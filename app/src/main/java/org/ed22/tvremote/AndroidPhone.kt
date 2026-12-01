package org.ed22.tvremote

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Downloads over https only (Android doesn't follow an https -> http redirect) and reads an APK's package and signer. */
class AndroidPhone(private val ctx: Context) : Phone {

    @Volatile private var conn: HttpURLConnection? = null
    override fun abort() { conn?.disconnect() }

    private fun open(url: String): HttpURLConnection {
        if (!Plan.isSafeUrl(url)) throw Problem(Plan.BAD_DOWNLOAD)
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.instanceFollowRedirects = true
        conn = c
        if (c.responseCode !in 200..299 || c.url.protocol != "https") {
            c.disconnect()
            throw Problem("Couldn't download the Ed22 TV app (error ${c.responseCode}). Check the internet and tap Try again.")
        }
        return c
    }

    override fun fetchText(url: String): String {
        val c = open(url)
        try { return c.inputStream.bufferedReader().use { it.readText() } } finally { c.disconnect() }
    }

    override fun download(url: String, to: File): String {
        val c = open(url)
        val md = MessageDigest.getInstance("SHA-256")
        try {
            c.inputStream.use { input ->
                to.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > 200L * 1024 * 1024) throw Problem(Plan.BAD_DOWNLOAD)
                        md.update(buf, 0, n)
                        out.write(buf, 0, n)
                    }
                }
            }
        } finally { c.disconnect() }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    @Suppress("DEPRECATION")
    override fun apkInfo(apk: File): Pair<String, List<String>>? {
        val pm = ctx.packageManager
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            val info = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES) ?: return null
            val si = info.signingInfo ?: return null
            info.packageName to (si.apkContentsSigners ?: return null).toList()   // the current signer(s)
        } else {
            val info = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNATURES) ?: return null
            info.packageName to (info.signatures ?: return null).toList()
        }
        val sha = sigs.second.map { sig ->
            MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
        }
        return sigs.first to sha
    }
}
