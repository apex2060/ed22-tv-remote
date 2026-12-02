package org.ed22.tvremote

/**
 * Pure rules for the link to Little Explorer (org.ed22.kiosk), no Android: who counts as the real Little Explorer, and what
 * its `verifyParentPin` answer means for the Setup gate.
 */
object KioskPlan {
    const val PKG = "org.ed22.kiosk"
    const val AUTHORITY = "org.ed22.kiosk.apps"
    const val METHOD = "verifyParentPin"

    /** SHA-256 of the Little Explorer release signing certificate (lowercase hex). */
    val KIOSK_CERTS = setOf("20b1728dc8261dc160f421cb4f22ccc618f507689b8c455cdfd87d80152ec549")

    /** What the Setup gate does with the kiosk's answer. */
    sealed class Answer {
        object Ok : Answer()
        object Wrong : Answer()
        data class Locked(val ms: Long) : Answer()
        /** Little Explorer has a parent PIN but couldn't check it right now (offline): try again, don't fall back. */
        object Unavailable : Answer()
        /** Nothing to check against (Little Explorer has no parent signed in / no profile PIN) or it isn't there / isn't ours / didn't answer: use this app's own PIN. */
        object Fallback : Answer()
    }

    /** The provider [authority] belongs to Little Explorer and that app is signed with a pinned certificate. */
    fun verified(providerPackage: String?, certs: Set<String>, pinned: Set<String> = KIOSK_CERTS): Boolean =
        providerPackage == PKG && certs.any { it.lowercase() in pinned }

    /** [result] / [lockedForMs] as Little Explorer answered (null = no answer). Unknown strings are never OK. */
    fun answer(result: String?, lockedForMs: Long): Answer = when (result) {
        "ok" -> Answer.Ok
        "wrong" -> Answer.Wrong
        "locked" -> Answer.Locked(lockedForMs.coerceAtLeast(0))
        "error" -> Answer.Unavailable
        else -> Answer.Fallback   // "no_pin", null, an old Little Explorer without the method, anything unexpected
    }
}
