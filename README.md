# P2PS

Aynı ağdaki cihazlar arasında, internete ve hesaba gerek olmadan dosya gönderme uygulaması. Telefonunuzdan bilgisayarınıza, bilgisayarınızdan tabletinize; dosyalar doğrudan cihazdan cihaza gider, arada sunucu yoktur.

Android, Windows, macOS ve Linux için tek kod tabanıyla, Kotlin Multiplatform ve Compose ile yazıldı. iOS sürümü deneyseldir.

![Masaüstünde klasör gönderme](docs/screenshots/gonderiliyor-klasor-genis.png)

| Gönderme | Onay | İlerleme (koyu tema) | Yarım kalanlar |
| :---: | :---: | :---: | :---: |
| ![Gönderme ekranı](docs/screenshots/gonder-dar.png) | ![Gelen istek ekranı](docs/screenshots/istek-dar.png) | ![Gönderme ilerlemesi](docs/screenshots/gonderiliyor-dar-koyu.png) | ![Yarım kalan dosyalar](docs/screenshots/al-yarim-dar.png) |

## Özellikler

- **Cihazları kendisi bulur.** Aynı ağda P2PS açık olan cihazlar listede görünür. Görünmezse IP adresiyle eklenir.
- **Dosya, çoklu dosya ve klasör gönderir.** Klasör yapısı korunur, alıcı bütün liste için bir kez onay verir.
- **Kaldığı yerden devam eder.** Bağlantı kopsa ya da uygulama kapansa bile gönderim sürdürülebilir. Klasör bu arada değiştiyse yalnızca yeni, değişen ve eksik dosyalar gider.
- **Dosyaları bozmaz.** Her parça SHA-256 ile doğrulanır. Var olan bir dosyanın üzerine yazılmaz, yenisi `ad (1).uzantı` olarak kaydedilir.
- **Onaysız dosya almaz.** Her aktarımı alıcı onaylar. İsteğe bağlı eşleştirme koduyla tanımadığınız cihazların istekleri baştan reddedilir.
- **İsterseniz şifreli gönderir.** Dosyanın içeriği, adı ve istekler şifrelenir. İki cihaz ilk seferde ekrandaki 6 haneli kod karşılaştırılarak doğrulanır, sonra bir daha sorulmaz.
- **Açık ve koyu tema.**

> [!WARNING]
> Şifreli gönderim **varsayılan olarak kapalıdır**. Kafe, otel, okul gibi ortak ağlarda gönderirken "Şifreli gönder"i açın. Ayarlardaki "Her zaman şifreli" seçilirse cihaz şifresiz dosya göndermez ve almaz.

## Platform durumu

| Platform | Durum |
| --- | --- |
| Windows, macOS, Linux | Destekleniyor (JDK 17+ ile kaynaktan çalışır) |
| Android 7.0 ve üzeri | Destekleniyor |
| iOS | Deneysel: derleniyor ve simülatörde açılıyor, ancak gerçek cihazda ve dosya aktarımında denenmedi. Klasör gönderme yok. |

## Kurulum

Henüz hazır paket yayımlanmadı, uygulama kaynaktan derlenir. JDK 17 veya üzeri gerekir. Android için ayrıca Android SDK gerekir; Gradle'ı indirmenize gerek yoktur.

```shell
git clone https://github.com/percinm/P2PS.git
cd P2PS
```

**Masaüstü**

```shell
./gradlew :composeApp:run
```

**Android** (APK, `androidApp/build/outputs/apk/debug/` klasöründe oluşur)

```shell
./gradlew :androidApp:assembleDebug
```

**iOS:** Mac'te `iosApp/iosApp.xcodeproj` dosyasını Xcode ile açın.

Windows'ta komutları `.\gradlew` ile başlatın.

## Kullanım

1. İki cihazda da P2PS'yi açın. İkisi de aynı ağda olmalı.
2. Gönderen cihazda dosyaları veya klasörü seçin, listeden alıcıyı seçip **Gönder**'e basın.
3. Alıcı cihazda **Kabul et**'e basın.

Aktarım yarıda kalırsa gönderen cihazdaki **Yarım kalanlar** kartından **Devam et**'e basın.

### Cihaz görünmüyorsa

- **Güvenlik duvarı:** Windows'ta uygulama ilk açılışta izin ister. Kuralları elle eklemek için `setup-firewall.ps1` dosyasını yönetici olarak çalıştırın. İzin yalnızca yerel ağ için geçerlidir.
- **IP ile ekleme:** Bazı ağlar cihaz keşfini engeller. Alıcının **Al** ekranındaki IP adresini, gönderende **IP ile ekle** alanına yazın.
- **Portlar:** TCP 8765 (aktarım) ve UDP 9877 (keşif) açık olmalıdır.

## Nasıl çalışır?

Her cihaz hem küçük bir HTTP sunucusu hem de istemci çalıştırır.

1. **Keşif:** Cihaz kendini UDP ile duyurur, bulunan cihaz HTTP üzerinden doğrulanır.
2. **Onay:** Gönderen, dosya bilgisini yollar. Alıcı onaylayınca oturum açılır ve elinde olan parçaları bildirir.
3. **Aktarım:** Dosya 512 KB'lık parçalar halinde, dört koldan gönderilir. Her parça alıcıda doğrulanır.
4. **Bitiş:** Dosya tamamlanana kadar `.p2ppart` uzantısıyla durur, gerçek adını en son alır.

**Şifreli gönderim:** Bağlantı [Noise Protocol](https://noiseprotocol.org/noise.html) XX el sıkışmasıyla (P-256, AES-256-GCM, SHA-256) kurulur; her aktarımın anahtarı yenidir. Doğrulanmış bir cihazın anahtarı değişirse gönderim durur. Karşı taraf şifrelemeyi desteklemiyorsa sessizce şifresize dönülmez. Şifreleme bağımsız bir denetimden geçmemiştir.

Karşı cihazdan gelen dosya adları ve yollar güvenilmez kabul edilir: indirme klasörünün dışına çıkan yollar reddedilir, uzantıyı gizleyen karakterler temizlenir.

## Geliştirme

| Klasör | İçerik |
| --- | --- |
| `composeApp` | Arayüz, sunucu, keşif ve aktarım dahil neredeyse bütün kod |
| `androidApp` | Android uygulama kabuğu |
| `iosApp` | Xcode projesi |

```shell
./gradlew :composeApp:jvmTest
```

Testler gerçek HTTP bağlantısı üzerinden aktarım, kesinti ve devam etme senaryolarını da kapsar. Ekranların görüntüleri `composeApp/build/screens` klasörüne yazılır. Mimarinin ayrıntıları ve dikkat edilecek noktalar [CLAUDE.md](CLAUDE.md) dosyasındadır.

**Kullanılanlar:** Kotlin Multiplatform, Compose Multiplatform, Ktor, Okio, cryptography-kotlin, kotlinx.serialization, kotlinx.coroutines.

## Bilinen sınırlar

- Şifreli gönderim için iki cihazda da bu özelliği içeren sürüm olmalıdır.
- Şifreli gönderimde de ağı izleyen biri hangi iki cihazın konuştuğunu, cihaz adlarını (keşif şifresizdir) ve yaklaşık veri miktarını görebilir.
- Android 15 ve üzerinde sistem, arka plandaki aktarım servisine günde toplam 6 saat izin verir.
- iOS'ta uygulama arka plana alınınca aktarım durur. Otomatik keşif için Apple'ın Multicast Networking izni gerekir, izin yoksa IP ile ekleme kullanılır.

## Lisans

[MIT](LICENSE)
