package org.percin.p2ps.direct

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import org.percin.p2ps.AppContext
import kotlin.coroutines.resume

actual fun createDirectNetwork(): DirectNetwork = AndroidDirectNetwork()

private val hostPermission: String
    get() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION

private fun canHost(): Boolean = Build.VERSION.SDK_INT >= 29 &&
    AppContext.instance.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT) &&
    AppContext.instance.checkSelfPermission(hostPermission) == PackageManager.PERMISSION_GRANTED

/** İzin verilmezse cihaz yayın açamaz ama başka cihazın ağına yine katılabilir. */
@Composable
actual fun rememberDirectPermission(onDone: () -> Unit): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { onDone() }
    return {
        if (Build.VERSION.SDK_INT < 29 || canHost()) onDone()
        else launcher.launch(
            if (Build.VERSION.SDK_INT >= 33) arrayOf(hostPermission)
            else arrayOf(hostPermission, Manifest.permission.ACCESS_COARSE_LOCATION)
        )
    }
}

/**
 * Yayın: Wi-Fi Direct grubu; karşı cihaz ona sıradan bir WPA2 ağı gibi bağlanır.
 * Katılma: yalnızca bu uygulamanın kullandığı geçici bağlantı. Sistem kullanıcıya bir kez sorar.
 */
private class AndroidDirectNetwork : DirectNetwork {
    private val context = AppContext.instance
    private val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val wifi = context.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val p2p by lazy { context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager }
    private var channel: WifiP2pManager.Channel? = null
    private var joined: ConnectivityManager.NetworkCallback? = null

    override suspend fun capabilities(): DirectCaps {
        if (Build.VERSION.SDK_INT < 29) return DirectCaps()
        val five = if (wifi.is5GHzBandSupported) listOf(5) else emptyList()
        val six = Build.VERSION.SDK_INT >= 30 && wifi.is6GHzBandSupported
        return DirectCaps(
            // Uygulamaların 6 GHz'de grup açması Android 16 ile geldi.
            hostBands = if (!canHost()) emptyList() else if (six && Build.VERSION.SDK_INT >= 36) listOf(6) + five else five,
            joinBands = if (six) listOf(6) + five else five,
            hostKeepsInternet = true
        )
    }

    override suspend fun host(bands: List<Int>): DirectCredentials {
        if (Build.VERSION.SDK_INT < 29 || !canHost()) throw DirectException("Yayın açma izni verilmemiş")
        val manager = p2p ?: throw DirectException("Bu cihazda Wi-Fi Direct yok")
        leave()
        val opened = manager.initialize(context, Looper.getMainLooper(), null) ?: throw DirectException("Wi-Fi Direct başlatılamadı")
        channel = opened
        var reason = ""
        for (band in bands) {
            try {
                return openGroup(manager, opened, band)
            } catch (e: DirectException) {   // ülke ya da donanım bu bantta izin vermiyor olabilir
                reason = e.message.orEmpty()
                removeGroup(manager, opened)
            }
        }
        leave()
        throw DirectException("Yayın açılamadı: $reason")
    }

    @RequiresApi(29)
    @SuppressLint("MissingPermission")   // canHost() denetledi
    private suspend fun openGroup(manager: WifiP2pManager, channel: WifiP2pManager.Channel, band: Int): DirectCredentials {
        val ssid = DirectCredentials.newSsid()
        val passphrase = DirectCredentials.newPassphrase()
        val config = WifiP2pConfig.Builder()
            .setNetworkName(ssid)
            .setPassphrase(passphrase)
            .setGroupOperatingBand(
                if (band == 6 && Build.VERSION.SDK_INT >= 36) WifiP2pConfig.GROUP_OWNER_BAND_6GHZ else WifiP2pConfig.GROUP_OWNER_BAND_5GHZ
            )
            .build()
        val failure = suspendCancellableCoroutine<Int?> { c ->
            manager.createGroup(channel, config, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { if (c.isActive) c.resume(null) }
                override fun onFailure(code: Int) { if (c.isActive) c.resume(code) }
            })
        }
        if (failure != null) throw DirectException("sistem reddetti ($failure)")

        repeat(40) {   // grup birkaç saniyede hazır olur
            val group = suspendCancellableCoroutine { c -> manager.requestGroupInfo(channel) { if (c.isActive) c.resume(it) } }
            val address = suspendCancellableCoroutine { c ->
                manager.requestConnectionInfo(channel) { if (c.isActive) c.resume(it?.groupOwnerAddress?.hostAddress) }
            }
            if (group?.networkName == ssid && address != null) {
                if (group.frequency in 1..<4900) throw DirectException("sistem 2,4 GHz seçti")
                return DirectCredentials(ssid, passphrase, address, band = if (group.frequency >= 5925) 6 else 5)
            }
            delay(250)
        }
        throw DirectException("grup hazır olmadı")
    }

    private suspend fun removeGroup(manager: WifiP2pManager, channel: WifiP2pManager.Channel) {
        suspendCancellableCoroutine { c ->
            manager.removeGroup(channel, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { if (c.isActive) c.resume(Unit) }
                override fun onFailure(code: Int) { if (c.isActive) c.resume(Unit) }
            })
        }
    }

    override suspend fun join(credentials: DirectCredentials) {
        if (Build.VERSION.SDK_INT < 29) throw DirectException("Android 10 ya da üzeri gerekir")
        leave()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(
                WifiNetworkSpecifier.Builder().setSsid(credentials.ssid).setWpa2Passphrase(credentials.passphrase).build()
            )
            .build()
        val ready = CompletableDeferred<Unit>()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                // Yeni bağlantılar bu ağdan kurulsun; yoksa Android onları interneti olan ağa yollar.
                connectivity.bindProcessToNetwork(network)
                ready.complete(Unit)
            }
            override fun onUnavailable() { ready.completeExceptionally(DirectException("Ağa bağlanılmadı")) }
            override fun onLost(network: Network) { connectivity.bindProcessToNetwork(null) }
        }
        joined = callback
        try {
            connectivity.requestNetwork(request, callback)
            withTimeout(credentials.joinTimeoutMs) { ready.await() }
        } catch (e: Exception) {
            leave()
            throw e
        }
    }

    override suspend fun leave() {
        joined?.let {
            joined = null
            connectivity.bindProcessToNetwork(null)
            try { connectivity.unregisterNetworkCallback(it) } catch (_: IllegalArgumentException) { }   // istek hiç kaydolmamış
        }
        channel?.let { open ->
            channel = null
            p2p?.let { removeGroup(it, open) }
            open.close()
        }
    }

}
