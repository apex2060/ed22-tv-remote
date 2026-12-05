package org.ed22.tvremote

import java.util.concurrent.Executors

/** The keys on the remote screen: Android key codes sent to the TV with `input keyevent`. */
enum class Key(val code: Int) {
    UP(19), DOWN(20), LEFT(21), RIGHT(22), OK(23), BACK(4), HOME(3), VOL_UP(24), VOL_DOWN(25), MUTE(164), POWER(26), PLAY_PAUSE(85)
}

/**
 * Sends keys to the saved TV over one adb connection that is kept open and made again when it drops.
 * One key at a time, in order, off the main thread. [done] gets null when it worked, or a plain message.
 */
class RemoteLink(private val connect: (host: String, port: Int) -> Tv) {
    private val exec = Executors.newSingleThreadExecutor()
    private var tv: Tv? = null
    private var at: String? = null

    fun send(host: String, port: Int, key: Key, done: (String?) -> Unit) {
        exec.execute { done(sendNow(host, port, key)) }
    }

    internal fun sendNow(host: String, port: Int, key: Key): String? {
        var last: Throwable? = null
        repeat(2) {   // a dropped connection: close it and try once more with a new one
            try {
                val t = open(host, port)
                t.shell("input keyevent ${key.code}")
                return null
            } catch (e: Exception) { last = e; drop() }
        }
        return Errors.explain(last ?: Exception(), host)
    }

    /** CA-12: asks the TV app who it is ([TvIdentity]) on the same connection, waiting for it (call off the main thread). */
    fun identity(host: String, port: Int): TvIdentity? = runCatching {
        exec.submit<TvIdentity?> { runCatching { TvIdentity.parse(open(host, port).shell(TvIdentity.COMMAND)) }.getOrElse { drop(); null } }.get()
    }.getOrNull()

    private fun open(host: String, port: Int): Tv {
        val want = "$host:$port"
        if (at != want) drop()
        return tv ?: connect(host, port).also { tv = it; at = want }
    }

    private fun drop() { runCatching { tv?.close() }; tv = null; at = null }

    fun close() { exec.execute { drop() }; exec.shutdown() }
}
