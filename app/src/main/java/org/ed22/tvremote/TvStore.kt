package org.ed22.tvremote

import org.json.JSONArray
import org.json.JSONObject

/** One TV this phone knows: found by Search, or set up. [id] is "host:port". */
data class SavedTv(
    val host: String,
    val port: Int,
    val name: String,
    /** FOUND (answered on the adb port) < ALLOWED (adb let us in) < REMOTE (the TV app's remote keys are on). */
    val keys: Keys,
    /** Last time it answered (Search found it, a key worked, or setup ran); 0 = never. */
    val lastSeen: Long,
    /** CA-12 (Ryan t509u): the TV app's own device id ([TvIdentity]); "" until learned over adb (Setup, Set up remote, or a later connect). */
    val deviceId: String = "",
    /** Its TV record, `kiosk_<owner>_<deviceId>` (the doc id the parent's TV app picks are keyed by); "" until learned or while unpaired. */
    val docId: String = "",
) {
    enum class Keys { FOUND, ALLOWED, REMOTE }
    val id get() = idOf(host, port)
    val address get() = if (port == Plan.ADB_PORT) host else "$host:$port"
    /** The name to show: the one the family gave it, else "TV at <address>". */
    val label get() = name.ifBlank { "TV at $address" }

    companion object { fun idOf(host: String, port: Int) = "$host:$port" }
}

/**
 * The TVs this phone remembers and which one the remote controls. Plain JSON in two strings (so it is tested on the JVM):
 * `tvs` = the list, `active` = the id. An older install only has `last` (one address): that becomes the first entry the first time
 * the list is read. `last` is still written (the active TV's address) so Setup's address box and "Set up remote on TV at …" keep working.
 */
class TvStore(private val read: (String) -> String?, private val write: (String, String) -> Unit, private val now: () -> Long = System::currentTimeMillis) {

    fun all(): List<SavedTv> {
        val json = read(TVS)
        if (json == null) {
            val legacy = Plan.parseAddress(read(LAST).orEmpty()) ?: return emptyList()
            // Migration: the one TV an older version saved. It was set up (or at least connected) from here, so the adb key was allowed.
            val tv = SavedTv(legacy.first, legacy.second, "", SavedTv.Keys.ALLOWED, 0L)
            save(listOf(tv), tv.id)
            return listOf(tv)
        }
        return parse(json)
    }

    fun active(): SavedTv? {
        val list = all()
        val id = read(ACTIVE)
        return list.firstOrNull { it.id == id } ?: list.firstOrNull()
    }

    fun select(id: String) { val l = all(); if (l.any { it.id == id }) save(l, id) }

    /** Search found it: remember it (a new one is not made active, a known one keeps its name and key state). */
    fun found(host: String, port: Int) {
        val l = all(); val id = SavedTv.idOf(host, port)
        val old = l.firstOrNull { it.id == id }
        val next = if (old == null) l + SavedTv(host, port, "", SavedTv.Keys.FOUND, now()) else l.map { if (it.id == id) it.copy(lastSeen = now()) else it }
        save(next, activeId(l) ?: id)
    }

    /** Setup (or a key) worked on it: remember it, never lowering the key state, and make it the one the remote controls when [makeActive]. */
    fun worked(host: String, port: Int, keys: SavedTv.Keys, makeActive: Boolean = false) {
        val l = all(); val id = SavedTv.idOf(host, port)
        val old = l.firstOrNull { it.id == id }
        val tv = if (old == null) SavedTv(host, port, "", keys, now()) else old.copy(keys = maxOf(old.keys, keys), lastSeen = now())
        val next = if (old == null) l + tv else l.map { if (it.id == id) tv else it }
        save(next, if (makeActive) id else activeId(l) ?: id)
    }

    /** The TV app said who it is ([TvIdentity]); an unknown address is ignored. An empty doc id (unpaired) keeps the one known. */
    fun identify(host: String, port: Int, ident: TvIdentity) {
        val l = all(); val id = SavedTv.idOf(host, port)
        if (l.none { it.id == id }) return
        save(l.map { if (it.id == id) it.copy(deviceId = ident.deviceId, docId = ident.docId.ifEmpty { if (it.deviceId == ident.deviceId) it.docId else "" }) else it }, activeId(l))
    }

