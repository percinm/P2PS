package org.percin.p2ps.network

import io.ktor.client.*
import io.ktor.client.engine.darwin.*

actual fun createHttpClient(): HttpClient = buildHttpClient(HttpClient(Darwin))
