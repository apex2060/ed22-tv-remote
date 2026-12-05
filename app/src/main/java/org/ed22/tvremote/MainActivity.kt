package org.ed22.tvremote

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import kotlin.concurrent.thread

/**
 * One screen at a time. Starts on the remote. Setup (behind the parent PIN): what to do on the TV -> find the TV ->
 * set it up -> done. Every setup screen has a Back or Cancel that stops what is running and goes back.
 */
class MainActivity : Activity() {

    private lateinit var page: LinearLayout
    private val prefs by lazy { getSharedPreferences("tvremote", MODE_PRIVATE) }
    private val pin by lazy { PinStore(getSharedPreferences("tvremote_pin", MODE_PRIVATE)) }
    private val link by lazy { RemoteLink { host, port -> DadbTv(host, port, File(filesDir, "adb")) } }
    private val tvs by lazy { TvStore({ prefs.getString(it, null) }, { k, v -> prefs.edit().putString(k, v).apply() }) }   // the TVs this phone knows
    private var job: Job? = null      // the setup that is running, if any

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(20), dp(24), dp(28))
        }
        setContentView(ScrollView(this).apply { isFillViewport = true; addView(page) })
        showRemote()
    }

    override fun onDestroy() {
        stopSessionPoll()
        job?.cancel()
        link.close()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when (page.tag) {
            "remote" -> super.onBackPressed()
            "work" -> cancelSetup()
            "find" -> showIntro()
            else -> showRemote()
        }
    }

    // --- The TV we know ---

    /** The TV the remote controls now (the active one of the saved TVs; an older install's single TV is migrated on first read). */
    private fun savedTv(): Pair<String, Int>? = tvs.active()?.let { it.host to it.port }

    // --- Remote ---

    /**
     * CA-12 phase 4: with Little Explorer here, ask it for the child on the tablet. A child -> the child screen (their TV apps);
     * parent mode or an LE too old to answer -> the full remote below, as before.
     */
    private fun showRemote() {
        if (!KioskLink.verified(this)) return showFullRemote()
        start("remote")
        title("TV Remote")
        body("Loading…", muted = true)
        thread {
            val s = childScreen()
            runOnUiThread {
                if (page.tag != "remote") return@runOnUiThread
                when (s) {
                    ChildMode.Screen.Full -> showFullRemote()
                    is ChildMode.Screen.Child -> showChild(s)
                    is ChildMode.Screen.Problem -> showChildProblem(s.text)
                }
            }
        }
    }

    /** Off the main thread: getCurrentChild, then this app's tool instance for that child. */
    private fun childScreen(): ChildMode.Screen {
        val c = KioskLink.request(this, "getCurrentChild")
        if (ChildMode.isParentMode(c)) return ChildMode.Screen.Full
        val (sid, name) = ChildMode.child(c) ?: return ChildMode.Screen.Problem(ChildMode.problem(c))
        val t = KioskLink.request(this, "getToolInstance", org.json.JSONObject().put("tool", "app:$packageName").put("studentId", sid))
        if (t is ChildMode.Answer.Old) return ChildMode.Screen.Full
        val r = (t as? ChildMode.Answer.Ok)?.result ?: return ChildMode.Screen.Problem(ChildMode.problem(t))
        learnIdentity()
        if (ChildMode.needsFlag(r)) KioskLink.request(this, "setToolFlag", ChildMode.flagParams())   // once: the next read has it; an old LE just doesn't answer
        val view = ChildMode.toolView(r)
        // t517u: a session already running for this child on the selected TV (the app was reopened) -> the remote keys show at once
        val running = ChildMode.firstActive(ChildMode.forSelected(view.targets, tvs.active()),
            { t -> KioskLink.tvStatus(this, t.path) }, sid, System.currentTimeMillis())
        return ChildMode.Screen.Child(sid, name, view, running)
    }

    /** CA-12 (Ryan t509u): off the main thread, the active TV's identity over adb when not known yet (backfill for TVs saved before). */
    private val idAsked = java.util.Collections.synchronizedSet(HashSet<String>())   // key-press backfill: once per TV per run

    private fun learnIdentity(once: Boolean = false) {
        val tv = tvs.active() ?: return
        if (once && !idAsked.add(tv.id)) return
        if (tv.deviceId.isNotEmpty() && tv.docId.isNotEmpty()) return
        if (tv.keys == SavedTv.Keys.FOUND) return       // adb never let this phone in
        link.identity(tv.host, tv.port)?.let { tvs.identify(tv.host, tv.port, it) }
    }

    private fun showChildProblem(text: String) {
        start("remote")
        title("TV Remote")
        body(text, top = 8)
        gap(1f)
        bigButton("Try again") { showRemote() }
        lightButton("Setup") { askPin() }
    }

    /** "<Name> · 45 min left", then a big button per app the parent picked for the selected TV; a tap opens it on the TV. */
    private fun showChild(c: ChildMode.Screen.Child) {
        start("remote")
        title("TV Remote")
        body(ChildMode.header(c.name, c.view), top = 8)
        val msg = body("", muted = true, top = 4)
        val shown = ChildMode.forSelected(c.view.targets, tvs.active())
        if (shown.isEmpty()) body(if (c.view.targets.isEmpty()) "Ask a parent to pick TV apps for you (TV manager › Manage)."
            else "No TV apps for you on ${tvs.active()?.label ?: "this TV"}. Switch TV, or ask a parent.", muted = true, top = 8)
        var busy = false
        // t517u: the remote keys under the tiles while this child has a session on the TV. AE-21 (t824u): each key is a command written
        // to the TV's Firestore doc through Little Explorer (like the parent remote on /me), not an adb key; the status line is the doc's.
        var session: ChildMode.Session? = c.session
        val controls = childControls(msg, { session?.path }, { p -> shown.firstOrNull { it.path == p }?.title ?: tvs.active()?.label ?: "TV" })
        val render = { controls.visibility = if (session != null) View.VISIBLE else View.GONE }
        val watch = { s: ChildMode.Session? -> session = s; render(); if (s != null) pollSession(c.studentId, s, msg) { n -> session = n; render() } }
        for (t in shown) {
            if (shown.size > 1) body(t.title, top = 16)
            for (app in t.apps) bigButton(app.label) {
                if (busy) return@bigButton
                if (!c.view.allowed) { msg.text = "No TV time left now."; return@bigButton }
                busy = true
                msg.text = "Opening ${app.label} on ${t.title}…"
                thread {
                    val o = openOnTv(c, t, app)
                    runOnUiThread { busy = false; if (page.tag == "remote") { msg.text = o.text; if (o.session != null) watch(o.session) } }
                }
            }
        }
        page.addView(controls, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(70 * 5)).apply { topMargin = dp(12) })
        render()
        if (session != null) watch(session)
        gap(1f)
        lightButton("Refresh") { showRemote() }
        if (tvs.all().size > 1) lightButton("Switch TV (${tvs.all().size})") { showTvList(edit = false) }
        lightButton("Setup") { askPin() }
    }

    /** Off the main thread: sendCommand, then getCommandResult every 2 s for up to 20 s -> the line to show. */
    private class Opened(val text: String, val session: ChildMode.Session? = null)

    private fun openOnTv(c: ChildMode.Screen.Child, t: ChildMode.Target, app: ChildMode.App): Opened {
        val sent = KioskLink.request(this, "sendCommand", ChildMode.sendParams(t, app.pkg, c.studentId, c.view.leftMs))
        if (sent is ChildMode.Answer.Err) return Opened(ChildMode.sendError(sent))
        val r = (sent as? ChildMode.Answer.Ok)?.result ?: return Opened("Update Little Explorer, then try again.")
        val id = r.optString("id")
        val limit = if (r.isNull("limitMs")) null else r.optLong("limitMs")
        val start = System.currentTimeMillis()
        while (true) {
            Thread.sleep(ChildMode.POLL_MS)
            val res = (KioskLink.request(this, "getCommandResult", org.json.JSONObject().put("target", t.path).put("id", id)) as? ChildMode.Answer.Ok)?.result
            val now = System.currentTimeMillis()
            ChildMode.resultText(res, app.label, limit, now - start >= ChildMode.WAIT_MS)?.let {
                return Opened(it, if (res?.optString("state") == "ok") ChildMode.opened(t.path, limit, now) else null)
            }
        }
    }

    /**
     * The remote keys for the child screen (hidden until a session runs). [pathOf] = the TV doc of the running session (read at each tap),
     * [titleOf] = that TV's name for the status line. AE-21: a tap writes a command to that doc (see [pressOnTv]); no adb.
     */
    private fun childControls(status: TextView, pathOf: () -> String?, titleOf: (String) -> String): LinearLayout {
        val press: (Key) -> Unit = { key -> pathOf()?.let { p -> pressOnTv(p, titleOf(p), key, status) } }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            row(null, Key.UP, null, press)
            row(Key.LEFT, Key.OK, Key.RIGHT, press)
            row(null, Key.DOWN, null, press)
            row(Key.BACK, Key.PLAY_PAUSE, Key.HOME, press)
            row(Key.VOL_DOWN, Key.MUTE, Key.VOL_UP, press)
        }
    }

    // AE-21: button -> TvDoc command -> Little Explorer's sendCommand (writes the TV doc's `command`) -> the TV's answer (status.remote).
    private val sendExec by lazy { java.util.concurrent.Executors.newSingleThreadExecutor() }   // sends in tap order, one at a time
    @Volatile private var keyGen = 0
    @Volatile private var tvMuted: Boolean? = null

    private fun showKeyLine(status: TextView, text: String, bad: Boolean) = runOnUiThread {
        if (page.tag == "remote") { status.text = text; status.setTextColor(getColor(if (bad) R.color.on_chrome else R.color.on_chrome_muted)) }
    }

    /** One button on the child screen. A newer tap replaces the wait for the older one's answer; only a problem is shown. */
    private fun pressOnTv(path: String, title: String, key: Key, status: TextView) {
        val cmd = TvDoc.command(key, tvMuted) ?: return
        TvDoc.mutedAfter(cmd)?.let { tvMuted = it }
        val gen = ++keyGen
        sendExec.execute {
            val sent = KioskLink.request(this, "sendCommand", TvDoc.sendParams(path, cmd))
            val id = (sent as? ChildMode.Answer.Ok)?.result?.optString("id").orEmpty()
            if (id.isEmpty()) { TvDoc.mutedAfter(cmd)?.let { tvMuted = !it }; return@execute showKeyLine(status, TvDoc.sendError(sent), true) }
            thread {
                val start = System.currentTimeMillis()
                while (gen == keyGen) {
                    Thread.sleep(TvDoc.RESULT_POLL_MS)
                    val r = (KioskLink.request(this, "getCommandResult", TvDoc.resultParams(path, id)) as? ChildMode.Answer.Ok)?.result
                    val line = TvDoc.resultText(r, System.currentTimeMillis() - start >= TvDoc.RESULT_WAIT_MS) ?: continue
                    if (gen == keyGen) showKeyLine(status, line.ifEmpty { title }, line.isNotEmpty())
                    return@thread
                }
            }
        }
    }

    private val handler by lazy { android.os.Handler(mainLooper) }
    private var sessionPoll: Runnable? = null

    private fun stopSessionPoll() { sessionPoll?.let { handler.removeCallbacks(it) }; sessionPoll = null }

    /** While [s] runs: every [ChildMode.SESSION_POLL_MS] read the TV's childSession (and the clock); [update] gets the session, or null when it ended. */
    private fun pollSession(studentId: String, s: ChildMode.Session, status: TextView, update: (ChildMode.Session?) -> Unit) {
        stopSessionPoll()
        val tick = object : Runnable {
            override fun run() {
                thread {
                    val a = KioskLink.tvStatus(this@MainActivity, s.path)     // AE-21: the TV doc's status (online, window, keys, muted, childSession)
                    runOnUiThread {
                        if (sessionPoll !== this || page.tag != "remote") return@runOnUiThread
                        val now = System.currentTimeMillis()
                        val n = ChildMode.next(s, a, studentId, now)
                        TvDoc.status(a, now)?.let { st ->
                            st.muted?.let { tvMuted = it }
                            TvDoc.note(st)?.let { status.text = it; status.setTextColor(getColor(R.color.on_chrome)) }
                        }
                        update(n)
                        if (n != null) handler.postDelayed(this, ChildMode.SESSION_POLL_MS) else sessionPoll = null
                    }
                }
            }
        }
        sessionPoll = tick
        handler.postDelayed(tick, TvDoc.FIRST_STATUS_MS)
    }

    /** One key to the saved TV over adb (the parent remote's path, also used under the child's tiles); [status] shows [shown] or what went wrong. */
    private fun keyPress(tv: Pair<String, Int>, status: TextView, shown: String): (Key) -> Unit = { key ->
        link.send(tv.first, tv.second, key) { err ->
            runOnUiThread {
                if (err == null) tvs.worked(tv.first, tv.second, SavedTv.Keys.ALLOWED)   // it answered: last seen now
                if (err == null && tvs.active()?.deviceId.isNullOrEmpty()) thread { learnIdentity(once = true) }   // backfill (CA-12)
                if (page.tag == "remote") {
                    status.text = err ?: shown
                    status.setTextColor(getColor(if (err == null) R.color.on_chrome_muted else R.color.on_chrome))
                }
            }
        }
    }

    private fun showFullRemote() {
        start("remote")
        title("TV Remote")
        val tv = savedTv()
        if (tv == null) {
            body("No TV yet.", top = 8)
            body("Tap Setup to connect your first TV.", muted = true)
            gap(1f)
        } else {
            val shown = tvs.active()?.label ?: "TV at ${tv.first}"
            val status = body(shown, muted = true)
            val press = keyPress(tv, status, shown)
            val pad = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            page.addView(pad, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(8) })
            pad.row(null, Key.UP, null, press)
            pad.row(Key.LEFT, Key.OK, Key.RIGHT, press)
            pad.row(null, Key.DOWN, null, press)
            pad.row(Key.BACK, null, Key.HOME, press)
            pad.row(Key.VOL_DOWN, Key.MUTE, Key.VOL_UP, press)
            pad.row(null, Key.POWER, null, press)
        }
        if (tv != null) lightButton("Switch TV (${tvs.all().size})") { showTvList(edit = false) }
        lightButton("Setup") { askPin() }
    }

    // --- Saved TVs: switch (anyone), rename / forget (behind the parent PIN like Setup) ---

    private fun showTvList(edit: Boolean) {
        start("tvs")
        title(if (edit) "Edit TVs" else "Switch TV")
        val list = tvs.all()
        val active = tvs.active()?.id
        val now = System.currentTimeMillis()
        if (list.isEmpty()) body("No TVs yet. Tap Setup on the remote to connect one.", muted = true)
        list.forEach { tv ->
            val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundResource(R.drawable.card); setPadding(dp(16), dp(14), dp(16), dp(14)) }
            card.addView(TextView(this).apply {
                text = (if (tv.id == active) "● " else "○ ") + tv.label
                setTextAppearance(R.style.Body)
                if (tv.id == active) setTypeface(null, Typeface.BOLD)
            })
            card.addView(TextView(this).apply { text = "${tv.address} · ${TvStore.describe(tv, now)}"; setTextAppearance(R.style.Body); setTextColor(getColor(R.color.on_chrome_muted)); textSize = 14f })
            if (edit) {
                val row = LinearLayout(this).apply { gravity = Gravity.END }
                row.addView(smallButton("Rename") { renameTv(tv) })
                row.addView(smallButton("Forget") { forgetTv(tv) })
                card.addView(row)
            } else {
                card.setOnClickListener { tvs.select(tv.id); showRemote() }
            }
            page.addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        }
        gap(1f)
        if (!edit && list.isNotEmpty()) lightButton("Edit TVs") { askPin { showTvList(edit = true) } }
        lightButton("Back") { showRemote() }
    }

    private fun smallButton(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text; isAllCaps = false; stateListAnimator = null
        setBackgroundResource(R.drawable.btn_light); setTextColor(getColor(R.color.on_chrome))
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(44)).apply { topMargin = dp(8); marginStart = dp(8) }
    }

    private fun renameTv(tv: SavedTv) {
        val field = EditText(this).apply {
            setText(tv.name); hint = "TV at ${tv.address}"; isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            filters = arrayOf(android.text.InputFilter.LengthFilter(TvStore.MAX_NAME))
            setSelection(text.length)
        }
        android.app.AlertDialog.Builder(this).setTitle("Name this TV").setView(field)
            .setPositiveButton("Save") { _, _ -> tvs.rename(tv.id, field.text.toString()); showTvList(edit = true) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun forgetTv(tv: SavedTv) {
        android.app.AlertDialog.Builder(this).setTitle("Forget ${tv.label}?")
            .setMessage("It is removed from this phone's list only. The TV is not changed, and you can find it again with Setup.")
            .setPositiveButton("Forget") { _, _ -> tvs.forget(tv.id); if (tvs.all().isEmpty()) showRemote() else showTvList(edit = true) }
            .setNegativeButton("Cancel", null).show()
    }

    private val labels = mapOf(Key.UP to "▲", Key.DOWN to "▼", Key.LEFT to "◀", Key.RIGHT to "▶", Key.OK to "OK", Key.BACK to "Back",
        Key.HOME to "Home", Key.VOL_UP to "Vol +", Key.VOL_DOWN to "Vol −", Key.MUTE to "Mute", Key.POWER to "Power", Key.PLAY_PAUSE to "▶❚❚")

    private fun LinearLayout.row(a: Key?, b: Key?, c: Key?, press: (Key) -> Unit) {
        val r = LinearLayout(this@MainActivity).apply { gravity = Gravity.CENTER }
        for (k in listOf(a, b, c)) {
            if (k == null) {
                r.addView(View(this@MainActivity), LinearLayout.LayoutParams(0, dp(60), 1f).apply { setMargins(dp(5), dp(5), dp(5), dp(5)) })
            } else {
                val big = k == Key.OK
                val btn = Button(this@MainActivity).apply {
                    text = labels.getValue(k)
                    textSize = if (k in setOf(Key.UP, Key.DOWN, Key.LEFT, Key.RIGHT)) 24f else 19f
                    isAllCaps = false
                    stateListAnimator = null
                    setBackgroundResource(if (big) R.drawable.btn_big else R.drawable.btn_light)
                    setTextColor(getColor(if (big) android.R.color.white else R.color.on_chrome))
                    setOnClickListener { press(k) }
                }
                r.addView(btn, LinearLayout.LayoutParams(0, dp(60), 1f).apply { setMargins(dp(5), dp(5), dp(5), dp(5)) })
            }
        }
        addView(r, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    // --- Parent PIN (opens Setup) ---

    private fun askPin(then: () -> Unit = { showIntro() }) {
        // With Little Explorer here (right app, right signing key) its parent PIN opens Setup; otherwise this app's own PIN.
        if (!KioskLink.verified(this)) return askLocalPin(then)
        start("pin")
        title("Parent PIN")
        body("Type your parent PIN (the one from your Ed22 account) to open Setup.", muted = true)
        val field = pinField()
        val msg = body("", top = 8)
        var busy = false
        val go = go@{
            val typed = field.text.toString()
            if (busy || typed.isEmpty()) return@go
            busy = true
            msg.text = "Checking…"
            thread {
                val a = KioskLink.verifyParentPin(this, typed)
                runOnUiThread {
                    busy = false
                    if (page.tag != "pin") return@runOnUiThread
                    when (a) {
                        KioskPlan.Answer.Ok -> { hideKeyboard(); then() }
                        KioskPlan.Answer.Wrong -> { field.setText(""); msg.text = "That PIN isn't right." }
                        is KioskPlan.Answer.Locked -> { field.setText(""); msg.text = "Too many tries. Wait ${(a.ms + 59_999) / 60_000} min and try again." }
                        KioskPlan.Answer.Unavailable -> msg.text = "Couldn't check the PIN right now. Make sure this device is online and try again."
                        KioskPlan.Answer.Fallback -> { hideKeyboard(); askLocalPin(then) }   // no parent PIN to check against in Little Explorer, or it didn't answer
                    }
                }
            }
        }
        field.setOnEditorActionListener { _, _, _ -> go(); true }
        bigButton("OK") { go() }
        lightButton("Back") { hideKeyboard(); showRemote() }
    }

    /** This app's own parent PIN (used when Little Explorer isn't here or has no parent PIN). */
    private fun askLocalPin(then: () -> Unit = { showIntro() }) {
        if (!pin.hasPin()) return showNewPin(then)
        start("pin")
        title("Parent PIN")
        body("Type the parent PIN to open Setup.", muted = true)
        val field = pinField()
        val msg = body("", top = 8)
        val go = {
            when (pin.verify(field.text.toString())) {
                Pin.Check.OK -> { hideKeyboard(); then() }
                Pin.Check.LOCKED -> { field.setText(""); msg.text = "Too many tries. Wait ${(pin.lockedForMs() + 59_999) / 60_000} min and try again." }
                Pin.Check.WRONG -> { field.setText(""); msg.text = "That PIN isn't right." }
            }
        }
        field.setOnEditorActionListener { _, _, _ -> go(); true }
        bigButton("OK") { go() }
        lightButton("Back") { hideKeyboard(); showRemote() }
    }

    private fun showNewPin(then: () -> Unit = { showIntro() }) {
        start("pin")
        title("Choose a parent PIN")
        body("4 to 8 numbers. You'll need it to open Setup, so children can't change the TV.", muted = true)
        val a = pinField()
        val b = pinField().apply { hint = "Type it again" }
        val msg = body("", top = 8)
        bigButton("Save PIN") {
            val x = a.text.toString()
            when {
                !Pin.REGEX.matches(x) -> msg.text = "The PIN must be 4 to 8 numbers."
                x != b.text.toString() -> msg.text = "The two PINs don't match."
                else -> { pin.set(x); hideKeyboard(); then() }
            }
        }
        lightButton("Back") { hideKeyboard(); showRemote() }
    }

    private fun pinField() = EditText(this).apply {
        hint = "PIN"
        textSize = 24f
        setTextColor(getColor(R.color.on_chrome))
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        imeOptions = EditorInfo.IME_ACTION_DONE
        isSingleLine = true
        page.addView(this)
    }

    private fun hideKeyboard() {
        currentFocus?.let { getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(it.windowToken, 0) }
    }

    // --- Setup screens ---

    private fun showIntro() {
        start("intro")
        title("Set up an Ed22 TV")
        body("Do these on the TV with its remote. This device must be on the same Wi-Fi as the TV.", muted = true)
        stepRow(R.drawable.pic_tv, "1", "Use a new TV, or reset it. When it asks, choose \"Set up basic TV\" and don't sign in to Google.")
        stepRow(R.drawable.pic_settings, "2", "Open Settings → System → About.")
        stepRow(R.drawable.pic_tap, "3", "Click \"Android TV OS build\" 7 times, until it says you are a developer.")
        stepRow(R.drawable.pic_toggle, "4", "Go back to System → Developer options and turn on \"USB debugging\".")
        stepRow(R.drawable.pic_wifi, "5", "Make sure the TV is on the same Wi-Fi as this device.")
        bigButton("Next") { showFind() }
        savedTv()?.let { (h, p) -> lightButton("Set up remote on TV at $h") { setUpRemote(h, p) } }
        lightButton("Back") { showRemote() }
    }

    /** "Set up remote": only the last step, for a TV that is already set up (or whose remote step didn't work). */
    private fun setUpRemote(host: String, port: Int) {
        start("work")
        title("Setting up the remote")
        body("Setting up remote…", muted = true)
        gap(1f)
        lightButton("Cancel") { cancelSetup() }
        val mine = Job().also { job = it }
        var ident: TvIdentity? = null
        thread {
            val result = runCatching {
                DadbTv(host, port, File(filesDir, "adb")).also { t -> mine.onCancel { t.close() } }.use { t ->
                    t.shell("echo ok").let { if (!it.contains("ok")) throw Problem("The TV answered, but not the way a TV should.") }
                    RemoteSetup(t, mine).run().also { r -> runCatching { TvIdentity.parse(t.shell(TvIdentity.COMMAND)) }.getOrNull()?.let { ident = it } }
                }
            }
            runOnUiThread {
                if (job !== mine) return@runOnUiThread
                job = null
                result.fold(
                    onSuccess = { r -> ident?.let { tvs.worked(host, port, SavedTv.Keys.ALLOWED); tvs.identify(host, port, it) }
                        if (r is RemoteSetup.Result.On) { tvs.worked(host, port, SavedTv.Keys.REMOTE); showDone(remoteOnly = true) } else showError((r as RemoteSetup.Result.Off).why) { setUpRemote(host, port) } },
                    onFailure = { showError(Errors.explain(it, host)) { setUpRemote(host, port) } },
                )
            }
        }
    }

    private fun showFind(found: List<String>? = null) {
        start("find")
        title("Find the TV")
        if (found == null) {
            body("Tap Search, or type the TV's address below.", muted = true)
        } else if (found.isEmpty()) {
            body("No TV found. Check step 4 (USB debugging) and the Wi-Fi, or type the address below.")
        } else {
            body("Tap your TV:")
            val known = tvs.all().associateBy { it.id }
            found.forEach { ip -> bigButton(known[SavedTv.idOf(ip, Plan.ADB_PORT)]?.label ?: "TV at $ip") { connect(ip, Plan.ADB_PORT) } }
        }
        val search = lightButton(if (found == null) "Search for the TV" else "Search again") {}
        search.setOnClickListener {
            val me = Scan.myIp(this)
            if (me == null) { showError("This device isn't on Wi-Fi. Connect it to the same Wi-Fi as the TV.", null); return@setOnClickListener }
            search.isEnabled = false
            search.text = "Searching…"
            thread {
                val list = Scan.find(me)
                runOnUiThread { list.forEach { tvs.found(it, Plan.ADB_PORT) }; if (page.tag == "find") showFind(list) }   // remembered even if the screen moved on
            }
        }

        body("TV address (on the TV: Settings → Network & Internet → your Wi-Fi):", muted = true, top = 28)
        val field = EditText(this).apply {
            hint = "like 192.168.1.54"
            textSize = 22f
            setTextColor(getColor(R.color.on_chrome))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_GO
            setText(tvs.active()?.address.orEmpty())
            isSingleLine = true
        }
        page.addView(field)
        val go = { ->
            val addr = Plan.parseAddress(field.text.toString())
            if (addr == null) field.error = "Type the numbers like 192.168.1.54" else connect(addr.first, addr.second)
        }
        field.setOnEditorActionListener { _, _, _ -> go(); true }
        bigButton("Connect") { go() }
        lightButton("Back") { hideKeyboard(); showIntro() }
    }

    private fun connect(host: String, port: Int) {
        hideKeyboard()
        start("work")
        title("Setting up the TV")
        val note = body("Look at the TV. If it asks \"Allow USB debugging?\", tick \"Always allow\" and choose Allow.").apply {
            setBackgroundResource(R.drawable.card)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val rows = Step.values().associateWith { body("○  ${it.label}", muted = true, top = 14) }
        var current: Step? = null
        gap(1f)
        lightButton("Cancel") { cancelSetup() }
        val mine = Job().also { job = it }
        val setup = Setup(
            tv = { DadbTv(host, port, File(filesDir, "adb")) },
            phone = AndroidPhone(this),
            manifestUrl = BuildConfig.TV_MANIFEST_URL,
            workDir = File(cacheDir, "apk"),
        )
        thread {
            val result = runCatching {
                setup.run(mine) { step ->
                    runOnUiThread {   // all marks happen on the UI thread, in order
                        if (job !== mine) return@runOnUiThread
                        current?.let { mark(rows.getValue(it), "✓", it.label, false) }
                        mark(rows.getValue(step), "▶", if (step == Step.REMOTE) "Setting up remote…" else step.label, true)
                        current = step
                        if (step.ordinal > Step.CONNECT.ordinal) note.visibility = View.GONE
                    }
                }
            }
            runOnUiThread {
                if (job !== mine) return@runOnUiThread       // cancelled: the screen has already moved on
                job = null
                result.fold(
                    onSuccess = {
                        tvs.worked(host, port, if (setup.remoteResult is RemoteSetup.Result.On) SavedTv.Keys.REMOTE else SavedTv.Keys.ALLOWED, makeActive = true)
                        thread { learnIdentity() }      // the TV just set up is the active one (CA-12, Ryan t509u)
                        showDone(setup.remoteResult)
                    },
                    onFailure = { showError(Errors.explain(it, host)) { connect(host, port) } },
                )
            }
        }
    }

    /** Stops the setup that is running (closes the adb connection and the download) and goes back to the find screen. */
    private fun cancelSetup() {
        job?.cancel()
        job = null
        showFind()
    }

    private fun showDone(remote: RemoteSetup.Result? = null, remoteOnly: Boolean = false) {
        start("done")
        page.addView(ImageView(this).apply { setImageResource(R.drawable.pic_done) }, LinearLayout.LayoutParams(dp(96), dp(96)))
        title("Done!")
        if (remoteOnly) {
            body("The remote buttons are on for this TV.")
        } else {
            body("The TV now shows a code.")
            body("On ed22.org go to Real Things → TVs → Add a TV, and type that code.", top = 12)
            // The TV works without them; Setup → "Set up remote on TV at …" tries again later.
            if (remote is RemoteSetup.Result.Off) body(remote.why, muted = true, top = 12)
        }
        gap(1f)
        bigButton("Open the remote") { showRemote() }
        lightButton("Set up another TV") { showIntro() }
    }

    private fun showError(message: String, retry: (() -> Unit)?) {
        start("error")
        page.addView(ImageView(this).apply { setImageResource(R.drawable.pic_error) }, LinearLayout.LayoutParams(dp(80), dp(80)))
        title("That didn't work")
        body(message)
        if (retry != null) bigButton("Try again") { retry() }
        lightButton("Back") { showFind() }
    }

    // --- Little view helpers ---

    private fun start(tag: String) { stopSessionPoll(); page.removeAllViews(); page.tag = tag }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun gap(weight: Float) = page.addView(View(this), LinearLayout.LayoutParams(0, 0, weight))

    private fun title(text: String) = TextView(this).apply {
        this.text = text
        setTextAppearance(R.style.Title)
        setPadding(0, dp(8), 0, dp(12))
        page.addView(this)
    }

    private fun body(text: String, muted: Boolean = false, top: Int = 0) = TextView(this).apply {
        this.text = text
        setTextAppearance(R.style.Body)
        if (muted) setTextColor(getColor(R.color.on_chrome_muted))
        page.addView(this, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) })
    }

    private fun mark(row: TextView, sign: String, label: String, active: Boolean) {
        row.text = "$sign  $label"
        row.setTextColor(getColor(if (active) R.color.accent else R.color.on_chrome))
        row.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun stepRow(icon: Int, number: String, text: String) {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(12), 0, dp(12)) }
        row.addView(ImageView(this).apply { setImageResource(icon) }, LinearLayout.LayoutParams(dp(52), dp(52)))
        row.addView(TextView(this).apply {
            this.text = number
            textSize = 26f
            setTypeface(null, Typeface.BOLD)
            setTextColor(getColor(R.color.accent))
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(dp(44), LinearLayout.LayoutParams.WRAP_CONTENT))
        row.addView(TextView(this).apply { this.text = text; setTextAppearance(R.style.Body) },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        page.addView(row)
    }

    private fun bigButton(text: String, onClick: () -> Unit) = button(R.drawable.btn_big, android.R.color.white, text, onClick)
    private fun lightButton(text: String, onClick: () -> Unit) = button(R.drawable.btn_light, R.color.on_chrome, text, onClick)

    private fun button(bg: Int, color: Int, text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        setBackgroundResource(bg)
        setTextColor(getColor(color))
        textSize = 21f
        isAllCaps = false
        gravity = Gravity.CENTER
        stateListAnimator = null
        setOnClickListener { onClick() }
        page.addView(this, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(64)).apply { topMargin = dp(16) })
    }
}
