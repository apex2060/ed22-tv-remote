package org.ed22.tvremote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RemoteSetupTest {
    private val key = "Q".repeat(700) + "= HOL-Kiosk@tv"

    class FakeClock : RemoteSetup.Clock { var t = 0L; override fun now() = t; override fun sleep(ms: Long) { t += ms } }

    /** The TV side: Ed22 TV app receiver + the system's pending adb request and its prompt. */
    inner class FakeTv(var sdk: Int = 33, var app: Boolean = true, var already: Boolean = false, var promptShows: Boolean = true,
                       var promptAfter: Int = 1, var keysWork: Boolean = true, var dropAt: Int = -1, var focusStart: String = "check") : Tv {
        val log = mutableListOf<String>()
        var state = "idle"; var pending = false; var prompt = false; var statusCalls = 0
        var focus = "check"; var checked = false
        override fun shell(command: String): String {
            log += command
            if (dropAt >= 0 && log.size >= dropAt) throw java.io.IOException("Broken pipe")
            return when {
                command == "getprop ro.build.version.sdk" -> "$sdk\n"
                command.endsWith("--es step begin") -> if (!app) "Broadcast completed: result=0\n" else {
                    state = if (already) "ok" else "waiting"; "Broadcast completed: result=1, data=\"key:$key\"\n" }
                command.endsWith("--es step status") -> {
                    statusCalls++
                    if (state == "waiting" && statusCalls >= promptAfter) { pending = true; prompt = promptShows }
                    "Broadcast completed: result=1, data=\"$state\"\n"
                }
                command.startsWith("service call adb 1 i32 1 s16 '") -> {
                    if (sdk >= 30 && pending && command == "service call adb 1 i32 1 s16 '$key'") { state = "ok"; pending = false }
                    "Result: Parcel(00000000    '....')\n"
                }
                command.startsWith("dumpsys window") -> if (prompt) "  mCurrentFocus=Window{1 u0 com.android.systemui/com.android.systemui.usb.UsbDebuggingActivity}\n" else "  mCurrentFocus=Window{2 u0 org.ed22.holkiosk/.MainActivity}\n"
                command.startsWith("input keyevent ") -> {
                    when (command.removePrefix("input keyevent ").toInt()) {
                        23 -> if (focus == "check") checked = !checked else if (focus == "allow" && prompt) {
                            prompt = false; if (keysWork && pending && checked) { state = "ok"; pending = false } }
                        20 -> if (focus == "check") focus = "cancel"
                        21 -> if (focus == "cancel") focus = "allow"
                        4 -> prompt = false
                    }
                    ""
                }
                else -> ""
            }
        }
        init { focus = focusStart }
        override fun install(apk: File) = "Success"
        override fun close() {}
    }

    private fun run(tv: FakeTv, useService: Boolean = true, clock: FakeClock = FakeClock()) = RemoteSetup(tv, Job(), clock, useService).run()

    @Test fun serviceAcceptsTheWaitingKeyAndClosesThePrompt() {
        val tv = FakeTv()
        val r = run(tv)
        assertTrue(r is RemoteSetup.Result.On && r.how == "service")
        assertFalse(tv.prompt)
        assertTrue(tv.log.none { it.startsWith("input keyevent 2") })   // no synthetic OK/Down/Left
    }

    @Test fun alreadyAcceptedKeyIsOnAtOnce() {
        val tv = FakeTv(already = true)
        val r = run(tv)
        assertEquals("already", (r as RemoteSetup.Result.On).how)
        assertTrue(tv.log.none { it.startsWith("service call") })
    }

    @Test fun olderTvUsesThePromptKeys() {
        val tv = FakeTv(sdk = 29)
        val r = run(tv)
        assertEquals("keys", (r as RemoteSetup.Result.On).how)
        assertEquals(listOf(23, 20, 21, 23), tv.log.filter { it.startsWith("input keyevent") }.map { it.substringAfterLast(' ').toInt() })
    }

    @Test fun keysOnlyModeWorksWhenFocusStartsOnTheCheckbox() {
        assertEquals("keys", (run(FakeTv(), useService = false) as RemoteSetup.Result.On).how)
    }

    @Test fun wrongFocusTimesOutWithoutFailingOrLooping() {
        val tv = FakeTv(focusStart = "cancel")
        val r = run(tv, useService = false)
        assertTrue(r is RemoteSetup.Result.Off)
        assertEquals(4, tv.log.count { it.startsWith("input keyevent") && !it.endsWith(" 4") })   // pressed once, not again
    }

    @Test fun promptNeverShowsGivesThePlainNoAnswerMessage() {
        val tv = FakeTv(sdk = 29, promptShows = false)
        assertEquals(RemoteSetup.Result.Off(RemoteSetup.OFF_NO_PROMPT), run(tv))
    }

    @Test fun oldTvAppWithoutTheReceiverIsSkipped() {
        assertEquals(RemoteSetup.Result.Off(RemoteSetup.OFF_OLD_APP), run(FakeTv(app = false)))
    }

    @Test fun adbDroppingMidWayIsOffNotACrash() {
        assertEquals(RemoteSetup.Result.Off(RemoteSetup.OFF_GENERIC), run(FakeTv(dropAt = 4)))
    }

    @Test fun cancelStopsIt() {
        val job = Job().apply { cancel() }
        try { RemoteSetup(FakeTv(), job, FakeClock()).run(); throw AssertionError("expected Cancelled") } catch (e: Cancelled) { }
    }

    @Test fun keyIsCheckedBeforeItGoesIntoTheShell() {
        assertFalse(RemoteSetup.KEY.matches("AAAA'; reboot; echo '"))
        assertFalse(RemoteSetup.KEY.matches("Q".repeat(700) + " x;rm"))
        assertTrue(RemoteSetup.KEY.matches(key))
    }

    @Test fun parsesAmBroadcastOutput() {
        assertEquals("ok", RemoteSetup.parseBroadcast("Broadcasting: Intent { }\nBroadcast completed: result=1, data=\"ok\"\n"))
        assertEquals(null, RemoteSetup.parseBroadcast("Broadcast completed: result=0\n"))
        assertEquals(null, RemoteSetup.parseBroadcast("Error: no receiver"))
    }

    @Test fun setupFinishesEvenWhenTheRemoteStepIsOff() {
        val dir = kotlin.io.path.createTempDirectory("tvr").toFile()
        val tv = SetupTest.FakeTv(installed = 99, owner = Plan.TV_PACKAGE)
        val phone = object : Phone {
            override fun fetchText(url: String) = """{"package":"org.ed22.holkiosk","versionCode":15,"versionName":"0.3.15","url":"https://x.test/a.apk","sha256":"${"a".repeat(64)}"}"""
            override fun download(url: String, to: File) = ""
            override fun apkInfo(apk: File) = null
        }
        val s = Setup({ tv }, phone, "https://x.test/u.json", dir)
        val steps = mutableListOf<Step>()
        s.run { steps += it }
        assertEquals(Step.REMOTE, steps.last())
        assertEquals(RemoteSetup.Result.Off(RemoteSetup.OFF_OLD_APP), s.remoteResult)
    }
}
