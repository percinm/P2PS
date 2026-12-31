package org.percin.p2ps.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.percin.p2ps.discovery.SendUiState
import org.percin.p2ps.model.Peer
import org.percin.p2ps.picker.PickedFile
import org.percin.p2ps.picker.rememberFilePicker
import org.percin.p2ps.picker.rememberSendFolderPicker
import org.percin.p2ps.transfer.PendingTransfer
import org.percin.p2ps.transfer.Selection

internal class SendActions(
    val selectFiles: (List<PickedFile>) -> Unit = {},
    val selectFolder: (String) -> Unit = {},
    val send: () -> Unit = {},
    val cancel: () -> Unit = {},
    val resume: (PendingTransfer) -> Unit = {},
    val dismiss: (PendingTransfer) -> Unit = {},
    val refresh: () -> Unit = {},
    val addByIp: (String) -> Unit = {},
    val clearIpError: () -> Unit = {},
    val setDirect: (Boolean) -> Unit = {}
)

@Composable
internal fun SendPage(
    state: SendUiState,
    peers: List<Peer>,
    pending: List<PendingTransfer>,
    isSearching: Boolean,
    ipError: String?,
    wide: Boolean,
    actions: SendActions
) {
    val pickFiles = rememberFilePicker(actions.selectFiles)
    val pickFolder = rememberSendFolderPicker(actions.selectFolder)
    val isDone = !state.isTransferring && state.transferStatus.startsWith("✅")
    // Seçili olan yarım aktarım zaten üstteki kartta görünüyor
    val otherPending = pending.filter { state.selection?.matches(it) != true }

    if (wide) {
        Row(Modifier.fillMaxSize().padding(horizontal = 32.dp).padding(bottom = 32.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            val panel = Modifier.weight(1f).fillMaxHeight()
            when {
                state.isTransferring -> SendProgress(state, true, panel, actions)
                isDone -> SendDone(state, true, panel)
                else -> WideFilePanel(state, panel, pickFiles, pickFolder)
            }
            Column(Modifier.width(400.dp).fillMaxHeight()) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SendNotice(state)
                    PeerList(state, peers, isSearching, ipError, actions)
                    otherPending.forEach { PendingCard(it, !state.isTransferring, actions) }
                }
                if (!state.isTransferring && !isDone) SendButton(state, actions)
            }
        }
        return
    }

    val full = Modifier.fillMaxSize().padding(16.dp)
    when {
        state.isTransferring -> SendProgress(state, false, full, actions)
        isDone -> SendDone(state, false, full)
        else -> Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Title("Dosya gönder")
                SendNotice(state)
                FileCard(state, pickFiles, pickFolder)
                PeerList(state, peers, isSearching, ipError, actions)
                otherPending.forEach { PendingCard(it, true, actions) }
            }
            SendButton(state, actions)
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun SendButton(state: SendUiState, actions: SendActions) {
    val label = when {
        state.isScanning -> "Klasör okunuyor…"
        state.selection == null -> "Dosya seçin"
        state.selectedPeer == null -> "Cihaz seçin"
        else -> "Gönder"
    }
    val always = state.alwaysEncrypt
    Spacer(Modifier.height(12.dp))
    SwitchRow(
        "Şifreli gönder",
        when {
            always -> "Ayarlarda her zaman açık."
            state.encrypt -> "Ağdaki başkaları dosyayı göremez."
            else -> "Kapalı. Kafe, otel, okul gibi ortak ağlarda açın."
        },
        checked = always || state.encrypt, enabled = !always
    ) { state.encrypt = it }
    Spacer(Modifier.height(8.dp))
    DirectSwitch(state.direct, state.directSupported, onChange = actions.setDirect)
    BigButton(
        label, actions.send, Modifier.fillMaxWidth().padding(top = 12.dp),
        enabled = !state.isScanning && state.selection != null && state.selectedPeer != null
    )
}

/** Hata, iptal ya da "devam etmeye hazır" bilgisi. */
@Composable
private fun SendNotice(state: SendUiState) {
    val status = state.transferStatus
    if (state.isTransferring || status.isBlank() || status.startsWith("✅")) return
    StatusNotice(status, if (state.showErrorDetail) state.errorDetail else null)
}

