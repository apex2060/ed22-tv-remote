package org.ed22.tvremote

import org.json.JSONArray
import org.json.JSONObject

/**
 * CA-12 phase 4 (Ryan t507u / t508u; ed22 tv-remote-web/CHILD-APPS-DESIGN.md §c): the child screen. Little Explorer's bridge
 * `request` v1 (ed22-kiosk PR #35) gives the child on the tablet and this app's tool instance for them (the parent's TV app picks in
 * `data.tv.targets` + `access.leftMs`). A tap sends `open {package, limitMs, studentId}` through `sendCommand` (LE replaces limitMs
 * with its own time left) and polls `getCommandResult`. No child (parent mode) or an LE too old to answer -> the full remote.
 * Pure, JVM-tested; the Android calls are in KioskLink / MainActivity.
 */
object ChildMode {
    const val METHOD = "request"
    const val POLL_MS = 2_000L
    const val WAIT_MS = 20_000L

    /** One bridge answer. [Old] = no answer / unknown method or type: an LE older than request v1 (or not there). */
    sealed class Answer {
        data class Ok(val result: JSONObject) : Answer()
        data class Err(val code: String, val message: String) : Answer()
        object Old : Answer()
    }

    fun answer(ok: Boolean?, result: String?, error: String?, message: String?): Answer = when {
        ok == null -> Answer.Old
        ok -> runCatching { Answer.Ok(JSONObject(result ?: "{}")) }.getOrElse { Answer.Err("error", "bad answer") }
        error == "unknown_type" -> Answer.Old
        else -> Answer.Err(error.orEmpty().ifEmpty { "error" }, message.orEmpty())
    }

    /** What the remote screen shows: the full remote (parent / old LE), the child screen, or an error with Retry. */
    sealed class Screen {
        object Full : Screen()
        data class Child(val studentId: String, val name: String, val view: ToolView, val session: Session? = null) : Screen()
        data class Problem(val text: String) : Screen()
    }

    data class App(val pkg: String, val label: String)

    /**
     * CA-12 (Ryan t517u): the child's running session on a TV. While there is one, the child screen shows the remote keys under the app tiles.
     * [until] = when the time ends (null = no limit), [since] = when this screen learned of it.
     */
    data class Session(val path: String, val until: Long?, val since: Long)

    /** A short moment after an open the TV may not have written `status.childSession` yet; an "ended" read inside it is not believed. */
    const val GRACE_MS = 15_000L
    const val SESSION_POLL_MS = 10_000L

    /** After a successful open on [path]: the session starts now and runs [limitMs] (null = no limit). */
    fun opened(path: String, limitMs: Long?, now: Long) = Session(path, limitMs?.let { now + it }, now)

    /** `status.childSession` ({active, studentId, until, ...}) -> a session when it is active for this child on [path] (not past `until`). */
    fun fromStatus(cs: JSONObject?, studentId: String, path: String, now: Long): Session? {
        if (cs == null || !cs.optBoolean("active") || cs.optString("studentId") != studentId) return null
        val until = if (!cs.has("until") || cs.isNull("until")) null else cs.optLong("until")
        if (until != null && until <= now) return null
        return Session(path, until, now)
    }

    /** getCommandResult's `childSession` from one answer (null = none, or no usable answer). */
    fun statusOf(a: Answer): JSONObject? = (a as? Answer.Ok)?.result?.optJSONObject("childSession")

    /**
     * The session after a poll: ended once its time is up; kept when the TV still shows it active for this child; when the TV shows it
     * ended, kept only inside [GRACE_MS] of the open; kept on an answer we could not read (offline), as only the clock ends it then.
     */
    fun next(s: Session, a: Answer, studentId: String, now: Long): Session? {
        if (s.until != null && now >= s.until) return null
        if (a !is Answer.Ok) return s
        return if (fromStatus(statusOf(a), studentId, s.path, now) != null || now - s.since < GRACE_MS) s else null
    }

    /** At screen start: the first shown TV whose status shows this child's session active. */
    fun firstActive(shown: List<Target>, status: (Target) -> Answer, studentId: String, now: Long): Session? =
        shown.firstNotNullOfOrNull { t -> fromStatus(statusOf(status(t)), studentId, t.path, now) }

    /** getCommandResult just to read the TV's `childSession` (the answer always carries it; the id only has to be there). */
    fun statusParams(t: Target): JSONObject = JSONObject().put("target", t.path).put("id", "0")
    data class Target(val id: String, val path: String, val title: String, val apps: List<App>)
    data class ToolView(val allowed: Boolean, val leftMs: Long?, val targets: List<Target>)

    /** getCurrentChild's answer -> Full (no child / old LE) or the child's id + name; anything else is a problem to retry. */
    fun child(a: Answer): Pair<String, String>? = (a as? Answer.Ok)?.result?.let { r ->
        r.optString("studentId").takeIf { it.isNotEmpty() }?.let { it to r.optString("name").ifBlank { "You" } }
    }

    fun isParentMode(a: Answer) = a is Answer.Old || (a is Answer.Err && a.code == "no_child")

