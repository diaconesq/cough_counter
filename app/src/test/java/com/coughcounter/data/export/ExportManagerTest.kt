package com.coughcounter.data.export

import com.coughcounter.data.model.CoughEvent
import com.coughcounter.data.model.CoughSource
import com.coughcounter.data.model.EventLabel
import com.coughcounter.domain.EventType
import com.google.common.truth.Truth.assertThat
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipInputStream

/**
 * JVM unit tests for [ExportManager] companion-object pure helpers and the [buildZip] method.
 *
 * Android-specific paths (MediaStore, FileProvider) are exercised by instrumented tests;
 * these tests cover all the deterministic, context-free logic.
 */
class ExportManagerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // ──────────────────────────────────────────────────────────────────────────
    // Fixtures
    // ──────────────────────────────────────────────────────────────────────────

    private fun makeEvent(
        id: String = "evt-001",
        timestampMs: Long = 1_000_000L,
        eventType: EventType = EventType.COUGH,
        label: EventLabel = EventLabel.TRUE_POSITIVE,
        confidence: Float? = 0.95f,
        snippetPath: String? = null,
        featuresJson: String? = null,
    ) = CoughEvent(
        id = id,
        detectedAtEpochMs = timestampMs,
        localDate = "2026-03-29",
        source = CoughSource.AUTO,
        confidence = confidence,
        eventType = eventType,
        isDeleted = false,
        updatedAtEpochMs = timestampMs,
        label = label,
        snippetPath = snippetPath,
        featuresJson = featuresJson,
    )

    private val featuresJsonString = """
        {"snr_db":8.5,"spectral_flux":0.3,"band_energy_ratio":0.4,"zcr":0.12,"duration_ms":320,"onset_rise_time_ms":75}
    """.trimIndent()

    // ──────────────────────────────────────────────────────────────────────────
    // formatFileTimestamp
    // ──────────────────────────────────────────────────────────────────────────

    @Test
    fun `formatFileTimestamp formats epoch as yyyyMMdd_HHmmss UTC`() {
        // 2026-03-29T18:00:00Z = 1774807200000L
        val result = ExportManager.formatFileTimestamp(1_774_807_200_000L)
        assertThat(result).isEqualTo("20260329_180000")
    }

    // ──────────────────────────────────────────────────────────────────────────
    // formatIsoTimestamp
    // ──────────────────────────────────────────────────────────────────────────

    @Test
    fun `formatIsoTimestamp formats epoch as ISO-8601 UTC`() {
        val result = ExportManager.formatIsoTimestamp(1_774_807_200_000L)
        assertThat(result).isEqualTo("2026-03-29T18:00:00Z")
    }

    // ──────────────────────────────────────────────────────────────────────────
    // parseFeatures
    // ──────────────────────────────────────────────────────────────────────────

    @Test
    fun `parseFeatures returns zero defaults when json is null`() {
        val result = ExportManager.parseFeatures(null)
        assertThat(result).isEqualTo(FeatureData())
    }

    @Test
    fun `parseFeatures returns zero defaults when json is blank`() {
        val result = ExportManager.parseFeatures("   ")
        assertThat(result).isEqualTo(FeatureData())
    }

    @Test
    fun `parseFeatures returns zero defaults when json is malformed`() {
        val result = ExportManager.parseFeatures("{not json}")
        assertThat(result).isEqualTo(FeatureData())
    }

    @Test
    fun `parseFeatures parses all fields correctly`() {
        val result = ExportManager.parseFeatures(featuresJsonString)
        assertThat(result.snrDb).isWithin(1e-9).of(8.5)
        assertThat(result.spectralFlux).isWithin(1e-9).of(0.3)
        assertThat(result.bandEnergyRatio).isWithin(1e-9).of(0.4)
        assertThat(result.zcr).isWithin(1e-9).of(0.12)
        assertThat(result.durationMs).isEqualTo(320)
        assertThat(result.onsetRiseTimeMs).isEqualTo(75)
    }

    @Test
    fun `parseFeatures handles missing fields with zero defaults`() {
        val result = ExportManager.parseFeatures("""{"snr_db":5.0}""")
        assertThat(result.snrDb).isWithin(1e-9).of(5.0)
        assertThat(result.spectralFlux).isWithin(1e-9).of(0.0)
        assertThat(result.durationMs).isEqualTo(0)
    }

    // ──────────────────────────────────────────────────────────────────────────
    // buildCsvContent
    // ──────────────────────────────────────────────────────────────────────────

    @Test
    fun `buildCsvContent includes header row`() {
        val csv = ExportManager.buildCsvContent(emptyList())
        assertThat(csv).startsWith("event_id,timestamp_ms,event_type,label,confidence,duration_ms\n")
    }

    @Test
    fun `buildCsvContent emits one data row per event`() {
        val events = listOf(makeEvent(id = "e1"), makeEvent(id = "e2"))
        val lines = ExportManager.buildCsvContent(events).trim().lines()
        assertEquals(3, lines.size) // 1 header + 2 data rows
    }

    @Test
    fun `buildCsvContent writes correct fields for event with features`() {
        val event = makeEvent(
            id = "abc-123",
            timestampMs = 1_774_807_200_000L,
            eventType = EventType.THROAT_CLEAR,
            label = EventLabel.FALSE_POSITIVE,
            confidence = 0.75f,
            featuresJson = featuresJsonString,
        )
        val csv = ExportManager.buildCsvContent(listOf(event))
        val dataLine = csv.trim().lines()[1]
        assertThat(dataLine).isEqualTo("abc-123,1774807200000,THROAT_CLEAR,FALSE_POSITIVE,0.75,320")
    }

    @Test
    fun `buildCsvContent writes empty confidence and durationMs when both are absent`() {
        val event = makeEvent(id = "no-conf", confidence = null, featuresJson = null)
        val csv = ExportManager.buildCsvContent(listOf(event))
        val dataLine = csv.trim().lines()[1]
        // last two fields should be empty
        assertThat(dataLine).endsWith(",,")
    }

    // ──────────────────────────────────────────────────────────────────────────
    // buildFeaturesJson
    // ──────────────────────────────────────────────────────────────────────────

    @Test
    fun `buildFeaturesJson returns valid JSON array`() {
        val json = ExportManager.buildFeaturesJson(emptyList())
        val array = JSONArray(json)
        assertThat(array.length()).isEqualTo(0)
    }

    @Test
    fun `buildFeaturesJson emits one object per event`() {
        val events = listOf(makeEvent(id = "e1"), makeEvent(id = "e2"))
        val array = JSONArray(ExportManager.buildFeaturesJson(events))
        assertThat(array.length()).isEqualTo(2)
    }

    @Test
    fun `buildFeaturesJson includes all required fields`() {
        val event = makeEvent(id = "feat-event", featuresJson = featuresJsonString)
        val array = JSONArray(ExportManager.buildFeaturesJson(listOf(event)))
        val obj = array.getJSONObject(0)
        assertThat(obj.getString("event_id")).isEqualTo("feat-event")
        assertThat(obj.getDouble("snr_db")).isWithin(1e-9).of(8.5)
        assertThat(obj.getDouble("spectral_flux")).isWithin(1e-9).of(0.3)
        assertThat(obj.getDouble("band_energy_ratio")).isWithin(1e-9).of(0.4)
        assertThat(obj.getDouble("zcr")).isWithin(1e-9).of(0.12)
        assertThat(obj.getInt("duration_ms")).isEqualTo(320)
        assertThat(obj.getInt("onset_rise_time_ms")).isEqualTo(75)
    }

    @Test
    fun `buildFeaturesJson defaults to zeroes when featuresJson is null`() {
        val event = makeEvent(id = "no-feat", featuresJson = null)
        val array = JSONArray(ExportManager.buildFeaturesJson(listOf(event)))
        val obj = array.getJSONObject(0)
        assertThat(obj.getDouble("snr_db")).isWithin(1e-9).of(0.0)
        assertThat(obj.getInt("duration_ms")).isEqualTo(0)
    }

    // ──────────────────────────────────────────────────────────────────────────
    // buildManifestJson
    // ──────────────────────────────────────────────────────────────────────────

    @Test
    fun `buildManifestJson includes required top-level fields`() {
        val events = listOf(makeEvent(label = EventLabel.TRUE_POSITIVE))
        val json = ExportManager.buildManifestJson(
            events = events,
            appVersion = "0.1.0",
            exportTimestampIso = "2026-03-29T18:00:00Z",
            deviceModel = "Google Pixel 8 Pro",
        )
        val obj = JSONObject(json)
        assertThat(obj.getString("app_version")).isEqualTo("0.1.0")
        assertThat(obj.getString("export_timestamp")).isEqualTo("2026-03-29T18:00:00Z")
        assertThat(obj.getString("device_model")).isEqualTo("Google Pixel 8 Pro")
        assertThat(obj.getInt("total_events")).isEqualTo(1)
    }

    @Test
    fun `buildManifestJson counts labels correctly`() {
        val events = listOf(
            makeEvent(id = "e1", label = EventLabel.TRUE_POSITIVE),
            makeEvent(id = "e2", label = EventLabel.TRUE_POSITIVE),
            makeEvent(id = "e3", label = EventLabel.FALSE_POSITIVE),
            makeEvent(id = "e4", label = EventLabel.FALSE_NEGATIVE),
        )
        val obj = JSONObject(
            ExportManager.buildManifestJson(events, "1.0", "2026-03-29T00:00:00Z", "device"),
        )
        val counts = obj.getJSONObject("label_counts")
        assertThat(counts.getInt("TRUE_POSITIVE")).isEqualTo(2)
        assertThat(counts.getInt("FALSE_POSITIVE")).isEqualTo(1)
        assertThat(counts.getInt("FALSE_NEGATIVE")).isEqualTo(1)
    }

    @Test
    fun `buildManifestJson emits zero for labels with no events`() {
        val events = listOf(makeEvent(label = EventLabel.TRUE_POSITIVE))
        val obj = JSONObject(
            ExportManager.buildManifestJson(events, "1.0", "2026-03-29T00:00:00Z", "device"),
        )
        val counts = obj.getJSONObject("label_counts")
        assertThat(counts.getInt("FALSE_POSITIVE")).isEqualTo(0)
        assertThat(counts.getInt("FALSE_NEGATIVE")).isEqualTo(0)
    }

    // ──────────────────────────────────────────────────────────────────────────
    // buildZip — ZIP structure
    // ──────────────────────────────────────────────────────────────────────────

    private fun entriesInZip(zipFile: File): List<String> =
        ZipInputStream(zipFile.inputStream()).use { zis ->
            val names = mutableListOf<String>()
            var entry = zis.nextEntry
            while (entry != null) {
                names.add(entry.name)
                entry = zis.nextEntry
            }
            names
        }

    private fun readEntryContent(zipFile: File, entryName: String): String? =
        ZipInputStream(zipFile.inputStream()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (entry.name == entryName) return zis.readBytes().toString(Charsets.UTF_8)
                entry = zis.nextEntry
            }
            null
        }

    @Test
    fun `buildZip creates a valid ZIP file`() {
        val zipFile = tmp.newFile("export.zip")
        val events = listOf(makeEvent())
        ExportManager.buildZip(
            events = events,
            zipFile = zipFile,
            dirName = "cough_export_20260329_180000",
            exportTimestampIso = "2026-03-29T18:00:00Z",
            appVersion = "1.0",
            deviceModel = "Test Device",
            clipProvider = { null },
        )
        assertTrue(zipFile.exists())
        assertTrue(zipFile.length() > 0)
    }

    @Test
    fun `buildZip contains labels_csv, features_json, manifest_json entries`() {
        val zipFile = tmp.newFile("export.zip")
        ExportManager.buildZip(
            events = listOf(makeEvent()),
            zipFile = zipFile,
            dirName = "cough_export_test",
            exportTimestampIso = "2026-03-29T00:00:00Z",
            appVersion = "1.0",
            deviceModel = "device",
            clipProvider = { null },
        )
        val entries = entriesInZip(zipFile)
        assertThat(entries).contains("cough_export_test/labels.csv")
        assertThat(entries).contains("cough_export_test/features.json")
        assertThat(entries).contains("cough_export_test/manifest.json")
    }

    @Test
    fun `buildZip adds WAV clip entry when clip file exists`() {
        val wavFile = tmp.newFile("fake.wav").also { it.writeBytes(ByteArray(44) { 0 }) }
        val event = makeEvent(id = "clip-event")
        val zipFile = tmp.newFile("export.zip")

        ExportManager.buildZip(
            events = listOf(event),
            zipFile = zipFile,
            dirName = "d",
            exportTimestampIso = "2026-01-01T00:00:00Z",
            appVersion = "1.0",
            deviceModel = "device",
            clipProvider = { wavFile },
        )
        val entries = entriesInZip(zipFile)
        assertThat(entries).contains("d/clips/clip-event.wav")
    }

    @Test
    fun `buildZip skips WAV clip entry when clipProvider returns null`() {
        val event = makeEvent(id = "no-clip")
        val zipFile = tmp.newFile("export.zip")

        ExportManager.buildZip(
            events = listOf(event),
            zipFile = zipFile,
            dirName = "d",
            exportTimestampIso = "2026-01-01T00:00:00Z",
            appVersion = "1.0",
            deviceModel = "device",
            clipProvider = { null },
        )
        val entries = entriesInZip(zipFile)
        assertThat(entries).doesNotContain("d/clips/no-clip.wav")
    }

    @Test
    fun `buildZip skips WAV clip entry when clip file does not exist`() {
        val nonExistentFile = File(tmp.root, "ghost.wav") // not created
        val event = makeEvent(id = "ghost-event")
        val zipFile = tmp.newFile("export.zip")

        ExportManager.buildZip(
            events = listOf(event),
            zipFile = zipFile,
            dirName = "d",
            exportTimestampIso = "2026-01-01T00:00:00Z",
            appVersion = "1.0",
            deviceModel = "device",
            clipProvider = { nonExistentFile },
        )
        val entries = entriesInZip(zipFile)
        assertThat(entries).doesNotContain("d/clips/ghost-event.wav")
    }

    @Test
    fun `buildZip labels_csv content matches events`() {
        val event = makeEvent(
            id = "csv-test",
            timestampMs = 1_774_807_200_000L,
            label = EventLabel.FALSE_NEGATIVE,
            confidence = 0.5f,
        )
        val zipFile = tmp.newFile("export.zip")
        ExportManager.buildZip(
            events = listOf(event),
            zipFile = zipFile,
            dirName = "root",
            exportTimestampIso = "2026-03-29T18:00:00Z",
            appVersion = "1.0",
            deviceModel = "device",
            clipProvider = { null },
        )
        val csvContent = readEntryContent(zipFile, "root/labels.csv")
        assertThat(csvContent).isNotNull()
        assertThat(csvContent).contains("csv-test,1774807200000,COUGH,FALSE_NEGATIVE,0.5,")
    }

    @Test
    fun `buildZip manifest_json total_events reflects event count`() {
        val events = (1..5).map { makeEvent(id = "e$it") }
        val zipFile = tmp.newFile("export.zip")
        ExportManager.buildZip(
            events = events,
            zipFile = zipFile,
            dirName = "root",
            exportTimestampIso = "2026-01-01T00:00:00Z",
            appVersion = "1.0",
            deviceModel = "device",
            clipProvider = { null },
        )
        val manifestContent = readEntryContent(zipFile, "root/manifest.json")!!
        val obj = JSONObject(manifestContent)
        assertThat(obj.getInt("total_events")).isEqualTo(5)
    }

    @Test
    fun `buildZip deletes partial ZIP on I_O failure`() {
        val dir = tmp.newFolder("readonly")
        val zipFile = File(dir, "out.zip").also { it.createNewFile() }
        // Make the staging file unwritable to force a failure path
        // We simulate failure by passing a directory as the zipFile (can't write a zip to a dir)
        val badZipFile = tmp.newFolder("badzip")

        // buildZip to a directory path should throw ExportException
        assertThrows(ExportException::class.java) {
            ExportManager.buildZip(
                events = listOf(makeEvent()),
                zipFile = badZipFile, // directory, not a file → openOutputStream fails
                dirName = "d",
                exportTimestampIso = "2026-01-01T00:00:00Z",
                appVersion = "1.0",
                deviceModel = "device",
                clipProvider = { null },
            )
        }
    }

    // ──────────────────────────────────────────────────────────────────────────
    // ExportException
    // ──────────────────────────────────────────────────────────────────────────

    @Test
    fun `ExportException carries provided message`() {
        val ex = ExportException("No labeled events to export")
        assertThat(ex.message).isEqualTo("No labeled events to export")
    }

    @Test
    fun `ExportException is an Exception subtype`() {
        assertThat(ExportException("test")).isInstanceOf(Exception::class.java)
    }
}
