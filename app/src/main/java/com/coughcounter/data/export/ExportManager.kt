package com.coughcounter.data.export

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import com.coughcounter.data.audio.AudioSnippetManager
import com.coughcounter.data.model.CoughEvent
import com.coughcounter.data.model.EventLabel
import com.coughcounter.data.repository.CoughRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

// ─────────────────────────────────────────────────────────────────────────────
// Internal value type — parsed DSP features per event
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Parsed DSP feature values for a single event.
 * All fields default to zero so that events with no [CoughEvent.featuresJson]
 * can still appear in the export with well-formed JSON.
 */
internal data class FeatureData(
    val snrDb: Double = 0.0,
    val spectralFlux: Double = 0.0,
    val bandEnergyRatio: Double = 0.0,
    val zcr: Double = 0.0,
    val durationMs: Int = 0,
    val onsetRiseTimeMs: Int = 0,
)

// ─────────────────────────────────────────────────────────────────────────────
// ExportManager
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Builds a labeled-data ZIP archive from all reviewed [CoughEvent]s and writes it to
 * the device's Downloads folder via [MediaStore] (API 29+) or a legacy path (API 26–28).
 *
 * **ZIP structure:**
 * ```
 * cough_export_{yyyyMMdd_HHmmss}/
 *   clips/
 *     {eventId}.wav      ← copied from event.snippetPath if the file exists
 *   labels.csv           ← one row per event
 *   features.json        ← array of per-event DSP feature objects
 *   manifest.json        ← export metadata
 * ```
 *
 * **Important invariants:**
 * - Always stages the ZIP in [Context.getCacheDir]/export_staging/ first.
 * - [ZipOutputStream] is closed in a `finally` block (via `use`) — no ZIP leak possible.
 * - Writes to Downloads with [MediaStore.Downloads.IS_PENDING] = 1 during write,
 *   cleared to 0 on success (API 29+).
 * - Returns a `content://` [Uri] via [FileProvider] — never a `file://` URI.
 * - Throws [ExportException] on any failure.
 */
