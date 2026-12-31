package org.percin.p2ps.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.percin.p2ps.secure.PairingPrompt

/** İki cihazın ekranında aynı anda görünen doğrulama kodu. */
@Composable
internal fun PairingScreen(prompt: PairingPrompt, onAnswer: (Boolean) -> Unit) {
    // Yanlışlıkla onayı önlemek için kısa bekleme (bkz. IncomingRequestScreen).
    var armed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(700); armed = true }

    Box(Modifier.fillMaxSize().background(P2PColors.Ground).safeDrawingPadding(), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                Title("Kodlar aynı mı?", size = 32.sp)
                Box(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(P2PColors.Lime).padding(vertical = 36.dp, horizontal = 16.dp),
                    contentAlignment = Alignment.Center
                ) { Title(prompt.code.chunked(3).joinToString(" "), size = 56.sp, color = P2PColors.OnLime) }
                Strong("Karşı cihaz: ${prompt.peerName}", size = 17.sp)
                Body("Diğer cihazın ekranına bakın. Aynı 6 rakamı görüyorsanız iki cihazda da onaylayın.")
                Body("Kodlar farklıysa ya da bu bağlantıyı beklemiyorsanız reddedin: araya biri girmiş olabilir.")
                Body("Bu cihazla bir daha kod sorulmaz.")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BigButton("Reddet", { onAnswer(false) }, Modifier.weight(1f), container = P2PColors.Soft, content = P2PColors.Ink)
                BigButton("Kodlar aynı", { onAnswer(true) }, Modifier.weight(1f), enabled = armed)
            }
        }
    }
}
