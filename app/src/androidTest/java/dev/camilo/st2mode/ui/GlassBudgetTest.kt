package dev.camilo.st2mode.ui

import android.content.res.Configuration
import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.camilo.st2mode.SettingsPreferences
import dev.camilo.st2mode.ThemePreference
import dev.camilo.st2mode.ble.AncMode
import dev.camilo.st2mode.ble.BleEndpoint
import dev.camilo.st2mode.ble.BondedDevice
import dev.camilo.st2mode.ble.ClientState
import dev.camilo.st2mode.ui.common.ControlTags
import dev.camilo.st2mode.ui.common.GlassEffectKey
import dev.camilo.st2mode.ui.common.GlassSourceKey
import dev.camilo.st2mode.ui.theme.St2ModeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The glass effect test from android-glass-ui PERFORMANCE.md → Measuring. It proves the blur
 * budget's structure on every screen, at the top and scrolled, with blur on and off; it does not
 * measure cost. Each capture logs the summed effect layout area under the "GlassBudget" tag.
 */
@RunWith(AndroidJUnit4::class)
class GlassBudgetTest {
    @get:Rule val rule = createComposeRule()

    @Test fun homeTop() = home(blur = true, scrolled = false)
    @Test fun homeScrolled() = home(blur = true, scrolled = true)
    @Test fun homeBlurOff() = home(blur = false, scrolled = true)
    @Test fun settingsTop() = settings(blur = true, scrolled = false)
    @Test fun settingsScrolled() = settings(blur = true, scrolled = true)
    @Test fun settingsBlurOff() = settings(blur = false, scrolled = true)

    /** A short window drops the dock inline with its solid fill: it must carry no effect. */
    @Test fun homeCompactDockIsSolid() {
        show(blur = true, compact = true) { Home(setupState) }
        rule.onNodeWithTag(ControlTags.ModeDock, useUnmergedTree = true).assertExists()
        audit("home-compact", blur = true,
            expected = listOf(ControlTags.HeaderBrand, ControlTags.HeaderSettings),
            hidden = listOf(ControlTags.ModeDock))
    }

    private fun home(blur: Boolean, scrolled: Boolean) {
        // A fixed height makes the setup state scroll on any test screen.
        show(blur, heightDp = HomeHeightDp) { Home(setupState) }
        if (scrolled) rule.onNodeWithTag(HomeContentTag).performTouchInput { swipeUp() }
        audit("home", blur, scrolled = scrolled,
            expected = listOf(ControlTags.HeaderBrand, ControlTags.HeaderSettings, ControlTags.ModeDock))
    }

    private fun settings(blur: Boolean, scrolled: Boolean) {
        show(blur) { SettingsScreen(setupState, SettingsPreferences(), true, {}, {}, {}, {}) }
        if (scrolled) rule.onNodeWithTag(SettingsListTag).performTouchInput { swipeUp() }
        audit("settings", blur, scrolled = scrolled,
            expected = listOf(ControlTags.HeaderBack, ControlTags.HeaderTitle))
    }

    private fun show(blur: Boolean, compact: Boolean = false, heightDp: Int? = null, screen: @Composable () -> Unit) {
        rule.setContent {
            St2ModeTheme(SettingsPreferences(theme = ThemePreference.Dark, wallpaperColors = false,
                reduceTransparency = !blur)) {
                val base = LocalConfiguration.current
                val configuration = if (compact) Configuration(base).apply { screenHeightDp = 400 } else base
                CompositionLocalProvider(LocalConfiguration provides configuration) {
                    if (heightDp != null) Box(Modifier.fillMaxWidth().height(heightDp.dp)) { screen() }
                    else screen()
                }
            }
        }
        rule.waitForIdle()
    }

