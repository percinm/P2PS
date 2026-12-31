package org.percin.p2ps.direct

import androidx.compose.runtime.Composable
import java.util.Base64

actual fun createDirectNetwork(): DirectNetwork {
    val os = System.getProperty("os.name").lowercase()
    return when {
        "windows" in os -> ScriptNetwork(WindowsWifi)
        "mac" in os -> ScriptNetwork(MacWifi)
        else -> ScriptNetwork(LinuxWifi)
    }
}

@Composable
actual fun rememberDirectPermission(onDone: () -> Unit): () -> Unit = onDone

/**
 * İşletim sisteminin kendi araçlarıyla çalışan betikler. Ağ adı ve şifre komut satırında değil, ortam
 * değişkenlerinde (P2PS_SSID, P2PS_PASS, P2PS_HOST, P2PS_BAND) taşınır.
 */
internal interface WifiScripts {
    /** Çıktı: "P2PS-OK yayın=5,6 katıl=5,6 internet=1 kablo=0". */
    val capabilities: List<String>
    /** Çıktı: "P2PS-OK <bu cihazın adresi>". Yayın açamayan sistemde null. */
    val host: List<String>?
    val join: List<String>
}

internal class ScriptNetwork(private val scripts: WifiScripts) : DirectNetwork {
    private var session: ScriptSession? = null

    override suspend fun capabilities(): DirectCaps {
        val probe = ScriptSession(scripts.capabilities)
        return try { parseCaps(probe.open()) } catch (_: DirectException) { DirectCaps() } finally { probe.close() }
    }

    override suspend fun host(bands: List<Int>): DirectCredentials {
        val script = scripts.host ?: throw DirectException("Bu bilgisayar yayın açamıyor")
        leave()
        var last: DirectException? = null
        for (band in bands) {
            val c = DirectCredentials(DirectCredentials.newSsid(), DirectCredentials.newPassphrase(), "", band = band)
            val opened = ScriptSession(script, env(c)).also { session = it }
            try { return c.copy(host = opened.open()) } catch (e: DirectException) { last = e }
        }
        session = null
        throw last ?: DirectException("Uygun bant yok")
    }

    override suspend fun join(credentials: DirectCredentials) {
        leave()
        ScriptSession(scripts.join, env(credentials)).also { session = it }.open()
    }

    override suspend fun leave() {
        val open = session ?: return
        session = null
        open.close()
    }

    private fun env(c: DirectCredentials) =
        mapOf("P2PS_SSID" to c.ssid, "P2PS_PASS" to c.passphrase, "P2PS_HOST" to c.host, "P2PS_BAND" to c.band.toString(),
            "P2PS_NAME" to PROFILE_NAME, "P2PS_WAIT" to (c.joinTimeoutMs / 1000 - 5).toString(), "LC_ALL" to "C.UTF-8")

    /** Geçici ağın bilgisayardaki profil adı; kullanıcının ağ adı komutlara girmesin diye sabittir. */
    private companion object { const val PROFILE_NAME = "P2PS-gecici" }
}

internal fun parseCaps(line: String): DirectCaps {
    val v = line.split(' ').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    fun bands(key: String) = v[key].orEmpty().split(',').mapNotNull { it.toIntOrNull() }.sortedDescending()
    return DirectCaps(bands("yayin"), bands("katil"), v["internet"] == "1", v["kablo"] == "1")
}

private fun powershell(script: String) = listOf(
    "powershell", "-NoProfile", "-NonInteractive", "-EncodedCommand",
    Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE))
)

private fun sh(script: String) = listOf("sh", "-c", script)

/** SSID onaltılık, şifre XML'e uygun yazılır: ikisinde de her karakter olabilir. */
internal const val WINDOWS_PROFILE = """
function New-Profile {
  ${'$'}hex=[BitConverter]::ToString([Text.Encoding]::UTF8.GetBytes(${'$'}env:P2PS_SSID)).Replace('-','')
  ${'$'}key=[Security.SecurityElement]::Escape(${'$'}env:P2PS_PASS)
  "<?xml version=`"1.0`"?><WLANProfile xmlns=`"http://www.microsoft.com/networking/WLAN/profile/v1`"><name>${'$'}env:P2PS_NAME</name><SSIDConfig><SSID><hex>${'$'}hex</hex></SSID><nonBroadcast>true</nonBroadcast></SSIDConfig><connectionType>ESS</connectionType><connectionMode>manual</connectionMode><MSM><security><authEncryption><authentication>WPA2PSK</authentication><encryption>AES</encryption><useOneX>false</useOneX></authEncryption><sharedKey><keyType>passPhrase</keyType><protected>false</protected><keyMaterial>${'$'}key</keyMaterial></sharedKey></security></MSM></WLANProfile>"
}
"""

