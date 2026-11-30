package com.skylightlim.umtimetable

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * Why Spectrum may be out of reach on the phone's network, when the app can tell. Spectrum has two addresses:
 * a public one, which UM's campus Wi-Fi doesn't connect to, and a campus one, which UM's own DNS gives out there.
 * A phone with Private DNS set to a provider (dns.adguard-dns.com, say) asks that provider instead, gets the
 * public address, and can't reach Spectrum on campus Wi-Fi at all: in the app or in Chrome.
 */
object NetworkHint {
    /** The Private DNS provider the phone uses on its Wi-Fi now ("dns.adguard-dns.com"), or null (Automatic, Off, mobile data). */
    fun privateDns(c: Context): String? = runCatching {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        val network = cm.activeNetwork ?: return null
        if (cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) return null
        cm.getLinkProperties(network)?.privateDnsServerName?.takeIf { it.isNotBlank() }
    }.getOrNull()

    /** What to do about it, for a message that Spectrum couldn't be reached; null when Private DNS isn't why. */
    fun advice(c: Context): String? = privateDns(c)?.let {
        "On UM's Wi-Fi, Private DNS ($it) sends Spectrum nowhere: set it to Automatic (Settings › Network & internet › Private DNS)."
    }
}
