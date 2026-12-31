package org.percin.p2ps

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.percin.p2ps.direct.DirectReceiver
import org.percin.p2ps.direct.HotspotStep
import org.percin.p2ps.direct.rememberDirectPermission
import org.percin.p2ps.discovery.CANCELLED_BY_USER
import org.percin.p2ps.discovery.DiscoveryViewModel
import org.percin.p2ps.discovery.ReceiveUiState
import org.percin.p2ps.discovery.SelfInfo
import org.percin.p2ps.platform.SystemBarsAppearance
import org.percin.p2ps.platform.installFirewallRules
import org.percin.p2ps.platform.isFirewallRuleInstalled
import org.percin.p2ps.settings.SettingsManager
import org.percin.p2ps.transfer.FileTransferEngine
import org.percin.p2ps.transfer.PartialFile
import org.percin.p2ps.ui.*

internal enum class Page(val label: String, val icon: ImageVector) {
    SEND("Gönder", P2PIcons.Send),
    RECEIVE("Al", P2PIcons.Receive),
    SETTINGS("Ayarlar", P2PIcons.Settings)
}

/** Bu genişlikten sonra iki sütunlu masaüstü düzeni kullanılır. */
private val WIDE_FROM = 840.dp

@Composable
fun App() {
    val dark = isDarkSelected()
    SystemBarsAppearance(dark)
    P2PSTheme(dark) {
        val vm: DiscoveryViewModel = viewModel { DiscoveryViewModel() }
        val selfInfo by vm.selfInfo.collectAsStateWithLifecycle()
        val engine by vm.engine.collectAsStateWithLifecycle()
        P2PScreen(vm, selfInfo, engine)
    }
}

@Composable
fun P2PScreen(vm: DiscoveryViewModel, selfInfo: SelfInfo, transferEngine: FileTransferEngine?) {
    val peers          by vm.peers.collectAsStateWithLifecycle()
    val isInitializing by vm.isInitializing.collectAsStateWithLifecycle()
    val pending        by vm.pendingTransfers.collectAsStateWithLifecycle()
    val manualAddError by vm.manualAddError.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableStateOf(Page.SEND) }

    val receiveState = vm.receiveUiState
    ReceiveEvents(transferEngine, receiveState, onRequest = { page = Page.RECEIVE })
    FirewallPrompt()

    val settings = remember { SettingsManager() }
    // Ayarlardan ya da izin ekranından dönünce değişmiş olabilir
    val downloadDir = remember(page, receiveState.pendingRequest) {
        settings.getDownloadDirectory()
    }
    val scope = rememberCoroutineScope()
    val noPartials = remember { MutableStateFlow(emptyList<PartialFile>()) }
    val partials by (transferEngine?.partialFiles ?: noPartials).collectAsStateWithLifecycle()
    LaunchedEffect(transferEngine, page, downloadDir, receiveState.isReceiving) {
        if (page == Page.RECEIVE) transferEngine?.refreshPartials(downloadDir)
    }
    val actions = remember(vm) {
        SendActions(
            selectFiles = vm::selectFiles, selectFolder = vm::selectFolder,
            send = vm::startSend, cancel = vm::cancelSend,
            resume = vm::resumePending, dismiss = vm::dismissPending,
            refresh = vm::refresh, addByIp = vm::addManualPeer, clearIpError = vm::clearManualAddError,
            setDirect = vm::setDirect
        )
    }

    // Uygulama arka plandayken izlenmez; o sırada gelen doğrulama isteği karşı tarafa açıklamayla reddedilir.
    val prompt = vm.pairingPrompts.current.collectAsStateWithLifecycle().value
    if (prompt != null) {
        key(prompt) { PairingScreen(prompt) { prompt.answer.complete(it) } }
        return
    }

    vm.hotspot?.let { hotspot ->
        when (val step = hotspot.step.collectAsStateWithLifecycle().value) {
            is HotspotStep.Enter -> { key(step) { HotspotEnterScreen(step, hotspot.guide) }; return }
            is HotspotStep.Open -> { HotspotOpenScreen(step, hotspot.guide); return }
            HotspotStep.Close -> HotspotCloseDialog(hotspot.guide, hotspot::dismissClose)
            null -> Unit
        }
    }

    vm.directReceiver.collectAsStateWithLifecycle().value?.let { DirectConsentPrompt(it, vm) }

    val request = receiveState.pendingRequest
    // İstek ekranı çerçevenin üstüne binmez, yerine geçer: alttaki düğmelere dokunulamaz.
    if (request == null) AppFrame(page, selfInfo, onPage = { page = it }) { wide ->
        when (page) {
            Page.SEND     -> SendPage(vm.sendUiState, peers, pending, isInitializing, manualAddError, wide, actions)
            Page.RECEIVE  -> ReceivePage(
                receiveState, selfInfo, downloadDir, wide, partials,
                onDeletePartial = { p -> scope.launch { transferEngine?.deletePartial(p) } }
            ) { sessionId ->
                transferEngine?.cancelTransfer(sessionId)
                receiveState.fail(CANCELLED_BY_USER)
            }
            Page.SETTINGS -> SettingsPage(
                settings, vm.trust, vm.sendUiState.alwaysEncrypt, vm::setAlwaysEncrypt,
                vm.sendUiState.direct, vm.sendUiState.directSupported, vm::setDirect
            )
        }
    }

    if (request != null) {
        key(request) {
            IncomingRequestScreen(
                senderName = (if (request.encrypted) vm.trust.find(request.requesterId)?.name else null)
                    ?: peers.firstOrNull { it.id == request.requesterId }?.name,
                request = request, downloadDir = downloadDir
            ) { accepted ->
                receiveState.pendingRequest = null
                if (accepted) {
                    receiveState.receiveStatus = "Alınıyor..."
                    BackgroundTransferSupport.onTransferStart(request.title)
                } else {
                    receiveState.reject()
                }
                request.answer.complete(accepted)
            }
        }
    }
}