@Singleton
class ExportManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: CoughRepository,
    @Suppress("UnusedPrivateMember") // retained for future clip-path override in tests
    private val audioSnippetManager: AudioSnippetManager,
) {

    // ──────────────────────────────────────────────────────────────────────────
    // Public API
    // ──────────────────────────────────────────────────────────────────────────

    /**
     * Builds the export ZIP and writes it to Downloads.
     *
     * @return A `content://` [Uri] via [FileProvider] pointing to the staged ZIP,
     *         suitable for passing to a ShareSheet [android.content.Intent].
     * @throws ExportException if there are no labeled events, or if any I/O step fails.
     */
    suspend fun buildExportZip(): Uri = withContext(Dispatchers.IO) {
        val events = repository.getEventsForExport().first()
        if (events.isEmpty()) {
            throw ExportException("No labeled events to export")
        }

        // Clean + recreate staging directory
        val stagingDir = File(context.cacheDir, STAGING_DIR).apply {
            deleteRecursively()
            mkdirs()
        }

        val nowMs = System.currentTimeMillis()
        val fileTimestamp = formatFileTimestamp(nowMs)
        val isoTimestamp = formatIsoTimestamp(nowMs)
        val fileName = "cough_export_$fileTimestamp.zip"
        val stagedFile = File(stagingDir, fileName)

        val appVersion = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0"
        }.getOrDefault("1.0")

        val deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim()

        buildZip(
            events = events,
            zipFile = stagedFile,
            dirName = "cough_export_$fileTimestamp",
            exportTimestampIso = isoTimestamp,
            appVersion = appVersion,
            deviceModel = deviceModel,
            clipProvider = { event ->
                event.snippetPath?.let { path -> File(path).takeIf { it.exists() && it.isFile } }
            },
        )

        writeToDownloads(stagedFile, fileName)

        // Return a content:// URI via FileProvider for the staged file (ShareSheet target)
        FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            stagedFile,
        )
    }

    /**
     * Deletes all files in the export staging directory.
     * Safe to call at any time; no-op if the directory does not exist.
     */
    fun deleteExportCache() {
        File(context.cacheDir, STAGING_DIR).deleteRecursively()
    }

    // ──────────────────────────────────────────────────────────────────────────
    // Downloads write helpers
    // ──────────────────────────────────────────────────────────────────────────

    private fun writeToDownloads(file: File, fileName: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            writeToDownloadsMediaStore(file, fileName)
        } else {
            writeToDownloadsLegacy(file, fileName)
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun writeToDownloadsMediaStore(file: File, fileName: String) {
        val contentValues = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, "application/zip")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }

        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues)
            ?: throw ExportException("MediaStore insert returned null for $fileName")

        try {
            resolver.openOutputStream(uri)
                ?.use { out -> file.inputStream().use { it.copyTo(out) } }
                ?: throw ExportException("ContentResolver.openOutputStream returned null")

            contentValues.clear()
            contentValues.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, contentValues, null, null)
        } catch (e: ExportException) {
            resolver.delete(uri, null, null)
            throw e
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw ExportException("Failed to write $fileName to Downloads: ${e.message}")
        }
    }

    private fun writeToDownloadsLegacy(file: File, fileName: String) {
        val downloadsDir =
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (!downloadsDir.exists()) downloadsDir.mkdirs()
        try {
            file.copyTo(File(downloadsDir, fileName), overwrite = true)
        } catch (e: Exception) {
            throw ExportException("Failed to write $fileName to Downloads (legacy): ${e.message}")
        }
    }

    // ──────────────────────────────────────────────────────────────────────────
    // Companion — pure helpers (testable without Android context)
    // ──────────────────────────────────────────────────────────────────────────

    companion object {

        private const val TAG = "ExportManager"
        internal const val STAGING_DIR = "export_staging"

        // ── Timestamp formatters ──────────────────────────────────────────────

        /** Formats [epochMs] as `yyyyMMdd_HHmmss` (UTC) for use in filenames. */
        internal fun formatFileTimestamp(epochMs: Long): String =
            SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                .also { it.timeZone = TimeZone.getTimeZone("UTC") }
                .format(Date(epochMs))

        /** Formats [epochMs] as `yyyy-MM-dd'T'HH:mm:ss'Z'` (UTC) for manifest JSON. */
        internal fun formatIsoTimestamp(epochMs: Long): String =
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
                .also { it.timeZone = TimeZone.getTimeZone("UTC") }
                .format(Date(epochMs))

        // ── Feature parsing ───────────────────────────────────────────────────

        /**
         * Parses [CoughEvent.featuresJson] into a [FeatureData].
         * Returns all-zero [FeatureData] when [json] is null or malformed.
         */
        internal fun parseFeatures(json: String?): FeatureData {
            if (json.isNullOrBlank()) return FeatureData()
            return try {
                val obj = JSONObject(json)
                FeatureData(
                    snrDb = obj.optDouble("snr_db", 0.0),
                    spectralFlux = obj.optDouble("spectral_flux", 0.0),
                    bandEnergyRatio = obj.optDouble("band_energy_ratio", 0.0),
                    zcr = obj.optDouble("zcr", 0.0),
                    durationMs = obj.optInt("duration_ms", 0),
                    onsetRiseTimeMs = obj.optInt("onset_rise_time_ms", 0),
                )
            } catch (e: Exception) {
                Log.w(TAG, "Failed to parse featuresJson: $json", e)
                FeatureData()
            }
        }

        // ── CSV builder ───────────────────────────────────────────────────────

        /**
         * Builds the `labels.csv` content from [events].
         * Header: `event_id,timestamp_ms,event_type,label,confidence,duration_ms`
         */
        internal fun buildCsvContent(events: List<CoughEvent>): String {
            val sb = StringBuilder()
            sb.append("event_id,timestamp_ms,event_type,label,confidence,duration_ms\n")
            for (event in events) {
                val features = parseFeatures(event.featuresJson)
                val confidence = event.confidence?.toString() ?: ""
                val durationMs = features.durationMs.takeIf { it > 0 }?.toString() ?: ""
                sb.append(
                    "${event.id},${event.detectedAtEpochMs},${event.eventType}," +
                        "${event.label},$confidence,$durationMs\n",
                )
            }
            return sb.toString()
        }

        // ── features.json builder ─────────────────────────────────────────────

        /**
         * Builds the `features.json` content — a JSON array with one object per event.
         * Fields: event_id, snr_db, spectral_flux, band_energy_ratio, zcr,
         *         duration_ms, onset_rise_time_ms.
         */
        internal fun buildFeaturesJson(events: List<CoughEvent>): String {
            val array = JSONArray()
            for (event in events) {
                val f = parseFeatures(event.featuresJson)
                array.put(
                    JSONObject().apply {
                        put("event_id", event.id)
                        put("snr_db", f.snrDb)
                        put("spectral_flux", f.spectralFlux)
                        put("band_energy_ratio", f.bandEnergyRatio)
                        put("zcr", f.zcr)
                        put("duration_ms", f.durationMs)
                        put("onset_rise_time_ms", f.onsetRiseTimeMs)
                    },
                )
            }
            return array.toString()
        }

        // ── manifest.json builder ─────────────────────────────────────────────

        /**
         * Builds the `manifest.json` content.
         * Fields: app_version, export_timestamp, device_model,
         *         total_events, label_counts (TRUE_POSITIVE / FALSE_POSITIVE / FALSE_NEGATIVE).
         */
        internal fun buildManifestJson(
            events: List<CoughEvent>,
            appVersion: String,
            exportTimestampIso: String,
            deviceModel: String,
        ): String {
            val labelCounts = events.groupingBy { it.label }.eachCount()
            val countsObj = JSONObject().apply {
                listOf(EventLabel.TRUE_POSITIVE, EventLabel.FALSE_POSITIVE, EventLabel.FALSE_NEGATIVE)
                    .forEach { label -> put(label.name, labelCounts[label] ?: 0) }
            }
            return JSONObject().apply {
                put("app_version", appVersion)
                put("export_timestamp", exportTimestampIso)
                put("device_model", deviceModel)
                put("total_events", events.size)
                put("label_counts", countsObj)
            }.toString()
        }

        // ── ZIP builder ───────────────────────────────────────────────────────

        /**
         * Builds the export ZIP at [zipFile] from [events].
         *
         * [clipProvider] is called once per event; a `null` return (or non-existent file)
         * means the clip is silently skipped from the `clips/` directory while the event
         * is still included in `labels.csv` and `features.json`.
         *
         * [ZipOutputStream] is always closed in a `finally` block via [use].
         *
         * @throws ExportException on any I/O failure.
         */
        @Throws(ExportException::class)
        internal fun buildZip(
            events: List<CoughEvent>,
            zipFile: File,
            dirName: String,
            exportTimestampIso: String,
            appVersion: String,
            deviceModel: String,
            clipProvider: (CoughEvent) -> File?,
        ) {
            val prefix = "$dirName/"
            val csvContent = buildCsvContent(events)
            val featuresJson = buildFeaturesJson(events)
            val manifestJson = buildManifestJson(events, appVersion, exportTimestampIso, deviceModel)

            try {
                ZipOutputStream(zipFile.outputStream().buffered()).use { zip ->
                    // labels.csv
                    zip.putNextEntry(ZipEntry("${prefix}labels.csv"))
                    zip.write(csvContent.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()

                    // features.json
                    zip.putNextEntry(ZipEntry("${prefix}features.json"))
                    zip.write(featuresJson.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()

                    // manifest.json
                    zip.putNextEntry(ZipEntry("${prefix}manifest.json"))
                    zip.write(manifestJson.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()

                    // WAV clips — skip silently when file is absent
                    for (event in events) {
                        val clip = clipProvider(event)
                        if (clip != null && clip.exists() && clip.isFile) {
                            try {
                                zip.putNextEntry(ZipEntry("${prefix}clips/${event.id}.wav"))
                                clip.inputStream().use { it.copyTo(zip) }
                                zip.closeEntry()
                            } catch (e: Exception) {
                                Log.w(TAG, "Skipping clip for event ${event.id}: ${e.message}")
                            }
                        }
                    }
                }
            } catch (e: ExportException) {
                zipFile.delete()
                throw e
            } catch (e: Exception) {
                zipFile.delete()
                throw ExportException("Failed to build ZIP: ${e.message}")
            }
        }
    }
}
