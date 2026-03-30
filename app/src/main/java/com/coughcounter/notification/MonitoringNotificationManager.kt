package com.coughcounter.notification

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.coughcounter.monitoring.BlockedReason
import com.coughcounter.monitoring.MonitoringForegroundService
import com.coughcounter.monitoring.MonitoringState
import com.coughcounter.ui.MainActivity
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages the persistent foreground-service notification for [MonitoringForegroundService].
 *
 * Per api-level-matrix.md:
 *  - Notification channel is mandatory (API 26+, which is our minSdk).
 *  - [NotificationCompat.Builder] is used for all API levels.
 *  - POST_NOTIFICATIONS is only required on API 33+; on API ≤ 32 channel creation is sufficient.
 *  - [NotificationCompat.Builder.setOngoing] prevents user dismissal while service is live.
 *
 * Per reliability-policy.md §3.1: silent monitoring failure is prohibited — the notification
 * MUST reflect the blocked state whenever monitoring cannot run.
 *
 * Per privacy-threat-model.md §5: no audio data or health event payloads in notification text.
 */
@Singleton
class MonitoringNotificationManager @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    companion object {
        const val CHANNEL_ID = "cough_monitor"
        const val NOTIFICATION_ID = 1001

        // Deep-link to app settings for PERMISSION_DENIED_AUDIO recovery
        const val SETTINGS_DEEP_LINK =
            "android.settings.APPLICATION_DETAILS_SETTINGS"
    }

    init {
        createNotificationChannel()
    }

    // -----------------------------------------------------------------------
    // Channel setup
    // -----------------------------------------------------------------------

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Cough Monitoring Status",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Persistent notification shown while cough monitoring is active."
            setShowBadge(false)
        }
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(channel)
    }

    // -----------------------------------------------------------------------
    // Notification construction
    // -----------------------------------------------------------------------

    /**
     * Builds a [Notification] that reflects the given [state].
     *
     *  - [MonitoringState.Active]  → mic icon, "Monitoring active — tap to open"
     *  - [MonitoringState.Blocked] → alert icon, reason text + recovery action button
     *  - [MonitoringState.Stopped] → "Monitoring stopped"
     */
    fun buildNotification(state: MonitoringState): Notification {
        val content = buildContent(state)
        val mainIntent = mainActivityPendingIntent()

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(content.iconRes)
            .setContentTitle(content.title)
            .setContentText(content.text)
            .setContentIntent(mainIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

        // Add "I Just Coughed" action button for active monitoring state
        if (state is MonitoringState.Active) {
            builder.addAction(
                android.R.drawable.ic_btn_speak_now,
                "I Just Coughed",
                fnCaptureActionPendingIntent(),
            )
        }

        // Add action button for blocked states with a recovery deep-link
        if (state is MonitoringState.Blocked && content.actionLabel != null) {
            val actionIntent = buildActionPendingIntent(state)
            if (actionIntent != null) {
                builder.addAction(
                    android.R.drawable.ic_menu_manage,
                    content.actionLabel,
                    actionIntent,
                )
            }
        }

        return builder.build()
    }

    // -----------------------------------------------------------------------
    // Content extraction (also exposed for unit testing)
    // -----------------------------------------------------------------------

    /** Pure function: maps [MonitoringState] to displayable notification content. */
    fun buildContent(state: MonitoringState): NotificationContent =
        when (state) {
            is MonitoringState.Active -> NotificationContent(
                title = "Cough monitoring active",
                text = "Monitoring active — tap to open",
                iconRes = android.R.drawable.ic_btn_speak_now,
                actionLabel = null,
            )
            is MonitoringState.Blocked -> NotificationContent(
                title = "Monitoring blocked",
                text = blockedText(state.reason),
                iconRes = android.R.drawable.ic_dialog_alert,
                actionLabel = state.recoveryAction.label,
            )
            is MonitoringState.Stopped -> NotificationContent(
                title = "Cough monitoring stopped",
                text = "Tap to resume monitoring",
                iconRes = android.R.drawable.ic_media_pause,
                actionLabel = null,
            )
        }

    /**
     * Returns a human-readable description for each [BlockedReason].
     * No health event payloads — only status text (privacy-threat-model.md THREAT-02).
     */
    private fun blockedText(reason: BlockedReason): String = when (reason) {
        BlockedReason.PERMISSION_DENIED_AUDIO ->
            "Microphone permission required — tap to grant"
        BlockedReason.FOREGROUND_SERVICE_START_FAILED ->
            "Service could not start — check notification or battery settings"
        BlockedReason.MICROPHONE_UNAVAILABLE ->
            "Microphone unavailable — retrying every 30 s"
        BlockedReason.AUTO_RESUME_BLOCKED ->
            "Monitoring stopped after reboot — tap to resume"
    }

    // -----------------------------------------------------------------------
    // Pending intents
    // -----------------------------------------------------------------------

    private fun fnCaptureActionPendingIntent(): PendingIntent {
        val intent = Intent(context, MonitoringForegroundService::class.java).apply {
            action = MonitoringForegroundService.ACTION_CAPTURE_MISSED_COUGH
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getService(context, 2, intent, flags)
    }

    private fun mainActivityPendingIntent(): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getActivity(context, 0, intent, flags)
    }

    private fun buildActionPendingIntent(state: MonitoringState.Blocked): PendingIntent? {
        return when (state.reason) {
            BlockedReason.PERMISSION_DENIED_AUDIO -> {
                val deepLink = state.recoveryAction.deepLink ?: return null
                settingsPendingIntent(deepLink)
            }
            // For all other blocked reasons (including AUTO_RESUME_BLOCKED where deepLink=null),
            // fall back to launching MainActivity so the user can manually resume monitoring.
            else -> mainActivityPendingIntent()
        }
    }

    private fun settingsPendingIntent(action: String): PendingIntent {
        val intent = Intent(action).apply {
            data = android.net.Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getActivity(context, 1, intent, flags)
    }
}

/**
 * Pure data bag representing the displayable content for a notification, decoupled from the
 * Android [android.app.Notification] API for easy unit testing.
 */
data class NotificationContent(
    val title: String,
    val text: String,
    val iconRes: Int,
    val actionLabel: String?,
)
