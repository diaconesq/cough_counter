package com.coughcounter.integration

import com.coughcounter.detection.CoughDetector
import com.coughcounter.detection.DetectionEvent
import com.coughcounter.detection.FrameFeatures
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Test double for [com.coughcounter.detection.CoughDetector].
 *
 * Extends [CoughDetector] (which is `open`) and overrides [processFrame] so that integration
 * tests can inject known [DetectionEvent] instances into the pipeline without exercising the
 * real DSP logic.
 *
 * Usage in tests:
 * ```kotlin
 * val fakeDetector = FakeCoughDetector()
 * fakeDetector.scheduleEvent(myDetectionEvent)
 *
 * // After pushing a buffer through FakeAudioCaptureEngine, processFrame will return
 * // myDetectionEvent on the first call and null on subsequent calls until another
 * // event is scheduled.
 * ```
 *
 * **Thread-safety:** [scheduleEvent] uses a [ConcurrentLinkedQueue] and is safe to call
 * from any thread including the test thread.
 */
class FakeCoughDetector : CoughDetector() {

    private val pendingEvents = ConcurrentLinkedQueue<DetectionEvent>()

    /**
     * Schedule [event] to be returned by the next [processFrame] call.
     * Multiple calls to [scheduleEvent] enqueue events in FIFO order.
     */
    fun scheduleEvent(event: DetectionEvent) {
        pendingEvents.add(event)
    }

    /**
     * Returns the next scheduled [DetectionEvent] from the queue, or `null` if none are pending.
     * The [features] and [frameIndex] parameters are intentionally ignored.
     */
    override fun processFrame(features: FrameFeatures, frameIndex: Int): DetectionEvent? {
        return pendingEvents.poll()
    }

    /** Clears the pending event queue in addition to resetting parent state. */
    override fun reset() {
        pendingEvents.clear()
        super.reset()
    }
}
