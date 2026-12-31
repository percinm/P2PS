package org.percin.p2ps.platform

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.percin.p2ps.P2PConfig
import java.util.Base64

private const val RULE_TCP = "P2PS_TCP_LAN"
private const val RULE_UDP = "P2PS_UDP_LAN"

// Eski sürümlerin eklediği kurallar (son ikisi bütün adreslere açıktı); yeniden kurulumda silinir.
private val LEGACY_RULES = listOf("P2PS Discovery", "P2PS HTTP", "P2PS_TCP", "P2PS_UDP")

internal fun isWindows(): Boolean =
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

/**
 * Yönetici olarak çalışacak komutlar. netsh tam yoluyla çağrılır ve modül yükleten cmdlet kullanılmaz;
 * böylece kullanıcının PATH / PSModulePath ayarı yetkili sürece başka bir kod sokamaz.
 */
internal fun firewallScript(): String {
    val names = (LEGACY_RULES + RULE_TCP + RULE_UDP).joinToString(",") { "'$it'" }
    fun add(rule: String, protocol: String, port: Int) =
        "& \$n advfirewall firewall add rule name=$rule dir=in action=allow protocol=$protocol localport=$port remoteip=localsubnet profile=any"
    return listOf(
        "\$n=[Environment]::SystemDirectory+'\\netsh.exe'",
        "foreach(\$r in $names){& \$n advfirewall firewall delete rule \"name=\$r\"}",
        add(RULE_TCP, "TCP", P2PConfig.HTTP_PORT),
        add(RULE_UDP, "UDP", P2PConfig.DISCOVERY_PORT)
    ).joinToString("\n")
}

/**
 * Tek UAC penceresi açan komut. Betik diske yazılmaz, komut satırında taşınır: geçici dosya olsaydı kullanıcı
 * izin verene kadar başka bir program içeriğini değiştirip yönetici yetkisi kazanabilirdi.
 */
internal fun firewallLauncher(): String {
    val encoded = Base64.getEncoder().encodeToString(firewallScript().toByteArray(Charsets.UTF_16LE))
    return "Start-Process -FilePath ([Environment]::SystemDirectory+'\\WindowsPowerShell\\v1.0\\powershell.exe') " +
        "-Verb RunAs -Wait -WindowStyle Hidden -ArgumentList '-NoProfile','-NonInteractive','-EncodedCommand','$encoded'"
}

actual fun installFirewallRules() {
    if (!isWindows()) return
    try {
        ProcessBuilder("powershell", "-NoProfile", "-Command", firewallLauncher()).start()
    } catch (e: Exception) {
        e.printStackTrace()
    }
}