/** Yayın: Windows'un "Mobil etkin nokta"sı (yönetici izni istemez, internet kesilmez). Katılma: netsh ile geçici profil. */
internal object WindowsWifi : WifiScripts {
    // NdisPhysicalMedium 9 = Wi-Fi, 14 = kablo. Metinler Windows'un diline göre değiştiği için kullanılmaz.
    private const val COMMON = """
${'$'}ErrorActionPreference='Stop'; ${'$'}ProgressPreference='SilentlyContinue'
${'$'}null=[Windows.Networking.Connectivity.NetworkInformation,Windows.Networking.Connectivity,ContentType=WindowsRuntime]
${'$'}null=[Windows.Networking.NetworkOperators.NetworkOperatorTetheringManager,Windows.Networking.NetworkOperators,ContentType=WindowsRuntime]
function Get-Wifi { Get-NetAdapter -Physical | Where-Object { ${'$'}_.NdisPhysicalMedium -eq 9 -and ${'$'}_.Status -ne 'Disabled' } | Select-Object -First 1 }
function Get-Tethering {
  ${'$'}p=[Windows.Networking.Connectivity.NetworkInformation]::GetInternetConnectionProfile()
  if(${'$'}null -eq ${'$'}p){ return ${'$'}null }
  if([Windows.Networking.NetworkOperators.NetworkOperatorTetheringManager]::GetTetheringCapabilityFromConnectionProfile(${'$'}p) -ne 'Enabled'){ return ${'$'}null }
  [Windows.Networking.NetworkOperators.NetworkOperatorTetheringManager]::CreateFromConnectionProfile(${'$'}p)
}
"""

    override val capabilities = powershell(COMMON + """
try {
  ${'$'}join=@(); ${'$'}hostBands=@()
  if(Get-Wifi){
    ${'$'}d=(netsh wlan show drivers) -join ' '
    foreach(${'$'}b in 6,5){ if(${'$'}d -match "\b${'$'}b GHz"){ ${'$'}join+=${'$'}b } }
    ${'$'}m=Get-Tethering
    # Kullanıcının kendi açtığı yayına dokunulmaz.
    if(${'$'}m -and ${'$'}m.TetheringOperationalState -eq 'Off'){
      ${'$'}c=${'$'}m.GetCurrentAccessPointConfiguration()
      foreach(${'$'}b in @(@(6,'SixGigahertz'),@(5,'FiveGigahertz'))){ try { if(${'$'}c.IsBandSupported(${'$'}b[1])){ ${'$'}hostBands+=${'$'}b[0] } } catch {} }
    }
  }
  ${'$'}wired=[int][bool](Get-NetAdapter -Physical | Where-Object { ${'$'}_.NdisPhysicalMedium -eq 14 -and ${'$'}_.Status -eq 'Up' -and (Get-NetRoute -InterfaceIndex ${'$'}_.InterfaceIndex -DestinationPrefix '0.0.0.0/0' -ErrorAction SilentlyContinue) })
  "P2PS-OK yayin=${'$'}(${'$'}hostBands -join ',') katil=${'$'}(${'$'}join -join ',') internet=1 kablo=${'$'}wired"
} catch { "P2PS-HATA ${'$'}(${'$'}_.Exception.Message)" }
""")

