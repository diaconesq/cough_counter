package com.coughcounter.monitoring

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Thin wrapper around [SharedPreferences] for app-level settings.
 *
 * Keys managed here:
 *  - `schedule_enabled`     — whether the monitoring schedule is active
 *  - `schedule_start_hour`  — hour (0–23) when monitoring should START (default 7)
 *  - `schedule_end_hour`    — hour (0–23) when monitoring should STOP  (default 23)
 *  - `use_voice_recognition`— A/B test: use VOICE_RECOGNITION audio source (default false)
 *  - `detection_sound`      — chime style on detection: "none"|"soft"|"chime"|"loud" (default "soft")
 */
@Singleton
class AppPreferences @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("cough_counter_prefs", Context.MODE_PRIVATE)

    var scheduleEnabled: Boolean
        get() = prefs.getBoolean("schedule_enabled", false)
        set(v) = prefs.edit().putBoolean("schedule_enabled", v).apply()

    /** 0–23 hour of day when monitoring should START. Default 7 (7 am). */
    var scheduleStartHour: Int
        get() = prefs.getInt("schedule_start_hour", 7)
        set(v) = prefs.edit().putInt("schedule_start_hour", v).apply()

    /** 0–23 hour of day when monitoring should STOP. Default 23 (11 pm). */
    var scheduleEndHour: Int
        get() = prefs.getInt("schedule_end_hour", 23)
        set(v) = prefs.edit().putInt("schedule_end_hour", v).apply()

    /** A/B test (Opt 8): when true, use VOICE_RECOGNITION audio source instead of MIC. */
    var useVoiceRecognition: Boolean
        get() = prefs.getBoolean("use_voice_recognition", false)
        set(v) = prefs.edit().putBoolean("use_voice_recognition", v).apply()

    /** True after the first-ever auto-start fires; prevents re-triggering on subsequent launches. */
    var hasAutoStarted: Boolean
        get() = prefs.getBoolean("has_auto_started", false)
        set(v) = prefs.edit().putBoolean("has_auto_started", v).apply()

    /**
     * Detection chime style. One of: "none", "soft", "chime", "loud".
     * Default "soft" — single pip at audible volume.
     */
    var detectionSound: String
        get() = prefs.getString("detection_sound", "soft") ?: "soft"
        set(v) = prefs.edit().putString("detection_sound", v).apply()

    /**
     * Returns true if the current wall-clock hour is within the configured monitoring schedule.
     * Always returns true when the schedule is disabled.
     *
     * Edge cases:
     *  - `startHour == endHour` → treat as always-on (not always-off).
     *  - Overnight schedule (e.g. 22–6): current hour ≥ start OR < end.
     */
    fun isWithinSchedule(): Boolean {
        if (!scheduleEnabled) return true
        val start = scheduleStartHour
        val end = scheduleEndHour
        if (start == end) return true   // degenerate: treat as always-on
        val current = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        return if (start < end) {
            current in start until end
        } else {
            // overnight: e.g. 22–6
            current >= start || current < end
        }
    }
}
