package org.percin.p2ps

interface Platform {
    val name: String
}

expect fun getPlatform(): Platform
/** Evrensel benzersiz ID üretir — her platform kendi implementasyonunu sağlar */
expect fun generateUUID(): String
