package io.github.slackin.slapster

import android.app.Application
import android.graphics.Bitmap
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Build
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.slackin.slapster.feedback.Feedback
import io.github.slackin.slapster.feedback.FeedbackDetails
import io.github.slackin.slapster.feedback.deviceName
import io.github.slackin.slapster.feedback.send
import io.github.slackin.slapster.feedback.toJpeg
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class FeedbackState(
    val isOpen: Boolean = false,
    /** Kept when the dialog is closed, so that shaking again doesn't lose it. */
    val message: String = "",
    val email: String = "",
    val screenshot: Bitmap? = null,
    val includesScreenshot: Boolean = true,
    /** What else is sent. */
    val details: FeedbackDetails? = null,
    val isSending: Boolean = false,
    @param:StringRes val error: Int? = null,
    /** To be thanked, once. */
    val wasSent: Boolean = false,
    /** Null if the device can't tell that it's shaken. */
    val opensWhenShaken: Boolean? = null,
)

/** Lets people write to Slapster's makers, by shaking the device or from the About page. */
class FeedbackViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as SlapsterApplication
    private val canFeelShaking =
        app.getSystemService(SensorManager::class.java).getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null

    private val _state = MutableStateFlow(
        FeedbackState(opensWhenShaken = if (canFeelShaking) app.settings.isShakingOn else null),
    )
    val state = _state.asStateFlow()

    fun open(screen: String, screenshot: Bitmap? = null) = _state.update {
        val details = FeedbackDetails(app.version, Build.VERSION.RELEASE, deviceName(), screen)
        if (it.isOpen) it else it.copy(isOpen = true, screenshot = screenshot, details = details, error = null)
    }

    fun close() = _state.update { if (it.isSending) it else it.copy(isOpen = false, screenshot = null) }

    fun write(message: String) = _state.update { it.copy(message = message) }

    fun writeEmail(email: String) = _state.update { it.copy(email = email, error = null) }

    fun includeScreenshot(isIncluded: Boolean) = _state.update { it.copy(includesScreenshot = isIncluded) }

    fun openWhenShaken(isOn: Boolean) {
        app.settings.isShakingOn = isOn
        _state.update { it.copy(opensWhenShaken = isOn) }
    }

    fun send() {
        val state = _state.value
        val details = state.details ?: return
        if (state.isSending || state.message.isBlank()) return
        _state.update { it.copy(isSending = true, error = null) }
        viewModelScope.launch {
            val error = withContext(Dispatchers.IO) {
                app.network.useForInternet()
                val screenshot = state.screenshot?.takeIf { state.includesScreenshot }?.toJpeg()
                Feedback(state.message.trim(), state.email.trim(), screenshot, details).send()
            }
            _state.update {
                if (error != null) {
                    it.copy(isSending = false, error = error)
                } else {
                    it.copy(isOpen = false, isSending = false, message = "", screenshot = null, wasSent = true)
                }
            }
        }
    }

    fun thanked() = _state.update { it.copy(wasSent = false) }
}
