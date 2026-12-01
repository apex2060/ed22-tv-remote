package org.ed22.tvremote

import android.content.SharedPreferences
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * This app's own parent PIN for Setup (4 to 8 digits, salted PBKDF2 hash, 5 wrong in a row lock it for 1, 2, 4, 8, max 15
 * minutes, the same rules as Little Explorer's). It is the fallback: with Little Explorer installed, Setup asks it to check
 * the parent PIN instead (KioskLink, over its app bridge) and this one is used only when Little Explorer is absent or has no
 * parent PIN yet. Chosen on first use. Never logged.
 */
object Pin {
    val REGEX = Regex("^\\d{4,8}$")
    const val MAX_FAILURES = 5
    private const val ITERATIONS = 120_000

    enum class Check { OK, WRONG, LOCKED }
    data class Attempts(val failures: Int, val lockouts: Int)
    data class Step(val check: Check, val state: Attempts, val lockedUntil: Long)

    fun hash(pin: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(pin.toCharArray(), salt, ITERATIONS, 256)).encoded

    fun matches(pin: String, salt: ByteArray, expected: ByteArray): Boolean =
        REGEX.matches(pin) && MessageDigest.isEqual(hash(pin, salt), expected)

    /** 1 min, then 2, 4, 8, capped at 15 min, for the 1st, 2nd, 3rd... lockout since the last correct PIN. */
    fun lockoutMs(previousLockouts: Int): Long = (60_000L shl previousLockouts.coerceIn(0, 4)).coerceAtMost(15 * 60_000L)

    fun step(ok: Boolean, state: Attempts, now: Long): Step {
        if (ok) return Step(Check.OK, Attempts(0, 0), 0)
        val failures = state.failures + 1
        if (failures >= MAX_FAILURES) return Step(Check.LOCKED, Attempts(0, state.lockouts + 1), now + lockoutMs(state.lockouts))
        return Step(Check.WRONG, Attempts(failures, state.lockouts), 0)
    }
}

/** [Pin] kept in private preferences. */
class PinStore(private val p: SharedPreferences) {
    fun hasPin() = p.contains("hash")

    fun set(pin: String) {
        require(Pin.REGEX.matches(pin)) { "PIN must be 4 to 8 digits" }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        p.edit().putString("salt", Base64.getEncoder().encodeToString(salt))
            .putString("hash", Base64.getEncoder().encodeToString(Pin.hash(pin, salt)))
            .putInt("failures", 0).putInt("lockouts", 0).putLong("until", 0).commit()
    }

    fun lockedForMs(now: Long = System.currentTimeMillis()) = (p.getLong("until", 0) - now).coerceAtLeast(0)

    /** Never throws; anything unreadable or empty is WRONG. */
    fun verify(pin: String, now: Long = System.currentTimeMillis()): Pin.Check {
        if (lockedForMs(now) > 0) return Pin.Check.LOCKED
        if (pin.isEmpty()) return Pin.Check.WRONG
        val salt = p.getString("salt", null)?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
        val want = p.getString("hash", null)?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
        val ok = salt != null && want != null && runCatching { Pin.matches(pin, salt, want) }.getOrDefault(false)
        val s = Pin.step(ok, Pin.Attempts(p.getInt("failures", 0), p.getInt("lockouts", 0)), now)
        p.edit().putInt("failures", s.state.failures).putInt("lockouts", s.state.lockouts).apply { if (s.lockedUntil > 0) putLong("until", s.lockedUntil) }.commit()
        return s.check
    }
}
