package org.ed22.tvremote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SetupTest {
    private val sha = "a".repeat(64)
    private val manifest = """{"package":"org.ed22.holkiosk","versionCode":15,"versionName":"0.3.15","url":"https://x.test/a.apk","sha256":"$sha"}"""

    class FakeTv(var accounts: Int = 0, var owner: String? = null, var installed: Long = 0, var dpmOut: String = "Success: Device owner set",
                 var a11y: String = "null") : Tv {
        val log = mutableListOf<String>()
        var installs = 0
        override fun shell(command: String): String {
            log += command
            return when {
                command == "echo ok" -> "ok\n"
                command == "dumpsys device_policy" -> owner?.let { "Device Owner:\n  admin=ComponentInfo{$it/$it.Admin}\n" } ?: "none"
                command == "dumpsys account" -> "  Accounts: $accounts\n"
                command.startsWith("dumpsys package") -> if (installed > 0) "versionCode=$installed minSdk=28" else ""
                command.startsWith("dpm set-device-owner") -> dpmOut
                command == "settings get secure enabled_accessibility_services" -> a11y
                else -> ""
            }
        }
        override fun install(apk: File): String { installs++; return "Success" }
        override fun close() {}
    }

    inner class FakePhone(var fileSha: String = sha, var pkg: String = Plan.TV_PACKAGE, var cert: String = Plan.TV_CERT_SHA256) : Phone {
        var downloads = 0
        override fun fetchText(url: String) = manifest
        override fun download(url: String, to: File): String { downloads++; to.writeText("apk"); return fileSha }
        override fun apkInfo(apk: File) = pkg to listOf(cert)
    }

    private val dir: File = Files.createTempDirectory("tvr").toFile()

    private fun run(tv: FakeTv, phone: Phone): List<Step> {
        val steps = mutableListOf<Step>()
        Setup({ tv }, phone, "https://x.test/update.json", dir).run { steps += it }
        return steps
    }

    private fun fails(tv: FakeTv, phone: Phone, message: String) {
        try { run(tv, phone); fail("expected a problem") } catch (e: Problem) { assertEquals(message, e.message) }
    }

    @Test fun freshTvDoesEveryStepInOrder() {
        val tv = FakeTv()
        assertEquals(Step.values().toList(), run(tv, FakePhone()))
        assertEquals(1, tv.installs)
        assertTrue("dpm set-device-owner ${Plan.TV_ADMIN}" in tv.log)
        assertTrue("settings put secure enabled_accessibility_services ${Plan.TV_KEY_FILTER}" in tv.log)
        assertTrue("settings put secure accessibility_enabled 1" in tv.log)
        assertTrue("am start -n ${Plan.TV_ACTIVITY}" in tv.log)
        assertTrue(tv.log.indexOf("am start -n ${Plan.TV_ACTIVITY}") < tv.log.indexOf("getprop ro.build.version.sdk"))
        assertTrue(dir.listFiles().isNullOrEmpty())   // the downloaded APK is removed
    }

    @Test fun accountOnTvStopsBeforeDownload() {
        val phone = FakePhone()
        fails(FakeTv(accounts = 1), phone, Plan.HAS_ACCOUNT)
        assertEquals(0, phone.downloads)
    }

    @Test fun otherOwnerStops() = fails(FakeTv(owner = "com.other"), FakePhone(), Plan.OTHER_OWNER)

    @Test fun badHashPackageOrCertIsRefusedAndNotInstalled() {
        for (phone in listOf(FakePhone(fileSha = "b".repeat(64)), FakePhone(pkg = "com.evil"), FakePhone(cert = "c".repeat(64)))) {
            val tv = FakeTv()
            fails(tv, phone, Plan.BAD_DOWNLOAD)
            assertEquals(0, tv.installs)
        }
    }

    @Test fun dpmRefusalIsExplained() = fails(FakeTv(dpmOut = "Not allowed to set the device owner because there are already some accounts on the device"), FakePhone(), Plan.HAS_ACCOUNT)

    @Test fun rerunOnFinishedTvSkipsInstallAndOwner() {
        val tv = FakeTv(owner = Plan.TV_PACKAGE, installed = 15, accounts = 1, a11y = Plan.TV_KEY_FILTER)
        val phone = FakePhone()
        run(tv, phone)
        assertEquals(0, phone.downloads)
        assertEquals(0, tv.installs)
        assertTrue(tv.log.none { it.startsWith("dpm") })
    }

    @Test fun olderInstallIsUpdated() {
        val tv = FakeTv(owner = Plan.TV_PACKAGE, installed = 13)
        run(tv, FakePhone())
        assertEquals(1, tv.installs)
        assertTrue(tv.log.none { it.startsWith("dpm") })
    }

    // --- Cancel ---

    @Test fun cancelBeforeStartThrowsCancelledAndTouchesNothing() {
        val tv = FakeTv(); val job = Job(); job.cancel()
        try { Setup({ tv }, FakePhone(), "https://x.test/update.json", dir).run(job) {}; fail("expected Cancelled") } catch (_: Cancelled) {}
        assertEquals(0, tv.installs)
        assertTrue(tv.log.none { it.startsWith("dpm") })
    }

    @Test fun cancelBetweenStepsStopsTheRest() {
        val tv = FakeTv(); val job = Job()
        try { Setup({ tv }, FakePhone(), "https://x.test/update.json", dir).run(job) { if (it == Step.DOWNLOAD) job.cancel() }; fail("expected Cancelled") } catch (_: Cancelled) {}
        assertEquals(0, tv.installs)
        assertTrue(tv.log.none { it.startsWith("dpm") })
    }

    @Test fun cancelWhileBlockedClosesTvAndPhoneAndIsNotAnError() {
        val closed = java.util.concurrent.atomic.AtomicBoolean(false)
        val aborted = java.util.concurrent.atomic.AtomicBoolean(false)
        val started = java.util.concurrent.CountDownLatch(1)
        val tv = object : Tv {
            override fun shell(command: String): String { started.countDown(); while (!closed.get()) Thread.sleep(5); throw java.io.IOException("closed") }
            override fun install(apk: File) = "Success"
            override fun close() { closed.set(true) }
        }
        val phone = object : Phone {
            override fun fetchText(url: String) = manifest
            override fun download(url: String, to: File) = sha
            override fun apkInfo(apk: File): Pair<String, List<String>>? = null
            override fun abort() { aborted.set(true) }
        }
        val job = Job(); var result: Throwable? = null
        val t = Thread { try { Setup({ tv }, phone, "https://x.test/update.json", dir).run(job) {} } catch (e: Throwable) { result = e } }
        t.start(); assertTrue(started.await(2, java.util.concurrent.TimeUnit.SECONDS))
        job.cancel(); t.join(2000)
        assertTrue(!t.isAlive); assertTrue(result is Cancelled); assertTrue(closed.get()); assertTrue(aborted.get())
    }

    // --- Remote ---

    @Test fun remoteSendsKeyCodesAndKeepsOneConnection() {
        val tv = FakeTv(); var opened = 0
        val link = RemoteLink { _, _ -> opened++; tv }
        assertEquals(null, link.sendNow("1.2.3.4", 5555, Key.OK))
        assertEquals(null, link.sendNow("1.2.3.4", 5555, Key.VOL_UP))
        assertEquals(listOf("input keyevent 23", "input keyevent 24"), tv.log)
        assertEquals(1, opened)
        link.sendNow("1.2.3.5", 5555, Key.HOME)          // another TV: a new connection
        assertEquals(2, opened)
    }

    @Test fun remoteReconnectsOnceThenExplains() {
        var calls = 0
        val bad = object : Tv { override fun shell(command: String): String { throw java.net.ConnectException("x") }; override fun install(apk: File) = ""; override fun close() {} }
        val link = RemoteLink { _, _ -> calls++; bad }
        val msg = link.sendNow("1.2.3.4", 5555, Key.UP)
        assertTrue(msg!!.contains("Can't reach a TV at 1.2.3.4"))
        assertEquals(2, calls)
    }

    @Test fun keyCodesAreTheAndroidOnes() {
        assertEquals(listOf(19, 20, 21, 22, 23, 4, 3, 24, 25, 164, 26, 85), Key.values().map { it.code })
    }
}
