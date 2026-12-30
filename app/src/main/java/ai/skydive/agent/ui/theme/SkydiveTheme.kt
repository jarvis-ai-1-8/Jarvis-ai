package ai.skydive.agent.ui.theme

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import ai.skydive.agent.R
import ai.skydive.agent.ui.WingedVisorPaletteSpec

// Legacy semantic tokens kept public for status badges & controls
val SoftGreen = Color(0xFF0F766E)
val WarmAmber = Color(0xFFD97706)
val SoftCoral = Color(0xFFDC2626)

data class SkydivePaletteSpec(
    val id: String,
    val label: String,
    val swatchHex: Long,
    val glassTopRgb: Triple<Int, Int, Int>,
    val glassMidRgb: Triple<Int, Int, Int>,
    val glassBotRgb: Triple<Int, Int, Int>,
    val glassRimAccentRgb: Triple<Int, Int, Int>,
    val light: ColorScheme,
    val dark: ColorScheme
)

data class SkydiveFontSpec(
    val id: String,
    val label: String,
    val displayFamily: FontFamily,
    val labelFamily: FontFamily,
    val bodyFamily: FontFamily
)

// Curated Unicode-safe fonts copied from the user's font library (zero legacy KrutiDev/Aakriti!)
val ManropeDisplayFamily = FontFamily(
    Font(R.font.manrope_semibold, FontWeight.SemiBold),
    Font(R.font.manrope_bold, FontWeight.Bold),
    Font(R.font.noto_sans_devanagari_bold, FontWeight.ExtraBold)
)

val ManropeLabelFamily = FontFamily(
    Font(R.font.manrope_semibold, FontWeight.Medium),
    Font(R.font.manrope_semibold, FontWeight.SemiBold),
    Font(R.font.manrope_bold, FontWeight.Bold)
)

val MontserratDisplayFamily = FontFamily(
    Font(R.font.montserrat_bold, FontWeight.SemiBold),
    Font(R.font.montserrat_bold, FontWeight.Bold)
)

val PlayfairDisplayFamily = FontFamily(
    Font(R.font.playfair_display_bold, FontWeight.SemiBold),
    Font(R.font.playfair_display_bold, FontWeight.Bold)
)

val NotoSerifBodyFamily = FontFamily(
    Font(R.font.noto_serif_regular, FontWeight.Normal),
    Font(R.font.noto_serif_regular, FontWeight.Medium),
    Font(R.font.playfair_display_bold, FontWeight.Bold)
)

val SpaceMonoLabelFamily = FontFamily(
    Font(R.font.space_mono_bold, FontWeight.Medium),
    Font(R.font.space_mono_bold, FontWeight.SemiBold),
    Font(R.font.space_mono_bold, FontWeight.Bold)
)

val CleanSansBodyFamily = FontFamily.SansSerif

val SkydiveFontPresets: List<SkydiveFontSpec> = listOf(
    SkydiveFontSpec(
        id = "modern",
        label = "Clean",
        displayFamily = ManropeDisplayFamily,
        labelFamily = ManropeLabelFamily,
        bodyFamily = CleanSansBodyFamily
    ),
    SkydiveFontSpec(
        id = "editorial",
        label = "Editorial",
        displayFamily = PlayfairDisplayFamily,
        labelFamily = ManropeLabelFamily,
        bodyFamily = NotoSerifBodyFamily
    ),
    SkydiveFontSpec(
        id = "studio",
        label = "Studio",
        displayFamily = MontserratDisplayFamily,
        labelFamily = ManropeLabelFamily,
        bodyFamily = CleanSansBodyFamily
    ),
    SkydiveFontSpec(
        id = "hud",
        label = "HUD",
        displayFamily = ManropeDisplayFamily,
        labelFamily = SpaceMonoLabelFamily,
        bodyFamily = CleanSansBodyFamily
    )
)

