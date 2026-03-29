package com.coughcounter.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented migration tests for [CoughCounterDatabase].
 *
 * Verifies both the incremental 1→2→3 path and the targeted 2→3 path.
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        CoughCounterDatabase::class.java,
    )

    private val dbName = "migration_test.db"

    /**
     * Tests the full 1 → 2 → 3 migration path.
     *
     * Creates a v1 schema, migrates through v2 to v3, then verifies that all three
     * new columns (label, snippet_path, features_json) are present in cough_events.
     */
    @Test
    fun migrate1To2To3_allNewColumnsPresent() {
        // Create v1 schema and insert a seed row.
        helper.createDatabase(dbName, 1).use { db ->
            db.execSQL(
                """
                INSERT INTO cough_events (id, detected_at_epoch_ms, local_date, source, updated_at_epoch_ms)
                VALUES ('evt-v1', 1000, '2024-01-01', 'AUTO', 2000)
                """.trimIndent()
            )
        }

        // Migrate v1 → v2.
        helper.runMigrationsAndValidate(dbName, 2, true, CoughCounterDatabase.MIGRATION_1_2)

        // Migrate v2 → v3 and validate schema against Room annotations.
        val db = helper.runMigrationsAndValidate(
            dbName, 3, true,
            CoughCounterDatabase.MIGRATION_1_2,
            CoughCounterDatabase.MIGRATION_2_3,
        )

        db.use {
            val cursor = it.query("SELECT * FROM cough_events WHERE id = 'evt-v1'")
            cursor.use { c ->
                assertThat(c.moveToFirst()).isTrue()

                // label column: default 'UNREVIEWED'
                val labelIdx = c.getColumnIndex("label")
                assertThat(labelIdx).isAtLeast(0)
                assertThat(c.getString(labelIdx)).isEqualTo("UNREVIEWED")

                // snippet_path column: nullable → null for legacy row
                val snippetIdx = c.getColumnIndex("snippet_path")
                assertThat(snippetIdx).isAtLeast(0)
                assertThat(c.isNull(snippetIdx)).isTrue()

                // features_json column: nullable → null for legacy row
                val featuresIdx = c.getColumnIndex("features_json")
                assertThat(featuresIdx).isAtLeast(0)
                assertThat(c.isNull(featuresIdx)).isTrue()
            }
        }
    }

    /**
     * Tests the targeted 2 → 3 migration path.
     *
     * Creates a v2 schema, migrates to v3, and verifies:
     * - label column exists with default 'UNREVIEWED'
     * - snippet_path column exists and is nullable (null for existing rows)
     * - features_json column exists and is nullable (null for existing rows)
     */
    @Test
    fun migrate2To3_labelDefaultIsUnreviewed_nullableColumnsAreNull() {
        // Create v2 schema and insert a seed row (no label/snippet/features columns yet).
        helper.createDatabase(dbName, 2).use { db ->
            db.execSQL(
                """
                INSERT INTO cough_events
                    (id, detected_at_epoch_ms, local_date, source, event_type, updated_at_epoch_ms)
                VALUES ('evt-v2', 1000, '2024-01-01', 'AUTO', 'COUGH', 2000)
                """.trimIndent()
            )
        }

        // Migrate v2 → v3 and validate schema against Room annotations.
        val db = helper.runMigrationsAndValidate(
            dbName, 3, true,
            CoughCounterDatabase.MIGRATION_2_3,
        )

        db.use {
            val cursor = it.query("SELECT * FROM cough_events WHERE id = 'evt-v2'")
            cursor.use { c ->
                assertThat(c.moveToFirst()).isTrue()

                // label column: DEFAULT 'UNREVIEWED' applied to existing row
                val labelIdx = c.getColumnIndex("label")
                assertThat(labelIdx).isAtLeast(0)
                assertThat(c.getString(labelIdx)).isEqualTo("UNREVIEWED")

                // snippet_path column: nullable → null for existing row
                val snippetIdx = c.getColumnIndex("snippet_path")
                assertThat(snippetIdx).isAtLeast(0)
                assertThat(c.isNull(snippetIdx)).isTrue()

                // features_json column: nullable → null for existing row
                val featuresIdx = c.getColumnIndex("features_json")
                assertThat(featuresIdx).isAtLeast(0)
                assertThat(c.isNull(featuresIdx)).isTrue()
            }
        }
    }
}
