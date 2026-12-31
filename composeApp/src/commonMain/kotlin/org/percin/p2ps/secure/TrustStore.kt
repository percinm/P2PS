package org.percin.p2ps.secure

import kotlinx.serialization.Serializable
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import org.percin.p2ps.network.sharedJson
import org.percin.p2ps.settings.SettingsManager
import org.percin.p2ps.transfer.PathSanitizer

/** Kodu karşılaştırılarak doğrulanmış cihaz. [key]: kalıcı açık anahtarı (base64). */
@Serializable
data class TrustedPeer(val id: String, val name: String, val key: String)

/** Bu cihazın kalıcı anahtarı ve doğrulanmış cihazlar; uygulamanın kendi ayarlarında durur. */
class TrustStore(private val settings: SettingsManager) {

    /** İlk şifreli bağlantıda üretilir. */
    internal val identity: KeyPair by lazy {
        val saved = settings.getIdentityKey()?.split('|')?.mapNotNull { it.decodeBase64()?.toByteArray() }
        val restored = saved?.takeIf { it.size == 2 }?.let { runCatching { KeyPair(it[0], it[1]) }.getOrNull() }
        restored ?: P256.generate().also {
            settings.setIdentityKey(encode(it.publicKey) + "|" + encode(it.privateDer))
        }
    }

    fun all(): List<TrustedPeer> = settings.getTrustedPeersJson()
        ?.let { runCatching { sharedJson.decodeFromString<List<TrustedPeer>>(it) }.getOrNull() } ?: emptyList()

    fun find(id: String): TrustedPeer? = all().firstOrNull { it.id == id }

    fun remove(id: String) = save(all().filterNot { it.id == id })

    internal fun isTrusted(id: String, key: ByteArray): Boolean = find(id)?.key == encode(key)

    /** Aynı kimlik daha önce başka bir anahtarla doğrulanmış: cihaz sıfırlanmış ya da taklit ediliyor. */
    internal fun isChanged(id: String, key: ByteArray): Boolean = find(id).let { it != null && it.key != encode(key) }

    internal fun add(id: String, name: String, key: ByteArray) =
        save(all().filterNot { it.id == id } + TrustedPeer(id, name, encode(key)))

    private fun save(list: List<TrustedPeer>) = settings.setTrustedPeersJson(sharedJson.encodeToString(list))
    private fun encode(bytes: ByteArray) = bytes.toByteString().base64()
}

/** El sıkışmada şifreli olarak taşınan cihaz bilgisi. */
@Serializable
internal data class PeerIdentity(val id: String, val name: String) {
    fun toBytes() = sharedJson.encodeToString(this).encodeToByteArray()

    companion object {
        fun parse(bytes: ByteArray): PeerIdentity {
            val raw = sharedJson.decodeFromString<PeerIdentity>(bytes.decodeToString())
            require(raw.id.isNotBlank() && raw.id.length <= 128) { "Geçersiz cihaz kimliği" }
            return raw.copy(name = PathSanitizer.displayName(raw.name))
        }
    }
}
