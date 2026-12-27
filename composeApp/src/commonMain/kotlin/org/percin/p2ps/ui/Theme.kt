package org.percin.p2ps.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import org.percin.p2ps.settings.SettingsManager

internal class Palette(
    val ground: Color, val card: Color, val soft: Color, val line: Color,
    val ink: Color, val onInk: Color, val muted: Color,
    val green: Color, val accent: Color,
    val errorInk: Color, val errorSoft: Color
)

internal val LightPalette = Palette(
    ground = Color(0xFFF1F4F2), card = Color.White, soft = Color(0xFFDCE5E0), line = Color(0xFF8FA39A),
    ink = Color(0xFF10211C), onInk = Color.White, muted = Color(0xFF4D5F58),
    green = Color(0xFF0B6B4F), accent = Color(0xFF0B6B4F),
    errorInk = Color(0xFF8C1D18), errorSoft = Color(0xFFFBE3E0)
)

internal val DarkPalette = Palette(
    ground = Color(0xFF0E1613), card = Color(0xFF1C2823), soft = Color(0xFF2A3933), line = Color(0xFF6D8178),
    ink = Color(0xFFEAF2EE), onInk = Color(0xFF10211C), muted = Color(0xFFA9BAB2),
    green = Color(0xFF0F7A5B), accent = Color(0xFF8ADDB8),
    errorInk = Color(0xFFFFB4AB), errorSoft = Color(0xFF4A1B18)
)

private val LocalPalette = staticCompositionLocalOf { LightPalette }

/** Uygulamanın renkleri; ekranlar rengi doğrudan buradan alır. Etkin temaya göre değişir. */
internal object P2PColors {
    val Ground: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.ground
    val Card: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.card
    val Soft: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.soft
    val Line: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.line
    val Ink: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.ink
    /** [Ink] zemin üstündeki yazı. */
    val OnInk: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.onInk
    val Muted: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.muted
    /** Beyaz yazılı dolgu yeşili. Yeşil yazı ve çizgi için [Accent] kullanılır. */
    val Green: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.green
    val Accent: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.accent
    val ErrorInk: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.errorInk
    val ErrorSoft: Color @Composable @ReadOnlyComposable get() = LocalPalette.current.errorSoft

    // İki temada da aynı: açık renkli zeminler ve üstlerindeki koyu yazı
    val Lime = Color(0xFFC8F169)
    val OnLime = Color(0xFF10211C)
}

internal enum class ThemeMode(val label: String) { AUTO("Otomatik"), LIGHT("Açık"), DARK("Koyu") }

/** Kayıtlı görünüm seçimi; değişince bütün ekranlar hemen yenilenir. */
internal object ThemeSetting {
    private val settings = SettingsManager()

    var mode by mutableStateOf(
        ThemeMode.entries.firstOrNull { it.name == settings.getThemeMode() } ?: ThemeMode.AUTO
    )
        private set

    fun select(value: ThemeMode) {
        mode = value
        settings.setThemeMode(value.name)
    }
}

@Composable
internal fun isDarkSelected(): Boolean = when (ThemeSetting.mode) {
    ThemeMode.AUTO -> isSystemInDarkTheme()
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

@Composable
internal fun P2PSTheme(dark: Boolean = isDarkSelected(), content: @Composable () -> Unit) {
    val p = if (dark) DarkPalette else LightPalette
    val base = if (dark) darkColorScheme() else lightColorScheme()
    CompositionLocalProvider(LocalPalette provides p) {
        MaterialTheme(
            colorScheme = base.copy(
                primary = p.accent,
                onPrimary = p.onInk,
                primaryContainer = P2PColors.Lime,
                onPrimaryContainer = P2PColors.OnLime,
                secondaryContainer = P2PColors.Lime,
                onSecondaryContainer = P2PColors.OnLime,
                background = p.ground,
                onBackground = p.ink,
                surface = p.card,
                onSurface = p.ink,
                surfaceVariant = p.soft,
                onSurfaceVariant = p.muted,
                surfaceContainer = p.card,
                surfaceContainerHigh = p.card,
                outline = p.line,
                error = p.errorInk,
                errorContainer = p.errorSoft,
            ),
            content = content
        )
    }
}
