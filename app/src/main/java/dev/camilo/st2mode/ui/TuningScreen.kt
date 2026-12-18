package dev.camilo.st2mode.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.RadioButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import dev.camilo.st2mode.R
import dev.camilo.st2mode.ble.ClientState
import dev.camilo.st2mode.ble.DuskDspAuthor
import dev.camilo.st2mode.ble.EqPreset
import dev.camilo.st2mode.ui.common.FloatingScaffold
import dev.camilo.st2mode.ui.common.FloatingScreenHeader
import dev.camilo.st2mode.ui.common.ScreenGutter
import dev.camilo.st2mode.ui.common.SectionLabel
import dev.camilo.st2mode.ui.common.SegmentGroupGap
import dev.camilo.st2mode.ui.common.SegmentedGroup
import dev.camilo.st2mode.ui.common.SegmentedRow

/** The scrolling tuning list, for tests. */
const val TuningListTag = "tuning-list"

/** The recommendation leads; the earbuds' own presets follow in the official app's order. */
private val PresetOrder = listOf(EqPreset.DuskDsp, EqPreset.Reference, EqPreset.BassPlus, EqPreset.BassMinus)

/**
 * Earbud tuning, one level below Home. The selected row is the set the earbuds last reported,
 * so nothing is selected until the first report; rows are disabled while not connected.
 */
@Composable
internal fun TuningScreen(state: ClientState, onBack: () -> Unit, onEq: (EqPreset) -> Unit) {
    val list = rememberLazyListState()
    FloatingScaffold(
        topBar = { FloatingScreenHeader(stringResource(R.string.eq_section), stringResource(R.string.back), onBack) },
        topEdgeVisible = { list.canScrollBackward },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().testTag(TuningListTag),
            state = list,
            contentPadding = PaddingValues(
                start = ScreenGutter, end = ScreenGutter,
                top = padding.calculateTopPadding(),
                bottom = padding.calculateBottomPadding() + SegmentGroupGap,
            ),
        ) {
            item { SectionLabel(stringResource(R.string.eq_preset)) }
            item {
                SegmentedGroup(Modifier.selectableGroup()) {
                    PresetOrder.forEachIndexed { index, preset ->
                        val selected = state.ready && state.eqSet == preset.setId
                        SegmentedRow(
                            index, PresetOrder.size, stringResource(preset.label()),
                            supporting = if (preset == EqPreset.DuskDsp) stringResource(R.string.eq_recommended, DuskDspAuthor) else null,
                            enabled = state.ready,
                            selected = selected,
                            interaction = Modifier.selectable(selected = selected, enabled = state.ready,
                                role = Role.RadioButton) { onEq(preset) },
                            trailing = { RadioButton(selected = selected, onClick = null, enabled = state.ready) },
                        )
                    }
                }
            }
        }
    }
}

internal fun EqPreset.label(): Int = when (this) {
    EqPreset.Reference -> R.string.eq_reference
    EqPreset.BassPlus -> R.string.eq_bass_plus
    EqPreset.BassMinus -> R.string.eq_bass_minus
    EqPreset.DuskDsp -> R.string.eq_dusk_dsp
}
