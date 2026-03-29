package com.coughcounter.detection

import com.coughcounter.domain.EventType
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test

/**
 * Unit tests for [CoughDetector] and [DetectionCoordinator].
 * Covers: threshold crossing, refractory/suppression windows, false-positive suppression,
 * REVIEW/ACCEPT zone boundaries, noise floor EMA, suppression window, merge window.
 */
class CoughDetectorTest {

    private lateinit var detector: CoughDetector

    @Before fun setUp() { detector = CoughDetector(hopMs = 10f) }

    // ── helpers ────────────────────────────────────────────────────────────────

    private fun silenceFeatures(rmsDb: Float = -60f) =
        FrameFeatures(rmsDb = rmsDb, zcr = 0.02f, flux = 0.01f, ber = 0.10f)

    /** Feed [frames] silent frames to initialise the noise floor; return next frame index. */
    private fun warmFloor(det: CoughDetector, floorDb: Float, frames: Int = 50): Int {
        for (i in 0 until frames) det.processFrame(silenceFeatures(floorDb), i)
        return frames
    }

    /**
     * Drive [det] through a synthetic cough event and return the first emitted [DetectionEvent].
     * Default params (flux=0.50, ber=0.80, onsetToPeakDb=12) produce ACCEPT-zone confidence ≈0.88.
     */
    private fun simulateCoughEvent(
        det: CoughDetector = detector,
        onsetFrame: Int,
        durationFrames: Int = 30,
        peakOffset: Int = 3,
        onsetRmsDb: Float = -20f,
        onsetToPeakDb: Float = 12f,
        flux: Float = 0.50f,
        ber: Float = 0.80f,
    ): DetectionEvent? {
        val peakRmsDb = onsetRmsDb + onsetToPeakDb
        val endRmsDb = peakRmsDb - 7f
        for (offset in 0 until durationFrames + 60) {
            val rmsDb = when {
                offset == 0 -> onsetRmsDb
                offset in 1 until peakOffset ->
                    onsetRmsDb + (offset.toFloat() / peakOffset) * onsetToPeakDb
                offset == peakOffset -> peakRmsDb
                offset >= durationFrames -> endRmsDb
                else -> peakRmsDb - (offset - peakOffset) * 0.3f
            }
            val result = det.processFrame(
                FrameFeatures(
                    rmsDb = rmsDb, zcr = 0.12f,
                    flux = if (offset == 0) flux else flux * 0.4f,
                    ber = if (offset == 0) ber else ber * 0.85f,
                ),
                onsetFrame + offset,
            )
            if (result != null) return result
        }
        return null
    }

    private fun makeEvent(
        onsetS: Float,
        endS: Float,
        confidence: Float = 0.80f,
        type: EventType = EventType.COUGH,
    ) = DetectionEvent(
        onsetTimeS = onsetS, peakTimeS = onsetS + (endS - onsetS) * 0.3f,
        endTimeS = endS, durationMs = (endS - onsetS) * 1000f, onsetRiseMs = 30f,
        peakSnrDb = 15f, peakFlux = 0.50f, peakBer = 0.70f, confidence = confidence,
        zone = DetectionZone.ACCEPT, type = type, noiseFloorDb = -60f,
    )

    // ── happy path ─────────────────────────────────────────────────────────────

    @Test fun `happy path emits ACCEPT DetectionEvent`() {
        val start = warmFloor(detector, -60f, 50)
        val event = simulateCoughEvent(onsetFrame = start)
        assertThat(event).isNotNull()
        assertThat(event!!.zone).isEqualTo(DetectionZone.ACCEPT)
        assertThat(event.confidence).isAtLeast(0.65f)
    }

    @Test fun `emitted event satisfies structural constraints`() {
        val start = warmFloor(detector, -60f, 50)
        val event = simulateCoughEvent(onsetFrame = start)
        assertThat(event).isNotNull()
        assertThat(event!!.durationMs).isAtLeast(60f)
        assertThat(event.durationMs).isAtMost(700f)
        assertThat(event.onsetRiseMs).isAtMost(150f)
        assertThat(event.peakSnrDb).isGreaterThan(0f)
        assertThat(event.confidence).isAtLeast(0f)
        assertThat(event.confidence).isAtMost(1f)
    }

