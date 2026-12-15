package dev.camilo.st2mode.ui.common

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.InfiniteRepeatableSpec
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

// Layout tokens (android-glass-ui TOKENS.md).
internal val ScreenGutter = 20.dp
internal val FloatingHeaderHeight = 52.dp
internal val FloatingHeaderGap = 10.dp
internal val DockOuterSpacing = 16.dp
internal val ScrollEdgeExtra = 20.dp
internal val ContentCardGap = 12.dp
internal val ContentCardPadding = 16.dp
internal val NoticeCardPadding = 24.dp
internal val SegmentGap = 2.dp
internal val SegmentGroupGap = 24.dp
internal val MinTouchTarget = 48.dp

/** Windows shorter than this, or with less effective height at the current font scale, place controls inline. */
private const val CompactWindowHeightDp = 480
private const val CompactEffectiveHeightDp = 360

/** Contraction trigger for docks while scrolling. */
internal val ScrollDirectionThreshold = 10.dp

/** Material disabled-content emphasis. */
internal const val DisabledContentAlpha = 0.38f

/** Override: looping status indicator; MotionScheme has no repeating spec. */
internal val StatusPulseSpec: InfiniteRepeatableSpec<Float> =
    infiniteRepeatable(tween(1200, easing = FastOutSlowInEasing), RepeatMode.Reverse)

private val GlassBlur = 20.dp
private const val GlassTintAlpha = .60f
private const val RimHighlightLight = .85f
private const val RimHighlightDark = .55f
private const val RimHighlightLerp = .55f
private const val RimShadeAlpha = .25f

/** Every glass effect samples about 2.6 % of the backdrop's pixels; Haze's default is full resolution. */
internal val GlassInputScale = HazeInputScale.Fixed(.16f)

/** Marks the node of every live glass effect, for the glass effect test (android-glass-ui PERFORMANCE.md). */
val GlassEffectKey = SemanticsPropertyKey<Unit>("GlassEffect")

/** Marks the screen's blur source, so the test can check there is one with blur on and none with it off. */
val GlassSourceKey = SemanticsPropertyKey<Unit>("GlassSource")

/**
 * The app-level half of the blur switch: false when the user asks to reduce transparency.
 * The scaffold combines it with the API level into its backdrop's single `blurEnabled`.
 */
val LocalGlassBlurAllowed = staticCompositionLocalOf { true }

/** Test tags of every floating control, for the glass effect test. */
object ControlTags {
    const val HeaderBrand = "header-brand"
    const val HeaderSettings = "header-settings"
    const val HeaderBack = "header-back"
    const val HeaderTitle = "header-title"
    const val ModeDock = "mode-dock"
}

private val LocalBackdrop = compositionLocalOf<HazeState?> { null }
private val LocalFloatingInsets = compositionLocalOf<WindowInsets> { WindowInsets(0, 0, 0, 0) }

@Composable
internal fun Modifier.floatingHeaderPadding(): Modifier =
    fillMaxWidth()
        .windowInsetsPadding(LocalFloatingInsets.current.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
        .padding(start = ScreenGutter, top = 16.dp, end = ScreenGutter, bottom = 4.dp)

@Composable
internal fun Modifier.floatingDockPadding(): Modifier =
    fillMaxWidth()
        .windowInsetsPadding(LocalFloatingInsets.current.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
        .padding(start = ScreenGutter, end = ScreenGutter, top = 12.dp, bottom = DockOuterSpacing)

/** True when floating controls should drop into the content flow with a solid fill. */
@Composable
internal fun rememberCompactWindow(): Boolean {
    val configuration = LocalConfiguration.current
    val fontScale = LocalDensity.current.fontScale
    return configuration.screenHeightDp < CompactWindowHeightDp ||
        configuration.screenHeightDp / fontScale < CompactEffectiveHeightDp
}

/** Touch exploration or disabled animations keep labels and indicators static. */
@Composable
internal fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    var reduced by remember { mutableStateOf(reducedMotion(context)) }
    DisposableEffect(context) {
        val manager = context.getSystemService(AccessibilityManager::class.java)
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { reduced = reducedMotion(context) }
        manager?.addTouchExplorationStateChangeListener(listener)
        onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
    }
    return reduced
}

private fun reducedMotion(context: Context): Boolean {
    val touchExploration = context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true
    val scale = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    return touchExploration || scale == 0f
}

/**
 * The screen's backdrop and its one blur switch. Never set `blurEnabled` on an effect: that
 * overrides this state, and below API 31 forces Haze's far slower RenderScript path.
 */
@Composable
internal fun rememberGlassBackdrop(): HazeState =
    rememberHazeState(blurEnabled = Build.VERSION.SDK_INT >= 31 && LocalGlassBlurAllowed.current)

/**
 * The content slot is the only blur source, attached only while blur is on. Controls and edge
 * bands are drawn as its siblings, so nothing blurs itself. Content receives scrollable padding
 * that clears the header and dock.
 */
@Composable
internal fun FloatingScaffold(
    topBar: @Composable () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    backdrop: HazeState = rememberGlassBackdrop(),
    topEdgeVisible: () -> Boolean = { true },
    bottomEdgeVisible: () -> Boolean = { false },
    contentWindowInsets: WindowInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout),
    content: @Composable (PaddingValues) -> Unit,
) {
    val statusHeight = contentWindowInsets.asPaddingValues().calculateTopPadding()
    CompositionLocalProvider(LocalBackdrop provides backdrop, LocalFloatingInsets provides contentWindowInsets) {
        Scaffold(
            topBar = topBar,
            bottomBar = bottomBar,
            containerColor = MaterialTheme.colorScheme.surface,
            contentWindowInsets = contentWindowInsets,
        ) { padding ->
            val headerHeight = (padding.calculateTopPadding() - statusHeight).coerceAtLeast(0.dp)
            // System status icons sit over a clear inset; only the app controls overlap the content.
            Box(Modifier.fillMaxSize().windowInsetsPadding(
                contentWindowInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            )) {
                val source = if (backdrop.blurEnabled) {
                    Modifier.hazeSource(backdrop).semantics { this[GlassSourceKey] = Unit }
                } else Modifier
                Box(Modifier.fillMaxSize().then(source)) {
                    content(PaddingValues(top = headerHeight, bottom = padding.calculateBottomPadding()))
                }
                ScrollEdgeBand(top = true, visible = topEdgeVisible(),
                    height = headerHeight + ScrollEdgeExtra, modifier = Modifier.align(Alignment.TopCenter))
                ScrollEdgeBand(top = false, visible = bottomEdgeVisible(),
                    height = padding.calculateBottomPadding() + ScrollEdgeExtra,
                    modifier = Modifier.align(Alignment.BottomCenter))
            }
        }
    }
}