@Composable
private fun SendProgress(state: SendUiState, wide: Boolean, modifier: Modifier, actions: SendActions) {
    val selection = state.selection
    val size = selection?.totalSize ?: 0L
    val count = if (selection != null && selection.single == null && state.fileIndex > 0) "${state.fileIndex} / ${selection.files.size} dosya\n" else ""
    val sending = state.transferStatus == "Gönderiliyor"
    val detail = when {
        !sending -> "${state.transferStatus} Karşı tarafın onayı bekleniyor olabilir."
        state.transferSpeed > 0 ->
            "$count${formatSize((size * state.transferProgress.coerceIn(0f, 1f)).toLong())} / ${formatSize(size)}, ${formatSpeed(state.transferSpeed)}"
        else -> count + formatSize(size)
    }
    Column(modifier, Arrangement.spacedBy(12.dp)) {
        ProgressPanel(
            title = "${state.selectedPeer?.name ?: "Cihaz"} cihazına gönderiliyor",
            fileName = state.currentFile ?: selection?.title ?: "",
            progress = state.transferProgress, detail = detail, wide = wide, modifier = Modifier.weight(1f).fillMaxWidth(), onCancel = actions.cancel
        )
        DirectSwitch(state.direct, state.directSupported, state.networkNotice, actions.setDirect)
    }
}

@Composable
private fun SendDone(state: SendUiState, wide: Boolean, modifier: Modifier) {
    val selection = state.selection
    val skipped = state.skippedFiles
    val what = when {
        selection == null -> "Dosya"
        selection.folder != null || skipped.isNotEmpty() -> "${selection.title}: ${selection.files.size - skipped.size} dosya"
        else -> selection.title
    }
    DonePanel(
        title = if (skipped.isEmpty() && state.unreadableFolders == 0) "Gönderildi" else "Bazı dosyalar atlandı",
        text = "$what artık ${state.selectedPeer?.name ?: "diğer"} cihazında." +
            (if (skipped.isEmpty()) "" else "\nOkunamadığı için gönderilmeyen ${skipped.size}: " + skipped.take(3).joinToString() + if (skipped.size > 3) "…" else "") +
            if (state.unreadableFolders > 0) "\nAçılamadığı için ${state.unreadableFolders} alt klasör gönderilmedi." else "",
        action = "Yeni dosya gönder", wide = wide, modifier = modifier
    ) {
        state.selection = null
        state.skippedFiles = emptyList()
        state.unreadableFolders = 0
        state.selectedPeer = null
        state.transferStatus = ""
        state.transferProgress = -1f
    }
}

private fun countAndSize(s: Selection): String =
    if (s.single != null) formatSize(s.totalSize) else "${s.files.size} dosya, ${formatSize(s.totalSize)}"

private fun iconFor(s: Selection?): ImageVector = when {
    s == null || s.single != null -> P2PIcons.File
    s.folder != null -> P2PIcons.Folder
    else -> P2PIcons.Files
}

@Composable
private fun FileCard(state: SendUiState, onFiles: () -> Unit, onFolder: (() -> Unit)?) {
    val selection = state.selection
    if (selection == null) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PickButton("Dosya seç", P2PIcons.Files, onFiles)
            if (onFolder != null) PickButton("Klasör seç", P2PIcons.Folder, onFolder)
        }
        return
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(P2PColors.Card).padding(16.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically
    ) {
        IconTile(iconFor(selection), 56.dp, 16.dp, 26.dp)
        Column(Modifier.weight(1f)) {
            Strong(selection.title, size = 16.sp, maxLines = 2)
            Body(if (selection.folder != null || selection.single != null) countAndSize(selection) else formatSize(selection.totalSize), size = 14.sp)
        }
        Box {
            var menu by remember { mutableStateOf(false) }
            LinkButton("Değiştir", { if (onFolder == null) onFiles() else menu = true })
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("Dosya seç") }, { menu = false; onFiles() })
                DropdownMenuItem({ Text("Klasör seç") }, { menu = false; onFolder?.invoke() })
            }
        }
    }
}

