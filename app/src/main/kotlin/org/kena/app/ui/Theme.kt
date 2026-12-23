package org.kena.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.kena.core.AttendanceStatus

/** A strong colour for text and filled buttons, and a pale one to put behind it. */
data class Tone(val strong: Color, val soft: Color, val onStrong: Color = Color.White)

/** Blue is for what can be pressed. The other colours only ever say how something stands. */
data class KenaColors(
    val header: Color,
    val headerSoft: Color,
    val good: Tone,
    val warning: Tone,
    val bad: Tone,
    val excused: Tone,
    val neutral: Tone,
)

private val lightTones = KenaColors(
    header = Color(0xFF174EA6),
    headerSoft = Color(0xFF2F66C0),
    good = Tone(Color(0xFF187445), Color(0xFFDDF3E6)),
    warning = Tone(Color(0xFF9A5200), Color(0xFFFDEBCF)),
    bad = Tone(Color(0xFFB92B35), Color(0xFFFBE0E1)),
    excused = Tone(Color(0xFF5A4FBF), Color(0xFFE8E5FB)),
    neutral = Tone(Color(0xFF56657F), Color(0xFFE9EEF6)),
)

private val darkTones = KenaColors(
    header = Color(0xFF12305F),
    headerSoft = Color(0xFF23467F),
    good = Tone(Color(0xFF7FD7A5), Color(0xFF123B27), Color(0xFF06210F)),
    warning = Tone(Color(0xFFF3BE73), Color(0xFF432B08), Color(0xFF2A1800)),
    bad = Tone(Color(0xFFFFA4A7), Color(0xFF4E1A1F), Color(0xFF3A0509)),
    excused = Tone(Color(0xFFC3BCFF), Color(0xFF302A62), Color(0xFF1A1446)),
    neutral = Tone(Color(0xFFA9B8D0), Color(0xFF243044), Color(0xFF101828)),
)

private val light = lightColorScheme(
    primary = Color(0xFF1D5FD1),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE1EBFC),
    onPrimaryContainer = Color(0xFF123E8A),
    secondary = Color(0xFF3D5F94),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE1EBFC),
    onSecondaryContainer = Color(0xFF123E8A),
    tertiary = Color(0xFF0B6E99),
    background = Color(0xFFF4F7FC),
    onBackground = Color(0xFF12203A),
    surface = Color.White,
    onSurface = Color(0xFF12203A),
    surfaceVariant = Color(0xFFE9EEF6),
    onSurfaceVariant = Color(0xFF56657F),
    surfaceTint = Color.White,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFF4F7FC),
    surfaceContainerHighest = Color(0xFFE9EEF6),
    outline = Color(0xFF7C8BA5),
    outlineVariant = Color(0xFFD8E1EF),
    error = Color(0xFFB92B35),
    errorContainer = Color(0xFFFBE0E1),
    onErrorContainer = Color(0xFF7C1820),
)

private val dark = darkColorScheme(
    primary = Color(0xFF8FB8FF),
    onPrimary = Color(0xFF06275C),
    primaryContainer = Color(0xFF1B3B70),
    onPrimaryContainer = Color(0xFFD6E4FF),
    secondary = Color(0xFFB0C6EC),
    secondaryContainer = Color(0xFF1B3B70),
    onSecondaryContainer = Color(0xFFD6E4FF),
    background = Color(0xFF0D1522),
    onBackground = Color(0xFFE6ECF7),
    surface = Color(0xFF162032),
    onSurface = Color(0xFFE6ECF7),
    surfaceVariant = Color(0xFF243044),
    onSurfaceVariant = Color(0xFFA9B8D0),
    surfaceTint = Color(0xFF162032),
    surfaceContainerLowest = Color(0xFF0D1522),
    surfaceContainerLow = Color(0xFF162032),
    surfaceContainer = Color(0xFF1B273B),
    surfaceContainerHigh = Color(0xFF1F2C42),
    surfaceContainerHighest = Color(0xFF243044),
    outline = Color(0xFF7588A6),
    outlineVariant = Color(0xFF2C3A52),
    error = Color(0xFFFFA4A7),
    errorContainer = Color(0xFF4E1A1F),
    onErrorContainer = Color(0xFFFFDAD9),
)

private fun type(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontSize = size.sp, lineHeight = line.sp, fontWeight = weight)

/** Nothing a teacher has to read is smaller than 12sp. */
private val typography = Typography(
    headlineMedium = type(26, 32, FontWeight.Bold),
    headlineSmall = type(22, 28, FontWeight.Bold),
    titleLarge = type(20, 26, FontWeight.Bold),
    titleMedium = type(17, 22, FontWeight.SemiBold),
    titleSmall = type(15, 20, FontWeight.SemiBold),
    bodyLarge = type(16, 22),
    bodyMedium = type(15, 20),
    bodySmall = type(13, 18),
    labelLarge = type(15, 20, FontWeight.SemiBold),
    labelMedium = type(13, 16, FontWeight.Medium),
    labelSmall = type(12, 16, FontWeight.Medium),
)

private val shapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

val LocalColors = staticCompositionLocalOf { lightTones }

@Composable
fun KenaTheme(content: @Composable () -> Unit) {
    val isDark = isSystemInDarkTheme()
    CompositionLocalProvider(LocalColors provides if (isDark) darkTones else lightTones) {
        MaterialTheme(if (isDark) dark else light, shapes, typography, content)
    }
}

@Composable
fun AttendanceStatus?.tone(): Tone = when (this) {
    AttendanceStatus.PRESENT -> LocalColors.current.good
    AttendanceStatus.LATE -> LocalColors.current.warning
    AttendanceStatus.ABSENT -> LocalColors.current.bad
    AttendanceStatus.EXCUSED -> LocalColors.current.excused
    null -> LocalColors.current.neutral
}
