package dev.camilo.st2mode.ui

import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import dev.camilo.st2mode.R
import dev.camilo.st2mode.ble.BatteryLevels
import dev.camilo.st2mode.ble.ClientState
import dev.camilo.st2mode.ui.common.contentEnter
import dev.camilo.st2mode.ui.common.contentExit
import dev.camilo.st2mode.ui.common.valueSwap
import kotlinx.coroutines.delay
import java.util.Date

/** Keeps a bud's letter, level and "low" together when the line wraps. */
private const val Nbsp = ' '

/**
 * Read-only battery status under the connection status: "Battery  L 82% · R 64%".
 * Live values use full contrast, and those at or below [LOW_BATTERY_LEVEL] turn red
 * with the word "low". A saved reading uses muted text and says when it was taken.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun BatteryLine(state: ClientState, modifier: Modifier = Modifier) {
    // Read the clock on every composition so a new report is never compared with an older
    // time, and recompose once more when the shown reading turns a day old.
    var expiryClock by remember { mutableLongStateOf(0L) }
    val now = maxOf(expiryClock, System.currentTimeMillis())
    val expiresAt = state.battery?.let { it.measuredAt + BatteryLevels.MAX_AGE_MS + 1 }
    LaunchedEffect(expiresAt) {
        if (expiresAt == null) return@LaunchedEffect
        // Loop in case the wall clock moved back while waiting.
        while (System.currentTimeMillis() < expiresAt) delay(expiresAt - System.currentTimeMillis())
        expiryClock = System.currentTimeMillis()
    }
    val presentation = batteryPresentation(state, now)
    // Keep the last line on screen while it animates out.
    val retained = remember { arrayOfNulls<BatteryPresentation>(1) }
    if (presentation != null) retained[0] = presentation
    val motion = MaterialTheme.motionScheme
    AnimatedVisibility(presentation != null, modifier, enter = contentEnter(), exit = contentExit()) {
        val shown = presentation ?: retained[0] ?: return@AnimatedVisibility
        AnimatedContent(
            shown,
            transitionSpec = { valueSwap(motion) },
            // A fresh report with the same levels updates in place instead of swapping.
            contentKey = { line ->
                if (line is BatteryPresentation.Levels && line.live) Triple(line.left, line.right, true) else line
            },
            label = "battery",
        ) { line ->
            val (text, description) = batteryText(line)
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { contentDescription = description },
            )
        }
    }
}

@Composable
private fun batteryText(line: BatteryPresentation): Pair<AnnotatedString, String> {
    val unavailable = stringResource(R.string.battery_unavailable)
    if (line !is BatteryPresentation.Levels) return AnnotatedString(unavailable) to unavailable

    val colors = MaterialTheme.colorScheme
    val valueStyle = MaterialTheme.typography.labelLarge
    val label = stringResource(R.string.battery_label)
    val left = stringResource(R.string.battery_left_short)
    val right = stringResource(R.string.battery_right_short)
    val unknown = stringResource(R.string.battery_unknown_level)
    val low = stringResource(R.string.battery_low)
    val leftLevel = line.left?.let { stringResource(R.string.battery_level, it) }
    val rightLevel = line.right?.let { stringResource(R.string.battery_level, it) }
    val time = DateFormat.getTimeFormat(LocalContext.current).format(Date(line.measuredAt))
    val lastSeen = stringResource(
        if (DateUtils.isToday(line.measuredAt)) R.string.battery_last_seen else R.string.battery_last_seen_yesterday,
        time,
    )

    fun bud(letter: String, level: Int?, shown: String?): Pair<String, Color> {
        val lowBud = line.isLow(level)
        val text = buildString {
            append(letter).append(Nbsp).append(shown ?: unknown)
            if (lowBud) append(Nbsp).append(low)
        }
        val color = when {
            lowBud -> colors.error
            line.live && level != null -> colors.onSurface
            else -> colors.onSurfaceVariant
        }
        return text to color
    }

    val text = buildAnnotatedString {
        append(label)
        append("  ")
        listOf(bud(left, line.left, leftLevel), bud(right, line.right, rightLevel)).forEachIndexed { index, (part, color) ->
            if (index > 0) append(" · ")
            withStyle(SpanStyle(color = color, fontWeight = valueStyle.fontWeight, fontFeatureSettings = "tnum")) {
                append(part)
            }
        }
        if (!line.live) append(" · $lastSeen")
    }

    val leftDescription = line.left?.let {
        stringResource(if (line.isLow(it)) R.string.battery_left_low_description else R.string.battery_left_description, it)
    } ?: stringResource(R.string.battery_left_unknown_description)
    val rightDescription = line.right?.let {
        stringResource(if (line.isLow(it)) R.string.battery_right_low_description else R.string.battery_right_description, it)
    } ?: stringResource(R.string.battery_right_unknown_description)
    val description = if (line.live) {
        stringResource(R.string.battery_live_description, leftDescription, rightDescription)
    } else {
        stringResource(R.string.battery_last_known_description, lastSeen, leftDescription, rightDescription)
    }
    return text to description
}
