package org.percin.p2ps.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.percin.p2ps.direct.rememberDirectPermission
import org.percin.p2ps.discovery.ReceiveUiState
import org.percin.p2ps.discovery.SelfInfo
import org.percin.p2ps.transfer.IncomingRequest
import org.percin.p2ps.transfer.PartialFile

@Composable
internal fun ReceivePage(
    state: ReceiveUiState,
    self: SelfInfo,
    downloadDir: String,
    wide: Boolean,
    partials: List<PartialFile> = emptyList(),
    onDeletePartial: (PartialFile) -> Unit = {},
    onCancel: (sessionId: String) -> Unit
) {
    val full = if (wide) Modifier.fillMaxSize().padding(horizontal = 32.dp).padding(bottom = 32.dp)
    else Modifier.fillMaxSize().padding(16.dp)
    val batch = state.fileCount > 1
    when {
        state.isReceiving -> ProgressPanel(
            title = if (batch) "${state.activeFileName} alınıyor" else "Dosya alınıyor",
            fileName = state.currentFile ?: state.activeFileName ?: "",
            progress = state.receiveProgress,
            detail = (if (batch && state.fileIndex > 0) "${state.fileIndex} / ${state.fileCount} dosya\n" else "") +
                (if (state.receiveSpeed > 0) formatSpeed(state.receiveSpeed) else "Bağlanıyor…") +
                if (state.direct) "\nHızlı doğrudan bağlantı açık. Bitince eski Wi-Fi'a dönülecek." else "",
            wide = wide, modifier = full,
            onCancel = state.activeSessionId?.let { id -> { onCancel(id) } }
        )
        state.receiveStatus.startsWith("✅") -> DonePanel(
            title = if (batch) "${state.fileIndex} dosya alındı" else "Dosya alındı",
            text = "${state.activeFileName ?: "Dosya"}\n" +
                (if (batch && state.fileIndex < state.fileCount) "Gönderici ${state.fileCount - state.fileIndex} dosyayı okuyamadı.\n" else "") +
                "Kaydedildiği klasör: $downloadDir",
            action = "Tamam", wide = wide, modifier = full
        ) {
            state.receiveStatus = ""
            state.receiveProgress = -1f
        }
        else -> Ready(state, self, downloadDir, wide, partials, onDeletePartial, full)
    }
}

@Composable
private fun Ready(
    state: ReceiveUiState, self: SelfInfo, downloadDir: String, wide: Boolean,
    partials: List<PartialFile>, onDelete: (PartialFile) -> Unit, modifier: Modifier
) {
    val notices: @Composable () -> Unit = {
        Title(if (self.error == null) "Almaya hazır" else "Dosya alınamıyor", Modifier.padding(start = 4.dp, top = 4.dp))
        if (self.error != null) Notice("Bağlantı açılamadı. P2PS başka bir pencerede açık olabilir.", self.error)
        if (state.receiveStatus.isNotBlank()) StatusNotice(state.receiveStatus, if (state.showErrorDetail) state.errorDetail else null)
    }
    val gap = Arrangement.spacedBy(16.dp)
    when {
        partials.isEmpty() -> Column(modifier, verticalArrangement = gap) {
            notices()
            SelfCard(self, 150, Modifier.weight(1f).verticalScroll(rememberScrollState()))
            FolderCard(downloadDir)
        }
        wide -> Row(modifier, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = gap) {
                notices()
                SelfCard(self, 150, Modifier.weight(1f).verticalScroll(rememberScrollState()))
                FolderCard(downloadDir)
            }
            Column(Modifier.width(400.dp).fillMaxHeight().verticalScroll(rememberScrollState())) { PartialList(partials, onDelete) }
        }
        else -> Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = gap) {
            notices()
            SelfCard(self, 88, Modifier)
            PartialList(partials, onDelete)
            FolderCard(downloadDir)
        }
    }
}

@Composable
private fun SelfCard(self: SelfInfo, iconSize: Int, scroll: Modifier) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(P2PColors.Green).then(scroll).padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterVertically)
    ) {
        Icon(P2PIcons.Inbox, null, tint = P2PColors.Lime, modifier = Modifier.size(iconSize.dp).align(Alignment.CenterHorizontally))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Body("Diğer cihazda şu adı seçin", color = Color.White)
            Title(self.name, size = 32.sp, color = Color.White)
            Body(self.ip, color = Color.White)
        }
    }
}

@Composable
private fun FolderCard(downloadDir: String) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(P2PColors.Card).padding(horizontal = 16.dp, vertical = 12.dp)) {
        Body("Dosyalar buraya kaydedilir", size = 13.sp)
        Strong(downloadDir)
    }
}

