package org.percin.p2ps.direct

import androidx.compose.runtime.Composable
import kotlinx.coroutines.CompletableDeferred
import platform.NetworkExtension.NEHotspotConfiguration
import platform.NetworkExtension.NEHotspotConfigurationManager

actual fun createDirectNetwork(): DirectNetwork = IosDirectNetwork()

@Composable
actual fun rememberDirectPermission(onDone: () -> Unit): () -> Unit = onDone

/**
 * Projeye "Hotspot Configuration" yetkisi eklenince true yapılmalı. Yetkisiz denemek boşuna bekletirdi;
 * o zamana kadar iPhone katılmaz, yalnızca erişim noktasını kullanıcıya açtırır (bkz. ManualHotspot).
 */
private const val HOTSPOT_ENTITLEMENT = false

/**
 * iOS uygulamalara yayın açtırmaz ve bandı bildirmez; yalnızca sistem onayıyla bir ağa katılır.
 * "Hotspot Configuration" yetkisi (entitlement) olmadan sistem reddeder, aktarım mevcut ağdan sürer.
 */
private class IosDirectNetwork : DirectNetwork {
    private var ssid: String? = null

    // 6 GHz'i olan iPhone'lar var ama sorulamıyor; bağlanamama riski yerine hepsinde bulunan bant bildirilir.
    override suspend fun capabilities() = DirectCaps(joinBands = if (HOTSPOT_ENTITLEMENT) listOf(5) else emptyList())

    override suspend fun host(bands: List<Int>): DirectCredentials = throw DirectException("iPhone yayın açamıyor")

    override suspend fun join(credentials: DirectCredentials) {
        leave()
        val configuration = NEHotspotConfiguration(sSID = credentials.ssid, passphrase = credentials.passphrase, isWEP = false)
        configuration.joinOnce = true
        ssid = credentials.ssid
        val done = CompletableDeferred<String?>()
        NEHotspotConfigurationManager.sharedManager.applyConfiguration(configuration) { error ->
            done.complete(error?.localizedDescription)
        }
        done.await()?.let {
            leave()
            throw DirectException("Ağa bağlanılmadı: $it")
        }
    }

    override suspend fun leave() {
        val name = ssid ?: return
        ssid = null
        NEHotspotConfigurationManager.sharedManager.removeConfigurationForSSID(name)
    }
}