/** Motorun alıcı olaylarını ekran durumuna aktarır. */
@Composable
private fun ReceiveEvents(transferEngine: FileTransferEngine?, receiveState: ReceiveUiState, onRequest: () -> Unit) {
    val currentOnRequest by rememberUpdatedState(onRequest)

    LaunchedEffect(transferEngine) {
        transferEngine?.incomingRequests?.collect { request ->
            receiveState.pendingRequest  = request
            receiveState.activeFileName  = request.title
            receiveState.currentFile     = null
            receiveState.fileIndex       = 0
            receiveState.fileCount       = request.files.size
            receiveState.activeSessionId = null   // gerçek oturum kimliği kabulden sonra motordan gelir
            receiveState.receiveProgress = 0f
            receiveState.isReceiving     = true
            receiveState.receiveSpeed    = 0L
            receiveState.receiveStatus   = "Onay bekleniyor..."
            receiveState.errorDetail     = null
            receiveState.showErrorDetail = false

            // Motor zaman aşımına uğratırsa (kullanıcı yanıt vermedi) istek ekranı açık kalmasın
            request.answer.invokeOnCompletion {
                if (receiveState.pendingRequest === request) {
                    receiveState.pendingRequest = null
                    if (receiveState.receiveStatus == "Onay bekleniyor...") receiveState.reject()
                }
            }
            currentOnRequest()
        }
    }

    // İptal edebilmek için motorun gerçek oturum kimliğini izle
    LaunchedEffect(transferEngine) {
        transferEngine?.activeReceiveSessionId?.collect { receiveState.activeSessionId = it }
    }

    LaunchedEffect(transferEngine) {
        transferEngine?.receiverProgressFlow?.collect { ts ->
            val wasReceiving = receiveState.isReceiving
            val name = receiveState.activeFileName ?: "Dosya"
            receiveState.receiveProgress = ts.progress
            receiveState.receiveSpeed    = ts.speedBytesPerSec
            if (ts.fileCount > 0) receiveState.fileIndex = ts.fileIndex
            receiveState.currentFile     = ts.fileName
            if (ts.errorMessage != null) {
                receiveState.fail(ts.errorMessage)
                if (wasReceiving) BackgroundTransferSupport.onTransferComplete(name, false)
            } else if (ts.progress >= 1f) {
                receiveState.receiveStatus = "✅ Tamamlandı"
                receiveState.isReceiving   = false
                if (wasReceiving) BackgroundTransferSupport.onTransferComplete(name, true)
            } else {
                receiveState.receiveStatus = "İndiriliyor..."
                BackgroundTransferSupport.onTransferProgress(name, (ts.progress * 100).toInt())
            }
        }
    }
}

