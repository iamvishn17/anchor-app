package com.anchor.app.data.local

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.runner.RunWith

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@RunWith(AndroidJUnit4::class)
class AnchorSyncRaceTest {
    @Test
    fun oversizedAndInvalidRecordTypesAreRejectedBeforeAnyWrite() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, AnchorDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = database.dao()
            try {
                dao.saveLocalChange(
                    RecordEntity("notes-app", "note", "large", "x".repeat(60_001), 1),
                    "upsert"
                )
                throw AssertionError("Oversized payload should be rejected.")
            } catch (_: IllegalArgumentException) {
                // Expected.
            }
            assertNull(dao.record("notes-app", "note", "large"))
            assertTrue(dao.queued(System.currentTimeMillis()).isEmpty())

            try {
                dao.saveLocalChange(
                    RecordEntity("notes-app", "Bad-Type", "invalid", "{}", 2),
                    "upsert"
                )
                throw AssertionError("Invalid record type should be rejected.")
            } catch (_: IllegalArgumentException) {
                // Expected.
            }
            assertNull(dao.record("notes-app", "Bad-Type", "invalid"))
        } finally {
            database.close()
        }
    }

    @Test
    fun acknowledgementAndPullCannotReplaceAnEditMadeWhileSending() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, AnchorDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = database.dao()
            val first = RecordEntity(
                appId = "notes-app", recordType = "note", id = "note-1",
                payloadJson = """{"text":"first"}""", updatedAt = 100
            )
            dao.saveLocalChange(first, "upsert")
            val firstOperation = dao.queued(System.currentTimeMillis()).single()
            dao.updateOutbox(firstOperation.opId, "sending", 0, 0, null)

            val second = first.copy(payloadJson = """{"text":"second"}""", updatedAt = 200)
            dao.saveLocalChange(second, "upsert")
            val secondOperation = dao.queued(System.currentTimeMillis()).single()
            assertNotEquals(firstOperation.opId, secondOperation.opId)

            dao.acknowledgeOperation(
                firstOperation.opId, "notes-app", "note", "note-1", version = 1, seq = 10
            )
            val afterAck = dao.record("notes-app", "note", "note-1")!!
            assertEquals(second.payloadJson, afterAck.payloadJson)
            assertEquals("pending", afterAck.syncState)

            dao.applyServerRecord(
                RecordEntity(
                    appId = "notes-app", recordType = "note", id = "note-1",
                    payloadJson = """{"text":"old server value"}""",
                    updatedAt = 150, version = 2, serverSeq = 11, syncState = "synced"
                )
            )
            val afterPull = dao.record("notes-app", "note", "note-1")!!
            assertEquals(second.payloadJson, afterPull.payloadJson)
            assertEquals("pending", afterPull.syncState)
            assertEquals(2L, afterPull.version)
            assertEquals(11L, afterPull.serverSeq)
            assertEquals(secondOperation.opId, dao.queued(System.currentTimeMillis()).single().opId)
        } finally {
            database.close()
        }
    }
}
