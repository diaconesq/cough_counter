package com.coughcounter.monitoring

import android.Manifest
import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.content.ContextCompat
import com.coughcounter.data.audio.AudioSnippetManager
import com.coughcounter.data.audio.SnippetRetentionManager
import com.coughcounter.data.audio.WavWriter
import com.coughcounter.data.model.CoughSource
import com.coughcounter.data.repository.CoughRepository
import com.coughcounter.detection.AudioCaptureEngine
import com.coughcounter.detection.AudioSource
import com.coughcounter.detection.DetectionCoordinator
import com.coughcounter.detection.DetectionZone
import com.coughcounter.detection.FeatureExtractor
import com.coughcounter.domain.LatencyProbe
import com.coughcounter.notification.MonitoringNotificationManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import javax.inject.Inject

/**
 * Foreground service that orchestrates the continuous cough monitoring pipeline:
 *
 *   AudioCaptureEngine → DetectionCoordinator → CoughRepository.insertEvent()
 *
 * Lifecycle policy: reliability-policy.md §2
 * Blocked state policy: reliability-policy.md §3
 * Microphone conflict handling: reliability-policy.md §5
 * Privacy constraints: privacy-threat-model.md §1, §5
 *
 * START_STICKY guarantees the OS recreates this service after an unexpected kill.
 * On null-intent restart, all precondition checks are re-evaluated.
 */
@AndroidEntryPoint
class MonitoringForegroundService : Service() {

    companion object {
        private const val TAG = "MonitoringService"

        const val ACTION_START = "com.coughcounter.monitoring.ACTION_START"
        const val ACTION_STOP = "com.coughcounter.monitoring.ACTION_STOP"
        const val ACTION_AUTO_RESUME_BLOCKED =
            "com.coughcounter.monitoring.ACTION_AUTO_RESUME_BLOCKED"

        /** Sent by the UI to capture the last 30 seconds of audio as a potential missed cough. */
        const val ACTION_CAPTURE_MISSED_COUGH = "com.coughcounter.ACTION_CAPTURE_MISSED_COUGH"

        const val PREF_FILE = "monitoring_prefs"
        const val PREF_MONITORING_WAS_ACTIVE = "monitoring_was_active"
        const val PREF_BLOCKED_REASON = "blocked_reason"

        /**
         * Last known wall-clock time (epoch ms) at which the monitoring pipeline was running.
         * Updated when the pipeline starts and every [HEARTBEAT_INTERVAL_MS]. Used to estimate
         * the monitoring gap when a START_STICKY restart is detected.
         */
        const val PREF_LAST_RUNNING_TIME = "last_running_time_ms"

        // Microphone recovery policy (reliability-policy.md §5.3)
        private const val MIC_RETRY_INTERVAL_MS = 30_000L
        private const val MIC_MAX_RETRIES = 10

        // Heartbeat interval for keeping PREF_LAST_RUNNING_TIME fresh
        private const val HEARTBEAT_INTERVAL_MS = 60_000L

        // Audio format constants for mic availability check
        private const val SAMPLE_RATE = 8_000

        /** Capacity of the PCM ring buffer: 30 seconds × 8 000 samples/s. */
        private const val RING_BUFFER_CAPACITY_SAMPLES = 30 * 8_000    // 240 000

        /** Samples to capture per auto-detected event: 4 seconds × 8 000 samples/s. */
        private const val SNIPPET_CAPTURE_SAMPLES = 4 * 8_000           // 32 000

        // Pre-event quiet check — suppress detections when background was noisy
        private const val PRE_EVENT_CHECK_SAMPLES = 5 * SAMPLE_RATE    // read 5 s from ring buffer
        private const val PRE_EVENT_BACKGROUND_SAMPLES = 2 * SAMPLE_RATE  // oldest 2 s = pre-event background
        // Fraction of background samples that are "active" (above noise floor) to consider noisy
        private const val PRE_EVENT_NOISY_FRACTION = 0.45f
        // Linear amplitude threshold for "active" sample (≈ −33 dBFS for 16-bit audio)
        private const val PRE_EVENT_ACTIVE_AMPLITUDE = 1500

        /**
         * Returns `true` if [ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE] should be used
         * when calling [startForeground] for the given [state].
         *
         * On Android 14+ (API 34) the OS throws a [SecurityException] if
         * `startForeground(..., FOREGROUND_SERVICE_TYPE_MICROPHONE)` is called without
         * RECORD_AUDIO being granted. When the service enters the blocked state due to
         * [BlockedReason.PERMISSION_DENIED_AUDIO] the audio permission is by definition absent,
         * so we must omit the microphone service type and use
         * [ServiceInfo.FOREGROUND_SERVICE_TYPE_NONE] instead.
         *
         * Exposed as `internal` so unit tests can assert this decision without needing
         * Android instrumentation or Robolectric.
         */
        internal fun requiresMicrophoneServiceType(state: MonitoringState): Boolean =
            !(state is MonitoringState.Blocked &&
                state.reason == BlockedReason.PERMISSION_DENIED_AUDIO)
    }

