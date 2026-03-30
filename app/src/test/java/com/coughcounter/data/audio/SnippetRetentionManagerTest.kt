package com.coughcounter.data.audio

import android.content.Context
import com.coughcounter.data.model.CoughEvent
import com.coughcounter.data.model.CoughSource
import com.coughcounter.data.model.DailyCount
import com.coughcounter.data.model.EventLabel
import com.coughcounter.data.repository.CoughRepository
import com.coughcounter.domain.EventType
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Unit tests for [SnippetRetentionManager] verifying the 7-day / 500-clip retention policy.
 *
 * Uses:
 * - [FakeAudioSnippetManager] — subclass of [AudioSnippetManager] that overrides file ops with
 *   in-memory state backed by a [TemporaryFolder].
 * - [FakeCoughRepositoryForRetention] — lightweight fake that only records [clearSnippetPath] calls.
 */
class SnippetRetentionManagerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var fakeSnippetManager: FakeAudioSnippetManager
    private lateinit var fakeRepository: FakeCoughRepositoryForRetention
    private lateinit var manager: SnippetRetentionManager

    @Before
    fun setUp() {
        fakeSnippetManager = FakeAudioSnippetManager()
        fakeRepository = FakeCoughRepositoryForRetention()
        manager = SnippetRetentionManager(fakeSnippetManager, fakeRepository)
    }

    // ── Helper ───────────────────────────────────────────────────────────────

    /** Creates a fake WAV file with the given [name] and [lastModifiedMs]. */
    private fun makeClip(name: String, lastModifiedMs: Long): File {
        val file = tmp.newFile(name)
        file.setLastModified(lastModifiedMs)
        fakeSnippetManager.addFile(file)
        return file
    }

    private val now get() = System.currentTimeMillis()

    // ── prune() — age policy ─────────────────────────────────────────────────

    @Test
    fun `prune - age policy - deletes clips older than 7 days`() = runTest {
        val oldClip = makeClip("1000.wav", now - SnippetRetentionManager.MAX_AGE_MS - 1_000)

        manager.prune()

        assertThat(fakeSnippetManager.deletedIds).contains(1000L)
        assertThat(fakeRepository.clearedPaths).contains(oldClip.absolutePath)
    }

    @Test
    fun `prune - age policy - retains clips within 7 days`() = runTest {
        makeClip("2000.wav", now - SnippetRetentionManager.MAX_AGE_MS + 60_000)

        manager.prune()

        assertThat(fakeSnippetManager.deletedIds).doesNotContain(2000L)
        assertThat(fakeRepository.clearedPaths).isEmpty()
    }

    @Test
    fun `prune - age policy - retains clips 1 second newer than cutoff`() = runTest {
        // 1 second NEWER than cutoff — must be retained regardless of slight time advance.
        makeClip("3000.wav", now - SnippetRetentionManager.MAX_AGE_MS + 1_000)

        manager.prune()

        assertThat(fakeSnippetManager.deletedIds).doesNotContain(3000L)
    }

    @Test
    fun `prune - age policy - never deletes missed_cough_pending_wav`() = runTest {
        val tempFile = makeClip(
            SnippetRetentionManager.TEMP_FILE_NAME,
            now - SnippetRetentionManager.MAX_AGE_MS - 1_000_000,
        )

        manager.prune()

        assertThat(fakeSnippetManager.deletedIds).isEmpty()
        assertThat(fakeRepository.clearedPaths).doesNotContain(tempFile.absolutePath)
    }

    @Test
    fun `prune - age policy - skips files with non-Long names`() = runTest {
        makeClip("not_a_number.wav", now - SnippetRetentionManager.MAX_AGE_MS - 1_000)

        manager.prune()

        // Should not crash; no deletion attempted
        assertThat(fakeSnippetManager.deletedIds).isEmpty()
    }

    // ── prune() — count policy ───────────────────────────────────────────────

    @Test
    fun `prune - count policy - deletes oldest when over 500`() = runTest {
        // Add 502 recent clips; all within 7 days (age policy won't touch them)
        // Oldest two: eventId 1 and 2
        makeClip("1.wav", now - 600_000)   // oldest
        makeClip("2.wav", now - 500_000)   // second oldest
        for (i in 3..502) {
            makeClip("$i.wav", now - 1_000)
        }

        manager.prune()

        // 502 clips → need to delete 2 (502 - 500)
        assertThat(fakeSnippetManager.deletedIds).containsExactly(1L, 2L)
    }

    @Test
    fun `prune - count policy - does nothing when at or below 500`() = runTest {
        for (i in 1..500) {
            makeClip("$i.wav", now - 1_000)
        }

        manager.prune()

        assertThat(fakeSnippetManager.deletedIds).isEmpty()
    }

    @Test
    fun `prune - count policy - never counts or deletes missed_cough_pending_wav`() = runTest {
        // 500 regular + 1 temp — count policy should not delete the temp file
        for (i in 1..500) {
            makeClip("$i.wav", now - 1_000)
        }
        val tempFile = makeClip(SnippetRetentionManager.TEMP_FILE_NAME, now - 500_000)

        manager.prune()

        // Temp should never be in deletedIds
        assertThat(fakeRepository.clearedPaths).doesNotContain(tempFile.absolutePath)
        assertThat(fakeSnippetManager.deletedIds).isEmpty()
    }

    @Test
    fun `prune - count policy - clears snippet path in DB for count-pruned clips`() = runTest {
        val oldFile = makeClip("1.wav", now - 600_000)
        for (i in 2..501) {
            makeClip("$i.wav", now - 1_000)
        }

        manager.prune()

        assertThat(fakeRepository.clearedPaths).contains(oldFile.absolutePath)
    }

    // ── prune() — combined age + count ──────────────────────────────────────

    @Test
    fun `prune - age and count both run - age removes first then count cap is checked`() = runTest {
        // 1 old clip (will be age-pruned) + 500 recent clips = 501 total
        // After age prune: 500 remain → count prune does nothing
        makeClip("999.wav", now - SnippetRetentionManager.MAX_AGE_MS - 1_000)
        for (i in 1..500) {
            makeClip("$i.wav", now - 1_000)
        }

        manager.prune()

        // Only the old clip was deleted
        assertThat(fakeSnippetManager.deletedIds).containsExactly(999L)
    }

    // ── prune() — idempotency ────────────────────────────────────────────────

    @Test
    fun `prune - is idempotent when called twice`() = runTest {
        makeClip("10.wav", now - SnippetRetentionManager.MAX_AGE_MS - 1_000)

        manager.prune()
        val deletedAfterFirst = fakeSnippetManager.deletedIds.toList()
        val clearedAfterFirst = fakeRepository.clearedPaths.toList()

        manager.prune() // second call — files already gone from fake manager

        // No additional deletions on the second pass
        assertThat(fakeSnippetManager.deletedIds).isEqualTo(deletedAfterFirst)
        assertThat(fakeRepository.clearedPaths).isEqualTo(clearedAfterFirst)
    }

    // ── prune() — empty directory ────────────────────────────────────────────

    @Test
    fun `prune - does nothing when no clips exist`() = runTest {
        manager.prune()

        assertThat(fakeSnippetManager.deletedIds).isEmpty()
        assertThat(fakeRepository.clearedPaths).isEmpty()
    }

    // ── pruneIfOverLimit() ───────────────────────────────────────────────────

    @Test
    fun `pruneIfOverLimit - returns immediately when clip count is at or below 500`() = runTest {
        for (i in 1..500) {
            makeClip("$i.wav", now - 1_000)
        }

        manager.pruneIfOverLimit()

        assertThat(fakeSnippetManager.deletedIds).isEmpty()
    }

    @Test
    fun `pruneIfOverLimit - delegates to prune when over 500`() = runTest {
        val oldest = makeClip("1.wav", now - 600_000)
        for (i in 2..501) {
            makeClip("$i.wav", now - 1_000)
        }

        manager.pruneIfOverLimit()

        assertThat(fakeSnippetManager.deletedIds).contains(1L)
        assertThat(fakeRepository.clearedPaths).contains(oldest.absolutePath)
    }

    @Test
    fun `pruneIfOverLimit - does not call prune when count is zero`() = runTest {
        manager.pruneIfOverLimit()

        assertThat(fakeSnippetManager.deletedIds).isEmpty()
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Test doubles
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Subclass of [AudioSnippetManager] that overrides all file-operation methods with in-memory
 * state, allowing [SnippetRetentionManager] to be tested without a real Android context.
 *
 * The superclass is initialised with an [android.app.Application] stub (available in the JVM
 * unit-test android.jar with `isReturnDefaultValues = true`). Every method that would use
 * `context.filesDir` is overridden, so the stub context is never accessed.
 */
private class FakeAudioSnippetManager : AudioSnippetManager(android.app.Application()) {

    private val files = mutableListOf<File>()
    val deletedIds = mutableListOf<Long>()

    fun addFile(file: File) {
        files.add(file)
    }

    override fun listAllClips(): List<File> = files.toList()

    override fun clipCount(): Int = files.size

    override suspend fun deleteClip(eventId: Long) {
        files.removeAll { it.name == "$eventId.wav" }
        deletedIds.add(eventId)
    }
}

/**
 * Minimal fake [CoughRepository] that only records [clearSnippetPath] calls.
 * All other methods throw [UnsupportedOperationException] since retention does not use them.
 */
private class FakeCoughRepositoryForRetention : CoughRepository {

    val clearedPaths = mutableListOf<String>()

    override suspend fun clearSnippetPath(snippetPath: String) {
        clearedPaths.add(snippetPath)
    }

    // ── Unused by SnippetRetentionManager ────────────────────────────────────

    override suspend fun insertEvent(
        detectedAtEpochMs: Long,
        source: CoughSource,
        confidence: Float?,
        note: String?,
        eventType: EventType,
    ): Result<CoughEvent> = error("not used by retention")

    override suspend fun softDeleteEvent(eventId: String): Result<Unit> =
        error("not used by retention")

    override suspend fun editTimestamp(
        originalId: String,
        correctedEpochMs: Long,
        source: CoughSource,
        confidence: Float?,
        note: String?,
    ): Result<CoughEvent> = error("not used by retention")

    override suspend fun editNote(eventId: String, newNote: String?): Result<Unit> =
        error("not used by retention")

    override fun observeEventsForDate(localDate: String): Flow<List<CoughEvent>> =
        error("not used by retention")

    override fun getDailyCount(date: String, eventType: EventType): Flow<DailyCount?> =
        error("not used by retention")

    override fun getTotalDailyCount(date: String): Flow<Int> =
        error("not used by retention")

    override fun observeAllDailyCounts(): Flow<List<DailyCount>> =
        error("not used by retention")

    override suspend fun updateEventLabel(eventId: String, label: EventLabel) =
        error("not used by retention")

    override suspend fun updateEventSnippetPath(eventId: String, path: String) =
        error("not used by retention")

    override fun getEventsForExport(): Flow<List<CoughEvent>> =
        error("not used by retention")

    override suspend fun getEventById(eventId: String): CoughEvent? =
        error("not used by retention")

    override suspend fun updateEventType(eventId: String, newType: EventType): Result<Unit> =
        error("not used by retention")
}
