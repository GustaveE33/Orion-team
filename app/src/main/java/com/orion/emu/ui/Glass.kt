package com.orion.emu.ui

import android.content.Context
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.WindowInsets
import android.content.res.Configuration
import android.os.Build
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.unit.Constraints
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import android.content.res.AssetManager
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import com.orion.emu.i18n.Text
import com.orion.emu.i18n.Tr
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.preference.PreferenceManager
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeChild
import com.orion.emu.widget.GlassPainter

/** Orion uses true black; Expressive uses a dark canvas tinted by the selected accent. */
val Night: Color get() = if (isM3Expressive) ExpressiveCanvas else Color(0xFF000000)
const val ORION_ACCENT_PREFERENCE = "orion_accent_color"
const val ORION_LOOK_PREFERENCE = "orion_look"
const val ORION_AMOLED_PREFERENCE = "orion_amoled"
const val ORION_FOLLOW_SYSTEM_PREFERENCE = "orion_follow_system"
const val ORION_FONT_SCALE_PREFERENCE = "orion_font_scale"
const val ORION_UI_SCALE_PREFERENCE = "orion_ui_scale"
const val FONT_SCALE_MIN = 0.8f
const val FONT_SCALE_MAX = 1.4f
const val UI_SCALE_MIN = 0.8f
const val UI_SCALE_MAX = 1.25f

enum class OrionAccent(
    val key: String,
    val title: String,
    val description: String,
    val primary: Color,
    val light: Color,
    val deep: Color,
    val onAccent: Color,
) {
    ORANGE("orange", "Orange", "Orion's original accent", Color(0xFFFFAD66), Color(0xFFFFD093), Color(0xFFFF9747), Color(0xFF241204)),
    CYAN("cyan", "Cyan", "A cool cyan accent", Color(0xFF67E8F9), Color(0xFFA5F3FC), Color(0xFF22D3EE), Color(0xFF083344)),
    GREEN("green", "Green", "A deep green accent", Color(0xFF39702F), Color(0xFF4B833F), Color(0xFF285623), Color(0xFFF5FFF2)),
    PINK("pink", "Pink", "A soft pink accent", Color(0xFFE085AF), Color(0xFFF2B3CE), Color(0xFFC65D8B), Color(0xFF250D1B)),
    YELLOW("yellow", "Yellow", "A bright yellow accent", Color(0xFFFDE047), Color(0xFFFEF08A), Color(0xFFEAB308), Color(0xFF332900)),
    PURPLE("purple", "Purple", "A vivid purple accent", Color(0xFFBF21EB), Color(0xFFB02AD0), Color(0xFF8F17AD), Color.White),
    DARK_BLUE("dark_blue", "Dark Blue", "A deep blue accent", Color(0xFF4F6BCE), Color(0xFF8298EA), Color(0xFF3A51AE), Color.White);

    companion object {
        fun fromKey(key: String?): OrionAccent = entries.firstOrNull { it.key == key } ?: ORANGE
    }
}

enum class OrionLook(val key: String, val title: String, val description: String) {
    ORION("orion", "Orion", "Orion's original look"),
    M3_EXPRESSIVE("m3_expressive", "Minimal", "A clean, solid look matched to your selected color");

    companion object {
        fun fromKey(key: String?): OrionLook = entries.firstOrNull { it.key == key } ?: ORION
    }
}

private val activeAccent = mutableStateOf(OrionAccent.ORANGE)
private val activeLook = mutableStateOf(OrionLook.ORION)
private val activeAmoled = mutableStateOf(false)
private val activeFollowSystem = mutableStateOf(false)
private val activeFontScale = mutableStateOf(1f)
private val activeUiScale = mutableStateOf(1f)
private val activeDynamicPalette = mutableStateOf<DynamicPalette?>(null)

/** The Android 12+ Material You palette, read from the framework's dynamic color resources. */
private data class DynamicPalette(
    val primary: Color,
    val light: Color,
    val deep: Color,
    val onAccent: Color,
    val surfaceBase: Color,
    val surfaceLowBase: Color,
    val surfaceHighBase: Color,
)

private val isM3Expressive get() = activeLook.value == OrionLook.M3_EXPRESSIVE
private val isAmoled get() = activeAmoled.value
private val dynamicPalette get() = if (activeFollowSystem.value) activeDynamicPalette.value else null
private val DefaultSurfaceBase = Color(0xFF101116)
private val DefaultSurfaceLowBase = Color(0xFF191A20)
private val DefaultSurfaceHighBase = Color(0xFF25262D)
private val AmoledSurfaceBase = Color(0xFF08080A)
private val AmoledSurfaceRaised = Color(0xFF121214)
private val SurfaceBase get() = dynamicPalette?.surfaceBase ?: DefaultSurfaceBase
private val SurfaceLowBase get() = dynamicPalette?.surfaceLowBase ?: DefaultSurfaceLowBase
private val SurfaceHighBase get() = dynamicPalette?.surfaceHighBase ?: DefaultSurfaceHighBase

private fun tonalSurface(base: Color, source: Color, amount: Float) = Color(
    red = base.red * (1f - amount) + source.red * amount,
    green = base.green * (1f - amount) + source.green * amount,
    blue = base.blue * (1f - amount) + source.blue * amount,
    alpha = 1f,
)

private val ExpressiveCanvas get() = if (isAmoled) Color(0xFF000000) else tonalSurface(SurfaceBase, Amber, 0.07f)
private val ExpressiveSurface get() = if (isAmoled) tonalSurface(AmoledSurfaceBase, Amber, 0.06f) else tonalSurface(SurfaceLowBase, Amber, 0.12f)
private val ExpressiveSurfaceRaised get() = if (isAmoled) tonalSurface(AmoledSurfaceRaised, AmberLight, 0.08f) else tonalSurface(SurfaceHighBase, AmberLight, 0.16f)

val Amber get() = dynamicPalette?.primary ?: activeAccent.value.primary
val AmberLight get() = dynamicPalette?.light ?: activeAccent.value.light
val AmberDeep get() = dynamicPalette?.deep ?: activeAccent.value.deep
val OnAmber get() = dynamicPalette?.onAccent ?: activeAccent.value.onAccent
private val ExpressiveSecondary get() = AmberLight
private val ExpressiveTertiary get() = AmberDeep

fun savedAccent(context: Context): OrionAccent = OrionAccent.fromKey(
    PreferenceManager.getDefaultSharedPreferences(context).getString(ORION_ACCENT_PREFERENCE, null),
)

