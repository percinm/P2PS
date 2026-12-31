package org.percin.p2ps

/** Uygulama genelinde kullanılan sabitler. Port / boyut değerleri tek yerden okunur. */
object P2PConfig {
    /** Her cihazda çalışan HTTP sunucusunun portu (TCP). */
    const val HTTP_PORT = 8765

    /** Peer keşfi için UDP broadcast portu. */
    const val DISCOVERY_PORT = 9877

    const val DEFAULT_CHUNK_SIZE = 512L * 1024
    const val MIN_CHUNK_SIZE = 16L * 1024
    const val MAX_CHUNK_SIZE = 8L * 1024 * 1024

    /** Transfer isteği / anons gibi JSON gövdeleri için üst sınır. */
    const val MAX_JSON_BODY = 64L * 1024

    /** Toplu aktarımda bir seferde gönderilebilecek dosya sayısı ve dosya listesi gövdesinin sınırı. */
    const val MAX_BATCH_FILES = 10_000
    const val MAX_BATCH_BODY = 4L * 1024 * 1024

    /**
     * Onaysız istek gövdelerinin aynı anda bellekte tutabileceği toplam, tek adresin payı ve gövdenin tamamlanma
     * süresi (bkz. BodyBudget). Tek adresin payı MAX_BATCH_BODY'den küçük olamaz.
     */
    const val INTAKE_TOTAL = 16L * 1024 * 1024
    const val INTAKE_PER_HOST = 8L * 1024 * 1024
    const val INTAKE_TIMEOUT_MS = 30_000L

    /** Onaylanmış aktarımların parçaları için aynı sınırlar; dört paralel MAX_CHUNK_SIZE parçaya yeter. */
    const val CHUNKS_TOTAL = 48L * 1024 * 1024
    const val CHUNKS_PER_HOST = 36L * 1024 * 1024
    const val CHUNK_TIMEOUT_MS = 120_000L

    /** Keşif listesinin ve tek adresten duyurulan cihazların üst sınırı. */
    const val MAX_PEERS = 100
    const val MAX_PEERS_PER_HOST = 4

    /** Bu süre boyunca hiç parça gelmeyen alıcı oturumu kapatılır (göndericinin bekleme süresinden, RECONNECT_TIMEOUT_MS, uzun olmalı). */
    const val SESSION_IDLE_TIMEOUT_MS = 180_000L

    /** Kopan bağlantının geri gelmesi bu kadar beklenir; alıcı oturumunun ömründen kısa olmalı. */
    const val RECONNECT_TIMEOUT_MS = 90_000L

    /** Daha küçük aktarımlarda ağ değiştirmek kazandıracağından uzun sürer. */
    const val DIRECT_MIN_BYTES = 100L * 1024 * 1024

    /** Kabul edilen en büyük dosya boyutu (1 TiB) — saçma metadata'ya karşı sınır. */
    const val MAX_FILE_SIZE = 1L shl 40

    /** Her parçanın SHA-256 özetinin taşındığı HTTP başlığı. */
    const val CHUNK_HASH_HEADER = "X-Chunk-Sha256"

    /** Gelen transfer isteğini kullanıcının yanıtlaması için beklenecek süre. */
    const val ACCEPT_TIMEOUT_MS = 60_000L
}
