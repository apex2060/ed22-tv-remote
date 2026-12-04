package org.ed22.tvremote

/**
 * AE-24 (Ryan t492u): turns on the TV app's remote keys with no tap on the TV, while this phone is connected over adb.
 *
 * The Ed22 TV app sends its keys through the TV's own adb (127.0.0.1:5555), which the TV allows once per key ("Allow USB
 * debugging?"). Here the TV app starts that connection ([RECEIVER] "begin", which answers with its public key), and this phone
 * accepts the waiting request with the system's adb service, the same call the prompt's Allow + "Always allow" makes:
 * `service call adb 1 i32 1 s16 '<key>'` (IAdbManager.allowDebugging, Android 11+; the adb shell holds MANAGE_DEBUGGING). The
 * system only accepts it for the key that is waiting, so nothing else is allowed. If that call isn't there (older TV) or doesn't
 * help, it presses the prompt's keys instead (OK = tick "Always allow", Down, Left = Allow, OK), only while the prompt has focus.
 *
 * Never throws (except [Cancelled]): setup must finish even if the remote can't be turned on now; "Set up remote" tries again.
 */
class RemoteSetup(private val tv: Tv, private val job: Job = Job(), private val clock: Clock = Clock.Real,
                  private val useService: Boolean = true) {

    interface Clock { fun now(): Long; fun sleep(ms: Long)
        object Real : Clock { override fun now() = System.currentTimeMillis(); override fun sleep(ms: Long) = Thread.sleep(ms) } }

    sealed class Result {
        data class On(val ms: Long, val how: String) : Result()        // how: "already" | "service" | "keys"
        data class Off(val why: String) : Result()                    // plain words, shown small on the Done screen
    }

    fun run(): Result = try { steps() } catch (e: Cancelled) { throw e } catch (e: Exception) {
        if (job.cancelled) throw Cancelled() else Result.Off(OFF_GENERIC)
    }

    private fun steps(): Result {
        val t0 = clock.now()
        job.check()
        val sdk = tv.shell("getprop ro.build.version.sdk").trim().toIntOrNull() ?: 0
        // The TV asks about one key at a time: a request left from an earlier try would hold ours back, so close it first.
        closePrompt()
        val begin = parseBroadcast(tv.shell("am broadcast -n $RECEIVER --es step begin"))
            ?: return Result.Off(OFF_OLD_APP)
        val key = begin.removePrefix("key:").trim()
        if (!begin.startsWith("key:") || !KEY.matches(key)) return Result.Off(OFF_OLD_APP)

        var serviceTries = 0
        var keysSent = false
        var sawPrompt = false
        while (clock.now() - t0 < TIMEOUT_MS) {
            job.check()
            val state = parseBroadcast(tv.shell("am broadcast -n $RECEIVER --es step status")) ?: "error: no answer"
            when {
                state == "ok" -> {
                    closePrompt()
                    val how = when { keysSent -> "keys"; serviceTries > 0 -> "service"; else -> "already" }
                    return Result.On(clock.now() - t0, how)
                }
                state.startsWith("error") -> { closePrompt(); return Result.Off(OFF_GENERIC) }
                state == "waiting" -> {
                    val prompt = promptShowing()
                    sawPrompt = sawPrompt || prompt
                    if (useService && sdk >= 30 && serviceTries < SERVICE_TRIES) {
                        // Only the waiting key is accepted; a call before the request reaches the system is ignored, so repeat it.
                        tv.shell("service call adb 1 i32 1 s16 '$key'")
                        serviceTries++
                    } else if (prompt && !keysSent && clock.now() - t0 > KEYS_AFTER_MS) {
                        if (pressAllow()) keysSent = true
                    }
                }
            }
            clock.sleep(POLL_MS)
        }
        closePrompt()
        return Result.Off(if (sawPrompt) OFF_GENERIC else OFF_NO_PROMPT)
    }

    private fun focus() = tv.shell("dumpsys window | grep -m1 mCurrentFocus")
    private fun promptShowing() = focus().contains(PROMPT)

    /** OK (tick "Always allow", focused first), Down, Left (Allow), OK; each only while the prompt still has focus. */
    private fun pressAllow(): Boolean {
        for (code in listOf(23, 20, 21, 23)) {
            if (!promptShowing()) return false
            tv.shell("input keyevent $code")
        }
        return true
    }

    /** After the system allowed the key the prompt can stay up; Back closes it (the system ignores the late "no"). */
    private fun closePrompt() {
        repeat(2) { if (promptShowing()) { tv.shell("input keyevent 4"); clock.sleep(300) } else return }
    }

    companion object {
        const val RECEIVER = "org.ed22.holkiosk/.AdbSetupReceiver"
        const val PROMPT = "UsbDebuggingActivity"
        const val TIMEOUT_MS = 25_000L
        const val POLL_MS = 400L
        const val KEYS_AFTER_MS = 6_000L
        const val SERVICE_TRIES = 8
        /** An adb public key line: base64 and an optional plain comment. Checked before it goes into a shell command. */
        val KEY = Regex("""^[A-Za-z0-9+/]{100,2000}={0,2}( [A-Za-z0-9@._-]{1,64})?$""")

        /** `am broadcast` output -> the receiver's data, or null when nobody answered (TV app too old / not there). */
        fun parseBroadcast(out: String): String? {
            val m = Regex("""Broadcast completed: result=(-?\d+)(?:, data="(.*)")?""").find(out) ?: return null
            if (m.groupValues[1] != "1") return null
            return m.groupValues[2]
        }

        const val OFF_OLD_APP = "The Ed22 TV app on this TV is too old for remote buttons. It updates itself; try Set up remote later."
        const val OFF_NO_PROMPT = "The TV didn't answer the remote request. Try Set up remote later."
        const val OFF_GENERIC = "The remote buttons couldn't be turned on right now. Try Set up remote later."
    }
}
