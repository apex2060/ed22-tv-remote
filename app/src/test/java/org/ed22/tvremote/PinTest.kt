package org.ed22.tvremote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinTest {
    private val salt = ByteArray(16) { it.toByte() }

    @Test fun hashMatchesOnlyTheRightWellFormedPin() {
        val h = Pin.hash("2468", salt)
        assertTrue(Pin.matches("2468", salt, h))
        assertFalse(Pin.matches("2469", salt, h))
        assertFalse(Pin.matches("", salt, h))
        assertFalse(Pin.matches("12", salt, Pin.hash("12", salt)))        // too short is never valid
        assertFalse(Pin.matches("abcd", salt, Pin.hash("abcd", salt)))
    }

    @Test fun regex() {
        assertTrue(Pin.REGEX.matches("1234")); assertTrue(Pin.REGEX.matches("12345678"))
        assertFalse(Pin.REGEX.matches("123")); assertFalse(Pin.REGEX.matches("123456789")); assertFalse(Pin.REGEX.matches("12a4"))
    }

    @Test fun fiveWrongLockThenGrow() {
        var s = Pin.Attempts(0, 0)
        repeat(4) { val r = Pin.step(false, s, 0); assertEquals(Pin.Check.WRONG, r.check); s = r.state }
        val r = Pin.step(false, s, 1000)
        assertEquals(Pin.Check.LOCKED, r.check)
        assertEquals(1000 + 60_000L, r.lockedUntil)
        assertEquals(Pin.Attempts(0, 1), r.state)
        assertEquals(120_000L, Pin.lockoutMs(1)); assertEquals(15 * 60_000L, Pin.lockoutMs(9))
        assertEquals(Pin.Attempts(0, 0), Pin.step(true, Pin.Attempts(3, 2), 0).state)
    }
}
