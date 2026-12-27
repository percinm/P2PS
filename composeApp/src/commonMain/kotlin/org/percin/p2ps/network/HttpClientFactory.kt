package org.percin.p2ps.network

import io.ktor.client.*
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.serialization.kotlinx.json.*
import kotlinx.serialization.json.Json

/**
 * Platform'a özgü Ktor engine'i sağlar.
 * Android → OkHttp, iOS → Darwin, Desktop → CIO
 */
expect fun createHttpClient(): HttpClient

val sharedJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    prettyPrint = false
}

fun buildHttpClient(engine: HttpClient): HttpClient = engine.config {
    install(ContentNegotiation) {
        json(sharedJson)
    }
    // Varsayılan engine zaman aşımları (CIO ~15 sn, OkHttp ~10 sn) "Kabul ediyor musunuz?"
    // diyaloğunu beklerken isteği koparıyordu. İstek bazında üzerine yazılabilir (bkz. PeerApi).
    install(HttpTimeout) {
        connectTimeoutMillis = 8_000
        requestTimeoutMillis = 30_000
        socketTimeoutMillis = 30_000
    }
}
