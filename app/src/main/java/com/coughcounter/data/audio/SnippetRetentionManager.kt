package com.coughcounter.data.audio

import android.util.Log
import com.coughcounter.data.repository.CoughRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Enforces the on-device retention policy for audio snippet clips:
 *
 * - **Age policy**: clips whose [java.io.File.lastModified] is older than [MAX_AGE_MS] (7 days)
 *   are deleted and their `snippet_path` cleared in the database.
 * - **Count policy**: if more than [MAX_CLIPS] (500) clips remain after age pruning, the oldest
 *   clips (by lastModified) are deleted until the count is at or below the cap.
 *
 * The temporary capture file `missed_cough_pending.wav` is **never** touched by this manager.
 *
 * Files whose name cannot be parsed as a [Long] eventId (e.g. the temp file above) are silently
 * skipped. All file I/O is dispatched on [Dispatchers.IO]. [prune] is idempotent.
 */
@Singleton
class SnippetRetentionManager @Inject constructor(
    private val audioSnippetManager: AudioSnippetManager,
    private val repository: CoughRepository,
) {

    companion object {
        private const val TAG = "SnippetRetentionManager"

        /** Filename of the temporary missed-cough capture — never deleted by retention. */
        const val TEMP_FILE_NAME = "missed_cough_pending.wav"

        /** Maximum number of retained clips. Clips beyond this are pruned oldest-first. */
        const val MAX_CLIPS = 500

        /** Milliseconds in 7 days. Clips older than this are deleted by the age policy. */
        const val MAX_AGE_MS = 7L * 24L * 60L * 60L * 1_000L
    }

    /**
     * Runs the full retention prune on [Dispatchers.IO]:
     *
     * 1. **Age policy** — deletes every clip whose [java.io.File.lastModified] is older than
     *    7 days and clears its `snippet_path` in the database.
     * 2. **Count policy** — if the count of remaining (non-temp) clips still exceeds [MAX_CLIPS],
     *    sorts them by [java.io.File.lastModified] ascending and deletes the oldest until the
     *    count equals [MAX_CLIPS].
     *
     * `missed_cough_pending.wav` is always skipped. Files with non-parseable names are skipped.
     * Safe to call multiple times (idempotent).
     */
    suspend fun prune(): Unit = withContext(Dispatchers.IO) {
        val cutoffMs = System.currentTimeMillis() - MAX_AGE_MS
        val allClips = audioSnippetManager.listAllClips()
        val remaining = mutableListOf<java.io.File>()

        // Do not prune files that belong to soft-deleted events (they may be restored via undo)
        val softDeletedPaths = repository.getSoftDeletedSnippetPaths().toSet()

        // ── 1. Age policy ───────────────────────────────────────────────────
        for (clip in allClips) {
            if (clip.name == TEMP_FILE_NAME) {
                remaining.add(clip) // never touched by retention
                continue
            }
            if (clip.absolutePath in softDeletedPaths) {
                remaining.add(clip) // protected: belongs to a soft-deleted event (undo window)
                continue
            }
            if (clip.lastModified() < cutoffMs) {
                val eventId = clip.nameWithoutExtension.toLongOrNull()
                if (eventId == null) {
                    Log.d(TAG, "age_prune: skipping non-eventId file ${clip.name}")
                    continue
                }
                Log.d(TAG, "age_prune: deleting ${clip.name}")
                audioSnippetManager.deleteClip(eventId)
                repository.clearSnippetPath(clip.absolutePath)
            } else {
                remaining.add(clip)
            }
        }

        // ── 2. Count policy ─────────────────────────────────────────────────
        val nonTemp = remaining.filter { it.name != TEMP_FILE_NAME }
        val excess = nonTemp.size - MAX_CLIPS
        if (excess > 0) {
            nonTemp.sortedBy { it.lastModified() }.take(excess).forEach { clip ->
                if (clip.absolutePath in softDeletedPaths) return@forEach // protected: undo window
                val eventId = clip.nameWithoutExtension.toLongOrNull()
                if (eventId == null) {
                    Log.d(TAG, "count_prune: skipping non-eventId file ${clip.name}")
                    return@forEach
                }
                Log.d(TAG, "count_prune: deleting ${clip.name}")
                audioSnippetManager.deleteClip(eventId)
                repository.clearSnippetPath(clip.absolutePath)
            }
        }
    }

    /**
     * Fast-path gate: returns immediately if the total clip count is at or below [MAX_CLIPS].
     * Otherwise delegates to [prune].
     *
     * Intended to be called after each snippet write to enforce the cap without the overhead of
     * a full prune on every event.
     */
    suspend fun pruneIfOverLimit() {
        if (audioSnippetManager.clipCount() <= MAX_CLIPS) return
        prune()
    }
}
