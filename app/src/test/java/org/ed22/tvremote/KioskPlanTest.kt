package org.ed22.tvremote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KioskPlanTest {
    private val kiosk = "20b1728dc8261dc160f421cb4f22ccc618f507689b8c455cdfd87d80152ec549"

    @Test fun onlyTheRealLittleExplorerIsTrusted() {
        assertTrue(KioskPlan.verified("org.ed22.kiosk", setOf(kiosk)))
        assertTrue(KioskPlan.verified("org.ed22.kiosk", setOf(kiosk.uppercase())))
        assertFalse(KioskPlan.verified("org.ed22.kiosk", setOf("00".repeat(32))))      // right name, other key
        assertFalse(KioskPlan.verified("org.ed22.kiosk", emptySet()))                    // not installed
        assertFalse(KioskPlan.verified("com.evil.app", setOf(kiosk)))                    // another app serving the authority
        assertFalse(KioskPlan.verified(null, setOf(kiosk)))                              // no such provider
    }

    @Test fun answersMapToTheGate() {
        assertEquals(KioskPlan.Answer.Ok, KioskPlan.answer("ok", 0))
        assertEquals(KioskPlan.Answer.Wrong, KioskPlan.answer("wrong", 0))
        assertEquals(KioskPlan.Answer.Locked(61_000), KioskPlan.answer("locked", 61_000))
        assertEquals(KioskPlan.Answer.Locked(0), KioskPlan.answer("locked", -5))
        assertEquals(KioskPlan.Answer.Unavailable, KioskPlan.answer("error", 0))   // a PIN exists but couldn't be read: try again, no fallback
        // no PIN in Little Explorer, no answer, an old Little Explorer, junk: never OK, fall back to this app's own PIN
        for (r in listOf("no_pin", null, "", "OK", "denied", "error", "1")) assertEquals(r, KioskPlan.Answer.Fallback, KioskPlan.answer(r, 0))
    }

    @Test fun bridgeConstantsMatchLittleExplorer() {
        assertEquals("org.ed22.kiosk.apps", KioskPlan.AUTHORITY)
        assertEquals("verifyParentPin", KioskPlan.METHOD)
    }
}