fun savedLook(context: Context): OrionLook = OrionLook.fromKey(
    PreferenceManager.getDefaultSharedPreferences(context).getString(ORION_LOOK_PREFERENCE, null),
)

fun savedAmoled(context: Context): Boolean =
    PreferenceManager.getDefaultSharedPreferences(context).getBoolean(ORION_AMOLED_PREFERENCE, false)

fun savedFollowSystem(context: Context): Boolean =
    PreferenceManager.getDefaultSharedPreferences(context).getBoolean(ORION_FOLLOW_SYSTEM_PREFERENCE, false)

fun savedFontScale(context: Context): Float =
    runCatching { PreferenceManager.getDefaultSharedPreferences(context).getFloat(ORION_FONT_SCALE_PREFERENCE, 1f) }
        .getOrDefault(1f).coerceIn(FONT_SCALE_MIN, FONT_SCALE_MAX)

fun savedUiScale(context: Context): Float =
    runCatching { PreferenceManager.getDefaultSharedPreferences(context).getFloat(ORION_UI_SCALE_PREFERENCE, 1f) }
        .getOrDefault(1f).coerceIn(UI_SCALE_MIN, UI_SCALE_MAX)

/** The Android 12+ dynamic palette, resolved once and kept until the wallpaper or night mode changes. */
private fun resolveDynamicPalette(context: Context): DynamicPalette? {
    if (Build.VERSION.SDK_INT < 31) return null
    val app = context.applicationContext
    fun color(id: Int): Color? = runCatching { Color(app.getColor(id)) }.getOrNull()
    val primary = color(android.R.color.system_accent1_200) ?: return null
    val light = color(android.R.color.system_accent1_100) ?: primary
    val deep = color(android.R.color.system_accent1_600)
        ?: color(android.R.color.system_accent1_700) ?: primary
    val onAccent = color(android.R.color.system_accent1_800) ?: Color(0xFF241204)
    val base = color(android.R.color.system_neutral1_900) ?: DefaultSurfaceBase
    val low = color(android.R.color.system_neutral1_800) ?: DefaultSurfaceLowBase
    val high = color(android.R.color.system_neutral1_700) ?: DefaultSurfaceHighBase
    return DynamicPalette(primary, light, deep, onAccent, base, low, high)
}

fun initializeAccent(context: Context) {
    activeAccent.value = savedAccent(context)
    syncCustomControlTheme()
}

fun initializeLook(context: Context) {
    activeLook.value = savedLook(context)
    syncCustomControlTheme()
}

/** Called once at startup before the first screen, and by [reloadAppearance]. */
fun initializeAppearance(context: Context) {
    activeAmoled.value = savedAmoled(context)
    activeFollowSystem.value = savedFollowSystem(context)
    activeFontScale.value = savedFontScale(context)
    activeUiScale.value = savedUiScale(context)
    refreshDynamicPalette(context)
}

/**
 * Re-reads every appearance setting from storage. Safe to call on the UI thread between frames (the game HUD uses it
 * when a preference changes); not during composition.
 */
fun reloadAppearance(context: Context) {
    activeAccent.value = savedAccent(context)
    activeLook.value = savedLook(context)
    activeAmoled.value = savedAmoled(context)
    activeFollowSystem.value = savedFollowSystem(context)
    activeFontScale.value = savedFontScale(context)
    activeUiScale.value = savedUiScale(context)
    refreshDynamicPalette(context)
}

/**
 * Re-resolves the Android 12+ palette (wallpaper change, activity resume, configuration change) and pushes the accent
 * to the native glass painter. No-op before Android 12 or while follow system is off.
 */
fun refreshDynamicPalette(context: Context) {
    val palette = if (activeFollowSystem.value) resolveDynamicPalette(context) else null
    if (activeDynamicPalette.value != palette) activeDynamicPalette.value = palette
    syncCustomControlTheme()
}

fun chooseAccent(context: Context, accent: OrionAccent) {
    activeAccent.value = accent
    syncCustomControlTheme()
    PreferenceManager.getDefaultSharedPreferences(context).edit()
        .putString(ORION_ACCENT_PREFERENCE, accent.key)
        .apply()
}

fun chooseLook(context: Context, look: OrionLook) {
    activeLook.value = look
    syncCustomControlTheme()
    PreferenceManager.getDefaultSharedPreferences(context).edit()
        .putString(ORION_LOOK_PREFERENCE, look.key)
        .apply()
}

fun chooseAmoled(context: Context, on: Boolean) {
    activeAmoled.value = on
    syncCustomControlTheme()
    PreferenceManager.getDefaultSharedPreferences(context).edit()
        .putBoolean(ORION_AMOLED_PREFERENCE, on)
        .apply()
}

fun chooseFollowSystem(context: Context, on: Boolean) {
    activeFollowSystem.value = on
    refreshDynamicPalette(context)
    PreferenceManager.getDefaultSharedPreferences(context).edit()
        .putBoolean(ORION_FOLLOW_SYSTEM_PREFERENCE, on)
        .apply()
}

/** A live preview while the finger is still on the slider; [keepFontScale] writes the final value. */
fun previewFontScale(scale: Float) {
    activeFontScale.value = clampFontScale(scale)
}

fun keepFontScale(context: Context, scale: Float) {
    val clamped = clampFontScale(scale)
    activeFontScale.value = clamped
    PreferenceManager.getDefaultSharedPreferences(context).edit()
        .putFloat(ORION_FONT_SCALE_PREFERENCE, clamped)
        .apply()
}

/** A live preview while the finger is still on the slider; [keepUiScale] writes the final value. */
fun previewUiScale(scale: Float) {
    activeUiScale.value = clampUiScale(scale)
}

fun keepUiScale(context: Context, scale: Float) {
    val clamped = clampUiScale(scale)
    activeUiScale.value = clamped
    PreferenceManager.getDefaultSharedPreferences(context).edit()
        .putFloat(ORION_UI_SCALE_PREFERENCE, clamped)
        .apply()
}

/** Keeps a text scale within the range Orion draws with. */
fun clampFontScale(scale: Float): Float = scale.coerceIn(FONT_SCALE_MIN, FONT_SCALE_MAX)

/** Keeps an interface scale within the range Orion draws with. */
fun clampUiScale(scale: Float): Float = scale.coerceIn(UI_SCALE_MIN, UI_SCALE_MAX)

private fun syncCustomControlTheme() {
    GlassPainter.setExpressiveTheme(
        isM3Expressive,
        Amber.toArgb(),
        AmberLight.toArgb(),
        ExpressiveSurface.toArgb(),
    )
}

