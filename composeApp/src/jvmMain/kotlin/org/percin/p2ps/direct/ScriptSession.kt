package org.percin.p2ps.direct

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Ağı kuran ve [close] çağrılınca eski haline getiren betik. Betik hazır olunca "P2PS-OK değer" ya da
 * "P2PS-HATA neden" yazar, sonra girişinin kapanmasını bekler. Uygulama çökse ya da öldürülse de giriş
 * kapanacağı için eski ağ yine geri gelir.
 */
internal class ScriptSession(private val command: List<String>, private val env: Map<String, String> = emptyMap()) {
    private var process: Process? = null

    /** Betiğin "P2PS-OK" satırındaki değer. */
    suspend fun open(): String {
        val p = withContext(Dispatchers.IO) {
            ProcessBuilder(command).redirectErrorStream(true).apply { environment().putAll(env) }.start()
        }
        process = p
        try {
            return runInterruptible(Dispatchers.IO) {
                val reader = p.inputStream.bufferedReader()
                var last = ""
                while (true) {
                    // Okuma kesilebilir olsun diye satır hazır olana kadar beklenir.
                    while (!reader.ready()) {
                        if (!p.isAlive && !reader.ready()) throw DirectException("Ağ komutu kapandı: ${last.take(200)}")
                        Thread.sleep(50)
                    }
                    val line = reader.readLine() ?: throw DirectException("Ağ komutu kapandı: ${last.take(200)}")
                    if (line.startsWith("P2PS-OK")) return@runInterruptible line.removePrefix("P2PS-OK").trim()
                    if (line.startsWith("P2PS-HATA")) throw DirectException(line.removePrefix("P2PS-HATA").trim())
                    if (line.isNotBlank()) last = line
                }
                @Suppress("UNREACHABLE_CODE") ""
            }
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    /** Betiğe durmasını söyler ve eski ağı geri getirmesini bekler. Süreç zorla kapatılmaz: geri dönüş yarıda kalırdı. */
    suspend fun close() = withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
        val p = process ?: return@withContext
        process = null
        try { p.outputStream.close() } catch (_: java.io.IOException) { }
        p.inputStream.use { input ->
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(RESTORE_SECONDS)
            // Çıktı borusu dolup betiği bekletmesin.
            while (p.isAlive && System.nanoTime() < deadline) {
                while (input.available() > 0) input.read(ByteArray(4096))
                p.waitFor(100, TimeUnit.MILLISECONDS)
            }
        }
        Unit
    }

    private companion object { const val RESTORE_SECONDS = 25L }
}
