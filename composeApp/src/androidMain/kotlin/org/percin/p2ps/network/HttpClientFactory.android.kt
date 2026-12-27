package org.percin.p2ps.network

import io.ktor.client.*
import io.ktor.client.engine.okhttp.*

actual fun createHttpClient(): HttpClient = buildHttpClient(HttpClient(OkHttp))
