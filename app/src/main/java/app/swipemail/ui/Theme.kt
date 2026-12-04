package app.swipemail.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Notion-like neutrals. */
data class Neutrals(
    val text: Color,
    val secondary: Color,
    val tertiary: Color,
    val divider: Color,
    val hover: Color,
    val surface: Color,
)

private val LightNeutrals = Neutrals(
    text = Color(0xFF37352F),
    secondary = Color(0xFF787774),
    tertiary = Color(0xFFA5A29A),
    divider = Color(0xFFE9E9E7),
    hover = Color(0xFFF1F1EF),
    surface = Color(0xFFFFFFFF),
)

private val DarkNeutrals = Neutrals(
    text = Color(0xFFE6E6E5),
    secondary = Color(0xFF9B9B9B),
    tertiary = Color(0xFF6F6F6F),
    divider = Color(0xFF2F2F2F),
    hover = Color(0xFF252525),
    surface = Color(0xFF202020),
)

val LocalNeutrals = staticCompositionLocalOf { LightNeutrals }

val DangerRed = Color(0xFFE03E3E)
val SkipBlue = Color(0xFF2383E2)
val StarYellow = Color(0xFFE0A800)

@Composable
fun MailyTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val n = if (dark) DarkNeutrals else LightNeutrals
    val scheme = if (dark) {
        darkColorScheme(
            primary = Color(0xFFE6E6E5), onPrimary = Color(0xFF191919),
            background = Color(0xFF191919), onBackground = n.text,
            surface = Color(0xFF191919), onSurface = n.text,
            surfaceVariant = n.hover, onSurfaceVariant = n.secondary,
            surfaceContainer = n.surface, surfaceContainerHigh = n.surface,
            outline = n.divider, outlineVariant = n.divider,
            error = DangerRed,
        )
    } else {
        lightColorScheme(
            primary = Color(0xFF191919), onPrimary = Color.White,
            background = Color.White, onBackground = n.text,
            surface = Color.White, onSurface = n.text,
            surfaceVariant = n.hover, onSurfaceVariant = n.secondary,
            surfaceContainer = n.surface, surfaceContainerHigh = Color(0xFFFBFBFA),
            outline = n.divider, outlineVariant = n.divider,
            error = DangerRed,
        )
    }
    val base = Typography()
    val type = base.copy(
        headlineLarge = TextStyle(fontSize = 32.sp, fontWeight = FontWeight.Bold, lineHeight = 38.sp),
        titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, lineHeight = 26.sp),
        titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, lineHeight = 22.sp),
        bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
        bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
        labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, lineHeight = 16.sp),
    )
    androidx.compose.runtime.CompositionLocalProvider(LocalNeutrals provides n) {
        MaterialTheme(colorScheme = scheme, typography = type, content = content)
    }
}

fun accountColor(index: Int): Color =
    Color(app.swipemail.data.AccountColors[index.mod(app.swipemail.data.AccountColors.size)])
