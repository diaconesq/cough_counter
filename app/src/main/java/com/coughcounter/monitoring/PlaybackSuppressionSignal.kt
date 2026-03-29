package com.coughcounter.monitoring

import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Thread-safe flag shared between [MonitoringForegroundService] and [HistoryViewModel].
 *
 * While [isSuppressed] is `true` the monitoring pipeline discards detected events without
 * persisting them, preventing the app from detecting audio that it is itself playing back
 * (e.g. snippet clips in the History screen).
 */
@Singleton
class PlaybackSuppressionSignal @Inject constructor() {

    private val active = AtomicBoolean(false)

    /** `true` while an audio snippet is being played back by the app. */
    val isSuppressed: Boolean get() = active.get()

    /** Call when snippet playback starts. */
    fun suppress() { active.set(true) }

    /** Call when snippet playback ends, pauses, or is stopped. */
    fun resume() { active.set(false) }
}
