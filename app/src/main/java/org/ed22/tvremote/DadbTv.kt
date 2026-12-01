package org.ed22.tvremote

import dadb.AdbKeyPair
import dadb.Dadb
import java.io.File

/** adb over Wi-Fi with dadb. The key pair lives in the app's private storage; the TV asks once to allow it. */
class DadbTv(host: String, port: Int, keyDir: File) : Tv {
    private val dadb: Dadb = Dadb.create(host, port, keyPair(keyDir), connectTimeout = 5_000, socketTimeout = 90_000)

    override fun shell(command: String): String = dadb.shell(command).allOutput

    override fun install(apk: File): String = when (val r = dadb.install(apk, "-r")) {
        is dadb.InstallResult.Success -> "Success"
        is dadb.InstallResult.Failure -> r.reason
    }

    override fun close() = dadb.close()

    companion object {
        /** The phone's adb key (made once). The TV shows it as "Ed22-TV-Remote" in its allow prompt. */
        fun keyPair(dir: File): AdbKeyPair {
            val priv = File(dir, "adbkey")
            val pub = File(dir, "adbkey.pub")
            if (!priv.exists() || !pub.exists()) {
                dir.mkdirs()
                AdbKeyPair.generate(priv, pub)
                pub.writeText(pub.readText().replace("unknown@unknown", "Ed22-TV-Remote"))
            }
            return AdbKeyPair.read(priv, pub)
        }
    }
}