    @Inject
    lateinit var repository: CoughRepository

    @Inject
    lateinit var stateHolder: MonitoringStateHolder

    @Inject
    lateinit var notificationManager: MonitoringNotificationManager

    @Inject
    lateinit var prefs: SharedPreferences

    @Inject
    lateinit var latencyProbeEmitter: LatencyProbeEmitter

    @Inject
    lateinit var recoveryEventEmitter: RecoveryEventEmitter

    @Inject
    lateinit var audioSnippetManager: AudioSnippetManager

    @Inject
    lateinit var missedCoughSignal: MissedCoughSignal

    @Inject
    lateinit var retentionManager: SnippetRetentionManager

    @Inject
    lateinit var playbackSuppression: PlaybackSuppressionSignal

    @Inject
    lateinit var appPreferences: AppPreferences

    // Detection pipeline components — created fresh each service start
    private var audioCaptureEngine: AudioCaptureEngine? = null
    private var detectionCoordinator: DetectionCoordinator? = null

    /**
     * AudioRecord is confirmed to initialise successfully. Set to `null` if allocation fails
     * with [OutOfMemoryError] (no-clip mode — detection continues, snippets are skipped).
     */
    @Volatile
    private var ringBuffer: PcmRingBuffer? = null

    // Service-scoped coroutine scope: SupervisorJob so child failures don't cancel siblings
    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(serviceJob + Dispatchers.Default)

    // Tracks the active pipeline collection job so it can be cancelled independently
    private var pipelineJob: Job? = null
    private var recoveryJob: Job? = null
    private var heartbeatJob: Job? = null
    private var scheduleResumeJob: Job? = null

    /**
     * Maps DetectionEvent.id → persisted CoughEvent.id for replacesId soft-delete deduplication.
     *
     * Declared at class level so the mapping survives pipeline restarts within a single service
     * lifetime. Cross-service-lifetime lookups are not possible: if the service is killed and
     * recreated by START_STICKY, any replacesId referencing an event from the prior lifetime will
     * be silently skipped (the soft-delete is a best-effort operation).
     */
    private val detectionIdToRepoId = HashMap<String, String>()

