package com.vinnovateit.latch.core.platform.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.vinnovateit.latch.core.mp.JHttpConnection
import com.vinnovateit.latch.core.mp.JUrl
import com.vinnovateit.latch.core.platform.HttpTransport
import com.vinnovateit.latch.core.platform.NetworkHandle
import java.net.HttpURLConnection
import java.net.URL

/**
 * Android binds a connection to a specific Network via Network.openConnection(),
 * exactly what AutoLoginManager/CaptivePortalDetector already did by hand --
 * this is just that same call behind the shared HttpTransport seam.
 */
class AndroidHttpTransport(
    private val context: Context? = null,
) : HttpTransport {
    private val connectivityManager: ConnectivityManager?
        get() = context?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    override fun open(url: JUrl, handle: NetworkHandle?): JHttpConnection {
        val javaUrl = URL(url.toString())
        val network = (handle as? AndroidNetworkHandle)?.network
        return JHttpConnection((network?.openConnection(javaUrl) ?: javaUrl.openConnection()) as HttpURLConnection)
    }

    override fun openPublic(url: JUrl): JHttpConnection {
        val javaUrl = URL(url.toString())
        val activeNetwork = runCatching { connectivityManager?.activeNetwork }.getOrNull()
        val conn = activeNetwork?.openConnection(javaUrl) ?: javaUrl.openConnection()
        return JHttpConnection(conn as HttpURLConnection)
    }

    override fun isOnline(): Boolean {
        val cm = connectivityManager ?: return true
        return runCatching {
            val active = cm.activeNetwork
            val caps = active?.let { cm.getNetworkCapabilities(it) }
            caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        }.getOrDefault(false)
    }
}
