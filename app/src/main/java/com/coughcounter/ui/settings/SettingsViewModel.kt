package com.coughcounter.ui.settings

import androidx.lifecycle.ViewModel
import com.coughcounter.monitoring.AppPreferences
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject

/**
 * ViewModel for [SettingsScreen].
 *
 * Reads initial values from [AppPreferences] and writes back on every change.
 * Exposes [StateFlow]s so the Compose UI can collect them reactively.
 */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val prefs: AppPreferences,
) : ViewModel() {

    private val _scheduleEnabled = MutableStateFlow(prefs.scheduleEnabled)
    val scheduleEnabled: StateFlow<Boolean> = _scheduleEnabled.asStateFlow()

    private val _startHour = MutableStateFlow(prefs.scheduleStartHour)
    val startHour: StateFlow<Int> = _startHour.asStateFlow()

    private val _endHour = MutableStateFlow(prefs.scheduleEndHour)
    val endHour: StateFlow<Int> = _endHour.asStateFlow()

    private val _useVoiceRecognition = MutableStateFlow(prefs.useVoiceRecognition)
    val useVoiceRecognition: StateFlow<Boolean> = _useVoiceRecognition.asStateFlow()

    private val _detectionSound = MutableStateFlow(prefs.detectionSound)
    val detectionSound: StateFlow<String> = _detectionSound.asStateFlow()

    fun setScheduleEnabled(v: Boolean) {
        _scheduleEnabled.value = v
        prefs.scheduleEnabled = v
    }

    fun setStartHour(v: Int) {
        _startHour.value = v
        prefs.scheduleStartHour = v
    }

    fun setEndHour(v: Int) {
        _endHour.value = v
        prefs.scheduleEndHour = v
    }

    fun setUseVoiceRecognition(v: Boolean) {
        _useVoiceRecognition.value = v
        prefs.useVoiceRecognition = v
    }

    fun setDetectionSound(v: String) {
        _detectionSound.value = v
        prefs.detectionSound = v
    }
}