    override val host = powershell(COMMON + """
Add-Type -AssemblyName System.Runtime.WindowsRuntime
function Wait-Op(${'$'}op,${'$'}type){
  if(${'$'}type){
    ${'$'}as=[System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object { ${'$'}_.Name -eq 'AsTask' -and ${'$'}_.GetParameters().Count -eq 1 -and ${'$'}_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' } | Select-Object -First 1
    ${'$'}t=${'$'}as.MakeGenericMethod(${'$'}type).Invoke(${'$'}null,@(${'$'}op))
  } else {
    ${'$'}as=[System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object { ${'$'}_.Name -eq 'AsTask' -and ${'$'}_.GetParameters().Count -eq 1 -and !${'$'}_.IsGenericMethod } | Select-Object -First 1
    ${'$'}t=${'$'}as.Invoke(${'$'}null,@(${'$'}op))
  }
  if(!${'$'}t.Wait(20000)){ throw 'Windows yanit vermedi' }
  if(${'$'}type){ ${'$'}t.Result }
}
${'$'}result=[Windows.Networking.NetworkOperators.NetworkOperatorTetheringOperationResult]
${'$'}m=${'$'}null; ${'$'}changed=${'$'}false
try {
  ${'$'}m=Get-Tethering
  if(!${'$'}m){ throw 'Mobil etkin nokta kullanilamiyor' }
  if(${'$'}m.TetheringOperationalState -ne 'Off'){ throw 'Mobil etkin nokta zaten acik' }
  ${'$'}c=${'$'}m.GetCurrentAccessPointConfiguration()
  ${'$'}old=@(${'$'}c.Ssid,${'$'}c.Passphrase,${'$'}c.Band)
  ${'$'}c.Ssid=${'$'}env:P2PS_SSID; ${'$'}c.Passphrase=${'$'}env:P2PS_PASS
  ${'$'}c.Band=${'$'}(if(${'$'}env:P2PS_BAND -eq '6'){'SixGigahertz'}else{'FiveGigahertz'})
  ${'$'}changed=${'$'}true
  Wait-Op (${'$'}m.ConfigureAccessPointAsync(${'$'}c))
  ${'$'}r=Wait-Op (${'$'}m.StartTetheringAsync()) ${'$'}result
  if(${'$'}r.Status -ne 'Success'){ throw "Yayin acilamadi (${'$'}(${'$'}r.Status))" }
  ${'$'}ip=${'$'}null
  for(${'$'}i=0; ${'$'}i -lt 40 -and !${'$'}ip; ${'$'}i++){
    # Etkin noktanin adresi: Wi-Fi Direct sanal kartindaki ozel adres
    ${'$'}ids=(Get-NetAdapter -IncludeHidden | Where-Object { ${'$'}_.Virtual -and ${'$'}_.NdisPhysicalMedium -eq 9 -and ${'$'}_.Status -eq 'Up' }).InterfaceIndex
    if(${'$'}ids){ ${'$'}ip=(Get-NetIPAddress -AddressFamily IPv4 -InterfaceIndex ${'$'}ids -ErrorAction SilentlyContinue | Where-Object { ${'$'}_.IPAddress -notlike '169.254.*' } | Select-Object -First 1).IPAddress }
    if(!${'$'}ip){ Start-Sleep -Milliseconds 250 }
  }
  if(!${'$'}ip){ throw 'Yayinin adresi alinamadi' }
  "P2PS-OK ${'$'}ip"
  ${'$'}null=[Console]::In.ReadToEnd()
} catch { "P2PS-HATA ${'$'}(${'$'}_.Exception.Message)" }
finally {
  if(${'$'}changed){
    try { if(${'$'}m.TetheringOperationalState -ne 'Off'){ ${'$'}null=Wait-Op (${'$'}m.StopTetheringAsync()) ${'$'}result } } catch {}
    try { ${'$'}c.Ssid=${'$'}old[0]; ${'$'}c.Passphrase=${'$'}old[1]; ${'$'}c.Band=${'$'}old[2]; Wait-Op (${'$'}m.ConfigureAccessPointAsync(${'$'}c)) } catch {}
  }
}
""")

