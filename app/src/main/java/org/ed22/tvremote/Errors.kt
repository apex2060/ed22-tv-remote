package org.ed22.tvremote

import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** Turns any failure into one plain sentence or two for the family. */
object Errors {
    fun explain(e: Throwable, host: String): String {
        val chain = generateSequence(e) { it.cause }.toList()
        chain.firstOrNull { it is Problem }?.let { return it.message ?: "" }
        val name = chain.joinToString(" ") { it.javaClass.simpleName }
        return when {
            chain.any { it is UnknownHostException } && chain.any { it.message?.contains("github") == true } -> NO_INTERNET
            chain.any { it is UnknownHostException } -> NO_INTERNET
            name.contains("AdbAuthException") ->
                "The TV said no. Tap Try again, then on the TV choose \"Always allow from this computer\" and Allow."
            chain.any { it is SocketTimeoutException } || name.contains("AdbTimeoutException") ->
                "The TV didn't answer in time. Look at the TV: if it asks \"Allow USB debugging?\", tick \"Always allow\" and choose Allow. Then tap Try again."
            chain.any { it is ConnectException || it is NoRouteToHostException } ->
                "Can't reach a TV at $host.\n\nCheck that the TV is on, that USB debugging is on (step 4), and that this device is on the same Wi-Fi as the TV."
            else -> "Something went wrong talking to the TV (${e.message ?: name}). Tap Try again."
        }
    }

    const val NO_INTERNET = "No internet on this device. Connect to Wi-Fi and tap Try again."
}