val SkydivePalettes: List<SkydivePaletteSpec> = listOf(
    WingedVisorPaletteSpec,
    SkydivePaletteSpec(
        id = "cobalt",
        label = "Cobalt",
        swatchHex = 0xFF0071E3,
        glassTopRgb = Triple(15, 23, 42),
        glassMidRgb = Triple(11, 18, 34),
        glassBotRgb = Triple(15, 23, 40),
        glassRimAccentRgb = Triple(147, 197, 253),
        light = lightColorScheme(
            primary = Color(0xFF0071E3),
            onPrimary = Color(0xFFFFFFFF),
            primaryContainer = Color(0xFFDBEAFE),
            onPrimaryContainer = Color(0xFF1E3A8A),
            secondary = Color(0xFF6E6E73),
            onSecondary = Color(0xFFFFFFFF),
            background = Color(0xFFF5F5F7),
            onBackground = Color(0xFF1D1D1F),
            surface = Color(0xFFFFFFFF),
            onSurface = Color(0xFF1D1D1F),
            surfaceVariant = Color(0xFFEBEBF0),
            onSurfaceVariant = Color(0xFF6E6E73),
            outline = Color(0xFFD2D2D7),
            error = Color(0xFFDC2626)
        ),
        dark = darkColorScheme(
            primary = Color(0xFF60A5FA),
            onPrimary = Color(0xFF0A1938),
            primaryContainer = Color(0xFF172554),
            onPrimaryContainer = Color(0xFFDBEAFE),
            secondary = Color(0xFF94A3B8),
            onSecondary = Color(0xFF0F172A),
            background = Color(0xFF090D16),
            onBackground = Color(0xFFF8FAFC),
            surface = Color(0xFF111827),
            onSurface = Color(0xFFF8FAFC),
            surfaceVariant = Color(0xFF1E293B),
            onSurfaceVariant = Color(0xFF94A3B8),
            outline = Color(0xFF334155),
            error = Color(0xFFF87171)
        )
    ),
    SkydivePaletteSpec(
        id = "jade",
        label = "Jade",
        swatchHex = 0xFF0F766E,
        glassTopRgb = Triple(14, 24, 30),
        glassMidRgb = Triple(10, 19, 24),
        glassBotRgb = Triple(14, 23, 29),
        glassRimAccentRgb = Triple(94, 234, 212),
        light = lightColorScheme(
            primary = Color(0xFF0F766E),
            onPrimary = Color(0xFFFFFFFF),
            primaryContainer = Color(0xFFCCFBF1),
            onPrimaryContainer = Color(0xFF115E59),
            secondary = Color(0xFF4B5563),
            onSecondary = Color(0xFFFFFFFF),
            background = Color(0xFFF5F8F7),
            onBackground = Color(0xFF111827),
            surface = Color(0xFFFFFFFF),
            onSurface = Color(0xFF111827),
            surfaceVariant = Color(0xFFE6EFEC),
            onSurfaceVariant = Color(0xFF4B5563),
            outline = Color(0xFFCBD7D3),
            error = Color(0xFFDC2626)
        ),
        dark = darkColorScheme(
            primary = Color(0xFF2DD4BF),
            onPrimary = Color(0xFF042F2E),
            primaryContainer = Color(0xFF113230),
            onPrimaryContainer = Color(0xFFCCFBF1),
            secondary = Color(0xFF9CA3AF),
            onSecondary = Color(0xFF111827),
            background = Color(0xFF0B0F14),
            onBackground = Color(0xFFF8FAFC),
            surface = Color(0xFF131922),
            onSurface = Color(0xFFF8FAFC),
            surfaceVariant = Color(0xFF1E2730),
            onSurfaceVariant = Color(0xFF9CA3AF),
            outline = Color(0xFF33404A),
            error = Color(0xFFF87171)
        )
    ),
    SkydivePaletteSpec(
        id = "paper",
        label = "Paper",
        swatchHex = 0xFFB45309,
        glassTopRgb = Triple(28, 24, 20),
        glassMidRgb = Triple(22, 18, 15),
        glassBotRgb = Triple(26, 22, 18),
        glassRimAccentRgb = Triple(252, 211, 77),
        light = lightColorScheme(
            primary = Color(0xFFB45309),
            onPrimary = Color(0xFFFFFFFF),
            primaryContainer = Color(0xFFFEF3C7),
            onPrimaryContainer = Color(0xFF78350F),
            secondary = Color(0xFF57534E),
            onSecondary = Color(0xFFFFFFFF),
            background = Color(0xFFFAF8F4),
            onBackground = Color(0xFF1C1917),
            surface = Color(0xFFFFFFFF),
            onSurface = Color(0xFF1C1917),
            surfaceVariant = Color(0xFFF0EBE3),
            onSurfaceVariant = Color(0xFF57534E),
            outline = Color(0xFFD6CFC4),
            error = Color(0xFFB91C1C)
        ),
        dark = darkColorScheme(
            primary = Color(0xFFF59E0B),
            onPrimary = Color(0xFF2D1602),
            primaryContainer = Color(0xFF3B2609),
            onPrimaryContainer = Color(0xFFFEF3C7),
            secondary = Color(0xFFA8A29E),
            onSecondary = Color(0xFF1C1917),
            background = Color(0xFF141210),
            onBackground = Color(0xFFFAFAF9),
            surface = Color(0xFF1F1B18),
            onSurface = Color(0xFFFAFAF9),
            surfaceVariant = Color(0xFF2B2521),
            onSurfaceVariant = Color(0xFFA8A29E),
            outline = Color(0xFF443C35),
            error = Color(0xFFF87171)
        )
    ),
    SkydivePaletteSpec(
        id = "slate",
        label = "Slate",
        swatchHex = 0xFF4F46E5,
        glassTopRgb = Triple(20, 20, 28),
        glassMidRgb = Triple(15, 15, 22),
        glassBotRgb = Triple(19, 19, 27),
        glassRimAccentRgb = Triple(199, 210, 254),
        light = lightColorScheme(
            primary = Color(0xFF4F46E5),
            onPrimary = Color(0xFFFFFFFF),
            primaryContainer = Color(0xFFE0E7FF),
            onPrimaryContainer = Color(0xFF312E81),
            secondary = Color(0xFF52525B),
            onSecondary = Color(0xFFFFFFFF),
            background = Color(0xFFF4F4F6),
            onBackground = Color(0xFF18181B),
            surface = Color(0xFFFFFFFF),
            onSurface = Color(0xFF18181B),
            surfaceVariant = Color(0xFFE8E8EE),
            onSurfaceVariant = Color(0xFF52525B),
            outline = Color(0xFFD4D4DC),
            error = Color(0xFFDC2626)
        ),
        dark = darkColorScheme(
            primary = Color(0xFF818CF8),
            onPrimary = Color(0xFF151238),
            primaryContainer = Color(0xFF1E1B4B),
            onPrimaryContainer = Color(0xFFE0E7FF),
            secondary = Color(0xFFA1A1AA),
            onSecondary = Color(0xFF18181B),
            background = Color(0xFF0A0A0E),
            onBackground = Color(0xFFF4F4F5),
            surface = Color(0xFF14141A),
            onSurface = Color(0xFFF4F4F5),
            surfaceVariant = Color(0xFF22222B),
            onSurfaceVariant = Color(0xFFA1A1AA),
            outline = Color(0xFF343442),
            error = Color(0xFFF87171)
        )
    )
)

