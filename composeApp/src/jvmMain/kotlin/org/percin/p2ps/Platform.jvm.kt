package org.percin.p2ps

class JVMPlatform: Platform {
    override val name: String = "Java ${System.getProperty("java.version")}"
}

actual fun getPlatform(): Platform = JVMPlatform()
actual fun generateUUID(): String = java.util.UUID.randomUUID().toString()
