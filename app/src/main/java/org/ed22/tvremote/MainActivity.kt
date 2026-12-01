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

/** One screen at a time: what to do on the TV -> find the TV -> set it up -> done (or a plain error with Try again). */
class MainActivity : Activity() {

    private lateinit var page: LinearLayout
    private val prefs by lazy { getSharedPreferences("tvremote", MODE_PRIVATE) }
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(28), dp(24), dp(32))
        }
        setContentView(ScrollView(this).apply { isFillViewport = true; addView(page) })
        showIntro()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            busy -> Unit                                   // setup running: stay
            page.tag == "intro" -> super.onBackPressed()
            else -> showIntro()
        }
    }

    // --- Screens ---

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
            found.forEach { ip -> bigButton("TV at $ip") { connect(ip, Plan.ADB_PORT) } }
        }
        val search = lightButton(if (found == null) "Search for the TV" else "Search again") {}
        search.setOnClickListener {
            val me = Scan.myIp(this)
            if (me == null) { showError("This device isn't on Wi-Fi. Connect it to the same Wi-Fi as the TV.", null); return@setOnClickListener }
            search.isEnabled = false
            search.text = "Searching…"
            thread { val list = Scan.find(me); runOnUiThread { if (page.tag == "find") showFind(list) } }
        }

        body("TV address (on the TV: Settings → Network & Internet → your Wi-Fi):", muted = true, top = 28)
        val field = EditText(this).apply {
            hint = "like 192.168.1.54"
            textSize = 22f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_GO
            setText(prefs.getString("last", ""))
            isSingleLine = true
        }
        page.addView(field)
        val go = { ->
            val addr = Plan.parseAddress(field.text.toString())
            if (addr == null) field.error = "Type the numbers like 192.168.1.54" else connect(addr.first, addr.second)
        }
        field.setOnEditorActionListener { _, _, _ -> go(); true }
        bigButton("Connect") { go() }
        lightButton("Back") { showIntro() }
    }

    private fun connect(host: String, port: Int) {
        currentFocus?.let { getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(it.windowToken, 0) }
        prefs.edit().putString("last", if (port == Plan.ADB_PORT) host else "$host:$port").apply()
        start("work")
        busy = true
        title("Setting up the TV")
        val note = body("Look at the TV. If it asks \"Allow USB debugging?\", tick \"Always allow\" and choose Allow.").apply {
            setBackgroundResource(R.drawable.card)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val rows = Step.values().associateWith { body("○  ${it.label}", muted = true, top = 14) }
        var current: Step? = null
        val setup = Setup(
            tv = { DadbTv(host, port, File(filesDir, "adb")) },
            phone = AndroidPhone(this),
            manifestUrl = BuildConfig.TV_MANIFEST_URL,
            workDir = File(cacheDir, "apk"),
        )
        thread {
            val result = runCatching {
                setup.run { step ->
                    runOnUiThread {   // all marks happen on the UI thread, in order
                        current?.let { mark(rows.getValue(it), "✓", it.label, false) }
                        mark(rows.getValue(step), "▶", step.label, true)
                        current = step
                        if (step.ordinal > Step.CONNECT.ordinal) note.visibility = View.GONE
                    }
                }
            }
            runOnUiThread {
                busy = false
                result.fold(
                    onSuccess = { showDone() },
                    onFailure = { showError(Errors.explain(it, host)) { connect(host, port) } },
                )
            }
        }
    }

    private fun showDone() {
        start("done")
        page.addView(ImageView(this).apply { setImageResource(R.drawable.pic_done) }, LinearLayout.LayoutParams(dp(96), dp(96)))
        title("Done!")
        body("The TV now shows a code.")
        body("On ed22.org go to Real Things → TVs → Add a TV, and type that code.", top = 12)
        bigButton("Set up another TV") { showIntro() }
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

    private fun start(tag: String) { page.removeAllViews(); page.tag = tag }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun title(text: String) = TextView(this).apply {
        this.text = text
        setTextAppearance(R.style.Title)
        setPadding(0, dp(8), 0, dp(12))
        page.addView(this)
    }

    private fun body(text: String, muted: Boolean = false, top: Int = 0) = TextView(this).apply {
        this.text = text
        setTextAppearance(R.style.Body)
        if (muted) setTextColor(getColor(R.color.muted))
        page.addView(this, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) })
    }

    private fun mark(row: TextView, sign: String, label: String, active: Boolean) {
        row.text = "$sign  $label"
        row.setTextColor(getColor(if (active) R.color.brand else R.color.ink))
        row.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun stepRow(icon: Int, number: String, text: String) {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(12), 0, dp(12)) }
        row.addView(ImageView(this).apply { setImageResource(icon) }, LinearLayout.LayoutParams(dp(52), dp(52)))
        row.addView(TextView(this).apply {
            this.text = number
            textSize = 26f
            setTypeface(null, Typeface.BOLD)
            setTextColor(getColor(R.color.brand))
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(dp(44), LinearLayout.LayoutParams.WRAP_CONTENT))
        row.addView(TextView(this).apply { this.text = text; setTextAppearance(R.style.Body) },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        page.addView(row)
    }

    private fun bigButton(text: String, onClick: () -> Unit) = button(R.style.BigButton, R.drawable.btn_big, android.R.color.white, text, onClick)
    private fun lightButton(text: String, onClick: () -> Unit) = button(R.style.LightButton, R.drawable.btn_light, R.color.brand, text, onClick)

    private fun button(style: Int, bg: Int, color: Int, text: String, onClick: () -> Unit) = Button(this, null, 0, style).apply {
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