    /** A blank name goes back to "TV at <address>". */
    fun rename(id: String, name: String) {
        val l = all()
        save(l.map { if (it.id == id) it.copy(name = name.trim().take(MAX_NAME)) else it }, activeId(l))
    }

    /** Forget a TV (only this phone's list; the TV itself is not touched). The active one moves to the first left. */
    fun forget(id: String) {
        val l = all(); val next = l.filter { it.id != id }
        save(next, activeId(l)?.takeIf { it != id } ?: next.firstOrNull()?.id)
    }

    private fun activeId(l: List<SavedTv>) = read(ACTIVE)?.takeIf { id -> l.any { it.id == id } } ?: l.firstOrNull()?.id

    private fun save(l: List<SavedTv>, active: String?) {
        write(TVS, JSONArray().also { a ->
            l.forEach { a.put(JSONObject().put("host", it.host).put("port", it.port).put("name", it.name).put("keys", it.keys.name).put("lastSeen", it.lastSeen)
                .put("deviceId", it.deviceId).put("docId", it.docId)) }
        }.toString())
        write(ACTIVE, active.orEmpty())
        // The older single address, for Setup's address box.
        write(LAST, l.firstOrNull { it.id == active }?.address.orEmpty())
    }

    private fun parse(json: String): List<SavedTv> = try {
        val a = JSONArray(json)
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val addr = Plan.parseAddress("${o.optString("host")}:${o.optInt("port", Plan.ADB_PORT)}") ?: return@mapNotNull null
            SavedTv(addr.first, addr.second, o.optString("name"), runCatching { SavedTv.Keys.valueOf(o.optString("keys")) }.getOrDefault(SavedTv.Keys.FOUND), o.optLong("lastSeen", 0L),
                o.optString("deviceId"), o.optString("docId"))
        }.distinctBy { it.id }
    } catch (e: Exception) { emptyList() }

    companion object {
        const val TVS = "tvs"; const val ACTIVE = "active"; const val LAST = "last"; const val MAX_NAME = 40

        /** "Connected · seen 5 min ago" for the list. */
        fun describe(tv: SavedTv, now: Long): String {
            val state = when (tv.keys) { SavedTv.Keys.FOUND -> "Found, not set up yet"; SavedTv.Keys.ALLOWED -> "Connected"; SavedTv.Keys.REMOTE -> "Remote on" }
            return if (tv.lastSeen <= 0) state else "$state · ${ago(now - tv.lastSeen)}"
        }

        fun ago(ms: Long): String {
            val m = ms.coerceAtLeast(0) / 60_000
            return when {
                m < 1 -> "seen just now"
                m < 60 -> "seen $m min ago"
                m < 48 * 60 -> "seen ${m / 60} h ago"
                else -> "seen ${m / (24 * 60)} days ago"
            }
        }
    }
}

/**
 * CA-12 (Ryan t509u): which TV record a saved TV is. The TV app answers over the adb connection the phone already has
 * (ed22-hol-kiosk AdbSetupReceiver, shell-only): data "device=<Prefs.deviceId>;doc=<kiosk_<owner>_<deviceId> or empty>".
 * An older TV app doesn't answer -> null (the child screen falls back to matching by name).
 */
data class TvIdentity(val deviceId: String, val docId: String) {
    companion object {
        const val COMMAND = "am broadcast -n org.ed22.holkiosk/.AdbSetupReceiver --es step identity"
        private val DEVICE = Regex("^[A-Za-z0-9_-]{1,64}$")
        private val DOC = Regex("^kiosk_[A-Za-z0-9_-]{1,128}_([A-Za-z0-9_-]{1,64})$")

        /** `am broadcast` output -> the identity, or null (no answer / malformed / a doc id that isn't this device's). */
        fun parse(out: String): TvIdentity? {
            val data = RemoteSetup.parseBroadcast(out) ?: return null
            val f = data.split(';').mapNotNull { p -> p.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }.toMap()
            val dev = f["device"].orEmpty(); val doc = f["doc"].orEmpty()
            if (!DEVICE.matches(dev)) return null
            if (doc.isNotEmpty() && (!DOC.matches(doc) || !doc.endsWith("_$dev"))) return null
            return TvIdentity(dev, doc)
        }
    }
}
