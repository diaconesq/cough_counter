package com.coughcounter.ui.history

/**
 * Represents the playback state of an audio snippet (4 s WAV clip) in the History screen.
 *
 * Transitions:
 *   Idle → Loading → Playing ⇄ Paused
 *                  ↘ Error
 *   Any state → Idle (stopSnippet / onCleared)
 */
sealed class SnippetPlaybackState {

    /** No playback in progress. */
    object Idle : SnippetPlaybackState()

    /** MediaPlayer is being prepared for the clip identified by [eventId]. */
    data class Loading(val eventId: String) : SnippetPlaybackState()

    /**
     * Clip is actively playing.
     *
     * @param eventId    The event whose WAV clip is playing.
     * @param progressMs Playback cursor position in milliseconds.
     * @param durationMs Total duration of the clip in milliseconds.
     */
    data class Playing(
        val eventId: String,
        val progressMs: Long,
        val durationMs: Long,
    ) : SnippetPlaybackState()

    /**
     * Playback has been paused.
     *
     * @param eventId    The event whose WAV clip is paused.
     * @param progressMs Playback cursor position at the moment of pause, in milliseconds.
     * Duration of the clip, in milliseconds.
     */
    data class Paused(
        val eventId: String,
        val progressMs: Long,
        val durationMs: Long,
    ) : SnippetPlaybackState()

    /**
     * An error occurred during playback preparation or execution.
     *
     * @param eventId The event whose WAV clip could not be played.
     * @param message Human-readable error description.
     */
    data class Error(val eventId: String, val message: String) : SnippetPlaybackState()
}
