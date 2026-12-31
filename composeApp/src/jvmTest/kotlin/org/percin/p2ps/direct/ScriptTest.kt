package org.percin.p2ps.direct

import kotlinx.coroutines.runBlocking
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.test.*

/** Ağ betikleri gerçek ağa dokunmadan denenir: sözdizimi, el sıkışma ve geri dönüş. */
class ScriptTest {
    private val windows = "windows" in System.getProperty("os.name").lowercase()

    private fun exec(command: List<String>, input: String = ""): Pair<Int, String> {
        val p = ProcessBuilder(command).redirectErrorStream(true).start()
        p.outputStream.use { it.write(input.toByteArray()) }
        val text = p.inputStream.bufferedReader().readText()
        assertTrue(p.waitFor(30, TimeUnit.SECONDS))
        return p.exitValue() to text
    }

    @Test
    fun windowsScriptsParse() {
        if (!windows) return
        for ((name, s) in listOf("yetenek" to WindowsWifi.capabilities, "yayın" to WindowsWifi.host, "katıl" to WindowsWifi.join)) {
            assertTrue(s.sumOf { it.length + 1 } < 32_000, "$name komut satırına sığmıyor")
            val check = "\$e=\$null; \$t=[Text.Encoding]::Unicode.GetString([Convert]::FromBase64String([Console]::In.ReadToEnd())); " +
                "\$null=[Management.Automation.Language.Parser]::ParseInput(\$t,[ref]\$null,[ref]\$e); if(\$e){ \$e | % { \"\$_\" }; exit 1 }"
            val (code, out) = exec(listOf("powershell", "-NoProfile", "-NonInteractive", "-Command", check), s.last())
            assertEquals(0, code, "$name: $out")
        }
        assertFalse("``" in String(Base64.getDecoder().decode(WindowsWifi.host.last()), Charsets.UTF_16LE))
    }

    /** Kullanıcının verdiği ağ adı ve şifre profili bozamaz. */
    @Test
    fun windowsProfileKeepsAnyName() {
        if (!windows) return
        val name = "Ayşe'nin \"<&\$(x)`"
        val pass = "a<b>&\"c'd\$(e)`"
        val script = WINDOWS_PROFILE + "\n\$x=[xml](New-Profile); \$x.WLANProfile.SSIDConfig.SSID.hex; \$x.WLANProfile.MSM.security.sharedKey.keyMaterial; \$x.WLANProfile.name"
        val p = ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-EncodedCommand", Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE)))
            .apply { environment().putAll(mapOf("P2PS_SSID" to name, "P2PS_PASS" to pass, "P2PS_NAME" to "P2PS-gecici")) }.start()
        p.outputStream.close()
        val lines = p.inputStream.bufferedReader().readLines()
        assertEquals(listOf(name.toByteArray().joinToString("") { "%02X".format(it) }, pass, "P2PS-gecici"), lines)
    }

    @Test
    fun shellScriptsParse() {
        val sh = listOf("sh", "C:/Program Files/Git/bin/sh.exe").firstOrNull { runCatching { exec(listOf(it, "-c", "true")).first == 0 }.getOrDefault(false) } ?: return
        for (s in listOf(LinuxWifi.capabilities, LinuxWifi.host, LinuxWifi.join, MacWifi.capabilities, MacWifi.join)) {
            val (code, out) = exec(listOf(sh, "-n"), s.last())
            assertEquals(0, code, out)
        }
    }

    @Test
    fun sessionWaitsAndRestores() = runBlocking {
        val mark = kotlin.io.path.createTempFile("p2ps").toFile().apply { delete() }
        val script = if (windows) listOf("powershell", "-NoProfile", "-NonInteractive", "-Command",
            "'P2PS-OK 10.0.0.1'; \$null=[Console]::In.ReadToEnd(); [IO.File]::WriteAllText(\$env:MARK,'x')")
        else listOf("sh", "-c", "echo 'P2PS-OK 10.0.0.1'; cat >/dev/null; echo x > \"\$MARK\"")
        val session = ScriptSession(script, mapOf("MARK" to mark.path))
        assertEquals("10.0.0.1", session.open())
        assertFalse(mark.exists())
        session.close()
        assertTrue(mark.exists(), "eski ağ geri getirilmedi")
        mark.delete()
        Unit
    }

    /** Yalnızca okur; bilgisayarın ağını değiştirmez. */
    @Test
    fun capabilitiesOfThisComputer() = runBlocking {
        val caps = createDirectNetwork().capabilities()
        println("Bu bilgisayar: $caps")
        assertTrue((caps.hostBands + caps.joinBands).all { it == 5 || it == 6 })
    }
}
