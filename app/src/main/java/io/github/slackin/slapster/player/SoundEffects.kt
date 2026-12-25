package io.github.slackin.slapster.player

import android.content.Context
import android.media.AudioManager
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

private const val IS_ON = "on"
private const val LEVELS = "levels"
private const val BASS = "bass"
private const val PRIORITY = 0

const val MAX_BASS = 1000

data class SoundState(
    /** False if this device has no equalizer that works. */
    val isSupported: Boolean = true,
    val isOn: Boolean = false,
    /** The middle of each band, in hertz. Empty until [SoundEffects.open] is called. */
    val bands: List<Int> = emptyList(),
    /** For each band, in hundredths of a decibel. */
    val levels: List<Int> = emptyList(),
    val range: IntRange = -1500..1500,
    val presets: List<String> = emptyList(),
    /** From 0 to [MAX_BASS]. */
    val bass: Int = 0,
)

/** The equalizer and bass boost that come with Android, for this app's player only. */
class SoundEffects(context: Context) {
    /** Ties the effects to the player. */
    val audioSession: Int = context.getSystemService(AudioManager::class.java).generateAudioSessionId()

    private val preferences = context.getSharedPreferences("sound", Context.MODE_PRIVATE)
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null

    private val _state = MutableStateFlow(SoundState(isOn = preferences.getBoolean(IS_ON, false)))
    val state = _state.asStateFlow()

    /** Sets up the effects if they are on, or if [evenIfOff], to show them on the screen. */
    fun open(evenIfOff: Boolean = false) {
        if (equalizer != null || !(_state.value.isOn || evenIfOff)) return
        val equalizer = effect { Equalizer(PRIORITY, audioSession) }
        if (equalizer == null || equalizer.numberOfBands <= 0) {
            _state.update { it.copy(isSupported = false) }
            return
        }
        this.equalizer = equalizer
        // Not every device has it. The equalizer works without.
        bassBoost = effect { BassBoost(PRIORITY, audioSession) }?.takeIf { it.strengthSupported }

        val count = equalizer.numberOfBands.toInt()
        val (lowest, highest) = equalizer.bandLevelRange
        val saved = preferences.getString(LEVELS, null)?.split(',')?.mapNotNull { it.toIntOrNull() }
        _state.update {
            it.copy(
                bands = (0 until count).map { band -> equalizer.getCenterFreq(band.toShort()) / 1000 },
                levels = saved?.takeIf { levels -> levels.size == count } ?: List(count) { 0 },
                range = lowest..highest,
                presets = (0 until equalizer.numberOfPresets).map { preset ->
                    // Some devices fill the rest of the name with zero characters.
                    equalizer.getPresetName(preset.toShort()).substringBefore('\u0000')
                },
                bass = preferences.getInt(BASS, 0),
            )
        }
        apply()
    }

    fun turnOn(isOn: Boolean) = change { it.copy(isOn = isOn) }

    fun setLevel(band: Int, level: Int) =
        change { it.copy(levels = it.levels.mapIndexed { i, old -> if (i == band) level else old }) }

    fun setBass(strength: Int) = change { it.copy(bass = strength) }

    fun usePreset(preset: Int) {
        val equalizer = equalizer ?: return
        effect { equalizer.usePreset(preset.toShort()) } ?: return
        change { state -> state.copy(levels = state.bands.indices.map { equalizer.getBandLevel(it.toShort()).toInt() }) }
    }

    fun release() {
        equalizer?.release()
        bassBoost?.release()
        equalizer = null
        bassBoost = null
    }

    private fun change(change: (SoundState) -> SoundState) {
        _state.update(change)
        val state = _state.value
        preferences.edit {
            putBoolean(IS_ON, state.isOn)
            putString(LEVELS, state.levels.joinToString(","))
            putInt(BASS, state.bass)
        }
        apply()
    }

    private fun apply() {
        val state = _state.value
        effect {
            equalizer?.let { equalizer ->
                state.levels.forEachIndexed { band, level -> equalizer.setBandLevel(band.toShort(), level.toShort()) }
                equalizer.enabled = state.isOn
            }
            bassBoost?.let {
                it.setStrength(state.bass.toShort())
                it.enabled = state.isOn && state.bass > 0
            }
        }
    }

    /** These fail with all sorts of exceptions, depending on the device. */
    private fun <T> effect(action: () -> T): T? = try {
        action()
    } catch (_: RuntimeException) {
        null
    }
}