val Ink: Color get() = if (isM3Expressive) Color(0xFFF1EFF7) else Color(0xFFF5F5F7)
val InkSoft: Color get() = if (isM3Expressive) Color(0xFFC9C5D0) else Color(0xADEBEBF0)
val InkFaint: Color get() = if (isM3Expressive) Color(0xFFA5A1AD) else Color(0x75EBEBF0)
val Danger = Color(0xFFFF7B72)

val AccentBrush get() = if (isM3Expressive) SolidColor(Amber) else Brush.verticalGradient(listOf(AmberLight, AmberDeep))
/** Solid sheets: dialogs, the add panel, messages. */
val SheetFill: Color get() = if (isM3Expressive) ExpressiveCanvas else Color(0xFF121214)
/** The in-game menu's glass: 62 % of its dark backing. */
private val ThinFill = Color(0x9E101218)
private val GlassFill = Brush.verticalGradient(listOf(Color(0x1AFFFFFF), Color(0x0CFFFFFF)))
private val GlassEdge = Brush.verticalGradient(listOf(Color(0x38FFFFFF), Color(0x0DFFFFFF), Color(0x17FFFFFF)))

/** The Material text styles in Inter, the face of the on-screen controls. */
@OptIn(ExperimentalTextApi::class)
private fun inter(assets: AssetManager): Typography {
    val family = FontFamily(
        listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).map {
            Font("fonts/Inter.ttf", assets, it, variationSettings = FontVariation.Settings(FontVariation.weight(it.weight)))
        },
    )
    fun TextStyle.set() = copy(fontFamily = family)
    return Typography().run {
        Typography(
            displayLarge.set(), displayMedium.set(), displaySmall.set(), headlineLarge.set(), headlineMedium.set(), headlineSmall.set(),
            titleLarge.set(), titleMedium.set(), titleSmall.set(), bodyLarge.set(), bodyMedium.set(), bodySmall.set(),
            labelLarge.set(), labelMedium.set(), labelSmall.set(),
        )
    }
}

@Composable
fun OrionTheme(content: @Composable () -> Unit) {
    val assets = LocalContext.current.assets
    val base = remember { inter(assets) }
    val expressive = isM3Expressive
    val colors = if (expressive) {
        darkColorScheme(
            primary = Amber, onPrimary = OnAmber,
            primaryContainer = tonalSurface(SurfaceHighBase, Amber, 0.36f), onPrimaryContainer = Ink,
            secondary = ExpressiveSecondary, onSecondary = OnAmber,
            secondaryContainer = tonalSurface(SurfaceHighBase, ExpressiveSecondary, 0.24f), onSecondaryContainer = Ink,
            tertiary = ExpressiveTertiary, onTertiary = OnAmber,
            tertiaryContainer = tonalSurface(SurfaceHighBase, ExpressiveTertiary, 0.20f), onTertiaryContainer = Ink,
            background = ExpressiveCanvas, onBackground = Ink, surface = ExpressiveCanvas, onSurface = Ink,
            surfaceVariant = ExpressiveSurfaceRaised, onSurfaceVariant = InkSoft,
            outline = tonalSurface(SurfaceHighBase, AmberLight, 0.6f),
            outlineVariant = tonalSurface(SurfaceHighBase, AmberLight, 0.23f),
        )
    } else {
        darkColorScheme(
            primary = Amber, onPrimary = OnAmber, primaryContainer = AmberDeep, onPrimaryContainer = OnAmber,
            secondary = AmberLight, onSecondary = OnAmber, secondaryContainer = AmberDeep, onSecondaryContainer = OnAmber,
            tertiary = AmberDeep, onTertiary = OnAmber, tertiaryContainer = Amber, onTertiaryContainer = OnAmber,
            background = Night, onBackground = Ink, surface = Night, onSurface = Ink,
        )
    }
    val standardTypography = base.copy(
        displaySmall = base.displaySmall.copy(fontWeight = FontWeight.Bold, letterSpacing = if (Tr.current.rtl) 0.sp else (-0.7).sp, fontSize = 28.sp, lineHeight = 34.sp),
        headlineSmall = base.headlineSmall.copy(fontSize = 21.sp, lineHeight = 27.sp),
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = if (Tr.current.rtl) 0.sp else (-0.3).sp, fontSize = 18.sp, lineHeight = 24.sp),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 21.sp, letterSpacing = 0.sp),
        bodyLarge = base.bodyLarge.copy(fontSize = 14.5.sp, lineHeight = 20.sp, letterSpacing = 0.sp),
        bodyMedium = base.bodyMedium.copy(fontSize = 13.sp, lineHeight = 18.sp, letterSpacing = 0.sp),
        bodySmall = base.bodySmall.copy(fontSize = 11.5.sp, lineHeight = 15.sp, letterSpacing = 0.1.sp),
        labelLarge = base.labelLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 13.sp, lineHeight = 18.sp),
        labelMedium = base.labelMedium.copy(fontSize = 11.sp),
        labelSmall = base.labelSmall.copy(fontSize = 10.5.sp),
    )
    val expressiveTypography = standardTypography.copy(
        displaySmall = standardTypography.displaySmall.copy(fontSize = 36.sp, lineHeight = 44.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.sp),
        headlineSmall = standardTypography.headlineSmall.copy(fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.Medium),
        titleLarge = standardTypography.titleLarge.copy(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.sp),
        titleMedium = standardTypography.titleMedium.copy(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.15.sp),
        titleSmall = standardTypography.titleSmall.copy(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.1.sp),
        bodyLarge = standardTypography.bodyLarge.copy(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.15.sp),
        bodyMedium = standardTypography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.25.sp),
        bodySmall = standardTypography.bodySmall.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.4.sp),
        labelLarge = standardTypography.labelLarge.copy(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.1.sp),
        labelMedium = standardTypography.labelMedium.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp),
        labelSmall = standardTypography.labelSmall.copy(fontSize = 11.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp),
    )
    // the language decides which way the screen reads, so Arabic and Persian mirror; the card backing is told its
    // live color, and the font/interface sizes are applied through the density so that sp and dp grow together
    val systemDensity = LocalDensity.current
    val uiScale = activeUiScale.value
    val fontScale = activeFontScale.value
    val scaledDensity = remember(systemDensity, uiScale, fontScale) {
        Density(systemDensity.density * uiScale, systemDensity.fontScale * fontScale)
    }
    CompositionLocalProvider(
        LocalLayoutDirection provides Tr.direction,
        LocalDensity provides scaledDensity,
        LocalCard provides CardBase,
    ) {
    MaterialTheme(
        colorScheme = colors,
        typography = if (expressive) expressiveTypography else standardTypography,
        content = content,
    )
    }
}

