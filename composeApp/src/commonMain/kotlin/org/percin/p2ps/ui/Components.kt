package org.percin.p2ps.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import org.percin.p2ps.direct.rememberDirectPermission
import kotlin.math.roundToInt

@Composable
internal fun Title(text: String, modifier: Modifier = Modifier, size: TextUnit = 30.sp, color: Color = P2PColors.Ink) {
    Text(
        text, modifier.semantics { heading() },
        color = color, fontSize = size, lineHeight = size * 1.2f,
        fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.02).em
    )
}

@Composable
internal fun Body(text: String, modifier: Modifier = Modifier, color: Color = P2PColors.Muted, size: TextUnit = 15.sp) {
    Text(text, modifier, color = color, fontSize = size, lineHeight = size * 1.5f)
}

/** Dosya ve cihaz adları gibi öne çıkan satırlar. */
@Composable
internal fun Strong(
    text: String, modifier: Modifier = Modifier, size: TextUnit = 15.sp,
    color: Color = P2PColors.Ink, maxLines: Int = Int.MAX_VALUE
) {
    Text(
        text, modifier, color = color, fontSize = size, lineHeight = (size.value * 1.4f).roundToInt().sp,
        fontWeight = FontWeight.Bold, maxLines = maxLines, overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun buttonColors(container: Color, content: Color) = ButtonDefaults.buttonColors(
    containerColor = container, contentColor = content,
    disabledContainerColor = P2PColors.Soft, disabledContentColor = P2PColors.Muted
)

/** Ekranın ana eylemi. */
@Composable
internal fun BigButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    container: Color = P2PColors.Green,
    content: Color = Color.White
) {
    Button(
        onClick = onClick, enabled = enabled,
        modifier = modifier.heightIn(min = 60.dp),
        shape = RoundedCornerShape(20.dp),
        colors = buttonColors(container, content)
    ) { Text(text, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold) }
}

@Composable
internal fun SmallButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    container: Color = P2PColors.Ink,
    content: Color = P2PColors.OnInk
) {
    Button(
        onClick = onClick, enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(16.dp),
        contentPadding = PaddingValues(horizontal = 18.dp),
        colors = buttonColors(container, content)
    ) { Text(text, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1) }
}

@Composable
internal fun LinkButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = P2PColors.Accent) {
    TextButton(onClick = onClick, modifier = modifier.heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = 8.dp)) {
        Text(text, color = color, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}

/** Hata ya da bilgi kutusu. */
@Composable
internal fun Notice(title: String, detail: String? = null, isError: Boolean = true) {
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(if (isError) P2PColors.ErrorSoft else P2PColors.Soft)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        val color = if (isError) P2PColors.ErrorInk else P2PColors.Ink
        Strong(title, size = 16.sp, color = color)
        if (!detail.isNullOrBlank() && detail != title) {
            Text(detail, color = color, fontSize = 14.sp, lineHeight = 20.sp, maxLines = 5, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Aktarım durumunu gösterir: ❌ ile başlıyorsa hata, değilse bilgi. */
@Composable
internal fun StatusNotice(status: String, detail: String?) =
    Notice(plainStatus(status), detail, isError = status.startsWith("❌"))

/** Başlık, açıklama ve anahtar; satırın tamamına dokunulabilir. */
@Composable
internal fun SwitchRow(title: String, help: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(P2PColors.Card)
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Strong(title, size = 16.sp)
            Body(help, size = 13.sp)
        }
        Switch(
            checked, onCheckedChange = null, enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White, checkedTrackColor = P2PColors.Green,
                disabledCheckedThumbColor = Color.White, disabledCheckedTrackColor = P2PColors.Green,
                uncheckedThumbColor = P2PColors.Muted, uncheckedTrackColor = P2PColors.Soft, uncheckedBorderColor = P2PColors.Muted
            )
        )
    }
}

/** Hızlı doğrudan bağlantı anahtarı. [notice]: süren aktarımda ağın o anki durumu, açıklamanın yerine geçer. */
@Composable
internal fun DirectSwitch(on: Boolean, supported: Boolean = true, notice: String? = null, onChange: (Boolean) -> Unit) {
    val askPermission = rememberDirectPermission { onChange(true) }
    SwitchRow(
        "Hızlı doğrudan bağlantı",
        notice ?: when {
            !on -> "Kapalı. Büyük dosyalarda modemi atlayıp 5 ya da 6 GHz Wi-Fi kurar."
            !supported -> "Bu cihazda 5 ya da 6 GHz Wi-Fi bulunamadı. Aktarım mevcut ağdan gider."
            else -> "100 MB ve üstünde geçici bir Wi-Fi kurulur. Bitene kadar internetiniz kesilebilir, sonra eski ağa dönülür."
        },
        checked = on
    ) { if (it) askPermission() else onChange(false) }
}

/** Yuvarlak köşeli zemin üstünde büyük simge. */
@Composable
internal fun IconTile(icon: ImageVector, size: Dp, corner: Dp, iconSize: Dp, container: Color = P2PColors.Lime, tint: Color = P2PColors.OnLime) {
    Box(Modifier.size(size).background(container, RoundedCornerShape(corner)), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(iconSize))
    }
}