    fun problem(a: Answer): String = when ((a as? Answer.Err)?.code) {
        "offline" -> "The tablet is offline. Connect to Wi-Fi and try again."
        "not_found" -> "Ask a parent to give you the TV Remote in Tools."
        "denied" -> "Little Explorer couldn't read your TV apps. Ask a parent."
        else -> "Couldn't reach Little Explorer. Try again."
    }

    fun toolView(r: JSONObject): ToolView {
        val a = r.optJSONObject("access") ?: JSONObject()
        val left = if (!a.has("leftMs") || a.isNull("leftMs")) null else a.optLong("leftMs")
        val t = r.optJSONObject("data")?.optJSONObject("tv")?.optJSONObject("targets") ?: JSONObject()
        val targets = t.keys().asSequence().mapNotNull { id ->
            val o = t.optJSONObject(id) ?: return@mapNotNull null
            val apps = (o.optJSONArray("apps") ?: JSONArray()).let { arr ->
                (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.filter { it.optString("package").isNotEmpty() }
                    .map { App(it.getString("package"), it.optString("label").ifBlank { it.getString("package") }) }
            }
            Target(id, o.optString("path"), o.optString("title").ifBlank { "TV" }, apps)
        }.filter { it.path.isNotEmpty() && it.apps.isNotEmpty() }.sortedBy { it.title.lowercase() }.toList()
        return ToolView(a.optBoolean("allowed", true) && (left == null || left > 0), left, targets)
    }

    /**
     * CA-12 follow-up (Ryan t513u): this app's time is TV time, not minutes on the tablet, so it tells Little Explorer not to time it
     * (`leTrack: false` on the child's instance of this tool, the bridge's `setToolFlag`). Written when the instance doesn't have it yet.
     */
    const val FLAG = "leTrack"
    fun needsFlag(r: JSONObject): Boolean = r.optJSONObject("data")?.opt(FLAG) != false
    fun flagParams(): JSONObject = JSONObject().put("name", FLAG).put("value", false)

    /** "45 min" / "1 h 5 min" (rounded up to the minute). */
    fun duration(ms: Long): String {
        val m = ((ms + 59_999) / 60_000).coerceAtLeast(0)
        return if (m < 60) "$m min" else if (m % 60 == 0L) "${m / 60} h" else "${m / 60} h ${m % 60} min"
    }

    /** "<Name> · 45 min left" / "<Name> · no limit" / "<Name> · no TV time left now". */
    fun header(name: String, v: ToolView): String = "$name · " + when {
        !v.allowed -> "no TV time left now"
        v.leftMs == null -> "no limit"
        else -> "${duration(v.leftMs)} left"
    }

    /**
     * The targets for the selected TV, by its identity (Ryan t509u): the target whose TV doc id is the saved TV's doc id, or ends in
     * `_<deviceId>` (kiosk_<owner>_<deviceId>). A TV whose identity is known but has no target shows nothing (no apps on this TV).
     * Only for a saved TV with no identity yet (an older TV app, not reached since): the only target, else a name match, else all.
     */
    fun forSelected(targets: List<Target>, selected: SavedTv?): List<Target> {
        val doc = selected?.docId.orEmpty(); val dev = selected?.deviceId.orEmpty()
        if (doc.isNotEmpty() || dev.isNotEmpty())
            return targets.filter { t -> val id = t.path.substringAfterLast('/').ifEmpty { t.id }; (doc.isNotEmpty() && id == doc) || (dev.isNotEmpty() && id.endsWith("_$dev")) }
        if (targets.size <= 1) return targets
        val n = selected?.label?.trim()?.lowercase().orEmpty()
        return targets.filter { it.title.trim().lowercase() == n }.ifEmpty { targets }
    }

    /** sendCommand params for a tap. limitMs is the time left as this screen knows it; LE puts its own number on the command. */
    fun sendParams(t: Target, pkg: String, studentId: String, leftMs: Long?): JSONObject = JSONObject()
        .put("target", t.path).put("studentId", studentId)
        .put("command", JSONObject().put("type", "open").put("package", pkg).put("limitMs", leftMs ?: JSONObject.NULL).put("studentId", studentId))

    /** sendCommand failed. */
    fun sendError(a: Answer.Err): String = when (a.code) {
        "limit" -> "No TV time left now."
        "offline" -> "The tablet is offline. Connect to Wi-Fi and try again."
        "denied" -> a.message.ifBlank { "That TV said no." }
        else -> "Couldn't send it. Try again."
    }

    /** getCommandResult's state / why, or null to keep waiting. [timedOut] = [WAIT_MS] passed. */
    fun resultText(r: JSONObject?, label: String, limitMs: Long?, timedOut: Boolean): String? {
        when (r?.optString("state")) {
            "ok" -> return if (limitMs == null) "$label is open." else "$label is open for ${duration(limitMs)}."
            "failed" -> {
                val why = r.optString("why")
                return when {
                    why.startsWith("TV is in use by") -> why
                    why.endsWith("is not in an open window") || why.startsWith("unknown type") -> "Update the TV app, then try again."
                    why.contains("not on") && why.contains("list") -> "$label isn't on your list for this TV any more."
                    why.isBlank() -> "The TV couldn't open $label."
                    else -> "The TV couldn't open $label ($why)."
                }
            }
        }
        return if (timedOut) "The TV didn't answer. Is it on?" else null
    }
}
