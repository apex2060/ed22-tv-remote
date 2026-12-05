package org.ed22.tvremote

import org.json.JSONObject

/**
 * AE-21 (Ryan t824u: "this part of the remote should act the same way as the parents remote - controlling through the firestore tv
 * object"): the child screen's remote buttons no longer press keys over adb. Each button writes a command to the TV's Firestore doc
 * (`share/library/myItems/kiosk_<owner>_<device>`, field `command`), exactly like the /me web remote, through Little Explorer's
 * bridge `request sendCommand` (it writes as the parent, or through tvShare for a TV the parent only controls through a share, and
 * stamps `id` / `at` / `by`). The HOL Kiosk TV app (0.3.18+) relays each key through its own adb. The status line comes from the
 * doc's `status` (bridge `getTvStatus`; an LE without it answers `getCommandResult`, which carries `childSession`). adb stays for Setup only.
 * Pure, JVM-tested.
 */
object TvDoc {
    /** The TV reports every few minutes (status.lastSeen); /me's online dot is 20 min. */
    const val ONLINE_MS = 20 * 60_000L
    const val RESULT_POLL_MS = 800L
    const val RESULT_WAIT_MS = 8_000L
    /** The first status read after a session starts (the poll after it is [ChildMode.SESSION_POLL_MS]): learns muted / online soon. */
    const val FIRST_STATUS_MS = 1_500L

    private fun key(name: String) = JSONObject().put("type", "key").put("keys", org.json.JSONArray().put(name))

    /**
     * The `command` for a button, the same shapes /me sends (tvShare accepts them too): `key {keys:[…]}`, `volume {delta | mute}`,
     * `media {action:'toggle'}`. [muted] = what the TV last said (null = not known): Mute sends the opposite. null = no command for a
     * child (the Power key).
     */
    fun command(k: Key, muted: Boolean?): JSONObject? = when (k) {
        Key.UP -> key("DPAD_UP"); Key.DOWN -> key("DPAD_DOWN"); Key.LEFT -> key("DPAD_LEFT"); Key.RIGHT -> key("DPAD_RIGHT")
        Key.OK -> key("DPAD_CENTER"); Key.BACK -> key("BACK"); Key.HOME -> key("HOME")
        Key.PLAY_PAUSE -> JSONObject().put("type", "media").put("action", "toggle")
        Key.VOL_UP -> JSONObject().put("type", "volume").put("delta", 1)
        Key.VOL_DOWN -> JSONObject().put("type", "volume").put("delta", -1)
        Key.MUTE -> JSONObject().put("type", "volume").put("mute", muted != true)
        Key.POWER -> null
    }

    /** The mute state a command leaves behind, or null when it isn't a mute command. */
    fun mutedAfter(cmd: JSONObject): Boolean? = if (cmd.optString("type") == "volume" && cmd.has("mute")) cmd.optBoolean("mute") else null

    fun sendParams(path: String, command: JSONObject): JSONObject = JSONObject().put("target", path).put("command", command)
    fun resultParams(path: String, id: String): JSONObject = JSONObject().put("target", path).put("id", id)
    fun statusParams(path: String): JSONObject = JSONObject().put("target", path)

    /** The TV doc's status as far as the remote cares. Null fields = the doc didn't say. */
    data class Status(val online: Boolean?, val windowOpen: Boolean?, val keysSetUp: Boolean?, val muted: Boolean?, val volume: Int?)

    /** getTvStatus's answer -> [Status]; null for anything else (an LE without it, an error, a TV with no status yet). */
    fun status(a: ChildMode.Answer, now: Long): Status? {
        val r = (a as? ChildMode.Answer.Ok)?.result ?: return null
        if (!r.has("hasStatus")) return null          // a getCommandResult answer: no status to read
        if (!r.optBoolean("hasStatus")) return Status(null, null, null, null, null)
        val seen = if (r.has("lastSeen") && !r.isNull("lastSeen")) r.optLong("lastSeen") else null
        return Status(
            online = seen?.let { now - it <= ONLINE_MS },
            windowOpen = r.optJSONObject("window")?.optBoolean("open"),
            keysSetUp = r.optJSONObject("keyService")?.let { if (it.has("paired")) it.optBoolean("paired") else null },
            muted = if (r.has("muted") && !r.isNull("muted")) r.optBoolean("muted") else null,
            volume = if (r.has("volume") && !r.isNull("volume")) r.optInt("volume") else null)
    }

    /** What to tell the child about the TV doc's state, or null when all is well (or not known). */
    fun note(s: Status?): String? = when {
        s == null -> null
        s.online == false -> "The TV looks off or not connected. Check that the TV is on."
        s.keysSetUp == false -> "The remote isn't set up on this TV yet. Ask a parent."
        s.windowOpen == false -> "The TV isn't open for you right now."
        else -> null
    }

    /**
     * The TV's status for a TV doc [path]: getTvStatus, and on an LE that doesn't know it (v1 without it) getCommandResult, whose answer
     * also carries `childSession`. [ask] = one bridge request.
     */
    fun statusVia(ask: (String, JSONObject) -> ChildMode.Answer, path: String): ChildMode.Answer {
        val a = ask("getTvStatus", statusParams(path))
        return if (a is ChildMode.Answer.Old) ask("getCommandResult", ChildMode.statusParams(ChildMode.Target("", path, "", emptyList()))) else a
    }

    /** sendCommand failed. */
    fun sendError(a: ChildMode.Answer): String = when (a) {
        is ChildMode.Answer.Err -> when (a.code) {
            "offline" -> "The tablet is offline. Connect to Wi-Fi and try again."
            "denied" -> a.message.ifBlank { "That TV said no." }
            else -> "Couldn't send it. Try again."
        }
        else -> "Update Little Explorer, then try again."
    }

    /**
     * getCommandResult's answer to a button: null = keep waiting; "" = it worked (nothing to say); else the line to show.
     * [timedOut] = [RESULT_WAIT_MS] passed with no answer.
     */
    fun resultText(r: JSONObject?, timedOut: Boolean): String? {
        when (r?.optString("state")) {
            "ok" -> return ""
            "failed" -> {
                val why = r.optString("why")
                return when {
                    why.startsWith("keys only work") || why == "window ended" -> "The TV isn't open for you right now."
                    why.startsWith("unknown type") -> "Update the TV app, then try again."
                    why.isBlank() -> "The TV couldn't do that."
                    else -> "The TV couldn't do that ($why)."
                }
            }
        }
        return if (timedOut) "The TV didn't answer. Is it on?" else null
    }
}
