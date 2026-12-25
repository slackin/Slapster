package io.github.slackin.slapster.player

import android.os.SystemClock
import kotlin.time.Duration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface SleepSetting {
    data object Off : SleepSetting
    data object EndOfSong : SleepSetting

    /** [end] is in the time of [SystemClock.elapsedRealtime]. */
    data class At(val end: Long) : SleepSetting {
        val remainingMs get() = (end - SystemClock.elapsedRealtime()).coerceAtLeast(0)
    }
}

/** Set on the screen, and carried out by [PlaybackService]. */
class SleepTimer {
    private val _setting = MutableStateFlow<SleepSetting>(SleepSetting.Off)
    val setting = _setting.asStateFlow()

    fun stopIn(time: Duration) {
        _setting.value = SleepSetting.At(SystemClock.elapsedRealtime() + time.inWholeMilliseconds)
    }

    fun stopAfterSong() {
        _setting.value = SleepSetting.EndOfSong
    }

    fun turnOff() {
        _setting.value = SleepSetting.Off
    }
}