fun resolveSkydivePalette(paletteId: String): SkydivePaletteSpec =
    SkydivePalettes.firstOrNull { it.id == paletteId.trim().lowercase() } ?: SkydivePalettes.first()

fun resolveSkydiveFontSpec(presetId: String): SkydiveFontSpec =
    SkydiveFontPresets.firstOrNull { it.id == presetId.trim().lowercase() } ?: SkydiveFontPresets.first()

private fun buildSkydiveTypography(spec: SkydiveFontSpec): Typography = Typography(
    headlineMedium = TextStyle(
        fontFamily = spec.displayFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 27.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.5).sp
    ),
    headlineSmall = TextStyle(
        fontFamily = spec.displayFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 23.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.35).sp
    ),
    titleLarge = TextStyle(
        fontFamily = spec.displayFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.2).sp
    ),
    titleMedium = TextStyle(
        fontFamily = spec.labelFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.5.sp,
        lineHeight = 22.sp,
        letterSpacing = if (spec.id == "hud") 0.1.sp else (-0.1).sp
    ),
    titleSmall = TextStyle(
        fontFamily = spec.labelFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 13.5.sp,
        lineHeight = 19.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = spec.bodyFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.5.sp
    ),
    bodySmall = TextStyle(
        fontFamily = spec.bodyFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 19.sp
    ),
    labelLarge = TextStyle(
        fontFamily = spec.labelFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.5.sp,
        lineHeight = 18.sp
    ),
    labelMedium = TextStyle(
        fontFamily = spec.labelFamily,
        fontWeight = FontWeight.Medium,
        fontSize = if (spec.id == "hud") 11.sp else 12.sp,
        lineHeight = 16.sp,
        letterSpacing = if (spec.id == "hud") 0.4.sp else 0.sp
    )
)

fun Modifier.pressBounce(
    enabled: Boolean = true,
    debounceMs: Long = 200L,
    onClick: () -> Unit
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val haptic = LocalHapticFeedback.current
    var lastTapMs by remember { mutableLongStateOf(0L) }

    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.96f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "press_scale"
    )

    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clickable(
            enabled = enabled,
            interactionSource = interactionSource,
            indication = null
        ) {
            val now = System.currentTimeMillis()
            if (now - lastTapMs >= debounceMs) {
                lastTapMs = now
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
        }
}

@Composable
fun SkydiveTheme(
    themePreference: String = "system",
    paletteId: String = "winged_visor",
    fontPresetId: String = "modern",
    darkTheme: Boolean = when (themePreference) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    },
    content: @Composable () -> Unit
) {
    val palette = remember(paletteId) { resolveSkydivePalette(paletteId) }
    val fontSpec = remember(fontPresetId) { resolveSkydiveFontSpec(fontPresetId) }
    val typography = remember(fontSpec) { buildSkydiveTypography(fontSpec) }

    MaterialTheme(
        colorScheme = if (darkTheme) palette.dark else palette.light,
        typography = typography,
        content = content
    )
}
