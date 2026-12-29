package com.libreproject.core.data.db

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.libreproject.core.data.WorkingCopyCoordinator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Room schema & migration verification suite powered by `androidx.room:room-testing` and
 * Robolectric so schema exports, DAO SQL, and future migrations run on JVM CI (G8).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibreDatabaseMigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        LibreDatabase::class.java,
    )

    @Test
    fun version1SchemaMatchesRoomAndPreservesRealDaoOperations() = runBlocking {
        val dbName = "libre-v1-verify.db"
        // Create DB directly from the exported schemas/com.libreproject.core.data.db.LibreDatabase/1.json.
        helper.createDatabase(dbName, 1).apply {
            execSQL(
                """
                INSERT INTO recent_documents
                    (uriRaw, displayName, mimeType, familyName, lastOpenedEpochMillis, fileSizeBytes, isPinned)
                VALUES
                    ('file:///docs/Report.odt', 'Report.odt', 'application/vnd.oasis.opendocument.text', 'WRITER', 1000, 2048, 1)
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO session_journals
                    (sessionId, originUriRaw, workingFilePath, displayName, mimeType, state, originLastModifiedMillis, lastCheckpointMillis, hasUnflushedChanges)
                VALUES
                    ('s-recover', 'file:///docs/Report.odt', '/tmp/s-recover/doc.odt', 'Report.odt', 'application/vnd.oasis.opendocument.text', '${WorkingCopyCoordinator.STATE_CLOSED_UNFLUSHED}', 900, 1200, 1),
                    ('s-clean', 'file:///docs/Done.odt', '/tmp/s-clean/doc.odt', 'Done.odt', 'application/vnd.oasis.opendocument.text', '${WorkingCopyCoordinator.STATE_CLOSED_CLEAN}', 800, 1100, 0)
                """.trimIndent(),
            )
            close()
        }

        val roomDb = Room.databaseBuilder(
            ApplicationProvider.getApplicationContext(),
            LibreDatabase::class.java,
            dbName,
        )
            .addMigrations(*LibreDatabaseMigrations.ALL)
            .allowMainThreadQueries()
            .build()

        try {
            // Re-opening a pinned document preserves isPinned via real SQLite @Transaction upsertKeepingPin.
            roomDb.recentDocumentDao().upsertKeepingPin(
                RecentDocumentEntity(
                    uriRaw = "file:///docs/Report.odt",
                    displayName = "Report.odt",
                    mimeType = "application/vnd.oasis.opendocument.text",
                    familyName = "WRITER",
                    lastOpenedEpochMillis = 2000L,
                    fileSizeBytes = 4096L,
                    isPinned = false,
                ),
            )
            val recents = roomDb.recentDocumentDao().observeAll().first()
            assertEquals(1, recents.size)
            assertTrue("Pinned flag must survive reopen in real SQLite", recents.single().isPinned)
            assertEquals(4096L, recents.single().fileSizeBytes)

            // Pending recovery query excludes clean sessions and keeps unflushed recovery rows.
            val pending = roomDb.sessionJournalDao().listPendingRecoveries()
            assertEquals(listOf("s-recover"), pending.map { it.sessionId })

            // In-place rename DAO query updates both originUriRaw and displayName (G10).
            roomDb.sessionJournalDao().updateOrigin(
                sessionId = "s-recover",
                originUriRaw = "file:///docs/Renamed.odt",
                displayName = "Renamed.odt",
            )
            val updated = roomDb.sessionJournalDao().findBySessionId("s-recover")
            assertNotNull(updated)
            assertEquals("file:///docs/Renamed.odt", updated!!.originUriRaw)
            assertEquals("Renamed.odt", updated.displayName)

            // Startup cleanup removes cleanly closed rows while retaining pending recoveries.
            roomDb.sessionJournalDao().deleteFinished(startedBefore = 5_000L, liveSessionIds = setOf("live-1"))
            assertNull(roomDb.sessionJournalDao().findBySessionId("s-clean"))
            assertNotNull(roomDb.sessionJournalDao().findBySessionId("s-recover"))
        } finally {
            roomDb.close()
        }
    }

    @Test
    fun migrateAllVersions_validatesFullSchemaChainFromV1ToCurrent() {
        val dbName = "libre-migrate-all.db"
        helper.createDatabase(dbName, 1).apply {
            execSQL(
                """
                INSERT INTO session_journals
                    (sessionId, originUriRaw, workingFilePath, displayName, mimeType, state, originLastModifiedMillis, lastCheckpointMillis, hasUnflushedChanges)
                VALUES
                    ('s1', 'content://provider/doc/1', '/tmp/s1/doc.odt', 'Doc.odt', 'application/vnd.oasis.opendocument.text', '${WorkingCopyCoordinator.STATE_ACTIVE}', 100, 200, 1)
                """.trimIndent(),
            )
            close()
        }

        // Verify every step 1 -> CURRENT_VERSION has a registered migration when version > 1.
        for (fromVersion in 1 until LibreDatabase.CURRENT_VERSION) {
            assertTrue(
                "Missing registered Migration($fromVersion, ${fromVersion + 1}) in LibreDatabaseMigrations.ALL",
                LibreDatabaseMigrations.ALL.any { it.startVersion == fromVersion && it.endVersion == fromVersion + 1 },
            )
        }

        val migrated = helper.runMigrationsAndValidate(
            dbName,
            LibreDatabase.CURRENT_VERSION,
            true,
            *LibreDatabaseMigrations.ALL,
        )
        migrated.query("SELECT sessionId, displayName, hasUnflushedChanges FROM session_journals").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("s1", cursor.getString(0))
            assertEquals("Doc.odt", cursor.getString(1))
            assertEquals(1, cursor.getInt(2))
        }
        migrated.close()
    }
}
