package org.percin.p2ps.network

import io.ktor.client.*
import io.ktor.client.engine.cio.*

actual fun createHttpClient(): HttpClient = buildHttpClient(HttpClient(CIO))