    // -----------------------------------------------------------------------
    // Lifecycle
    // -----------------------------------------------------------------------

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Entry point for all service starts.
     *
     * Returns [START_STICKY] unconditionally so the OS recreates this service after an
     * unexpected kill (reliability-policy.md §2.4).
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                Log.d(TAG, "service_stop reason=user")
                performCleanStop()
                return START_NOT_STICKY
            }
            ACTION_AUTO_RESUME_BLOCKED -> {
                handleAutoResumeBlocked()
                return START_STICKY
            }
            ACTION_CAPTURE_MISSED_COUGH -> {
                handleCaptureMissedCough()
                return START_STICKY
            }
        }

        // null intent = START_STICKY restart by OS (reliability-policy.md §2.4)
        val isOsRestart = intent == null || intent.action != ACTION_START
        val startReason = if (!isOsRestart) "user" else "restart"
        Log.d(TAG, "service_start reason=$startReason")

        // Recovery detection: if monitoring was active and this is an OS restart,
        // emit a RecoveryEvent so consumers can observe the gap.
        if (isOsRestart) {
            checkAndEmitRecovery()
        }

        // On explicit user-initiated start (ACTION_START), run the full retention prune so that
        // stale / excess clips are cleaned up at the beginning of each monitoring session.
        if (!isOsRestart) {
            serviceScope.launch(Dispatchers.IO) { retentionManager.prune() }
        }

        runPrechecksAndStartPipeline()
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        Log.d(TAG, "service_stop reason=destroy")
        cancelAllJobs()
    }

    // -----------------------------------------------------------------------
    // Precondition checks and pipeline startup (reliability-policy.md §2.2)
    // -----------------------------------------------------------------------

    private fun runPrechecksAndStartPipeline() {
        // Step 1: RECORD_AUDIO permission
        if (!hasRecordAudioPermission()) {
            Log.w(TAG, "blocked_entered errorCode=PERMISSION_DENIED_AUDIO")
            val blockedState = enterBlockedState(
                reason = BlockedReason.PERMISSION_DENIED_AUDIO,
                errorCode = "PERMISSION_DENIED_AUDIO",
                recoveryAction = RecoveryAction(
                    label = "Grant Permission",
                    deepLink = android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                ),
            )
            startForegroundNotification(blockedState)
            stopSelf()
            return
        }

        // Step 2: POST_NOTIFICATIONS permission (API 33+ only)
        if (Build.VERSION.SDK_INT >= 33 && !hasPostNotificationsPermission()) {
            Log.w(TAG, "blocked_entered errorCode=FOREGROUND_SERVICE_START_FAILED")
            val blockedState = enterBlockedState(
                reason = BlockedReason.FOREGROUND_SERVICE_START_FAILED,
                errorCode = "FOREGROUND_SERVICE_START_FAILED",
                recoveryAction = RecoveryAction(
                    label = "Check Notification Settings",
                    deepLink = android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                ),
            )
            startForegroundNotification(blockedState)
            stopSelf()
            return
        }

        // Step 3: Attempt AudioRecord initialisation
        if (!isMicrophoneAvailable()) {
            Log.w(TAG, "microphone_lost errorCode=MICROPHONE_UNAVAILABLE")
            val blockedState = enterBlockedState(
                reason = BlockedReason.MICROPHONE_UNAVAILABLE,
                errorCode = "MICROPHONE_UNAVAILABLE",
                recoveryAction = RecoveryAction(
                    label = "Close Other Audio Apps",
                    deepLink = null,
                ),
            )
            // Start the foreground notification so the service can remain alive for polling
            startForegroundNotification(blockedState)
            startMicrophoneRecoveryLoop()
            // Do NOT call stopSelf() — service stays alive to poll (reliability-policy.md §5.2)
            return
        }

        // Step 4: startForeground() with Active notification
        val activeState = MonitoringState.Active()
        try {
            startForegroundNotification(activeState)
        } catch (e: Exception) {
            Log.e(TAG, "blocked_entered errorCode=FOREGROUND_SERVICE_START_FAILED: ${e.message}")
            enterBlockedState(
                reason = BlockedReason.FOREGROUND_SERVICE_START_FAILED,
                errorCode = "FOREGROUND_SERVICE_START_FAILED",
                recoveryAction = RecoveryAction(
                    label = "Check Battery Settings",
                    deepLink = android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                ),
            )
            stopSelf()
            return
        }

        // Step 5: Mark active and begin monitoring loop
        stateHolder.updateState(activeState)
        prefs.edit().putBoolean(PREF_MONITORING_WAS_ACTIVE, true).apply()
        startMonitoringPipeline()
    }

    // -----------------------------------------------------------------------
    // Monitoring pipeline (reliability-policy.md §2)
    // -----------------------------------------------------------------------

    @Suppress("MissingPermission") // checked in runPrechecksAndStartPipeline step 1
    private fun startMonitoringPipeline() {
        // Opt 6: schedule check — if outside the monitoring window, defer and wait
        if (!appPreferences.isWithinSchedule()) {
            Log.d(TAG, "pipeline_deferred: outside monitoring schedule")
            scheduleResumeAlarm()
            return
        }

        cancelPipelineJob()
        cancelHeartbeatJob()

        val engine = AudioCaptureEngine()
        audioCaptureEngine = engine

        // Lazy-allocate the 30-second PCM ring buffer now that AudioRecord is confirmed available.
        // On OOM fall back to no-clip mode (detection continues; snippets are silently skipped).
        ringBuffer = try {
            PcmRingBuffer(RING_BUFFER_CAPACITY_SAMPLES)
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "PcmRingBuffer OOM — running in no-clip mode")
            null
        }

        // Wrap the capture engine with a ring-buffer tap so writes happen on the audio IO thread.
        val audioSource: AudioSource =
            ringBuffer?.let { RingBufferTapAudioSource(engine, it) } ?: engine

        // Opt 8: audio source A/B test — MIC (default) or VOICE_RECOGNITION
        val selectedAudioSource = if (appPreferences.useVoiceRecognition) {
            MediaRecorder.AudioSource.VOICE_RECOGNITION
        } else {
            MediaRecorder.AudioSource.MIC
        }

        // Create FeatureExtractor at service level so we can observe lastBufferWasSilent (Opt 7)
        val featureExtractor = FeatureExtractor()
        val coordinator = DetectionCoordinator(audioSource, featureExtractor)
        detectionCoordinator = coordinator

        // Record the start time so restart recovery can estimate the gap
        val startTimeMs = System.currentTimeMillis()
        prefs.edit().putLong(PREF_LAST_RUNNING_TIME, startTimeMs).apply()

        // Heartbeat: keep PREF_LAST_RUNNING_TIME fresh for accurate gap estimation on restart
        heartbeatJob = serviceScope.launch {
            while (isActive) {
                delay(HEARTBEAT_INTERVAL_MS)
                prefs.edit().putLong(PREF_LAST_RUNNING_TIME, System.currentTimeMillis()).apply()
            }
        }

        // Opt 7: thread-priority management — lower priority after sustained silence
        var consecutiveSilentBuffers = 0
        val silencePriorityThreshold = 25  // ~5 s at 50 buffers/sec (8 kHz / 160 samples)

        // Ambient noise gate: rolling window tracks fraction of non-silent frames
        val noiseWindowSize = 150          // 3 s at 20 ms/frame (faster response)
        val noisyTriggerFraction = 0.60f   // >60% non-silent → suppress (was 75%, too strict)
        val noisyRecoverFraction = 0.30f   // <30% non-silent → resume
        val noiseWindow = ArrayDeque<Boolean>(noiseWindowSize)
        val isAmbientNoisyRef = java.util.concurrent.atomic.AtomicBoolean(false)
        var quietRecoveryFrames = 0
        val quietRecoveryThreshold = 750  // 15 s at ~20 ms/frame

        // Map from DetectionEvent.id → persisted CoughEvent.id for replacesId deduplication
        // (class-level field; retained across pipeline restarts within this service lifetime)

        pipelineJob = serviceScope.launch {
            // Opt 6: schedule watcher — stop pipeline if schedule window closes
            val scheduleWatcherJob = launch {
                while (isActive) {
                    delay(5 * 60 * 1000L) // check every 5 min
                    if (!appPreferences.isWithinSchedule()) {
                        Log.d(TAG, "pipeline_stopped: outside monitoring schedule")
                        cancelPipelineJob()
                        scheduleResumeAlarm()
                        break
                    }
                }
            }

            try {
                coordinator.detectionFlow(
                    audioSource = selectedAudioSource,
                    onBufferProcessed = { wasSilent ->
                        // Opt 7: adjust thread priority after sustained silence
                        if (wasSilent) {
                            consecutiveSilentBuffers++
                            if (consecutiveSilentBuffers == silencePriorityThreshold) {
                                android.os.Process.setThreadPriority(
                                    android.os.Process.THREAD_PRIORITY_BACKGROUND,
                                )
                            }
                        } else {
                            if (consecutiveSilentBuffers >= silencePriorityThreshold) {
                                android.os.Process.setThreadPriority(
                                    android.os.Process.THREAD_PRIORITY_DEFAULT,
                                )
                            }
                            consecutiveSilentBuffers = 0
                        }

                        // Ambient noise gate: rolling window of non-silent frames
                        if (noiseWindow.size >= noiseWindowSize) noiseWindow.removeFirst()
                        noiseWindow.addLast(!wasSilent)
                        if (noiseWindow.size >= 50) { // need ≥ 1 s before judging (was 100 = 2 s)
                            val noisyFraction = noiseWindow.count { it }.toFloat() / noiseWindow.size
                            if (isAmbientNoisyRef.get()) {
                                // Recovery path: require sustained quiet for 15 s before re-enabling
                                if (noisyFraction <= noisyRecoverFraction) {
                                    quietRecoveryFrames++
                                    if (quietRecoveryFrames >= quietRecoveryThreshold) {
                                        isAmbientNoisyRef.set(false)
                                        quietRecoveryFrames = 0
                                        serviceScope.launch {
                                            stateHolder.updateState(MonitoringState.Active(ambientNoisy = false))
                                        }
                                    }
                                } else {
                                    quietRecoveryFrames = 0  // noise came back — reset the quiet counter
                                }
                            } else {
                                quietRecoveryFrames = 0
                                if (noisyFraction > noisyTriggerFraction) {
                                    isAmbientNoisyRef.set(true)
                                    serviceScope.launch {
                                        stateHolder.updateState(MonitoringState.Active(ambientNoisy = true))
                                    }
                                }
                            }
                        }
                    },
                ).collect { event ->
                    val detectedAtMs = System.currentTimeMillis()

                    // Discard detections while the app is playing back a snippet clip so the
                    // microphone doesn't pick up the speaker output as a real cough.
                    if (playbackSuppression.isSuppressed) return@collect

                    // Zone gate: only ACCEPT-zone events (confidence ≥ 0.65); REVIEW events
                    // (0.45–0.65) are borderline and contribute the majority of false positives.
                    if (event.zone != DetectionZone.ACCEPT) return@collect

                    // External audio gate: phone actively playing music/podcasts/navigation → self-noise FP.
                    val audioMgr = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    if (audioMgr.isMusicActive) return@collect

                    // Ambient noise gate: sustained loud environment → suppress until quiet.
                    if (isAmbientNoisyRef.get()) return@collect

                    // Pre-event quiet check: suppress FPs that occur in sustained noisy background
                    val rb = ringBuffer
                    if (rb != null) {
                        val recentSamples = rb.readLast(PRE_EVENT_CHECK_SAMPLES)
                        if (recentSamples.size >= PRE_EVENT_BACKGROUND_SAMPLES) {
                            val backgroundSamples = recentSamples.copyOfRange(0, PRE_EVENT_BACKGROUND_SAMPLES)
                            val activeFraction = backgroundSamples.count { kotlin.math.abs(it.toInt()) > PRE_EVENT_ACTIVE_AMPLITUDE }.toFloat() / backgroundSamples.size
                            if (activeFraction > PRE_EVENT_NOISY_FRACTION) {
                                Log.d(TAG, "pre_event_gate: suppressed event (background active=${"%.2f".format(activeFraction)})")
                                return@collect
                            }
                        }
                    }

                    // replacesId deduplication: soft-delete the superseded event before inserting
                    val replacesId = event.replacesId
                    if (replacesId != null) {
                        val originalRepoId = detectionIdToRepoId[replacesId]
                        if (originalRepoId != null) {
                            repository.softDeleteEvent(originalRepoId)
                                .onFailure { e ->
                                    Log.w(TAG, "replacesId soft-delete failed for $originalRepoId: ${e.message}")
                                }
                        }
                    }

                    // Insert the (new or merged) event
                    val result = repository.insertEvent(
                        detectedAtEpochMs = detectedAtMs,
                        source = CoughSource.AUTO,
                        confidence = event.confidence,
                        eventType = event.type,
                    )

                    result.onSuccess { coughEvent ->
                        // Track detection→repo ID mapping for future replacesId lookups
                        detectionIdToRepoId[event.id] = coughEvent.id

                        // Emit latency probe — daily_counts.updated_at_epoch_ms is set to the
                        // same `:nowMs` as cough_events.updated_at_epoch_ms in the same
                        // transaction (event-daily-contract.md §3.1), so both probe timestamps
                        // are equal to coughEvent.updatedAtEpochMs.
                        val persistedAtMs = coughEvent.updatedAtEpochMs
                        latencyProbeEmitter.tryEmit(
                            LatencyProbe(
                                eventId = event.id,
                                detectedAtEpochMs = detectedAtMs,
                                persistedAtEpochMs = persistedAtMs,
                                dailyCountUpdatedAtEpochMs = persistedAtMs,
                            )
                        )

                        // Fire-and-forget: capture 4-second PCM snippet from ring buffer.
                        // Wait 2 s before reading so the ring buffer accumulates 2 s of
                        // post-cough audio, yielding ~2 s pre-cough + ~2 s post-cough.
                        val rb = ringBuffer
                        if (rb != null) {
                            serviceScope.launch(Dispatchers.IO) {
                                delay(2_000L)
                                val samples = rb.readLast(SNIPPET_CAPTURE_SAMPLES)
                                val path = audioSnippetManager.writeClip(
                                    eventId = coughEvent.detectedAtEpochMs,
                                    samples = samples,
                                )
                                if (path != null) {
                                    repository.updateEventSnippetPath(coughEvent.id, path)
                                    retentionManager.pruneIfOverLimit()
                                }
                            }
                        }

                        // Audible chime on every accepted detection event
                        playDetectionChime()
                    }
                    result.onFailure { e ->
                        Log.w(TAG, "insertEvent failed for detection ${event.id}: ${e.message}")
                    }
                }
            } catch (e: SecurityException) {
                // RECORD_AUDIO revoked at runtime
                Log.w(TAG, "blocked_entered errorCode=PERMISSION_DENIED_AUDIO (runtime revoke)")
                enterBlockedState(
                    reason = BlockedReason.PERMISSION_DENIED_AUDIO,
                    errorCode = "PERMISSION_DENIED_AUDIO",
                    recoveryAction = RecoveryAction(
                        label = "Grant Permission",
                        deepLink = android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    ),
                )
                updateNotification(stateHolder.state.value)
                stopSelf()
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Pipeline was cancelled intentionally (user pressed Stop or service is shutting
                // down). This is NOT a mic error — do not enter blocked state.
                throw e
            } catch (e: Exception) {
                // AudioRecord dead object or mic conflict at runtime
                Log.w(TAG, "microphone_lost errorCode=MICROPHONE_UNAVAILABLE: ${e.message}")
                handleMicLostDuringMonitoring()
            } finally {
                // Opt 7: restore normal thread priority when pipeline stops
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DEFAULT)
                scheduleWatcherJob.cancel()
            }
        }
    }

    /**
     * Opt 6: polls every 5 minutes and calls [runPrechecksAndStartPipeline] once the
     * monitoring schedule allows resumption. Any previously pending schedule-resume job is
     * cancelled before launching a new one.
     */
    private fun scheduleResumeAlarm() {
        scheduleResumeJob?.cancel()
        scheduleResumeJob = serviceScope.launch {
            while (isActive) {
                delay(5 * 60 * 1000L)
                if (appPreferences.isWithinSchedule()) {
                    Log.d(TAG, "schedule_resume: within window, restarting pipeline")
                    runPrechecksAndStartPipeline()
                    break
                }
            }
        }
    }

    // -----------------------------------------------------------------------
    // Microphone recovery (reliability-policy.md §5)
    // -----------------------------------------------------------------------

    private fun handleMicLostDuringMonitoring() {
        cancelPipelineJob()
        val blockedState = enterBlockedState(
            reason = BlockedReason.MICROPHONE_UNAVAILABLE,
            errorCode = "MICROPHONE_UNAVAILABLE",
            recoveryAction = RecoveryAction(
                label = "Close Other Audio Apps",
                deepLink = null,
            ),
        )
        updateNotification(blockedState)
        startMicrophoneRecoveryLoop()
    }

    private fun startMicrophoneRecoveryLoop() {
        cancelRecoveryJob()
        recoveryJob = serviceScope.launch {
            var retries = 0
            while (isActive && retries < MIC_MAX_RETRIES) {
                delay(MIC_RETRY_INTERVAL_MS)
                if (!isActive) break

                if (isMicrophoneAvailable()) {
                    Log.d(TAG, "microphone_recovered after retries=$retries")
                    // Re-check RECORD_AUDIO (could have been revoked during outage)
                    if (!hasRecordAudioPermission()) {
                        enterBlockedState(
                            reason = BlockedReason.PERMISSION_DENIED_AUDIO,
                            errorCode = "PERMISSION_DENIED_AUDIO",
                            recoveryAction = RecoveryAction(
                                label = "Grant Permission",
                                deepLink = android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            ),
                        )
                        updateNotification(stateHolder.state.value)
                        stopSelf()
                        return@launch
                    }
                    stateHolder.updateState(MonitoringState.Active())
                    updateNotification(MonitoringState.Active())
                    prefs.edit().putBoolean(PREF_MONITORING_WAS_ACTIVE, true).apply()
                    Log.d(TAG, "blocked_exited")
                    startMonitoringPipeline()
                    return@launch
                }
                retries++
            }

            if (retries >= MIC_MAX_RETRIES) {
                // Transition to full blocked state after exhausting retries (§5.2)
                Log.w(TAG, "blocked_entered max retries exhausted errorCode=MICROPHONE_UNAVAILABLE")
                val fullBlocked = enterBlockedState(
                    reason = BlockedReason.MICROPHONE_UNAVAILABLE,
                    errorCode = "MICROPHONE_UNAVAILABLE",
                    recoveryAction = RecoveryAction(
                        label = "Retry",
                        deepLink = null,
                    ),
                )
                updateNotification(fullBlocked)
            }
        }
    }

    // -----------------------------------------------------------------------
    // Blocked state (reliability-policy.md §3)
    // -----------------------------------------------------------------------

    /**
     * Transitions to [MonitoringState.Blocked], persists the reason across process death, and
     * updates the persistent notification. Returns the new state for convenience.
     *
     * Per §3.3: AudioRecord must be released in all blocked state transitions.
     */
    private fun enterBlockedState(
        reason: BlockedReason,
        errorCode: String,
        recoveryAction: RecoveryAction,
    ): MonitoringState.Blocked {
        cancelPipelineJob() // stops AudioRecord via flow finally-block
        val blocked = MonitoringState.Blocked(reason, errorCode, recoveryAction)
        stateHolder.updateState(blocked)
        // Persist blocked reason so it can be re-surfaced after process death (§3.3)
        prefs.edit().putString(PREF_BLOCKED_REASON, reason.name).apply()
        return blocked
    }

    // -----------------------------------------------------------------------
    // Boot auto-resume blocked handler
    // -----------------------------------------------------------------------

    private fun handleAutoResumeBlocked() {
        Log.w(TAG, "boot_recovery_attempted success=false")
        val blocked = enterBlockedState(
            reason = BlockedReason.AUTO_RESUME_BLOCKED,
            errorCode = "AUTO_RESUME_BLOCKED",
            recoveryAction = RecoveryAction(
                label = "Resume Monitoring",
                deepLink = null,
            ),
        )
        // Show notification so the user is informed even without opening the app
        startForegroundNotification(blocked)
    }

    // -----------------------------------------------------------------------
    // Clean stop (reliability-policy.md §2.6)
    // -----------------------------------------------------------------------

    private fun performCleanStop() {
        // Write false BEFORE stopping so BOOT_COMPLETED does not auto-resume (§2.5)
        prefs.edit()
            .putBoolean(PREF_MONITORING_WAS_ACTIVE, false)
            .remove(PREF_BLOCKED_REASON)
            .apply()
        stateHolder.updateState(MonitoringState.Stopped)
        cancelAllJobs() // releases AudioRecord via flow finally-block
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    // -----------------------------------------------------------------------
    // Foreground notification helpers
    // -----------------------------------------------------------------------

    private fun startForegroundNotification(state: MonitoringState) {
        val notification = notificationManager.buildNotification(state)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Android 14+ throws SecurityException if FOREGROUND_SERVICE_TYPE_MICROPHONE is used
            // without RECORD_AUDIO being granted. When the service is in PERMISSION_DENIED_AUDIO
            // blocked state the permission is absent by definition, so use TYPE_NONE instead so
            // the blocked-state notification can still be posted safely.
            val serviceType = if (requiresMicrophoneServiceType(state)) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                0 // FOREGROUND_SERVICE_TYPE_NONE equivalent; avoids deprecated constant
            }
            startForeground(
                MonitoringNotificationManager.NOTIFICATION_ID,
                notification,
                serviceType,
            )
        } else {
            startForeground(MonitoringNotificationManager.NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(state: MonitoringState) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE)
            as android.app.NotificationManager
        manager.notify(
            MonitoringNotificationManager.NOTIFICATION_ID,
            notificationManager.buildNotification(state),
        )
    }

    // -----------------------------------------------------------------------
    // Permission checks
    // -----------------------------------------------------------------------

    private fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun hasPostNotificationsPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= 33) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    // -----------------------------------------------------------------------
    // Microphone availability probe (reliability-policy.md §2.2, §5.1)
    // -----------------------------------------------------------------------

    /**
     * Attempts to initialise a minimal [AudioRecord] to verify the microphone is accessible.
     * Releases the [AudioRecord] immediately after the check.
     * Returns `true` if the mic is available.
     *
     * The RECORD_AUDIO permission is verified by the caller before this method is ever reached,
     * so suppressing the lint MissingPermission warning here is safe.
     */
    @SuppressLint("MissingPermission")
    private fun isMicrophoneAvailable(): Boolean {
        return try {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBuf == AudioRecord.ERROR_BAD_VALUE || minBuf == AudioRecord.ERROR) {
                return false
            }
            val probeSource = if (appPreferences.useVoiceRecognition) {
                MediaRecorder.AudioSource.VOICE_RECOGNITION
            } else {
                MediaRecorder.AudioSource.MIC
            }
            val probe = AudioRecord(
                probeSource,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf,
            )
            try {
                probe.state == AudioRecord.STATE_INITIALIZED
            } finally {
                probe.release()
            }
        } catch (e: Exception) {
            false
        }
    }

    // -----------------------------------------------------------------------
    // Job lifecycle helpers
    // -----------------------------------------------------------------------

    private fun cancelPipelineJob() {
        pipelineJob?.cancel()
        pipelineJob = null
    }

    private fun cancelRecoveryJob() {
        recoveryJob?.cancel()
        recoveryJob = null
    }

    private fun cancelHeartbeatJob() {
        heartbeatJob?.cancel()
        heartbeatJob = null
    }

    private fun cancelScheduleResumeJob() {
        scheduleResumeJob?.cancel()
        scheduleResumeJob = null
    }

    private fun cancelAllJobs() {
        cancelPipelineJob()
        cancelRecoveryJob()
        cancelHeartbeatJob()
        cancelScheduleResumeJob()
        // Cancelling serviceJob cascades to all child coroutines, triggering AudioRecord.release()
        // in AudioCaptureEngine.audioFlow()'s finally block
        serviceScope.cancel()
    }

    // -----------------------------------------------------------------------
    // Public state accessor (for testing and service binding consumers)
    // -----------------------------------------------------------------------

    /** Exposes the shared state flow. Delegates to [MonitoringStateHolder]. */
    fun observeMonitoringState(): StateFlow<MonitoringState> = stateHolder.state

    // -----------------------------------------------------------------------
    // Recovery detection (START_STICKY restart gap estimation)
    // -----------------------------------------------------------------------

    /**
     * Checks if monitoring was active before a process kill (via [PREF_MONITORING_WAS_ACTIVE])
     * and, if so, emits a [RecoveryEvent] with the estimated gap.
     *
     * `internal` so integration tests can call this directly without starting the full service.
     */
    internal fun checkAndEmitRecovery(nowMs: Long = System.currentTimeMillis()) {
        val wasActive = prefs.getBoolean(PREF_MONITORING_WAS_ACTIVE, false)
        if (!wasActive) return

        val lastRunningMs = prefs.getLong(PREF_LAST_RUNNING_TIME, nowMs)
        val estimatedGapMs = maxOf(0L, nowMs - lastRunningMs)
        Log.d(TAG, "service_recovery_detected estimatedGapMs=$estimatedGapMs")
        recoveryEventEmitter.tryEmit(
            RecoveryEvent(restartedAtMs = nowMs, estimatedGapMs = estimatedGapMs)
        )
    }

    // -----------------------------------------------------------------------
    // Detection chime
    // -----------------------------------------------------------------------

    /**
     * Plays a short subtle pip after each accepted detection event.
     *
     * Uses [ToneGenerator] on [AudioManager.STREAM_NOTIFICATION] — lighter than MediaPlayer.
     * Silent when the device is in [AudioManager.RINGER_MODE_SILENT].
     * Volume 45/100 and 80 ms duration keep it unobtrusive.
     */
    private fun playDetectionChime() {
        val sound = appPreferences.detectionSound
        if (sound == "none") return
        try {
            val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (audioManager.ringerMode == AudioManager.RINGER_MODE_SILENT) return
            val (tone, volume, durationMs) = when (sound) {
                "soft"  -> Triple(ToneGenerator.TONE_SUP_PIP,        85,  120)
                "chime" -> Triple(ToneGenerator.TONE_PROP_BEEP2,     90,  350)
                "loud"  -> Triple(ToneGenerator.TONE_CDMA_ONE_MIN_BEEP, 100, 300)
                else    -> Triple(ToneGenerator.TONE_SUP_PIP,        85,  120)
            }
            val toneGen = ToneGenerator(AudioManager.STREAM_RING, volume)
            toneGen.startTone(tone, durationMs)
            serviceScope.launch {
                delay((durationMs + 150).toLong())
                toneGen.release()
            }
        } catch (e: Exception) {
            Log.w(TAG, "playDetectionChime failed: ${e.message}")
        }
    }

    // -----------------------------------------------------------------------
    // Missed-cough capture (ACTION_CAPTURE_MISSED_COUGH)
    // -----------------------------------------------------------------------

    /**
     * Handles [ACTION_CAPTURE_MISSED_COUGH]: reads the full 30-second ring buffer, writes it to
     * `filesDir/snippets/missed_cough_pending.wav`, then signals the UI via [MissedCoughSignal].
     *
     * No-op (with debug log) when the ring buffer is null (OOM / pipeline not running).
     */
    private fun handleCaptureMissedCough() {
        val rb = ringBuffer
        if (rb == null) {
            Log.d(TAG, "handleCaptureMissedCough: ring buffer unavailable — skipped")
            return
        }
        serviceScope.launch(Dispatchers.IO) {
            val actual = rb.readLast(RING_BUFFER_CAPACITY_SAMPLES)
            // If monitoring just started the ring buffer may not be full yet.
            // Prepend silence so the WAV is always exactly 30 s, keeping the real audio
            // at the end (correct temporal order) and letting FnCaptureViewModel's
            // 30-s-based position math work correctly in all cases.
            val samples = if (actual.size < RING_BUFFER_CAPACITY_SAMPLES) {
                ShortArray(RING_BUFFER_CAPACITY_SAMPLES).also {
                    actual.copyInto(it, destinationOffset = RING_BUFFER_CAPACITY_SAMPLES - actual.size)
                }
            } else {
                actual
            }
            val outFile = File(filesDir, "snippets/missed_cough_pending.wav")
            outFile.parentFile?.mkdirs()
            if (WavWriter.write(samples, outFile, SAMPLE_RATE)) {
                Log.d(TAG, "handleCaptureMissedCough: wrote ${samples.size} samples → ${outFile.absolutePath}")
                missedCoughSignal.emit(outFile.absolutePath)
            } else {
                Log.w(TAG, "handleCaptureMissedCough: WavWriter failed")
            }
        }
    }
}
