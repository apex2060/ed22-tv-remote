package org.ed22.tvremote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanTest {
    private val good = """{"package":"org.ed22.holkiosk","versionCode":15,"versionName":"0.3.15",
        "url":"https://github.com/apex2060/ed22-hol-kiosk-releases/releases/download/build-15/ed22-hol-kiosk-15.apk",
        "sha256":"59FDDAABAA04F4EEB2F124A8035BD6EF661FEA330BBE08FB242A090E0A9C1A63"}"""

    @Test fun manifestParses() {
        val m = Plan.parseManifest(good)
        assertEquals(15L, m.versionCode)
        assertEquals("59fddaabaa04f4eeb2f124a8035bd6ef661fea330bbe08fb242a090e0a9c1a63", m.sha256)
    }

    @Test fun manifestRejectsWrongPackageHttpBadShaAndJunk() {
        for (bad in listOf(good.replace("org.ed22.holkiosk", "com.evil"), good.replace("https://", "http://"),
                good.replace("https://github.com", "https://u@github.com"), good.replace("59FD", "ZZFD"), "nope", "{}")) {
            try { Plan.parseManifest(bad); throw AssertionError("accepted $bad") } catch (e: Problem) { assertEquals(Plan.BAD_DOWNLOAD, e.message) }
        }
    }

    @Test fun addresses() {
        assertEquals("192.168.1.54" to 5555, Plan.parseAddress(" 192.168.1.54 "))
        assertEquals("10.0.2.2" to 5557, Plan.parseAddress("10.0.2.2:5557"))
        assertNull(Plan.parseAddress("192.168.1.300"))
        assertNull(Plan.parseAddress("tv.local"))
        assertNull(Plan.parseAddress("1.2.3.4:70000"))
        val n = Plan.neighbours("192.168.1.20")
        assertEquals(253, n.size)
        assertTrue("192.168.1.1" in n && "192.168.1.254" in n && "192.168.1.20" !in n)
    }

    @Test fun accounts() {
        assertEquals(0, Plan.accountCount("User UserInfo{0:Owner:c13} :\n  Accounts: 0\n"))
        assertEquals(1, Plan.accountCount("User UserInfo{0:Owner:c13} :\n  Accounts: 1\n    Account {name=a@gmail.com, type=com.google}\n"))
        assertEquals(2, Plan.accountCount("Account {name=a, type=x}\nAccount {name=b, type=y}"))
    }

    @Test fun deviceOwner() {
        assertNull(Plan.deviceOwner("Current Device Policy Manager state:\n  Enabled Device Admins (User 0, provisioningState: 0):\n"))
        assertEquals("org.ed22.holkiosk", Plan.deviceOwner("""
            Device Owner:
              admin=ComponentInfo{org.ed22.holkiosk/org.ed22.holkiosk.AdminReceiver}
              name=
              package=org.ed22.holkiosk""".trimIndent()))
        assertEquals("com.other", Plan.deviceOwner("Device Owner: \n    admin=ComponentInfo{com.other/com.other.Admin}\n"))
    }

    @Test fun installedVersion() {
        assertEquals(15L, Plan.installedVersion("Packages:\n  Package [org.ed22.holkiosk] (abc):\n    versionCode=15 minSdk=28 targetSdk=34\n"))
        assertEquals(0L, Plan.installedVersion("Unable to find package: org.ed22.holkiosk"))
    }

    @Test fun accessibilityMerge() {
        assertEquals(Plan.TV_KEY_FILTER, Plan.mergeAccessibility("null"))
        assertEquals(Plan.TV_KEY_FILTER, Plan.mergeAccessibility(""))
        assertEquals("a/.B:${Plan.TV_KEY_FILTER}", Plan.mergeAccessibility("a/.B\n"))
        assertEquals("a/.B:${Plan.TV_KEY_FILTER}", Plan.mergeAccessibility("a/.B:${Plan.TV_KEY_FILTER}"))
    }

    @Test fun deviceOwnerMessages() {
        assertNull(Plan.deviceOwnerProblem("Success: Device owner set to package ComponentInfo{org.ed22.holkiosk/org.ed22.holkiosk.AdminReceiver}\nActive admin set to component {org.ed22.holkiosk/org.ed22.holkiosk.AdminReceiver}"))
        assertEquals(Plan.HAS_ACCOUNT, Plan.deviceOwnerProblem("java.lang.IllegalStateException: Not allowed to set the device owner because there are already some accounts on the device."))
        assertEquals(Plan.OTHER_OWNER, Plan.deviceOwnerProblem("java.lang.IllegalStateException: Trying to set the device owner (...), but device owner (...) is already set."))
        assertEquals(Plan.MANY_USERS, Plan.deviceOwnerProblem("java.lang.IllegalStateException: Not allowed to set the device owner because there are already several users on the device."))
        assertTrue(Plan.deviceOwnerProblem("Error: Unknown admin: ComponentInfo{x/y}")!!.contains("didn't install"))
    }

    @Test fun installMessages() {
        assertNull(Plan.installProblem("Success\n"))
        assertTrue(Plan.installProblem("Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE: ...]")!!.contains("different copy"))
        assertTrue(Plan.installProblem("Failure [INSTALL_FAILED_INSUFFICIENT_STORAGE]")!!.contains("out of space"))
    }
}