@Composable
private fun RowScope.PickButton(text: String, icon: ImageVector, onClick: () -> Unit) {
    Surface(
        onClick = onClick, modifier = Modifier.weight(1f).heightIn(min = 104.dp),
        shape = RoundedCornerShape(24.dp), color = Color.Transparent,
        border = BorderStroke(2.dp, P2PColors.Line)
    ) {
        Column(Modifier.padding(12.dp), Arrangement.spacedBy(8.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            Icon(icon, null, tint = P2PColors.Ink)
            Text(text, color = P2PColors.Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun WideFilePanel(state: SendUiState, modifier: Modifier, onFiles: () -> Unit, onFolder: (() -> Unit)?) {
    val selection = state.selection
    Column(
        modifier.clip(RoundedCornerShape(32.dp)).background(P2PColors.Green).padding(36.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        IconTile(iconFor(selection), 120.dp, 32.dp, 60.dp)
        Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    selection?.title ?: "Ne göndereceksiniz?", color = Color.White,
                    fontSize = 40.sp, lineHeight = 46.sp, fontWeight = FontWeight.ExtraBold,
                    maxLines = 3, overflow = TextOverflow.Ellipsis
                )
                if (selection != null) Body(countAndSize(selection), color = Color.White, size = 18.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BigButton("Dosya seç", onFiles, container = Color.White, content = P2PColors.OnLime)
                if (onFolder != null) BigButton("Klasör seç", onFolder, container = Color.White, content = P2PColors.OnLime)
            }
        }
    }
}

@Composable
private fun PeerList(state: SendUiState, peers: List<Peer>, isSearching: Boolean, ipError: String?, actions: SendActions) {
    var ipOpen by remember { mutableStateOf(false) }
    var ip by remember { mutableStateOf("") }
    // Eklenen cihaz listeye düşünce giriş alanını kapat
    LaunchedEffect(peers) {
        if (ipOpen && peers.any { it.host == ip.trim() && it.isOnline }) { ipOpen = false; ip = "" }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Title("Kime?", Modifier.weight(1f), size = 20.sp)
            if (isSearching) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            IconButton(onClick = actions.refresh) { Icon(P2PIcons.Refresh, "Cihazları yenile", tint = P2PColors.Ink, modifier = Modifier.size(20.dp)) }
        }
        if (peers.isEmpty()) {
            Body(
                if (isSearching) "Cihazlar aranıyor…"
                else "Ağda cihaz bulunamadı. Diğer cihazda da P2PS açık olmalı ve ikisi aynı ağda bulunmalı."
            )
        }
        peers.forEach { peer ->
            PeerRow(peer, selected = state.selectedPeer?.id == peer.id, enabled = peer.isOnline && !state.isTransferring) {
                state.selectedPeer = if (state.selectedPeer?.id == peer.id) null else peer
            }
        }
        if (!ipOpen) {
            LinkButton("Cihaz görünmüyor mu? IP ile ekle", { ipOpen = true }, Modifier.offset(x = (-8).dp))
        } else {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                OutlinedTextField(
                    value = ip, onValueChange = { ip = it; actions.clearIpError() },
                    label = { Text("IP adresi") }, placeholder = { Text("192.168.1.20") },
                    singleLine = true, isError = ipError != null, shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.weight(1f)
                )
                SmallButton("Ekle", { actions.addByIp(ip) })
            }
            if (ipError != null) Body(ipError, color = P2PColors.ErrorInk, size = 14.sp)
        }
    }
}

@Composable
private fun PeerRow(peer: Peer, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Surface(
        shape = shape, color = if (peer.isOnline) P2PColors.Card else P2PColors.Soft.copy(alpha = 0.35f),
        border = BorderStroke(2.dp, if (selected) P2PColors.Accent else Color.Transparent),
        modifier = Modifier.fillMaxWidth().clip(shape)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
    ) {
        Row(Modifier.heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
            Icon(if (isPhone(peer.platform)) P2PIcons.Phone else P2PIcons.Computer, null, tint = if (peer.isOnline) P2PColors.Ink else P2PColors.Muted)
            Column(Modifier.weight(1f)) {
                Strong(peer.name, size = 16.sp, color = if (peer.isOnline) P2PColors.Ink else P2PColors.Muted, maxLines = 1)
                Body(if (peer.isOnline) "${platformName(peer.platform)}, ${peer.host}" else "Çevrimdışı", size = 13.sp)
            }
            if (selected) CheckBadge(26, P2PColors.Green, Color.White)
        }
    }
}

@Composable
private fun PendingCard(item: PendingTransfer, enabled: Boolean, actions: SendActions) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(P2PColors.Soft)
            .padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Body("Yarım kaldı, ${item.peerName}", size = 13.sp)
            Strong(item.name, maxLines = 1)
            val left = (item.size - item.sentBytes).coerceAtLeast(0L)
            Body("%${percentOf(item.sentBytes, item.size)}, ${formatSize(left)} kaldı", size = 13.sp)
        }
        SmallButton("Devam et", { actions.resume(item) }, enabled = enabled)
        IconButton(onClick = { actions.dismiss(item) }) { Icon(P2PIcons.Close, "Listeden sil: ${item.name}", tint = P2PColors.Ink, modifier = Modifier.size(20.dp)) }
    }
}