    private fun audit(
        screen: String,
        blur: Boolean,
        expected: List<String>,
        scrolled: Boolean = false,
        hidden: List<String> = emptyList(),
    ) {
        rule.waitForIdle()
        val capture = "$screen ${if (scrolled) "scrolled" else "top"} blur=${if (blur) "on" else "off"}"
        val effects = nodes(GlassEffectKey)
        val sources = nodes(GlassSourceKey)
        val window = rule.onRoot(useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val density = rule.density.density

        // Expected controls exist either way, so the test cannot pass by finding nothing.
        expected.forEach { rule.onNodeWithTag(it, useUnmergedTree = true).assertExists() }
        if (!blur) {
            assertEquals("$capture: effects with blur off", 0, effects.size)
            assertEquals("$capture: sources with blur off", 0, sources.size)
            log(capture, effects, density)
            return
        }
        assertEquals("$capture: one blur source", 1, sources.size)
        val tags = effects.map { it.config.getOrNull(SemanticsProperties.TestTag) }
        expected.forEach { assertTrue("$capture: $it is not glass (found $tags)", it in tags) }
        hidden.forEach { assertTrue("$capture: hidden or solid $it carries an effect", it !in tags) }
        assertTrue("$capture: ${effects.size} effects over the budget of $MaxEffects", effects.size <= MaxEffects)

        effects.forEach { node ->
            val tag = node.config.getOrNull(SemanticsProperties.TestTag)
            val bounds = node.boundsInRoot
            assertTrue("$capture: untagged effect at $bounds", tag != null)
            if (tag !in WidthOverrides) {
                assertTrue("$capture: $tag spans the window (${bounds.width} of ${window.width})",
                    bounds.width < window.width * WideFraction)
            }
            // The effect sits on the capsule, not on a larger container: its content fills it
            // up to the capsule's own padding.
            val content = node.children.map { it.boundsInRoot }.reduceOrNull { a, b -> Rect(minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom)) }
            assertTrue("$capture: $tag effect has no content", content != null)
            val slack = MaxCapsulePaddingDp * density + 1f
            assertTrue("$capture: $tag effect $bounds is larger than its control $content",
                content!!.left - bounds.left <= slack && bounds.right - content.right <= slack &&
                    content.top - bounds.top <= slack && bounds.bottom - content.bottom <= slack)
        }
        log(capture, effects, density)
    }

    private fun nodes(key: androidx.compose.ui.semantics.SemanticsPropertyKey<Unit>): List<SemanticsNode> =
        rule.onAllNodes(SemanticsMatcher.keyIsDefined(key), useUnmergedTree = true).fetchSemanticsNodes()

    private fun log(capture: String, effects: List<SemanticsNode>, density: Float) {
        val area = effects.sumOf { (it.size.width * it.size.height).toDouble() } / (density * density)
        Log.i("GlassBudget", "$capture effects=${effects.size} area=${area.toInt()}dp2 " +
            effects.joinToString { "${it.config.getOrNull(SemanticsProperties.TestTag)}=" +
                "${(it.size.width / density).toInt()}x${(it.size.height / density).toInt()}" })
    }

    private companion object {
        /** Design limit for blurred controls over a scrolling list (TOKENS.md → Blur budget). */
        const val MaxEffects = 3
        /** An effect this wide or wider counts as spanning the window. */
        const val WideFraction = .85f
        /** Recorded override (docs/android-design.md): the mode dock fills the width between gutters. */
        val WidthOverrides = setOf(ControlTags.ModeDock)
        /** Largest inset from a capsule's edge to its content: the 16 dp label padding, plus slack. */
        const val MaxCapsulePaddingDp = 24
        const val HomeHeightDp = 600

        val setupState = ClientState(
            status = "select endpoint",
            bonded = listOf(
                BondedDevice("00:11:22:33:44:55", "Space Travel 2 (sample)", preferred = true),
                BondedDevice("66:77:88:99:AA:BB", "Studio Buds (sample)", preferred = false),
            ),
            selectedAddress = "00:11:22:33:44:55",
            lastKnownMode = AncMode.Anc,
            endpoints = (1..3).map { BleEndpoint("C0:FF:EE:00:00:0$it", "Space Travel 2") },
        )
    }
}

@Composable
private fun Home(state: ClientState) =
    HomeScreen(state, onSettings = {}, onConnect = {}, onDisconnect = {}, onEndpoint = {}, onMode = {})
