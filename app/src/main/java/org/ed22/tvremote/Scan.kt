package org.ed22.tvremote

import android.content.Context
import android.net.ConnectivityManager
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Finds TVs on this Wi-Fi: addresses in our /24 that answer on the adb port. */
object Scan {
    fun myIp(ctx: Context): String? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
        val lp = cm.getLinkProperties(cm.activeNetwork) ?: return null
        return lp.linkAddresses.map { it.address }.filterIsInstance<Inet4Address>().firstOrNull { !it.isLoopbackAddress }?.hostAddress
    }

    fun find(myIp: String, port: Int = Plan.ADB_PORT): List<String> {
        val pool = Executors.newFixedThreadPool(48)
        val found = java.util.Collections.synchronizedList(mutableListOf<String>())
        for (ip in Plan.neighbours(myIp)) pool.execute {
            try { Socket().use { it.connect(InetSocketAddress(ip, port), 600); found += ip } } catch (_: Exception) {}
        }
        pool.shutdown()
        pool.awaitTermination(30, TimeUnit.SECONDS)
        return found.sortedBy { it.substringAfterLast('.').toInt() }
    }
}