    override val join = powershell(COMMON + WINDOWS_PROFILE + """
${'$'}name=${'$'}env:P2PS_NAME; ${'$'}added=${'$'}false; ${'$'}prev=${'$'}null
try {
  ${'$'}w=Get-Wifi
  if(!${'$'}w){ throw 'Wi-Fi karti yok ya da kapali' }
  ${'$'}prev=([Windows.Networking.Connectivity.NetworkInformation]::GetConnectionProfiles() | Where-Object { ${'$'}_.IsWlanConnectionProfile -and ${'$'}_.GetNetworkConnectivityLevel() -ne 'None' } | Select-Object -First 1).ProfileName
  ${'$'}f=[IO.Path]::GetTempFileName()
  try {
    [IO.File]::WriteAllText(${'$'}f,(New-Profile))
    ${'$'}null=netsh wlan add profile "filename=${'$'}f" "interface=${'$'}(${'$'}w.Name)" user=current
    if(${'$'}LASTEXITCODE){ throw 'Gecici ag eklenemedi' }
  } finally { [IO.File]::Delete(${'$'}f) }
  ${'$'}added=${'$'}true
  ${'$'}net=${'$'}env:P2PS_HOST.Substring(0,${'$'}env:P2PS_HOST.LastIndexOf('.')+1)
  ${'$'}ok=${'$'}false
  for(${'$'}i=0; ${'$'}i -lt 2*[int]${'$'}env:P2PS_WAIT -and !${'$'}ok; ${'$'}i++){
    if(${'$'}i % 12 -eq 0){ ${'$'}null=netsh wlan connect "name=${'$'}name" "interface=${'$'}(${'$'}w.Name)" }
    Start-Sleep -Milliseconds 500
    ${'$'}ok=[bool](Get-NetIPAddress -AddressFamily IPv4 -InterfaceIndex ${'$'}w.InterfaceIndex -ErrorAction SilentlyContinue | Where-Object { ${'$'}_.IPAddress.StartsWith(${'$'}net) -and ${'$'}_.AddressState -eq 'Preferred' })
  }
  if(!${'$'}ok){ throw 'Aga baglanilamadi' }
  'P2PS-OK'
  ${'$'}null=[Console]::In.ReadToEnd()
} catch { "P2PS-HATA ${'$'}(${'$'}_.Exception.Message)" }
finally {
  if(${'$'}added){
    ${'$'}null=netsh wlan delete profile "name=${'$'}name" "interface=${'$'}(${'$'}w.Name)"
    if(${'$'}prev){ ${'$'}null=netsh wlan connect "name=${'$'}prev" "interface=${'$'}(${'$'}w.Name)" }
  }
}
""")
}

/** NetworkManager (nmcli). Yayın açan kart ev ağından ayrılır. */
internal object LinuxWifi : WifiScripts {
    private const val COMMON = """
command -v nmcli >/dev/null 2>&1 || { echo "P2PS-HATA NetworkManager bulunamadı"; exit 1; }
dev=${'$'}(nmcli -t -f DEVICE,TYPE device | awk -F: '${'$'}2=="wifi"{print ${'$'}1; exit}')
[ -n "${'$'}dev" ] || { echo "P2PS-HATA Wi-Fi kartı yok"; exit 1; }
prev=${'$'}(nmcli -t -f UUID,DEVICE connection show --active | awk -F: -v d="${'$'}dev" '${'$'}2==d{print ${'$'}1; exit}')
trap '' INT HUP
restore() {
  nmcli connection delete "${'$'}P2PS_NAME" >/dev/null 2>&1
  [ -n "${'$'}prev" ] && nmcli --wait 20 connection up uuid "${'$'}prev" >/dev/null 2>&1
}
"""

    override val capabilities = sh(COMMON + """
p=${'$'}(nmcli -t -f WIFI-PROPERTIES device show "${'$'}dev")
has() { printf '%s\n' "${'$'}p" | grep -q "^WIFI-PROPERTIES.${'$'}1:yes"; }
bands=""; has 5GHZ && bands=5
join="${'$'}bands"; has 6GHZ && join="6,${'$'}bands"
has AP || bands=""
w=0; nmcli -t -f TYPE,STATE device | grep -q '^ethernet:connected${'$'}' && w=1
echo "P2PS-OK yayin=${'$'}bands katil=${'$'}join internet=${'$'}w kablo=${'$'}w"
""")

