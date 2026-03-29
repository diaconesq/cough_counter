package com.coughcounter.domain

/**
 * Discriminates the type of a detected acoustic event.
 *
 * Shared across the detection layer ([com.coughcounter.detection]) and the data/persistence layer
 * ([com.coughcounter.data.model]) to avoid a cross-module import of a detection-specific type
 * into Room entities.
 *
 * Per dsp-spec.md §7.4 and thresholds.yaml throat_clear_profile, two profiles are recognised:
 *  - [COUGH]        – explosive onset (≤ 80 ms), 120–700 ms duration, BER ≥ 0.25.
 *  - [THROAT_CLEAR] – gradual onset (≤ 150 ms), 60–400 ms duration, BER ≥ 0.20.
 */
enum class EventType {
    /** A full cough event: rapid onset, high spectral energy in 500–2000 Hz band. */
    COUGH,

    /** A throat-clear event: more gradual onset, typically shorter duration (60–400 ms). */
    THROAT_CLEAR,
}

/** Toggles between [EventType.COUGH] and [EventType.THROAT_CLEAR]. */
fun EventType.toggle(): EventType = when (this) {
    EventType.COUGH -> EventType.THROAT_CLEAR
    EventType.THROAT_CLEAR -> EventType.COUGH
}