/** What a pane is made of: solid enough that no star of the sky shows through behind its words. */
private val CardBase: Color get() = if (isM3Expressive) ExpressiveSurface else Color(0xF20A0A0C)
val ExpressiveLook: Boolean get() = isM3Expressive
val ExpressiveCardSurface: Color get() = ExpressiveSurface

/**
 * The cards' own backing; a page that lays them over a picture asks for a thinner one. OrionTheme provides its live
 * color, so the look, wallpaper and black take effect everywhere at once. The old default cached a single tone once
 * per process, which made a card surface keep a stale color until the app restarted.
 */
val LocalCard = compositionLocalOf<Color> { error("LocalCard requires OrionTheme") }

/** Keeps words that stand on the open sky readable when a star passes behind them. */
val Halo get() = Shadow(Night, Offset.Zero, 16f)

/** Dialogs opened over a running game (the layout editor) are thin glass the game shows through, and do not darken it. */
val LocalThinDialogs = compositionLocalOf { false }

/** A group of lines that lies on a pane already, so it draws no card of its own. */
val LocalBare = compositionLocalOf { false }

/** A pane of glass without blur: cheap enough for every card in a scrolling list. [base] lies beneath the glass. */
private fun glassShape() = RoundedCornerShape(if (isM3Expressive) 20.dp else 24.dp)

fun Modifier.glass(shape: Shape = glassShape(), base: Color = CardBase): Modifier {
    val clipped = clip(shape).background(if (isM3Expressive && base.alpha < 0.9f) ExpressiveSurface else base)
    return if (isM3Expressive) clipped
    else clipped.background(GlassFill).border(1.dp, GlassEdge, shape)
}

fun Modifier.glassEdge(shape: Shape): Modifier =
    if (isM3Expressive) border(1.dp, AmberLight.copy(alpha = 0.3f), shape) else border(1.dp, GlassEdge, shape)

/** A floating pane that blurs what passes behind it (Android 12 and later; a darker tint before). */
fun Modifier.frosted(state: HazeState, shape: Shape): Modifier {
    if (isM3Expressive) return clip(shape).background(ExpressiveSurface).border(1.dp, AmberLight.copy(alpha = 0.3f), shape)
    return shadow(18.dp, shape, ambientColor = Color.Black, spotColor = Color.Black)
        .clip(shape)
        .hazeChild(state, shape, HazeStyle(backgroundColor = Night, tints = listOf(HazeTint(Color(0x8A121214))), blurRadius = 30.dp, noiseFactor = 0.03f))
        .background(GlassFill)
        .border(1.dp, GlassEdge, shape)
}

/**
 * Whether the finger has sunk what it is on: a moment after it came down, so that a finger that is only starting a
 * scroll moves nothing, and briefly after a tap that was quicker than that.
 */
@Composable
private fun sunk(source: MutableInteractionSource): Boolean {
    var down by remember { mutableStateOf(false) }
    LaunchedEffect(source) {
        var waiting: Job? = null
        source.interactions.collect { interaction ->
            when (interaction) {
                is PressInteraction.Press -> {
                    waiting?.cancel()
                    waiting = launch {
                        delay(REST_MS)
                        down = true
                    }
                }
                is PressInteraction.Release -> if (waiting?.isActive == true) {
                    waiting?.cancel()
                    down = true
                    waiting = launch {
                        delay(REST_MS)
                        down = false
                    }
                } else down = false
                is PressInteraction.Cancel -> {
                    waiting?.cancel()
                    down = false
                }
            }
        }
    }
    return down
}

private const val REST_MS = 90L