    // ── threshold crossing: each condition individually ─────────────────────

    @Test fun `no trigger when SNR below 5 dB`() {
        warmFloor(detector, -30f, 50) // floor=-30; onset=-26 → SNR=4 dB < 5
        assertThat(detector.processFrame(
            FrameFeatures(rmsDb = -26f, zcr = 0.12f, flux = 0.50f, ber = 0.80f), 50
        )).isNull()
    }

    @Test fun `no trigger when flux below 0_12`() {
        warmFloor(detector, -60f, 50)
        assertThat(detector.processFrame(
            FrameFeatures(rmsDb = -20f, zcr = 0.12f, flux = 0.11f, ber = 0.80f), 50
        )).isNull()
    }

    @Test fun `no trigger when BER below 0_25`() {
        warmFloor(detector, -60f, 50)
        assertThat(detector.processFrame(
            FrameFeatures(rmsDb = -20f, zcr = 0.12f, flux = 0.50f, ber = 0.24f), 50
        )).isNull()
    }

    @Test fun `no trigger when ZCR below 0_05`() {
        warmFloor(detector, -60f, 50)
        assertThat(detector.processFrame(
            FrameFeatures(rmsDb = -20f, zcr = 0.04f, flux = 0.50f, ber = 0.80f), 50
        )).isNull()
    }

    @Test fun `no trigger when ZCR above 0_25`() {
        warmFloor(detector, -60f, 50)
        assertThat(detector.processFrame(
            FrameFeatures(rmsDb = -20f, zcr = 0.26f, flux = 0.50f, ber = 0.80f), 50
        )).isNull()
    }

    // ── event duration validation (R1) ─────────────────────────────────────

    @Test fun `event shorter than 60 ms is rejected (R1)`() {
        // Synthesise a 5-frame (50 ms) burst then silence. After the 8-frame peak-search window
        // completes, the retroactive scan (§7.1) finds 6 dB decay at frame 5 → 50 ms < 60 ms min
        // → R1 rejects. Silence afterwards ensures no re-trigger inflates the result.
        warmFloor(detector, -60f, 50)
        val onset = 50
        val activeFrames = listOf(
            FrameFeatures(rmsDb = -20f, zcr = 0.12f, flux = 0.50f, ber = 0.80f), // 0: trigger
            FrameFeatures(rmsDb = -16f, zcr = 0.12f, flux = 0.20f, ber = 0.68f), // 1
            FrameFeatures(rmsDb = -12f, zcr = 0.12f, flux = 0.20f, ber = 0.68f), // 2
            FrameFeatures(rmsDb =  -8f, zcr = 0.12f, flux = 0.20f, ber = 0.68f), // 3: peak (−8 dBFS)
            FrameFeatures(rmsDb = -10f, zcr = 0.12f, flux = 0.20f, ber = 0.68f), // 4
        )
        // Silence from frame 5 onward (−60 dBFS falls well below end threshold → decay at idx=5)
        var event: DetectionEvent? = null
        for (i in 0 until 80) {
            val frame = if (i < activeFrames.size) activeFrames[i] else silenceFeatures(-60f)
            val result = detector.processFrame(frame, onset + i)
            if (result != null) { event = result; break }
        }
        assertThat(event).isNull()
    }

    // ── false-positive suppression: confidence < 0.45 → REJECT zone ────────

    @Test fun `event with confidence below 0_45 is discarded`() {
        // floor=-40; onset=-35→SNR=5dB→sPeakDb=0; flux=0.125→sFlux≈0.013; ber=0.26→sBer≈0.018
        // durationFrames=15→150ms; sDur≈0.281; confidence≈0.092 < 0.45 → REJECT
        warmFloor(detector, -40f, 100)
        assertThat(simulateCoughEvent(
            onsetFrame = 100, onsetRmsDb = -35f, onsetToPeakDb = 0f,
            flux = 0.125f, ber = 0.26f, durationFrames = 15,
        )).isNull()
    }

