package com.coughcounter.data.audio

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages on-device audio snippet storage inside app-private storage.
 *
 * Clips are stored at: `context.filesDir/snippets/{eventId}.wav`
 *
 * The `snippets/` directory is excluded from Android cloud backup and
 * device-transfer via `data_extraction_rules.xml` — do **not** modify
 * the manifest's backup rules here.
 *
 * All file I/O is dispatched on [Dispatchers.IO].
 * All [java.io.IOException]s and [SecurityException]s are caught, logged as
 * warnings, and surfaced as `null` / no-ops so callers never treat storage
 * failures as fatal.
 */
@Singleton
open class AudioSnippetManager @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    private companion object {
        const val TAG = "AudioSnippetManager"
        const val SNIPPETS_DIR = "snippets"
    }

    // -------------------------------------------------------------------------
    // Directory access — created on first use
    // -------------------------------------------------------------------------

    private fun snippetsDir(): File =
        File(context.filesDir, SNIPPETS_DIR).also { dir ->
            if (!dir.exists()) {
                try {
                    dir.mkdirs()
                } catch (e: SecurityException) {
                    Log.w(TAG, "Could not create snippets directory", e)
                }
            }
        }

    // -------------------------------------------------------------------------
    // Public API
    // -------------------------------------------------------------------------

    /**
     * Writes a WAV clip for [eventId].
     *
     * @return Absolute path of the written file, or `null` on failure.
     */
    suspend fun writeClip(eventId: Long, samples: ShortArray): String? =
        withContext(Dispatchers.IO) {
            val file = clipFile(eventId)
            if (WavWriter.write(samples, file, 8_000)) {
                file.absolutePath
            } else {
                Log.w(TAG, "WavWriter failed for eventId=$eventId")
                null
            }
        }

    /**
     * Deletes the WAV clip for [eventId].
     * No-op (with log warning) if the file does not exist or cannot be deleted.
     */
    open suspend fun deleteClip(eventId: Long): Unit =
        withContext(Dispatchers.IO) {
            val file = clipFile(eventId)
            if (file.exists() && !file.delete()) {
                Log.w(TAG, "Failed to delete clip for eventId=$eventId: ${file.absolutePath}")
            }
        }

    /**
     * Returns a [File] reference for the clip associated with [eventId].
     * The file may not exist.
     */
    fun getClipFile(eventId: Long): File = clipFile(eventId)

    /**
     * Lists all `.wav` files currently in the snippets directory.
     * Returns an empty list if the directory is absent or a [SecurityException] occurs.
     */
    open fun listAllClips(): List<File> =
        try {
            snippetsDir()
                .listFiles { f -> f.isFile && f.extension == "wav" }
                ?.toList()
                ?: emptyList()
        } catch (e: SecurityException) {
            Log.w(TAG, "Could not list clips", e)
            emptyList()
        }

    /** Returns the total number of stored WAV clips. */
    open fun clipCount(): Int = listAllClips().size

    // -------------------------------------------------------------------------
    // Internal helpers
    // -------------------------------------------------------------------------

    private fun clipFile(eventId: Long): File =
        File(snippetsDir(), "$eventId.wav")
}
