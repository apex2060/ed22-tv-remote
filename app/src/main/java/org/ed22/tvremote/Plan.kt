package org.ed22.tvremote

import org.json.JSONObject

/** Pure rules for setting up a TV (no Android, no network), so they are unit-tested on the JVM. */
object Plan {
    const val TV_PACKAGE = "org.ed22.holkiosk"
    const val TV_ADMIN = "org.ed22.holkiosk/.AdminReceiver"
    const val TV_KEY_FILTER = "org.ed22.holkiosk/org.ed22.holkiosk.KeyFilterService"
    const val TV_ACTIVITY = "org.ed22.holkiosk/.MainActivity"
    const val ADB_PORT = 5555

    /** SHA-256 of the Ed22 TV app's (HOL Kiosk) release signing certificate. A download signed by anything else is refused. */
    const val TV_CERT_SHA256 = "9c9efd581aff7a20820c8093c4f54244927f3b6927b3d30f1754a3e3fba8f983"

    data class Manifest(val pkg: String, val versionCode: Long, val versionName: String, val url: String, val sha256: String)

    /** Parses update.json and checks it; throws [Problem] with a plain message if it is not usable. */
    fun parseManifest(json: String): Manifest {
        val o = try { JSONObject(json) } catch (e: Exception) { throw Problem(BAD_DOWNLOAD) }
        val m = Manifest(
            pkg = o.optString("package"),
            versionCode = o.optLong("versionCode", -1),
            versionName = o.optString("versionName"),
            url = o.optString("url"),
            sha256 = o.optString("sha256").lowercase(),
        )
        if (m.pkg != TV_PACKAGE || m.versionCode <= 0 || !isSafeUrl(m.url) || !Regex("[0-9a-f]{64}").matches(m.sha256)) {
            throw Problem(BAD_DOWNLOAD)
        }
        return m
    }

    fun isSafeUrl(url: String): Boolean = url.startsWith("https://") && !url.substringAfter("https://").substringBefore('/').contains('@')

    /** "192.168.1.54", "192.168.1.54:5555" -> host and port; null if it isn't an address. */
    fun parseAddress(text: String): Pair<String, Int>? {
        val t = text.trim()
        val m = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(?::(\d{1,5}))?$""").matchEntire(t) ?: return null
        val parts = (1..4).map { m.groupValues[it].toInt() }
        if (parts.any { it > 255 }) return null
        val port = m.groupValues[5].takeIf { it.isNotEmpty() }?.toInt() ?: ADB_PORT
        if (port !in 1..65535) return null
        return parts.joinToString(".") to port
    }

    /** The other addresses in this device's /24 (a bigger network is scanned only around our own address). */
    fun neighbours(myIp: String): List<String> {
        val p = parseAddress(myIp)?.first?.split('.') ?: return emptyList()
        val base = "${p[0]}.${p[1]}.${p[2]}."
        return (1..254).map { base + it }.filter { it != myIp }
    }

    /** `dumpsys account` -> how many accounts are on the TV (Device Owner can only be set with none). */
    fun accountCount(dumpsysAccount: String): Int {
        Regex("""Accounts:\s*(\d+)""").find(dumpsysAccount)?.let { return it.groupValues[1].toInt() }
        return Regex("""Account \{name=""").findAll(dumpsysAccount).count()
    }

    /** `dumpsys device_policy` -> the Device Owner's package, or null if there is none. */
    fun deviceOwner(dumpsysPolicy: String): String? {
        val i = dumpsysPolicy.indexOf("Device Owner")
        if (i < 0) return null
        val section = dumpsysPolicy.substring(i, minOf(dumpsysPolicy.length, i + 600))
        return Regex("""admin=ComponentInfo\{([^/}]+)/""").find(section)?.groupValues?.get(1)
            ?: Regex("""package=([\w.]+)""").find(section)?.groupValues?.get(1)
    }

    /** `dumpsys package <pkg>` -> installed versionCode, or 0 if not installed. */
    fun installedVersion(dumpsysPackage: String): Long =
        Regex("""versionCode=(\d+)""").find(dumpsysPackage)?.groupValues?.get(1)?.toLong() ?: 0

    /** Adds our key filter to the TV's enabled accessibility services, keeping any already there. */
    fun mergeAccessibility(current: String): String {
        val list = current.trim().takeUnless { it.isEmpty() || it == "null" }?.split(':')?.filter { it.isNotBlank() } ?: emptyList()
        return if (TV_KEY_FILTER in list) list.joinToString(":") else (list + TV_KEY_FILTER).joinToString(":")
    }

    /** `dpm set-device-owner` output -> null if it worked, else a plain message. */
    fun deviceOwnerProblem(output: String): String? {
        val o = output.lowercase()
        if (o.contains("success")) return null
        return when {
            o.contains("account") -> HAS_ACCOUNT
            o.contains("already set") || o.contains("already has a device owner") || o.contains("device owner is already") -> OTHER_OWNER
            o.contains("several users") || o.contains("multiple users") || o.contains("users on the device") -> MANY_USERS
            o.contains("already provisioned") -> PROVISIONED
            o.contains("unknown admin") -> "The Ed22 TV app didn't install correctly. Tap Try again."
            else -> "The TV wouldn't let the Ed22 TV app take charge.\n\n" + output.trim().take(300)
        }
    }

    /** `pm install` output -> null if it worked, else a plain message. */
    fun installProblem(output: String): String? {
        if (output.trim().startsWith("Success")) return null
        return when {
            output.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE") || output.contains("signatures do not match") ->
                "A different copy of the Ed22 TV app is already on this TV. Remove it on the TV (Settings → Apps), then tap Try again."
            output.contains("INSTALL_FAILED_INSUFFICIENT_STORAGE") -> "The TV is out of space. Remove an app on the TV, then tap Try again."
            output.contains("INSTALL_FAILED_VERSION_DOWNGRADE") -> "The TV already has a newer Ed22 TV app."
            else -> "The TV couldn't install the Ed22 TV app.\n\n" + output.trim().take(300)
        }
    }

    const val HAS_ACCOUNT = "This TV has an account signed in (like a Google account), so it can't be set up this way.\n\n" +
        "Reset the TV (Settings → System → About → Reset). When it starts again, choose \"Set up basic TV\" and don't sign in. Then try again."
    const val OTHER_OWNER = "This TV is already managed by another app. It has to be reset before it can be set up (Settings → System → About → Reset)."
    const val MANY_USERS = "This TV has more than one user or profile. Reset it, set it up without signing in, then try again."
    const val PROVISIONED = "This TV was already set up in a way that blocks this. Reset it, choose \"Set up basic TV\", then try again."
    const val BAD_DOWNLOAD = "The Ed22 TV app download didn't check out, so it wasn't used. Check the internet and tap Try again."
}

/** A problem with a message for the family (shown as is). */
class Problem(message: String) : Exception(message)