    // ── REVIEW zone: 0.45 ≤ confidence < 0.65 ──────────────────────────────

    @Test fun `event with moderate confidence emits REVIEW DetectionEvent`() {
        // floor=-20; onset=-8→SNR=12dB→sPeakDb=0.583; flux=0.30→sFlux=0.474;
        // ber=0.45→sBer=0.364; durationFrames=35→350ms→sDur=0.906
        // confidence≈0.204+0.119+0.073+0.181=0.577 → REVIEW (0.45≤0.577<0.65)
        val det = CoughDetector(hopMs = 10f)
        warmFloor(det, -20f, 100)
        val event = simulateCoughEvent(
            det = det, onsetFrame = 100,
            onsetRmsDb = -8f, onsetToPeakDb = 0f,
            flux = 0.30f, ber = 0.45f, durationFrames = 35,
        )
        assertThat(event).isNotNull()
        assertThat(event!!.zone).isEqualTo(DetectionZone.REVIEW)
        assertThat(event.confidence).isAtLeast(0.45f)
        assertThat(event.confidence).isLessThan(0.65f)
    }

    // ── noise floor initialisation and EMA suspension ──────────────────────

    @Test fun `first frame initialises floor without emitting event`() {
        assertThat(detector.processFrame(silenceFeatures(-60f), 0)).isNull()
    }

    @Test fun `EMA suspension allows consecutive cough detection`() {
        val start = warmFloor(detector, -60f, 100)
        assertThat(simulateCoughEvent(onsetFrame = start)).isNotNull()  // first cough
        // Floor should not have drifted; a second cough is still detectable
        val start2 = start + 80
        for (i in start2 until start2 + 5) detector.processFrame(silenceFeatures(-60f), i)
        assertThat(simulateCoughEvent(onsetFrame = start2 + 5)).isNotNull()  // second cough
    }

    // ── reset ───────────────────────────────────────────────────────────────

    @Test fun `reset clears state — post-reset emits no event on init frame`() {
        warmFloor(detector, -60f, 50)
        detector.processFrame(FrameFeatures(-20f, 0.12f, 0.50f, 0.80f), 50)
        detector.reset()
        assertThat(detector.processFrame(silenceFeatures(-60f), 0)).isNull()
    }

    @Test fun `detector emits event after reset and re-warmup`() {
        warmFloor(detector, -60f, 50).let { simulateCoughEvent(onsetFrame = it) }
        detector.reset()
        val start2 = warmFloor(detector, -60f, 50)
        assertThat(simulateCoughEvent(onsetFrame = start2)).isNotNull()
    }

    // ── dual-profile classification: COUGH vs THROAT_CLEAR ─────────────────

    @Test fun `event with short duration and low BER is classified as THROAT_CLEAR`() {
        // ber=0.27 triggers (≥ 0.25); peakBer=0.27 < 0.30 AND durationMs≈120 < 250 → THROAT_CLEAR
        val start = warmFloor(detector, -60f, 50)
        val event = simulateCoughEvent(
            onsetFrame = start,
            durationFrames = 12,   // ≈ 120 ms (≥ 60 ms min, < 250 ms → THROAT_CLEAR condition)
            ber = 0.27f,
        )
        assertThat(event).isNotNull()
        assertThat(event!!.type).isEqualTo(EventType.THROAT_CLEAR)
    }

    @Test fun `COUGH vs THROAT_CLEAR boundary — long duration is always classified as COUGH`() {
        // durationFrames=30 → 300 ms ≥ 250 ms → COUGH regardless of BER
        val start = warmFloor(detector, -60f, 50)
        val event = simulateCoughEvent(
            onsetFrame = start,
            durationFrames = 30,
            ber = 0.27f,           // low BER, but duration ≥ 250 ms → COUGH
        )
        assertThat(event).isNotNull()
        assertThat(event!!.type).isEqualTo(EventType.COUGH)
    }