/** Yarım alınmış dosyalar. Devam etmek göndericinin elinde; burada yalnızca silinebilir. */
@Composable
private fun PartialList(partials: List<PartialFile>, onDelete: (PartialFile) -> Unit) {
    var asking by remember { mutableStateOf<PartialFile?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Title("Yarım kalanlar", Modifier.padding(start = 4.dp, top = 8.dp), size = 20.sp)
        Body("Gönderen cihaz yeniden gönderince kaldığı yerden devam eder.", Modifier.padding(start = 4.dp), size = 14.sp)
        partials.take(MAX_PARTIAL_ROWS).forEach { p ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(P2PColors.Card)
                    .padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Strong(p.name, maxLines = 2)
                    Body("%${percentOf(p.receivedBytes, p.totalSize)} alındı, diskte ${formatSize(p.diskBytes)}", size = 13.sp)
                }
                LinkButton("Sil", { asking = p }, color = P2PColors.ErrorInk)
            }
        }
        if (partials.size > MAX_PARTIAL_ROWS) Body("ve ${partials.size - MAX_PARTIAL_ROWS} dosya daha", Modifier.padding(start = 4.dp), size = 14.sp)
    }
    asking?.let { p ->
        AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text("Yarım dosya silinsin mi?") },
            text = { Text("${p.name} diskten kalıcı olarak silinir. Yeniden gönderilirse baştan başlar.") },
            confirmButton = { SmallButton("Sil", { onDelete(p); asking = null }) },
            dismissButton = { LinkButton("Vazgeç", { asking = null }) }
        )
    }
}

private const val MAX_PARTIAL_ROWS = 50

/** Gelen istek: bütün ekranı kaplar, dosya adları diske yazılacak gerçek adlardır ve hepsi listelenir. */
@Composable
internal fun IncomingRequestScreen(
    senderName: String?,
    request: IncomingRequest,
    downloadDir: String,
    onAnswer: (Boolean) -> Unit
) {
    // Ekran, kullanıcı başka bir yere dokunurken belirebilir; yanlışlıkla onayı önlemek için kısa bekleme.
    var armed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(700); armed = true }
    val files = request.files
    val many = files.size > 1
    val what = if (many) "${files.size} dosya" else "dosya"
    var allowDirect by remember { mutableStateOf(request.allowDirect) }
    val accept = {
        request.allowDirect = allowDirect
        onAnswer(true)
    }
    val acceptWithPermission = rememberDirectPermission(accept)

    Box(Modifier.fillMaxSize().background(P2PColors.Ground).safeDrawingPadding(), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            LazyColumn(Modifier.weight(1f)) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
                        Title("${senderName ?: "Tanınmayan bir cihaz"} size $what göndermek istiyor", size = 32.sp)
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(P2PColors.Lime).padding(24.dp),
                            verticalArrangement = Arrangement.spacedBy(28.dp)
                        ) {
                            IconTile(if (many) P2PIcons.Files else P2PIcons.File, 104.dp, 28.dp, 52.dp, container = P2PColors.OnLime, tint = P2PColors.Lime)
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Title(request.title, size = 24.sp, color = P2PColors.OnLime)   // kısaltılmaz: uzantı her zaman görünmeli
                                Body(formatSize(request.totalSize), color = P2PColors.OnLime, size = 16.sp)
                                Body("Kaydedileceği yer: $downloadDir", color = P2PColors.OnLime)
                            }
                        }
                        Body("Yalnızca tanıdığınız cihazlardan gelen dosyaları kabul edin.")
                        Body(
                            if (request.encrypted) "Şifreli gönderim: cihaz doğrulandı, ağdaki başkaları dosyayı göremez."
                            else "Şifresiz gönderim: dosya ağda açık gider, gönderenin adı da doğrulanmadı."
                        )
                        if (request.direct) SwitchRow(
                            "Hızlı doğrudan bağlantı",
                            if (allowDirect) "Gönderen, geçici ve hızlı bir Wi-Fi'a geçmek istiyor. Aktarım bitene kadar bu cihazın interneti kesilebilir, sonra eski ağa dönülür."
                            else "İzin verilmedi. Dosya mevcut ağdan gelir.",
                            checked = allowDirect
                        ) { allowDirect = it }
                        if (many) Title("Dosyalar", size = 20.sp)
                    }
                }
                if (many) items(files) { f ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), Arrangement.spacedBy(12.dp)) {
                        Text(f.path, Modifier.weight(1f), color = P2PColors.Ink, fontSize = 15.sp, lineHeight = 21.sp)
                        Body(formatSize(f.size), size = 14.sp)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BigButton("Reddet", { onAnswer(false) }, Modifier.weight(1f), container = P2PColors.Soft, content = P2PColors.Ink)
                BigButton("Kabul et", { if (allowDirect) acceptWithPermission() else accept() }, Modifier.weight(1f), enabled = armed)
            }
        }
    }
}