    override val host = sh(COMMON + """
nmcli connection add type wifi ifname "${'$'}dev" con-name "${'$'}P2PS_NAME" autoconnect no ssid "${'$'}P2PS_SSID" \
  802-11-wireless.mode ap 802-11-wireless.band a ipv4.method shared ipv6.method disabled \
  wifi-sec.key-mgmt wpa-psk wifi-sec.psk "${'$'}P2PS_PASS" >/dev/null 2>&1 || { echo "P2PS-HATA Yayın ayarlanamadı"; restore; exit 1; }
if nmcli --wait 25 connection up "${'$'}P2PS_NAME" >/dev/null 2>&1; then
  ip=${'$'}(nmcli -g IP4.ADDRESS device show "${'$'}dev" | head -n 1 | cut -d/ -f1)
  if [ -n "${'$'}ip" ]; then echo "P2PS-OK ${'$'}ip"; cat >/dev/null; else echo "P2PS-HATA Yayının adresi alınamadı"; fi
else echo "P2PS-HATA Yayın açılamadı"; fi
restore
""")

    override val join = sh(COMMON + """
ok=""; end=${'$'}((${'$'}(date +%s) + P2PS_WAIT - 17))
while [ ${'$'}(date +%s) -lt ${'$'}end ] && [ -z "${'$'}ok" ]; do
  nmcli device wifi rescan ifname "${'$'}dev" ssid "${'$'}P2PS_SSID" >/dev/null 2>&1; sleep 2
  nmcli --wait 15 device wifi connect "${'$'}P2PS_SSID" password "${'$'}P2PS_PASS" ifname "${'$'}dev" name "${'$'}P2PS_NAME" >/dev/null 2>&1 && ok=1
done
if [ -n "${'$'}ok" ]; then echo "P2PS-OK"; cat >/dev/null; else echo "P2PS-HATA Ağa bağlanılamadı"; fi
restore
""")
}

/** macOS uygulamalara yayın açtırmaz; yalnızca katılır. Eski ağın adı gizlendiği için dönüşü sistemin otomatik bağlanması yapar. */
internal object MacWifi : WifiScripts {
    private const val COMMON = """
dev=${'$'}(networksetup -listallhardwareports | awk '/Hardware Port: (Wi-Fi|AirPort)/{getline; print ${'$'}2; exit}')
[ -n "${'$'}dev" ] || { echo "P2PS-HATA Wi-Fi kartı yok"; exit 1; }
trap '' INT HUP
"""

    override val capabilities = sh(COMMON + """
p=${'$'}(system_profiler SPAirPortDataType 2>/dev/null)
b=""; case "${'$'}p" in *5GHz*) b=5;; esac
case "${'$'}p" in *6GHz*) b="6,${'$'}b";; esac
w=0; r=${'$'}(route -n get default 2>/dev/null | awk '/interface:/{print ${'$'}2}'); [ -n "${'$'}r" ] && [ "${'$'}r" != "${'$'}dev" ] && w=1
echo "P2PS-OK yayin= katil=${'$'}b internet=0 kablo=${'$'}w"
""")

    override val host: List<String>? = null

    override val join = sh(COMMON + """
net="${'$'}{P2PS_HOST%.*}."; ok=""; end=${'$'}((${'$'}(date +%s) + P2PS_WAIT))
while [ ${'$'}(date +%s) -lt ${'$'}end ] && [ -z "${'$'}ok" ]; do
  networksetup -setairportnetwork "${'$'}dev" "${'$'}P2PS_SSID" "${'$'}P2PS_PASS" >/dev/null 2>&1
  i=0; while [ ${'$'}i -lt 5 ] && [ -z "${'$'}ok" ]; do
    sleep 1; case "${'$'}(ipconfig getifaddr "${'$'}dev" 2>/dev/null)" in "${'$'}net"*) ok=1;; esac; i=${'$'}((i+1))
  done
done
if [ -n "${'$'}ok" ]; then echo "P2PS-OK"; cat >/dev/null; else echo "P2PS-HATA Ağa bağlanılamadı"; fi
networksetup -removepreferredwirelessnetwork "${'$'}dev" "${'$'}P2PS_SSID" >/dev/null 2>&1
networksetup -setairportpower "${'$'}dev" off; sleep 1; networksetup -setairportpower "${'$'}dev" on
""")
}