    @Test fun `happy path high-BER event is classified as COUGH`() {
        // Default params: ber=0.80 (peakBer=0.80 ≥ 0.30) and duration=300ms → COUGH
        val start = warmFloor(detector, -60f, 50)
        val event = simulateCoughEvent(onsetFrame = start)
        assertThat(event).isNotNull()
        assertThat(event!!.type).isEqualTo(EventType.COUGH)
    }

    // ── coordinator: suppression window ─────────────────────────────────────

    @Test fun `coordinator suppresses event within 1000 ms window`() {
        val coordinator = DetectionCoordinator(audioCaptureEngine = AudioCaptureEngine())
        val a = makeEvent(onsetS = 0f, endS = 0.35f)
        val b = makeEvent(onsetS = 1.0f, endS = 1.35f) // gap=650ms < 1000ms → suppressed
        assertThat(coordinator.testAntiDuplicate(a, null)).isNotNull()
        assertThat(coordinator.testAntiDuplicate(b, a)).isNull()
    }

    @Test fun `coordinator passes event outside all windows`() {
        val coordinator = DetectionCoordinator(audioCaptureEngine = AudioCaptureEngine())
        val a = makeEvent(onsetS = 0f, endS = 0.35f)
        val b = makeEvent(onsetS = 2.5f, endS = 2.85f) // gap=2150ms > 1800ms → passes
        assertThat(coordinator.testAntiDuplicate(a, null)).isNotNull()
        assertThat(coordinator.testAntiDuplicate(b, a)).isNotNull()
    }

    // ── coordinator: merge window ───────────────────────────────────────────

    @Test fun `coordinator identifies event in merge window`() {
        val coordinator = DetectionCoordinator(audioCaptureEngine = AudioCaptureEngine())
        val a = makeEvent(onsetS = 0f, endS = 0.35f)
        val b = makeEvent(onsetS = 1.5f, endS = 1.85f) // gap=1150ms → 1000<1150<1800 → merge
        assertThat(coordinator.testIsMergeReplacement(b, a)).isTrue()
        assertThat(coordinator.testAntiDuplicate(b, a)).isNull() // not directly emitted
    }

    @Test fun `coordinator merge produces correct merged event`() {
        val coordinator = DetectionCoordinator(audioCaptureEngine = AudioCaptureEngine())
        val a = makeEvent(onsetS = 0f, endS = 0.35f, confidence = 0.75f)
        val b = makeEvent(onsetS = 1.5f, endS = 1.85f, confidence = 0.85f)
        val merged = coordinator.testMerge(a, b)
        assertThat(merged.merged).isTrue()
        assertThat(merged.onsetTimeS).isWithin(0.001f).of(0f)
        assertThat(merged.endTimeS).isWithin(0.001f).of(1.85f)
        assertThat(merged.confidence).isWithin(0.001f).of(0.85f)
        assertThat(merged.zone).isEqualTo(DetectionZone.ACCEPT)
    }

    @Test fun `event inside suppression or beyond merge window is not a merge candidate`() {
        val coordinator = DetectionCoordinator(audioCaptureEngine = AudioCaptureEngine())
        val a = makeEvent(onsetS = 0f, endS = 0.35f)
        // Inside suppression (gap=150ms): not merge
        assertThat(coordinator.testIsMergeReplacement(makeEvent(0.5f, 0.85f), a)).isFalse()
        // Beyond merge window (gap=2150ms): not merge
        assertThat(coordinator.testIsMergeReplacement(makeEvent(2.5f, 2.85f), a)).isFalse()
    }
}

// Internal test accessors for DetectionCoordinator's private anti-duplicate methods
internal fun DetectionCoordinator.testAntiDuplicate(c: DetectionEvent, last: DetectionEvent?) =
    applyAntiDuplicateForTest(c, last)
internal fun DetectionCoordinator.testIsMergeReplacement(c: DetectionEvent, last: DetectionEvent?) =
    isMergeReplacementForTest(c, last)
internal fun DetectionCoordinator.testMerge(a: DetectionEvent, b: DetectionEvent) =
    mergeEventsForTest(a, b)