/**
 * A `surface` gradient scrim with no blur: a full-width blur here would be the largest effect on
 * the screen. The brush is cached and the fade runs in the draw layer, so neither recomposes per
 * frame; the band leaves composition once faded out. Passes touches through.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ScrollEdgeBand(top: Boolean, visible: Boolean, height: Dp, modifier: Modifier) {
    val surface = MaterialTheme.colorScheme.surface
    val fade = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val brush = remember(surface, top) {
        val stops = arrayOf(0f to surface, .5f to surface.copy(alpha = ScrimMidAlpha), 1f to Color.Transparent)
        Brush.verticalGradient(*if (top) stops else stops.reversedArray().map { (p, c) -> 1f - p to c }.toTypedArray())
    }
    AnimatedVisibility(visible, modifier, enter = fadeIn(fade), exit = fadeOut(fade)) {
        Box(Modifier.fillMaxWidth().height(height).background(brush))
    }
}

/** Edge band scrim: opaque at the outer edge, this alpha halfway, transparent at the inner edge. */
private const val ScrimMidAlpha = .9f

/**
 * The single glass surface for every control. Blurs only the content layer behind it and carries
 * a lit rim instead of a shadow. [blurred] = false is the solid inline state; it attaches no
 * effect at all, since a transparent tint over a live blur still pays for the blur.
 */
@Composable
internal fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    blurred: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    // The scaffold's one blur switch: with blur off every surface takes the solid state.
    val source = if (blurred) LocalBackdrop.current?.takeIf { it.blurEnabled } else null
    val rim = remember(colors.surface, colors.surfaceContainerHigh, colors.outlineVariant) {
        val highlight = if (colors.surface.luminance() < .5f) RimHighlightDark else RimHighlightLight
        Brush.verticalGradient(listOf(
            lerp(colors.surfaceContainerHigh, Color.White, RimHighlightLerp).copy(alpha = highlight),
            Color.Transparent,
            colors.outlineVariant.copy(alpha = RimShadeAlpha),
        ))
    }
    // A static style lets Haze reuse its cached blur effect.
    val style = remember(colors.surface, colors.surfaceContainerHigh) {
        HazeStyle(
            backgroundColor = colors.surface,
            tint = HazeTint(colors.surfaceContainerHigh.copy(alpha = GlassTintAlpha)),
            blurRadius = GlassBlur,
            noiseFactor = 0f,
        )
    }
    // The effect sits on the measured capsule itself, never on a larger positioning container.
    val effect = if (source != null) {
        Modifier.clip(shape)
            .hazeEffect(source, style) { inputScale = GlassInputScale }
            .semantics { this[GlassEffectKey] = Unit }
    } else Modifier
    Surface(
        modifier = modifier.then(effect),
        shape = shape,
        color = if (source != null) Color.Transparent else colors.surfaceContainerHigh,
        contentColor = colors.onSurface,
        border = BorderStroke(1.dp, rim),
        content = content,
    )
}

/** Split header: a 52 dp back circle beside a title capsule that grows for wrapped text. */
@Composable
internal fun FloatingScreenHeader(title: String, backLabel: String, onBack: () -> Unit) {
    Row(
        Modifier.floatingHeaderPadding(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(FloatingHeaderGap),
    ) {
        GlassSurface(Modifier.testTag(ControlTags.HeaderBack)) {
            IconButton(onClick = onBack, modifier = Modifier.size(FloatingHeaderHeight)) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, backLabel)
            }
        }
        GlassSurface(Modifier.weight(1f, fill = false).testTag(ControlTags.HeaderTitle)) {
            Box(
                Modifier.heightIn(min = FloatingHeaderHeight).padding(horizontal = 16.dp, vertical = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}