@Composable
internal fun CheckBadge(size: Int, container: Color, tint: Color) {
    Box(Modifier.size(size.dp).background(container, CircleShape), contentAlignment = Alignment.Center) {
        Icon(P2PIcons.Check, contentDescription = null, tint = tint, modifier = Modifier.size((size * 0.62f).dp))
    }
}

@Composable
private fun Panel(color: Color, wide: Boolean, modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(if (wide) 32.dp else 28.dp)).background(color).padding(if (wide) 36.dp else 24.dp),
        verticalArrangement = Arrangement.SpaceBetween, content = content
    )
}

/** Büyük yüzdeli aktarım paneli (gönderme ve alma ekranları ortak kullanır). */
@Composable
internal fun ProgressPanel(
    title: String,
    fileName: String,
    progress: Float,
    detail: String,
    wide: Boolean,
    modifier: Modifier = Modifier,
    onCancel: (() -> Unit)?
) {
    val p = progress.coerceIn(0f, 1f)
    Panel(P2PColors.Green, wide, modifier) {
        Title(title, size = if (wide) 26.sp else 22.sp, color = Color.White)
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            val size = if (wide) 160.sp else 104.sp
            Text(
                "%${(p * 100).toInt()}", color = Color.White, fontSize = size, lineHeight = size,
                fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.05).em, maxLines = 1, softWrap = false
            )
            LinearProgressIndicator(
                progress = { p },
                modifier = Modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(7.dp)),
                color = P2PColors.Lime,
                trackColor = Color.White.copy(alpha = 0.25f),
                gapSize = 0.dp,
                drawStopIndicator = {}
            )
            Strong(fileName, size = 17.sp, color = Color.White, maxLines = 2)
            Text(detail, color = Color.White, fontSize = 15.sp, lineHeight = 22.sp)
        }
        if (onCancel != null) {
            BigButton("İptal et", onCancel, Modifier.fillMaxWidth(), container = Color.White, content = P2PColors.OnLime)
        } else {
            Spacer(Modifier.height(1.dp))
        }
    }
}

/** Aktarım bitti paneli. */
@Composable
internal fun DonePanel(
    title: String,
    text: String,
    action: String,
    wide: Boolean,
    modifier: Modifier = Modifier,
    onAction: () -> Unit
) {
    Panel(P2PColors.Lime, wide, modifier) {
        CheckBadge(88, P2PColors.OnLime, P2PColors.Lime)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Title(title, size = if (wide) 48.sp else 40.sp, color = P2PColors.OnLime)
            Text(text, color = P2PColors.OnLime, fontSize = 17.sp, lineHeight = 25.sp, maxLines = 5, overflow = TextOverflow.Ellipsis)
        }
        BigButton(action, onAction, Modifier.fillMaxWidth(), container = P2PColors.OnLime)
    }
}
