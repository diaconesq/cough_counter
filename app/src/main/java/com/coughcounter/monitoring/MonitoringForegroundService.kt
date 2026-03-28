package com.coughcounter.monitoring

import android.app.Service
import android.content.Intent
import android.os.IBinder

/**
 * Foreground service that hosts the continuous audio monitoring pipeline.
 *
 * This is a placeholder stub. Full implementation (AudioRecord setup, DSP pipeline wiring,
 * notification management, lifecycle handling) is deferred to T5.
 */
class MonitoringForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // TODO(T5): Start foreground notification and audio monitoring pipeline
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        // TODO(T5): Stop audio monitoring pipeline and release resources
    }
}