/** Gönderen, aktarım sürerken hızlı bağlantıyı açtı. */
@Composable
private fun DirectConsentPrompt(receiver: DirectReceiver, vm: DiscoveryViewModel) {
    val consent = receiver.consent.collectAsStateWithLifecycle().value ?: return
    val allow = rememberDirectPermission { consent.answer.complete(true) }
    AlertDialog(
        onDismissRequest = { consent.answer.complete(false) },
        title = { Text("Hızlı bağlantıya geçilsin mi?") },
        text = {
            Text(
                "${vm.trust.find(consent.senderId)?.name ?: "Gönderen cihaz"} aktarımı hızlandırmak için geçici bir Wi-Fi kurmak istiyor. " +
                    "Aktarım bitene kadar bu cihazın interneti kesilebilir, sonra eski ağa dönülür."
            )
        },
        confirmButton = { SmallButton("İzin ver", { allow() }) },
        dismissButton = { LinkButton("Mevcut ağda kal", { consent.answer.complete(false) }) }
    )
}

@Composable
private fun FirewallPrompt() {
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (!isFirewallRuleInstalled()) show = true }
    if (!show) return
    AlertDialog(
        onDismissRequest = { show = false },
        title = { Text("Ağ erişimi gerekli") },
        text = { Text("Diğer cihazların bu bilgisayara ulaşabilmesi için Windows Güvenlik Duvarı'na bir defalık izin eklenmeli. İzin yalnızca aynı yerel ağdaki cihazlar için geçerli olur.") },
        confirmButton = { SmallButton("İzin ver (yönetici)", { installFirewallRules(); show = false }) },
        dismissButton = { LinkButton("Daha sonra", { show = false }) }
    )
}

/** Gezinme çerçevesi: dar ekranda alt çubuk, geniş ekranda üst çubuk. */
@Composable
internal fun AppFrame(page: Page, selfInfo: SelfInfo, onPage: (Page) -> Unit, content: @Composable (wide: Boolean) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= WIDE_FROM
        Scaffold(
            containerColor = P2PColors.Ground,
            contentColor = P2PColors.Ink,
            topBar = { if (wide) TopNav(page, selfInfo, onPage) },
            bottomBar = { if (!wide) BottomNav(page, onPage) }
        ) { padding -> Box(Modifier.fillMaxSize().padding(padding)) { content(wide) } }
    }
}

@Composable
private fun TopNav(page: Page, selfInfo: SelfInfo, onPage: (Page) -> Unit) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 32.dp, vertical = 20.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Title("P2PS", Modifier.weight(1f), size = 24.sp)
        Row(Modifier.clip(RoundedCornerShape(20.dp)).background(P2PColors.Card).padding(4.dp), Arrangement.spacedBy(4.dp)) {
            Page.entries.forEach { p ->
                Box(
                    Modifier.height(44.dp).clip(RoundedCornerShape(16.dp))
                        .background(if (p == page) P2PColors.Lime else P2PColors.Card)
                        .selectable(p == page, role = Role.Tab) { onPage(p) }.padding(horizontal = 20.dp),
                    contentAlignment = Alignment.Center
                ) { Text(p.label, color = if (p == page) P2PColors.OnLime else P2PColors.Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold) }
            }
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
            Text(selfInfo.name, color = P2PColors.Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Body(selfInfo.ip, size = 13.sp)
        }
    }
}

@Composable
private fun BottomNav(page: Page, onPage: (Page) -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(P2PColors.Card).navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
        Arrangement.spacedBy(8.dp)
    ) {
        Page.entries.forEach { p ->
            Column(
                Modifier.weight(1f).heightIn(min = 56.dp).clip(RoundedCornerShape(18.dp))
                    .background(if (p == page) P2PColors.Lime else P2PColors.Card)
                    .selectable(p == page, role = Role.Tab) { onPage(p) }.padding(vertical = 6.dp),
                Arrangement.spacedBy(3.dp, Alignment.CenterVertically), Alignment.CenterHorizontally
            ) {
                Icon(p.icon, null, tint = if (p == page) P2PColors.OnLime else P2PColors.Ink, modifier = Modifier.size(22.dp))
                Text(p.label, color = if (p == page) P2PColors.OnLime else P2PColors.Ink, fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
