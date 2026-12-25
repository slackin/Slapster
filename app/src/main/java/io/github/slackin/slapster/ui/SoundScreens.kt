package io.github.slackin.slapster.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.slackin.slapster.R
import io.github.slackin.slapster.player.MAX_BASS
import io.github.slackin.slapster.player.SleepSetting
import io.github.slackin.slapster.player.SleepTimer
import io.github.slackin.slapster.player.SoundEffects
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.delay

private val sleepMinutes = listOf(15, 30, 45, 60, 90)

@Composable
fun Equalizer(effects: SoundEffects) {
    val state by effects.state.collectAsStateWithLifecycle()
    LaunchedEffect(effects) { effects.open(evenIfOff = true) }
    if (!state.isSupported) {
        Message(stringResource(R.string.no_equalizer))
        return
    }
    LazyColumn {
        item(key = "on") {
            Row(
                Modifier.fillMaxWidth()
                    .toggleable(state.isOn, role = Role.Switch, onValueChange = effects::turnOn)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.use_equalizer))
                Switch(state.isOn, onCheckedChange = null)
            }
        }
        item(key = "presets") {
            LazyRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(state.presets) { index, name ->
                    AssistChip({ effects.usePreset(index) }, { Text(name) }, enabled = state.isOn)
                }
            }
        }
        itemsIndexed(state.bands) { band, hertz ->
            val level = state.levels[band]
            Level(
                label = if (hertz < 1000) "$hertz Hz" else "%.4s kHz".format(hertz / 1000f).replace(".0 ", " "),
                value = (if (level > 99) "+" else "") + "${level / 100} dB",
                position = level.toFloat(),
                range = state.range.first.toFloat()..state.range.last.toFloat(),
                isOn = state.isOn,
                onChange = { effects.setLevel(band, it.toInt()) },
            )
        }
        item(key = "bass") {
            Level(
                label = stringResource(R.string.bass),
                value = "${state.bass * 100 / MAX_BASS}%",
                position = state.bass.toFloat(),
                range = 0f..MAX_BASS.toFloat(),
                isOn = state.isOn,
                onChange = { effects.setBass(it.toInt()) },
            )
        }
    }
}

@Composable
private fun Level(
    label: String,
    value: String,
    position: Float,
    range: ClosedFloatingPointRange<Float>,
    isOn: Boolean,
    onChange: (Float) -> Unit,
) {
    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(64.dp), style = MaterialTheme.typography.bodySmall)
        Slider(position, onChange, Modifier.weight(1f), enabled = isOn, valueRange = range)
        Text(value, Modifier.width(56.dp), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.End)
    }
}

/** "Stops in 14 min", or null if the timer is off. */
@Composable
fun sleepLabel(timer: SleepTimer): String? {
    val setting by timer.setting.collectAsStateWithLifecycle()
    return when (val current = setting) {
        SleepSetting.Off -> null
        SleepSetting.EndOfSong -> stringResource(R.string.stops_after_song)
        is SleepSetting.At -> {
            val minutes by produceState(current.minutesLeft(), current) {
                while (true) {
                    value = current.minutesLeft()
                    delay(10_000)
                }
            }
            pluralStringResource(R.plurals.stops_in, minutes, minutes)
        }
    }
}

private fun SleepSetting.At.minutesLeft() = ((remainingMs + 59_999) / 60_000).toInt()

@Composable
fun SleepTimerDialog(timer: SleepTimer, onClose: () -> Unit) {
    val setting by timer.setting.collectAsStateWithLifecycle()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.sleep_timer)) },
        text = {
            LazyColumn {
                items(sleepMinutes) { minutes ->
                    Choice(pluralStringResource(R.plurals.minutes, minutes, minutes)) {
                        timer.stopIn(minutes.minutes)
                        onClose()
                    }
                }
                item {
                    Choice(stringResource(R.string.end_of_song)) {
                        timer.stopAfterSong()
                        onClose()
                    }
                }
            }
        },
        confirmButton = {
            if (setting != SleepSetting.Off) {
                TextButton({
                    timer.turnOff()
                    onClose()
                }) { Text(stringResource(R.string.turn_off)) }
            }
        },
        dismissButton = { TextButton(onClose) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun Choice(text: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp)) { Text(text) }
}
