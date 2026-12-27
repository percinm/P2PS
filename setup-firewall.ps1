# P2PS Windows Güvenlik Duvarı Kuralları
# Yönetici olarak çalıştırın (uygulama da aynı kuralları "İzin Ver" ile kendisi ekleyebilir).
# Kural adları uygulamadakilerle aynıdır: P2PS_TCP_LAN, P2PS_UDP_LAN. Yalnızca yerel alt ağdan gelen bağlantılara izin verir.

$tcpPort = 8765   # P2PConfig.HTTP_PORT
$udpPort = 9877   # P2PConfig.DISCOVERY_PORT

Write-Host "P2PS güvenlik duvarı kuralları kuruluyor..." -ForegroundColor Cyan

# Eski sürümlerin kural adları + mevcut kurallar temizlenir (tekrar çalıştırmak güvenlidir)
foreach ($name in @("P2PS Discovery", "P2PS HTTP", "P2PS_TCP", "P2PS_UDP", "P2PS_TCP_LAN", "P2PS_UDP_LAN")) {
    netsh advfirewall firewall delete rule name="$name" | Out-Null
}

netsh advfirewall firewall add rule name="P2PS_TCP_LAN" dir=in action=allow protocol=TCP localport=$tcpPort remoteip=localsubnet profile=any | Out-Null
Write-Host "  TCP $tcpPort kuralı eklendi." -ForegroundColor Green
netsh advfirewall firewall add rule name="P2PS_UDP_LAN" dir=in action=allow protocol=UDP localport=$udpPort remoteip=localsubnet profile=any | Out-Null
Write-Host "  UDP $udpPort kuralı eklendi." -ForegroundColor Green

Write-Host "`nTamamlandı. Uygulamayı kapatıp yeniden açın." -ForegroundColor Cyan
