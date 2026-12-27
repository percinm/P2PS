package org.percin.p2ps.platform

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.percin.p2ps.P2PConfig
import java.io.File

private const val RULE_TCP = "P2PS_TCP_LAN"
private const val RULE_UDP = "P2PS_UDP_LAN"

// Eski sürümlerin eklediği kurallar (son ikisi bütün adreslere açıktı); yeniden kurulumda silinir.
private val LEGACY_RULES = listOf("P2PS Discovery", "P2PS HTTP", "P2PS_TCP", "P2PS_UDP")

private fun isWindows(): Boolean =
    System.getProperty("os.name").lowercase().contains("windows")

fun isMac(): Boolean =
    System.getProperty("os.name").lowercase().contains("mac")

private fun ruleExists(name: String): Boolean = try {
    val p = ProcessBuilder("netsh", "advfirewall", "firewall", "show", "rule", "name=$name")
        .redirectErrorStream(true)
        .start()
    p.inputStream.readBytes()          // çıktıyı tüket, süreç takılmasın
    p.waitFor() == 0                   // eşleşen kural yoksa netsh 1 döner
} catch (_: Exception) {
    true                               // netsh çalışmıyorsa kullanıcıyı sürekli rahatsız etme
}

actual suspend fun isFirewallRuleInstalled(): Boolean = withContext(Dispatchers.IO) {
    if (!isWindows()) return@withContext true
    ruleExists(RULE_TCP) && ruleExists(RULE_UDP)
}

actual fun installFirewallRules() {
    if (!isWindows()) return
    try {
        val script = File.createTempFile("p2ps_fw_", ".ps1")
        script.deleteOnExit()
        script.writeText(buildString {
            for (legacy in LEGACY_RULES) {
                appendLine("netsh advfirewall firewall delete rule name=\"$legacy\" | Out-Null")
            }
            appendLine("netsh advfirewall firewall delete rule name=\"$RULE_TCP\" | Out-Null")
            appendLine("netsh advfirewall firewall delete rule name=\"$RULE_UDP\" | Out-Null")
            appendLine("netsh advfirewall firewall add rule name=\"$RULE_TCP\" dir=in action=allow protocol=TCP localport=${P2PConfig.HTTP_PORT} remoteip=localsubnet profile=any")
            appendLine("netsh advfirewall firewall add rule name=\"$RULE_UDP\" dir=in action=allow protocol=UDP localport=${P2PConfig.DISCOVERY_PORT} remoteip=localsubnet profile=any")
        })

        // Tek UAC penceresiyle yönetici olarak çalıştır. Yol tek tırnak içinde verilir.
        val path = script.absolutePath.replace("'", "''")
        val inner = "Start-Process powershell -Verb RunAs -Wait -WindowStyle Hidden " +
            "-ArgumentList '-NoProfile','-ExecutionPolicy','Bypass','-File','$path'"
        ProcessBuilder("powershell", "-NoProfile", "-Command", inner).start()
    } catch (e: Exception) {
        e.printStackTrace()
    }
}
