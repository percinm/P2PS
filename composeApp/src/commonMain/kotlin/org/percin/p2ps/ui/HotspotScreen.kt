package org.percin.p2ps.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.percin.p2ps.direct.HotspotGuide
import org.percin.p2ps.direct.HotspotLogin
import org.percin.p2ps.direct.HotspotStep

/** Erişim noktasının adı ve şifresi: karşı cihaz bunlarla kendiliğinden bağlanır. */
@Composable
internal fun HotspotEnterScreen(step: HotspotStep.Enter, guide: HotspotGuide) {
    var name by remember { mutableStateOf(step.saved.name) }
    var pass by remember { mutableStateOf(step.saved.passphrase) }
    val login = HotspotLogin(name.trim(), pass.trim())
    HotspotFrame(
        "Erişim noktanızı kullanalım",
        "Vazgeç", { step.answer.complete(null) },
        "Devam", { step.answer.complete(login) }, enabled = login.isValid()
    ) {
        Body("Bu cihazda erişim noktasını uygulama açamıyor, siz açacaksınız. Önce bilgilerini girin, sonra nasıl açılacağı gösterilir.")
        Strong("Ağın adı", size = 15.sp)
        Input(name, { name = it }, Modifier.fillMaxWidth())
        Strong("Şifre", size = 15.sp)
        Input(pass, { pass = it }, Modifier.fillMaxWidth(), placeholder = "En az 8 karakter")
        Body("${guide.whereToFind} Büyük küçük harfler dahil aynı yazın.")
        Body("Bilgiler bu cihazda saklanır ve karşı cihaza şifreli gönderilir.")
    }
}

@Composable
internal fun HotspotOpenScreen(step: HotspotStep.Open, guide: HotspotGuide) {
    HotspotFrame("Şimdi erişim noktasını açın", "Vazgeç", { step.aborted.complete(Unit) }) {
        guide.openSteps.forEachIndexed { i, text ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(P2PColors.Card).padding(16.dp),
                Arrangement.spacedBy(14.dp), Alignment.CenterVertically
            ) {
                Title("${i + 1}", size = 24.sp)
                Strong(text, Modifier.weight(1f), size = 16.sp)
            }
        }
        Strong("Ağın adı: ${step.login.name}", size = 16.sp)
        Body("Karşı cihaz bağlanınca bu ekran kapanır ve aktarım kaldığı yerden sürer.")
        Body("Dosya mobil verinizden gitmez. Ancak karşı cihaz bağlıyken kendi internetini bu cihaz üzerinden kullanabilir.")
    }
}

@Composable
internal fun HotspotCloseDialog(guide: HotspotGuide, onDone: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Erişim noktasını kapatın") },
        text = { Text("Eski Wi-Fi ağınıza dönmek için: ${guide.closeHint} Aktarım sürüyorsa oradan devam eder.") },
        confirmButton = { SmallButton("Tamam", onDone) }
    )
}

@Composable
private fun HotspotFrame(
    title: String, cancel: String, onCancel: () -> Unit,
    action: String? = null, onAction: () -> Unit = {}, enabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    Box(Modifier.fillMaxSize().background(P2PColors.Ground).safeDrawingPadding().imePadding(), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Title(title, size = 32.sp)
                content()
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BigButton(cancel, onCancel, Modifier.weight(1f), container = P2PColors.Soft, content = P2PColors.Ink)
                if (action != null) BigButton(action, onAction, Modifier.weight(1f), enabled = enabled)
            }
        }
    }
}
