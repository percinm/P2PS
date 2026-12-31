package org.percin.p2ps.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.percin.p2ps.direct.hotspotGuide
import org.percin.p2ps.discovery.getAvailableNetworkInterfaces
import org.percin.p2ps.picker.rememberFolderPicker
import org.percin.p2ps.secure.TrustStore
import org.percin.p2ps.settings.SettingsManager

private const val AUTO_NETWORK = "Otomatik"

@Composable
internal fun SettingsPage(
    settings: SettingsManager, trust: TrustStore,
    alwaysEncrypt: Boolean, onAlwaysEncrypt: (Boolean) -> Unit,
    direct: Boolean, directSupported: Boolean, onDirect: (Boolean) -> Unit
) {
    var folder by remember { mutableStateOf(settings.getDownloadDirectory()) }
    val networks = remember { getAvailableNetworkInterfaces() }
    val initialNetwork = remember { settings.getPreferredNetwork() ?: AUTO_NETWORK }
    var network by remember { mutableStateOf(initialNetwork) }
    var networkMenu by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf(settings.getPairingCode() ?: "") }
    var saved by remember { mutableStateOf(false) }

    val pickFolder = rememberFolderPicker { path -> if (path != null) { folder = path; saved = false } }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 600.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            Title("Ayarlar")

            Field("Görünüm", null) { ThemePicker() }

            Field("Güvenlik", "Şifresiz gönderim biraz daha hızlıdır, ama ortak ağlarda güvenli değildir. Kapalıyken şifreli göndermeyi her seferinde kendiniz seçersiniz.") {
                SwitchRow(
                    "Her zaman şifreli", "Bu cihaz şifresiz dosya göndermez ve almaz. Diğer cihazda da P2PS'nin yeni sürümü olmalı.",
                    checked = alwaysEncrypt, onChange = onAlwaysEncrypt
                )
            }

            Field(
                "Hız",
                "İki cihaz da destekliyorsa 6 GHz, yoksa 5 GHz seçilir. Ağ değişirken aktarım durur, sonra kendiliğinden sürer. Kurulamazsa ya da daha hızlı çıkmazsa mevcut ağda kalınır. " +
                    "Sistem ağa katılmak için izin sorabilir. İlk kullanımda iki ekrandaki kodu karşılaştırırsınız." +
                    if (hotspotGuide() != null) " Bu cihazda erişim noktasını gerektiğinde siz açarsınız, adımlar ekranda gösterilir." else ""
            ) { DirectSwitch(direct, directSupported, onChange = onDirect) }

            TrustedDevices(trust)

            Field("Kayıt klasörü", "Yazma izniniz olan bir klasör seçin.") {
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    Input(folder, { folder = it; saved = false }, Modifier.weight(1f))
                    SmallButton("Seç", { pickFolder() }, Modifier.heightIn(min = 56.dp), container = P2PColors.Soft, content = P2PColors.Ink)
                }
            }

            Field("Ağ", if (network != initialNetwork) "Ağ değişikliği, uygulama yeniden açılınca geçerli olur." else null) {
                Box(Modifier.fillMaxWidth()) {
                    Surface(onClick = { networkMenu = true }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = P2PColors.Card) {
                        Row(Modifier.heightIn(min = 56.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            val label = networks.firstOrNull { it.name == network }?.let { "${it.displayName}, ${it.address}" } ?: network
                            Text(label, Modifier.weight(1f), color = P2PColors.Ink, fontSize = 16.sp)
                            Icon(P2PIcons.ChevronDown, null, tint = P2PColors.Ink, modifier = Modifier.size(20.dp))
                        }
                    }
                    DropdownMenu(expanded = networkMenu, onDismissRequest = { networkMenu = false }) {
                        DropdownMenuItem(text = { Text(AUTO_NETWORK) }, onClick = { network = AUTO_NETWORK; networkMenu = false; saved = false })
                        networks.forEach { net ->
                            DropdownMenuItem(
                                text = { Text("${net.displayName}, ${net.address}") },
                                onClick = { network = net.name; networkMenu = false; saved = false }
                            )
                        }
                    }
                }
            }

            Field("Eşleştirme kodu (isteğe bağlı)", "İki cihaza da aynı kodu girin. Kodu bilmeyen cihazların istekleri reddedilir. Kod yalnızca şifreli gönderimde çalışır: bu cihaza şifresiz gönderilemez.") {
                Input(code, { code = it; saved = false }, Modifier.fillMaxWidth(), placeholder = "Kod yok")
            }


            BigButton(if (saved) "Kaydedildi" else "Kaydet", {
                settings.setPairingCode(code.trim())
                settings.setDownloadDirectory(folder.trim())
                settings.setPreferredNetwork(if (network == AUTO_NETWORK) "" else network)
                saved = true
            }, Modifier.fillMaxWidth())
        }
    }
}

/** Kodu karşılaştırılmış cihazlar. Silinen cihazla ilk şifreli gönderimde kod yeniden sorulur. */
@Composable
private fun TrustedDevices(trust: TrustStore) {
    var devices by remember { mutableStateOf(trust.all()) }
    Field("Doğrulanmış cihazlar", if (devices.isEmpty()) "Henüz yok. İlk şifreli gönderimde iki ekrandaki kodu karşılaştırırsınız." else null) {
        devices.forEach { d ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(P2PColors.Card).padding(start = 16.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Strong(d.name, Modifier.weight(1f).padding(vertical = 14.dp), size = 16.sp, maxLines = 1)
                LinkButton("Sil", { trust.remove(d.id); devices = trust.all() })
            }
        }
    }
}

@Composable
private fun ThemePicker() {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(P2PColors.Card).padding(4.dp).selectableGroup(),
        Arrangement.spacedBy(4.dp)
    ) {
        ThemeMode.entries.forEach { mode ->
            val on = ThemeSetting.mode == mode
            Box(
                Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(14.dp))
                    .background(if (on) P2PColors.Lime else P2PColors.Card)
                    .selectable(on, role = Role.RadioButton) { ThemeSetting.select(mode) },
                contentAlignment = Alignment.Center
            ) {
                Text(mode.label, color = if (on) P2PColors.OnLime else P2PColors.Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun Field(label: String, help: String?, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, color = P2PColors.Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        content()
        if (help != null) Body(help, size = 14.sp)
    }
}

@Composable
internal fun Input(value: String, onChange: (String) -> Unit, modifier: Modifier, placeholder: String? = null) {
    TextField(
        value = value, onValueChange = onChange, modifier = modifier, singleLine = true,
        placeholder = placeholder?.let { { Text(it) } },
        shape = RoundedCornerShape(16.dp),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = P2PColors.Card, unfocusedContainerColor = P2PColors.Card,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent
        )
    )
}
