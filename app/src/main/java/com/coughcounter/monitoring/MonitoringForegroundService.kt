package com.coughcounter.monitoring

import android.Manifest
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.content.ContextCompat
import com.coughcounter.data.model.CoughSource
import com.coughcounter.data.repository.CoughRepository
import com.coughcounter.detection.AudioCaptureEngine
import com.coughcounter.detection.DetectionCoordinator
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

        const val PREF_FILE = "monitoring_prefs"
        const val PREF_MONITORING_WAS_ACTIVE = "monitoring_was_active"
        const val PREF_BLOCKED_REASON = "blocked_reason"

        // Microphone recovery policy (reliability-policy.md §5.3)
        private const val MIC_RETRY_INTERVAL_MS = 30_000L
        private const val MIC_MAX_RETRIES = 10

        // Audio format constants for mic availability check
        private const val SAMPLE_RATE = 16_000
    }

    @Inject
    lateinit var repository: CoughRepository

    @Inject
    lateinit var stateHolder: MonitoringStateHolder

    @Inject
    lateinit var notificationManager: MonitoringNotificationManager

    @Inject
    lateinit var prefs: SharedPreferences

    // Detection pipeline components — created fresh each service start
    private var audioCaptureEngine: AudioCaptureEngine? = null
    private var detectionCoordinator: DetectionCoordinator? = null

    // Service-scoped coroutine scope: SupervisorJob so child failures don't cancel siblings
    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(serviceJob + Dispatchers.Default)

    // Tracks the active pipeline collection job so it can be cancelled independently
    private var pipelineJob: Job? = null
    private var recoveryJob: Job? = null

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
        }

        // null intent = START_STICKY restart by OS (reliability-policy.md §2.4)
        val startReason = if (intent?.action == ACTION_START) "user" else "restart"
        Log.d(TAG, "service_start reason=$startReason")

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
        val activeState = MonitoringState.Active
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
        cancelPipelineJob()
        val engine = AudioCaptureEngine()
        audioCaptureEngine = engine
        val coordinator = DetectionCoordinator(engine)
        detectionCoordinator = coordinator

        pipelineJob = serviceScope.launch {
            try {
                coordinator.detectionFlow().collect { event ->
                    repository.insertEvent(
                        detectedAtEpochMs = event.detectedAtMs,
                        source = CoughSource.AUTO,
                        confidence = event.confidence,
                        eventType = event.type,
                    )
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
            } catch (e: Exception) {
                // AudioRecord dead object or mic conflict at runtime
                Log.w(TAG, "microphone_lost errorCode=MICROPHONE_UNAVAILABLE: ${e.message}")
                handleMicLostDuringMonitoring()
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
                    stateHolder.updateState(MonitoringState.Active)
                    updateNotification(MonitoringState.Active)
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                MonitoringNotificationManager.NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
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
     */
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
            val probe = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf,
            )
            val initialized = probe.state == AudioRecord.STATE_INITIALIZED
            probe.release()
            initialized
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

    private fun cancelAllJobs() {
        cancelPipelineJob()
        cancelRecoveryJob()
        // Cancelling serviceJob cascades to all child coroutines, triggering AudioRecord.release()
        // in AudioCaptureEngine.audioFlow()'s finally block
        serviceScope.cancel()
    }

    // -----------------------------------------------------------------------
    // Public state accessor (for testing and service binding consumers)
    // -----------------------------------------------------------------------

    /** Exposes the shared state flow. Delegates to [MonitoringStateHolder]. */
    fun observeMonitoringState(): StateFlow<MonitoringState> = stateHolder.state
}

// -----------------------------------------------------------------------
// Extension: epoch timestamp from DetectionEvent
// -----------------------------------------------------------------------
// DetectionEvent uses floating-point stream-relative times; we derive an absolute
// epoch timestamp using System.currentTimeMillis() at the moment of persistence.
// This is the simplest correct approach — the service is the source of truth for
// wall-clock time, and DSP onset times are relative to the stream start.
private val com.coughcounter.detection.DetectionEvent.detectedAtMs: Long
    get() = System.currentTimeMillis()