/** Sinks a little under the finger and springs back; ringed in the accent color while a gamepad or keyboard is on it. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun Modifier.pressable(
    enabled: Boolean = true, scale: Float = 0.965f, role: Role = Role.Button,
    /** Given by one who wants to watch the presses too. */
    source: MutableInteractionSource? = null,
    /** The color that says a controller is on it; white where the face itself is accented. */
    ring: Color = Amber,
    /** What it feels and sounds like; a switch plays its own, because what it plays depends on which way it goes. */
    cue: Feel.Cue? = when (role) { Role.Switch -> null; Role.Tab -> Feel.Cue.SELECT; else -> Feel.Cue.TAP },
    /** Match the outline to a control's visible shape instead of the generic rounded rectangle. */
    focusShape: Shape? = null,
    onClick: () -> Unit,
): Modifier = composed {
    val view = LocalView.current
    val layoutDirection = LocalLayoutDirection.current
    val own = remember { MutableInteractionSource() }
    @Suppress("NAME_SHADOWING") val source = source ?: own
    val down = sunk(source)
    val bringIntoView = remember { BringIntoViewRequester() }
    val size by animateFloatAsState(
        if (down) scale else 1f,
        spring(
            dampingRatio = if (isM3Expressive) 0.6f else 0.62f,
            stiffness = if (isM3Expressive) 800f else Spring.StiffnessMediumLow,
        ),
        label = "press",
    )
    val focused by source.collectIsFocusedAsState()
    LaunchedEffect(focused) {
        if (focused) {
            bringIntoView.bringIntoView()
            androidx.compose.runtime.withFrameNanos { }
            bringIntoView.bringIntoView()
        }
    }
    drawWithContent {
        drawContent()
        // a finger never leaves focus behind, so this shows only when the keys move around
        if (focused) drawControllerFocusOutline(ring, focusShape, layoutDirection)
    }.graphicsLayer {
        scaleX = size
        scaleY = size
    }.bringIntoViewRequester(bringIntoView)
        .clickable(source, indication = null, enabled = enabled, role = role) {
        cue?.let { Feel.play(view, it) }
        onClick()
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawControllerFocusOutline(
    ring: Color,
    shape: Shape?,
    layoutDirection: androidx.compose.ui.unit.LayoutDirection,
) {
    val stroke = Stroke(2.dp.toPx())
    if (shape == CircleShape) {
        val radius = (minOf(size.width, size.height) / 2f - stroke.width).coerceAtLeast(0f)
        drawCircle(ring, radius = radius, style = stroke)
    } else if (shape == null) {
        val corner = minOf(18.dp.toPx(), size.height / 2, size.width / 2)
        drawRoundRect(ring, style = stroke, cornerRadius = CornerRadius(corner))
    } else {
        drawOutline(shape.createOutline(size, layoutDirection, this), ring, style = stroke)
    }
}

/** Draws the controller outline on a visual target while another modifier owns focus and clicks. */
fun Modifier.controllerFocusRing(
    source: MutableInteractionSource,
    focusShape: Shape? = null,
    ring: Color = Amber,
): Modifier = composed {
    val layoutDirection = LocalLayoutDirection.current
    val focused by source.collectIsFocusedAsState()
    drawWithContent {
        drawContent()
        if (focused) drawControllerFocusOutline(ring, focusShape, layoutDirection)
    }
}

@Composable
fun AccentButton(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true, onClick: () -> Unit) {
    val shape: Shape = if (isM3Expressive) RoundedCornerShape(16.dp) else CircleShape
    Row(
        modifier.pressable(enabled, ring = Color.White, focusShape = shape, onClick = onClick)
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .then(if (isM3Expressive) Modifier else Modifier.shadow(10.dp, shape, spotColor = AmberDeep, ambientColor = AmberDeep))
            .clip(shape).background(AccentBrush).heightIn(min = if (isM3Expressive) 52.dp else 44.dp).padding(horizontal = 22.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(19.dp), tint = OnAmber)
            Spacer(Modifier.width(8.dp))
        }
        Text(text, color = OnAmber, style = MaterialTheme.typography.titleMedium, maxLines = 1)
    }
}

private val LocalButtonHeight = compositionLocalOf { 38.dp }

/** The buttons that close a dialog: at its end, in one line and all of one height. */
@Composable
fun ButtonRow(content: @Composable RowScope.() -> Unit) {
    CompositionLocalProvider(LocalButtonHeight provides 44.dp) {
        Row(
            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically, content = content,
        )
    }
}

@Composable
fun GlassButton(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, tint: Color = Ink, enabled: Boolean = true, onArt: Boolean = false, onClick: () -> Unit) {
    val shape: Shape = if (isM3Expressive) RoundedCornerShape(16.dp) else CircleShape
    val buttonTint = if (isM3Expressive && !onArt) MaterialTheme.colorScheme.onSecondaryContainer else tint
    val buttonFill = if (isM3Expressive && !onArt) MaterialTheme.colorScheme.secondaryContainer else CardBase
    Row(
        modifier.pressable(enabled, focusShape = shape, onClick = onClick).graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .glass(shape, if (onArt) Color(0x73000000) else buttonFill)
            .heightIn(min = if (isM3Expressive) 48.dp else LocalButtonHeight.current).padding(horizontal = 18.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(20.dp), tint = buttonTint)
            Spacer(Modifier.width(6.dp))
        }
        Text(text, color = buttonTint, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

@Composable
fun RoundButton(icon: ImageVector, label: String, modifier: Modifier = Modifier, tint: Color = Ink, size: Dp = 40.dp, onArt: Boolean = false, onClick: () -> Unit) {
    val base = if (onArt) Color(0x73000000) else CardBase
    Box(modifier.pressable(scale = 0.9f, focusShape = CircleShape, onClick = onClick).size(size).glass(CircleShape, base), contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(size * 0.5f), tint = tint)
    }
}

/** Tabs in one glass capsule; the light pill slides to the chosen one. */
@Composable
fun Segmented(options: List<String>, selected: Int, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
    if (options.isEmpty()) return
    val safe = selected.coerceIn(0, options.lastIndex)
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    // on a pane of glass (the in-game menu, the editor) it is as thin as the chips there
    val containerShape: Shape = if (isM3Expressive) RoundedCornerShape(20.dp) else CircleShape
    val selectedShape: Shape = if (isM3Expressive) RoundedCornerShape(12.dp) else CircleShape
    val height = if (isM3Expressive) 46.dp else 38.dp
    BoxWithConstraints(
        modifier.height(height).glass(containerShape, if (LocalBare.current) Color(0x40000000) else CardBase)
            .then(if (isM3Expressive) Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, containerShape) else Modifier)
            .padding(4.dp),
    ) {
        val slot = if (options.size <= 3) maxWidth / options.size else maxOf(maxWidth / options.size, 102.dp)
        val total = slot * options.size
        val scrollable = total > maxWidth + 0.5.dp
        val at by animateDpAsState(
            slot * safe,
            spring(
                dampingRatio = if (isM3Expressive) 0.8f else 0.78f,
                stiffness = if (isM3Expressive) 380f else Spring.StiffnessMediumLow,
            ),
            label = "pill",
        )
        LaunchedEffect(safe, scrollable, slot, maxWidth) {
            if (scrollable) {
                val centerPx = with(density) { (slot * safe + slot / 2 - maxWidth / 2).toPx() }.toInt().coerceAtLeast(0)
                scroll.animateScrollTo(centerPx)
            }
        }
        Box(if (scrollable) Modifier.fillMaxSize().clip(containerShape).horizontalScroll(scroll) else Modifier.fillMaxSize()) {
            Box(Modifier.width(total).fillMaxHeight()) {
                Box(
                    Modifier.offset(x = at).width(slot).fillMaxHeight().padding(1.dp).clip(selectedShape)
                        .background(if (isM3Expressive) MaterialTheme.colorScheme.primary else Color(0x33FFFFFF)),
                )
                Row(Modifier.fillMaxSize()) {
                    options.forEachIndexed { index, option ->
                        val color by animateColorAsState(
                            if (index == safe && isM3Expressive) OnAmber else if (index == safe) Ink else InkSoft,
                            label = "tab",
                        )
                        Box(
                            Modifier.width(slot).fillMaxHeight()
                                .pressable(role = Role.Tab, focusShape = selectedShape) { onSelect(index) }
                                .clip(selectedShape)
                                .padding(horizontal = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                option,
                                color = color,
                                style = MaterialTheme.typography.labelLarge,
                                textAlign = TextAlign.Center,
                                softWrap = false,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun Chip(text: String, modifier: Modifier = Modifier, strong: Boolean = false) {
    val chipShape: Shape = if (isM3Expressive && strong) RoundedCornerShape(10.dp) else CircleShape
    Text(
        text,
        modifier.clip(chipShape).background(
            when {
                strong -> AccentBrush
                isM3Expressive -> SolidColor(MaterialTheme.colorScheme.tertiaryContainer)
                else -> SolidColor(Color(0xA6101012))
            },
        ).border(1.dp, if (isM3Expressive) MaterialTheme.colorScheme.tertiary.copy(alpha = 0.35f) else Color(0x33FFFFFF), chipShape)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        color = if (strong) OnAmber else if (isM3Expressive) MaterialTheme.colorScheme.onTertiaryContainer else Ink,
        style = MaterialTheme.typography.labelSmall, maxLines = 1,
    )
}

@Composable
fun Toggle(checked: Boolean, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) {
    val view = LocalView.current
    val linkedFocusSource = LocalToggleFocusSource.current
    val trackShape: Shape = if (isM3Expressive) RoundedCornerShape(12.dp) else CircleShape
    val at by animateDpAsState(
        if (checked) if (isM3Expressive) 24.dp else 20.dp else 2.dp,
        spring(
            dampingRatio = if (isM3Expressive) 0.6f else 0.7f,
            stiffness = if (isM3Expressive) 800f else Spring.StiffnessMedium,
        ),
        label = "knob",
    )
    val track by animateColorAsState(
        if (checked && isM3Expressive) MaterialTheme.colorScheme.primary
        else if (checked) AmberDeep else if (isM3Expressive) ExpressiveSurfaceRaised else Color(0x33FFFFFF),
        label = "track",
    )
    Box(modifier.size(if (isM3Expressive) 50.dp else 46.dp, if (isM3Expressive) 32.dp else 28.dp)
        .pressable(scale = 0.94f, role = Role.Switch, source = linkedFocusSource, focusShape = trackShape) {
        Feel.play(view, if (checked) Feel.Cue.OFF else Feel.Cue.ON)
        onChange(!checked)
    }.clip(trackShape).background(track)) {
        Box(
            Modifier.align(Alignment.CenterStart).offset(x = at)
                .size(24.dp).then(if (isM3Expressive) Modifier else Modifier.shadow(4.dp, CircleShape)).clip(CircleShape)
                .background(if (isM3Expressive && checked) OnAmber else Color.White),
        )
    }
}

/** Lines inside a dialog stand closer than the ones of a page. */
private val LocalInDialog = staticCompositionLocalOf { false }
private val LocalToggleFocusSource = compositionLocalOf<MutableInteractionSource?> { null }

/** One line of a settings list. */
@Composable
fun SettingRow(
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    value: String? = null,
    onClick: (() -> Unit)? = null,
    /** For a game's own value: lights the line's icon and offers the way back to the container's. */
    own: (() -> Unit)? = null,
    icon: ImageVector? = null,
    trailing: (@Composable () -> Unit)? = null,
    /** A component's logo, in the icon's place. */
    mark: Mark? = null,
    /** The environment variable(s) the setting really sets, under the explanation, so that the plain name can be found by its real one. */
    variable: String? = null,
    iconLit: Boolean = false,
    /** A small mark right after the name, such as "Official". */
    tag: String? = null,
    /** Keep focus feedback on a trailing switch even when the containing row is focused. */
    focusToggleAtTrailing: Boolean = false,
    detailStyle: TextStyle = MaterialTheme.typography.bodySmall,
) {
    val tight = LocalInDialog.current
    val pad = LocalPadScope.current
    val toggleFocusSource = if (focusToggleAtTrailing && trailing != null) remember { MutableInteractionSource() } else null
    val open = onClick?.let { go -> { pad?.memory?.value = title; go() } }
    val interactive = if (open != null && isM3Expressive) {
        Modifier.padReturn(title).pressable(scale = 0.975f, source = toggleFocusSource, ring = if (toggleFocusSource == null) Amber else Color.Transparent, onClick = open)
    } else if (open != null) {
        Modifier.padReturn(title).pressable(scale = 0.985f, source = toggleFocusSource, ring = if (toggleFocusSource == null) Amber else Color.Transparent, onClick = open)
    } else Modifier
    Row(
        modifier.fillMaxWidth().then(interactive)
            .heightIn(min = if (tight) 44.dp else if (isM3Expressive) 56.dp else 50.dp)
            .padding(horizontal = if (tight) 10.dp else 14.dp, vertical = if (tight) 7.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (mark != null) {
            MarkTile(mark, lit = iconLit || own != null)
            Spacer(Modifier.width(12.dp))
        } else if (icon != null) {
            IconTile(icon, lit = iconLit || own != null)
            Spacer(Modifier.width(12.dp))
        } else Spacer(Modifier.width(if (tight) 2.dp else 4.dp))
        NameAndValue(title, value, detail, variable, if (own != null) Amber else InkSoft, Modifier.weight(1f), tag, detailStyle)
        if (own != null) {
            Spacer(Modifier.width(8.dp))
            RoundButton(Icons.Undo, "Use the container's", size = 28.dp, tint = Amber, onClick = own)
        }
        if (trailing != null) {
            Spacer(Modifier.width(10.dp))
            CompositionLocalProvider(LocalToggleFocusSource provides toggleFocusSource) { trailing() }
        } else if (onClick != null) {
            Icon(Icons.Forward, null, Modifier.size(if (isM3Expressive) 20.dp else 18.dp), tint = if (isM3Expressive) ExpressiveSecondary else InkFaint)
        }
    }
}

/** The small square an icon sits in; lit with the accent color where a game keeps its own value. */
@Composable
fun IconTile(icon: ImageVector, lit: Boolean = false, modifier: Modifier = Modifier) {
    val tileShape: Shape = if (isM3Expressive) {
        RoundedCornerShape(topStart = 13.dp, topEnd = 8.dp, bottomEnd = 13.dp, bottomStart = 5.dp)
    } else RoundedCornerShape(10.dp)
    val tileFill = when {
        lit && isM3Expressive -> MaterialTheme.colorScheme.primary
        lit -> Amber.copy(alpha = 0.22f)
        isM3Expressive -> MaterialTheme.colorScheme.secondaryContainer
        else -> Color(0x14FFFFFF)
    }
    val iconTint = when {
        lit && isM3Expressive -> OnAmber
        lit -> Amber
        isM3Expressive -> MaterialTheme.colorScheme.onSecondaryContainer
        else -> InkSoft
    }
    Box(modifier.size(if (isM3Expressive) 36.dp else 32.dp).clip(tileShape).background(tileFill), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(if (isM3Expressive) 20.dp else 18.dp), tint = iconTint)
    }
}

/**
 * A setting's name, its value and the line of explanation. The value stands at the right where the name still fits on
 * one line beside it, and under the name where it does not, so that neither is ever squeezed into a narrow column.
 */
@Composable
private fun NameAndValue(title: String, value: String?, detail: String?, variable: String?, valueColor: Color, modifier: Modifier, tag: String? = null, detailStyle: TextStyle = MaterialTheme.typography.bodySmall) {
    Layout(
        content = {
            Row(Modifier.layoutId("title"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, Modifier.weight(1f, fill = false), color = Ink, style = MaterialTheme.typography.bodyLarge)
                if (tag != null) Text(
                    tag, Modifier.clip(RoundedCornerShape(6.dp)).background(Color(0x38FFAD66)).padding(horizontal = 7.dp, vertical = 2.dp),
                    color = Amber, style = MaterialTheme.typography.labelSmall, maxLines = 1,
                )
            }
            if (value != null) Text(
                value, Modifier.layoutId("value"), color = valueColor, style = MaterialTheme.typography.bodyMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (detail != null) Text(detail, Modifier.layoutId("detail"), color = InkFaint, style = detailStyle)
            if (variable != null) Text(
                variable, Modifier.layoutId("variable"), color = InkFaint.copy(alpha = 0.8f),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
            )
        },
        modifier = modifier,
    ) { parts, constraints ->
        fun part(id: String) = parts.firstOrNull { it.layoutId == id }
        val room = constraints.maxWidth
        val gap = 10.dp.roundToPx()
        val name = part("title")!!
        val wanted = part("value")?.maxIntrinsicWidth(constraints.maxHeight) ?: 0
        val beside = wanted in 1..(room * 0.58f).toInt() && name.maxIntrinsicWidth(constraints.maxHeight) <= room - wanted - gap
        val loose = Constraints(maxWidth = room)
        val side = if (beside) part("value")!!.measure(Constraints(maxWidth = wanted)) else null
        val column = if (side != null) Constraints(maxWidth = room - side.width - gap) else loose
        val first = name.measure(column)
        val under = if (side == null) part("value")?.measure(loose) else null
        val last = part("detail")?.measure(column)
        val named = part("variable")?.measure(column)
        val tall = first.height + (under?.height ?: 0) + (last?.height ?: 0) + (named?.height ?: 0)
        val height = maxOf(tall, side?.height ?: 0, constraints.minHeight)
        layout(room, height) {
            var y = (height - tall) / 2
            first.placeRelative(0, y)
            y += first.height
            under?.let {
                it.placeRelative(0, y)
                y += it.height
            }
            last?.placeRelative(0, y)
            y += last?.height ?: 0
            named?.placeRelative(0, y)
            side?.placeRelative(room - side.width, (height - side.height) / 2)
        }
    }
}

@Composable
fun SettingsGroup(title: String?, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val bare = LocalBare.current
    Column(modifier.fillMaxWidth()) {
        if (title != null) {
            if (isM3Expressive && !bare) {
                Row(
                    Modifier.padding(start = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(10.dp, 18.dp).clip(RoundedCornerShape(topStart = 8.dp, topEnd = 3.dp, bottomEnd = 8.dp, bottomStart = 3.dp))
                            .background(ExpressiveTertiary),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        com.orion.emu.i18n.Tr.t(title),
                        color = ExpressiveSecondary,
                        style = MaterialTheme.typography.titleMedium.copy(shadow = Halo),
                    )
                }
            } else {
                Text(
                    com.orion.emu.i18n.Tr.t(title).let { if (isM3Expressive) it else it.uppercase() },
                    Modifier.padding(start = if (bare) 6.dp else 16.dp, bottom = if (bare) 2.dp else 6.dp),
                    color = if (bare) InkSoft else InkFaint,
                    style = MaterialTheme.typography.labelMedium.copy(shadow = Halo),
                )
            }
        }
        val expressiveShape = RoundedCornerShape(20.dp)
        val card = if (bare) Modifier else Modifier.glass(
            if (isM3Expressive) expressiveShape else RoundedCornerShape(20.dp),
            if (isM3Expressive) ExpressiveSurface else LocalCard.current,
        ).then(if (isM3Expressive) Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, expressiveShape) else Modifier)
            .padding(vertical = 4.dp)
        Column(Modifier.fillMaxWidth().then(card), content = content)
    }
}

@Composable
fun GlassField(
    value: String,
    onChange: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    onDone: (() -> Unit)? = null,
    /** A password: shown as dots and kept from the keyboard's suggestions. */
    secret: Boolean = false,
) {
    val field = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var typing by remember { mutableStateOf(false) }
    var asked by remember { mutableStateOf(false) }
    LaunchedEffect(asked) {
        if (asked) {
            runCatching { field.requestFocus() }
            keyboard?.show()
            asked = false
        }
    }
    val fieldShape: Shape = if (isM3Expressive) RoundedCornerShape(16.dp) else CircleShape
    val fieldFill = if (isM3Expressive) ExpressiveSurfaceRaised else CardBase
    val onPad = if (Pad.active && !typing) Modifier.pressable(scale = 0.99f, focusShape = fieldShape) { typing = true; asked = true } else Modifier
    Row(
        modifier.fillMaxWidth().then(onPad).glass(fieldShape, fieldFill)
            .heightIn(min = if (isM3Expressive) 50.dp else 42.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(18.dp), tint = InkSoft)
            Spacer(Modifier.width(10.dp))
        }
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text(hint, color = InkFaint, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
            BasicTextField(
                value, onChange,
                Modifier.fillMaxWidth().focusRequester(field).focusProperties { canFocus = !Pad.active || typing }
                    .onFocusChanged { if (!it.isFocused && !asked) typing = false }
                    .onPreviewKeyEvent {
                        val way = when (it.key) {
                            Key.DirectionUp -> FocusDirection.Up
                            Key.DirectionDown -> FocusDirection.Down
                            else -> return@onPreviewKeyEvent false
                        }
                        if (it.type == KeyEventType.KeyDown) {
                            typing = false
                            keyboard?.hide()
                            focus.moveFocus(way)
                        }
                        true
                    },
                singleLine = true,
                textStyle = TextStyle(color = Ink, fontSize = MaterialTheme.typography.bodyLarge.fontSize),
                cursorBrush = SolidColor(Amber),
                keyboardOptions = KeyboardOptions(
                    imeAction = if (onDone != null) ImeAction.Done else ImeAction.Default,
                    keyboardType = if (secret) KeyboardType.Password else KeyboardType.Text, autoCorrectEnabled = !secret,
                ),
                keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
                visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            )
        }
    }
}

/**
 * A dialog as a solid glass sheet that never grows taller than the screen. The [actions], its buttons, stay below the content
 * and in view; only the content scrolls, so that a sideways phone, which has little height, never pushes them off the screen.
 */
@Composable
fun GlassDialog(title: String, onDismiss: () -> Unit, scrolls: Boolean = true, actions: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val orientation = LocalConfiguration.current.orientation
    val dismiss by rememberUpdatedState(onDismiss)
    val thin = LocalThinDialogs.current
    // the dialog is told about the keyboard, to stay above it
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = LocalView.current
        LaunchedEffect(orientation) { (view.parent as? DialogWindowProvider)?.window?.let { SystemBars.follow(it, orientation) } }
        LaunchedEffect(thin) { if (thin) (view.parent as? DialogWindowProvider)?.window?.setDimAmount(0f) }
        val shape = RoundedCornerShape(if (isM3Expressive) 28.dp else 24.dp)
        val keyboard = WindowInsets.ime
        val density = LocalDensity.current
        // a keyboard on a sideways phone leaves room for what is typed and what it finds, no more
        val cramped by remember(orientation, density) {
            derivedStateOf { orientation == Configuration.ORIENTATION_LANDSCAPE && keyboard.getBottom(density) > 0 }
        }
        // The window covers the screen whatever the dialog's height. A window only as tall as the dialog is told of
        // less keyboard once the dialog is smaller, which made it grow, be covered and shrink again, without end.
        Box(
            Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { dismiss() } }
                .systemBarsPadding().imePadding().padding(horizontal = 24.dp, vertical = if (cramped) 4.dp else 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.widthIn(max = 380.dp).fillMaxWidth().clip(shape)
                    .background(if (isM3Expressive) SheetFill else if (thin) ThinFill else SheetFill)
                    .then(if (isM3Expressive) Modifier else Modifier.background(GlassFill))
                    .then(
                        if (isM3Expressive) Modifier.border(1.dp, ExpressiveSecondary.copy(alpha = 0.3f), shape)
                        else Modifier.border(1.dp, GlassEdge, shape),
                    )
                    // a tap on the dialog itself is not a tap beside it
                    .pointerInput(Unit) { detectTapGestures {} }.padding(if (cramped) 6.dp else 14.dp),
            ) {
                if (!cramped) {
                    Text(title, Modifier.padding(horizontal = 8.dp), color = Ink, style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(10.dp))
                }
                val pad = remember { PadScope() }
                LaunchedEffect(Pad.active) {
                    if (Pad.active) {
                        delay(150)
                        if (!pad.focused || pad.start != null) pad.enter()
                    }
                }
                CompositionLocalProvider(LocalInDialog provides true, LocalPadScope provides pad, LocalBare provides (thin || LocalBare.current)) {
                    val scroll = rememberScrollState()
                    Column(Modifier.weight(1f, fill = false).focusRequester(pad.whole).onFocusChanged { pad.focused = it.hasFocus }.focusGroup()) {
                        Column(
                            Modifier.weight(1f, fill = false).then(if (scrolls) Modifier.fadingEdges(scroll).verticalScroll(scroll) else Modifier),
                            content = content,
                        )
                        if (actions != null) {
                            Spacer(Modifier.height(12.dp))
                            actions()
                        }
                    }
                }
            }
        }
    }
}

/** Pick one of a few values. */
@Composable
fun <T> ChoiceDialog(
    title: String, options: List<Pair<T, String>>, selected: T?, onDismiss: () -> Unit, detail: (T) -> String? = { null }, onPick: (T) -> Unit,
) {
    GlassDialog(title, onDismiss) {
        options.forEach { (value, label) ->
            SettingRow(label, Modifier.padStart(value == selected), detail = detail(value), onClick = { onPick(value) }, trailing = {
                if (value == selected) Icon(Icons.Check, "Chosen", Modifier.size(20.dp), tint = Amber) else Spacer(Modifier.size(20.dp))
            })
        }
    }
}

@Composable
fun TextDialog(
    title: String, initial: String, hint: String, confirm: String, onDismiss: () -> Unit, allowEmpty: Boolean = false,
    /** Says why the text cannot be taken (and holds the confirm button back), or null when it can. */
    reject: (String) -> String? = { null },
    onConfirm: (String) -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    GlassDialog(title, onDismiss) {
        val problem = reject(text.trim())
        val ok = (allowEmpty || text.isNotBlank()) && problem == null
        val done = { if (ok) onConfirm(text.trim()) }
        GlassField(text, { text = it }, hint, onDone = done)
        if (problem != null) Text(problem, Modifier.padding(start = 8.dp, top = 8.dp), color = Danger, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(16.dp))
        ButtonRow {
            GlassButton("Cancel", onClick = onDismiss)
            AccentButton(confirm, enabled = ok, onClick = done)
        }
    }
}

/** The app's slider: a thin track and a round knob, as light as the switches beside it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlassSlider(
    value: Float,
    onChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    range: ClosedFloatingPointRange<Float> = 0f..1f,
    onDone: (() -> Unit)? = null,
) {
    val part = ((value - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)
    var held by remember { mutableStateOf(false) }
    val keys = Modifier.onFocusChanged { held = it.hasFocus }.onPreviewKeyEvent {
        val way = when (it.key) {
            Key.DirectionLeft -> -1
            Key.DirectionRight -> 1
            else -> return@onPreviewKeyEvent false
        }
        if (it.type == KeyEventType.KeyDown) {
            onChange((value + way * (range.endInclusive - range.start) / 20f).coerceIn(range.start, range.endInclusive))
        } else onDone?.invoke()
        true
    }
    val ringShape: Shape = if (isM3Expressive) RoundedCornerShape(8.dp) else CircleShape
    val ring = if (held && Pad.active) Modifier.border(2.dp, Amber, ringShape) else Modifier
    Slider(
        value, onChange, modifier.then(keys).then(ring).height(32.dp), valueRange = range, onValueChangeFinished = onDone,
        thumb = {
            Box(
                Modifier.size(if (isM3Expressive) 24.dp else 20.dp)
                    .then(if (isM3Expressive) Modifier else Modifier.shadow(4.dp, CircleShape))
                    .clip(if (isM3Expressive) RoundedCornerShape(8.dp) else CircleShape)
                    .background(if (isM3Expressive) MaterialTheme.colorScheme.tertiary else Color.White),
            )
        },
        track = {
            Box(
                Modifier.fillMaxWidth().height(if (isM3Expressive) 8.dp else 5.dp)
                    .clip(if (isM3Expressive) RoundedCornerShape(4.dp) else CircleShape)
                    .background(if (isM3Expressive) ExpressiveSurfaceRaised else Color(0x33FFFFFF)),
            ) {
                Box(
                    Modifier.fillMaxWidth(part).fillMaxHeight()
                        .background(if (isM3Expressive) MaterialTheme.colorScheme.secondary else AmberDeep),
                )
            }
        },
    )
}
