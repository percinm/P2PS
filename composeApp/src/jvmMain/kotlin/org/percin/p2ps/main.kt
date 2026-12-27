package org.percin.p2ps

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.compose.ui.unit.dp
import org.percin.p2ps.platform.isMac
import org.percin.p2ps.ui.P2PSTheme

fun main() {
    application {
        var showMacInfo by remember { mutableStateOf(isMac()) }

        val windowState = rememberWindowState(width = 1100.dp, height = 780.dp)
        val appIcon = remember { loadAppIcon() }

        Window(
            onCloseRequest = ::exitApplication,
            title = "P2PS",
            icon = appIcon,
            state = windowState,
        ) {
            P2PSTheme {
                Box(Modifier.fillMaxSize()) {
                    App()

                    if (showMacInfo) {
                        AlertDialog(
                            onDismissRequest = { showMacInfo = false },
                            title = { Text("Güvenlik Duvarı Ayarı") },
                            text = {
                                Text(
                                    "Diğer cihazların bu uygulamayı bulabilmesi için:\n\n" +
                                    "Sistem Ayarları → Ağ → Güvenlik Duvarı → Seçenekler\n" +
                                    "→ P2PS uygulamasını ekle → Gelen bağlantılara izin ver",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            },
                            confirmButton = {
                                TextButton(onClick = { showMacInfo = false }) {
                                    Text("Tamam")
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}
