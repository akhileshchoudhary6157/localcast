package com.akhilesh.localcast

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.provider.Settings
import java.net.Inet4Address
import java.net.NetworkInterface

object LocalNetwork {
    private var watching = false

    /**
     * When Wi-Fi has no internet, Android sends apps over mobile data, where the other device can't be reached.
     * This app never needs the internet, so it stays on Wi-Fi whenever there is one.
     */
    fun stayOnWifi(context: Context) {
        if (watching) return
        watching = true
        val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java)
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        manager.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val current = manager.activeNetwork?.let(manager::getNetworkCapabilities)
                val wired = current?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
                if (!wired) manager.bindProcessToNetwork(network)
            }

            override fun onLost(network: Network) {
                if (manager.boundNetworkForProcess == network) manager.bindProcessToNetwork(null)
            }
        })
    }

    /** Addresses other devices nearby can use, most likely one first. Includes this device's own hotspot. */
    fun addresses(): List<String> = try {
        NetworkInterface.getNetworkInterfaces().asSequence()
            .filter { it.isUp && !it.isLoopback }
            .mapNotNull { nic ->
                val rank = PREFERRED.indexOfFirst { nic.name.startsWith(it) }
                if (rank < 0) null else rank to nic
            }
            .sortedBy { it.first }
            .flatMap { (_, nic) -> nic.inetAddresses.asSequence() }
            .filter { it is Inet4Address && it.isSiteLocalAddress }
            .mapNotNull { it.hostAddress }
            .distinct()
            .take(4)
            .toList()
    } catch (e: Exception) {
        emptyList()
    }

    fun deviceName(context: Context): String =
        Settings.Global.getString(context.contentResolver, "device_name")?.takeIf { it.isNotBlank() }
            ?: Build.MODEL

    private val PREFERRED = listOf("wlan", "eth", "swlan", "ap", "softap", "p2p", "bridge", "br")
}
