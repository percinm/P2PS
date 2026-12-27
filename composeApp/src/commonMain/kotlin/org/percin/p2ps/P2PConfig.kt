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

    /** Bu süre boyunca hiç parça gelmeyen alıcı oturumu kapatılır (göndericinin 3 denemesinden uzun olmalı). */
    const val SESSION_IDLE_TIMEOUT_MS = 120_000L

    /** Kabul edilen en büyük dosya boyutu (1 TiB) — saçma metadata'ya karşı sınır. */
    const val MAX_FILE_SIZE = 1L shl 40

    /** Her parçanın SHA-256 özetinin taşındığı HTTP başlığı. */
    const val CHUNK_HASH_HEADER = "X-Chunk-Sha256"

    /** Gelen transfer isteğini kullanıcının yanıtlaması için beklenecek süre. */
    const val ACCEPT_TIMEOUT_MS = 60_000L
}
