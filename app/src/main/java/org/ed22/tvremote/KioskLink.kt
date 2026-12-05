package org.ed22.tvremote

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import java.security.MessageDigest

/**
 * The link to Little Explorer, which already knows the parent PIN. Setup asks it "is this the parent PIN?" over its generic
 * app bridge (`content://org.ed22.kiosk.apps`, ContentProvider.call(), method `verifyParentPin`) and gets back only
 * ok / wrong / locked / no_pin: the PIN is never sent back, stored, or logged here. Before every call this app checks that
 * the provider belongs to org.ed22.kiosk and that app is signed with the Little Explorer release certificate; Little
 * Explorer checks this app's signing key the same way. Call off the main thread.
 */
object KioskLink {
    private val uri = Uri.parse("content://${KioskPlan.AUTHORITY}")

    /** SHA-256 of each signing certificate of [pkg] (lowercase hex), empty when not installed. */
    fun certs(ctx: Context, pkg: String): Set<String> = try {
        val pm = ctx.packageManager
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
            if (info == null) emptyArray() else if (info.hasMultipleSigners()) info.apkContentsSigners else info.signingCertificateHistory
        } else {
            @Suppress("DEPRECATION") pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures
        }
        sigs.orEmpty().map { s -> MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet()
    } catch (e: Exception) { emptySet() }

    /** The bridge is there and is really Little Explorer. */
    fun verified(ctx: Context): Boolean {
        val info = try { ctx.packageManager.resolveContentProvider(KioskPlan.AUTHORITY, 0) } catch (e: Exception) { null } ?: return false
        return KioskPlan.verified(info.packageName, certs(ctx, KioskPlan.PKG))
    }

    /**
     * CA-12: Little Explorer's generic `request` v1 (ed22-kiosk PR #35): {v, type, params JSON} -> [ChildMode.Answer].
     * [ChildMode.Answer.Old] when the bridge isn't Little Explorer, is missing, or doesn't know `request` (an older LE).
     */
    fun request(ctx: Context, type: String, params: org.json.JSONObject = org.json.JSONObject()): ChildMode.Answer {
        if (!verified(ctx)) return ChildMode.Answer.Old
        val b = try {
            ctx.contentResolver.call(uri, ChildMode.METHOD, null, Bundle().apply { putInt("v", 1); putString("type", type); putString("params", params.toString()) })
        } catch (e: Exception) { null }
        return ChildMode.answer(if (b == null || !b.containsKey("ok")) null else b.getBoolean("ok"), b?.getString("result"), b?.getString("error"), b?.getString("message"))
    }

    /** AE-21: the TV doc's status through the bridge (getTvStatus; an older LE answers getCommandResult, which also has `childSession`). */
    fun tvStatus(ctx: Context, path: String): ChildMode.Answer = TvDoc.statusVia({ type, params -> request(ctx, type, params) }, path)

    /** Asks Little Explorer whether [pin] is the parent PIN. [KioskPlan.Answer.Fallback] when it can't or won't say. */
    fun verifyParentPin(ctx: Context, pin: String): KioskPlan.Answer {
        if (!verified(ctx)) return KioskPlan.Answer.Fallback
        val b = try {
            ctx.contentResolver.call(uri, KioskPlan.METHOD, null, Bundle().apply { putString("pin", pin) })
        } catch (e: Exception) { null }
        return KioskPlan.answer(b?.getString("result"), b?.getLong("lockedForMs") ?: 0)
    }
}
