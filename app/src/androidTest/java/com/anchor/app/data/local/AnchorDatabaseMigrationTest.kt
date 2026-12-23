package com.anchor.app.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Query
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@Dao
interface LegacyTestDao {
    @Query("SELECT * FROM outbox")
    suspend fun allOutbox(): List<OutboxEntity>
}

@Database(
    entities = [RecordEntity::class, OutboxEntity::class, SyncStateEntity::class],
    version = 1,
    exportSchema = false
)
abstract class LegacyAnchorDatabase : RoomDatabase() {
    abstract fun dao(): LegacyTestDao
}

@RunWith(AndroidJUnit4::class)
class AnchorDatabaseMigrationTest {
    @Test
    fun queuedOutboxOperationSurvivesVersionUpgrade() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "anchor-migration-test.sqlite"
        context.deleteDatabase(name)

        val legacy = Room.databaseBuilder(context, LegacyAnchorDatabase::class.java, name)
            .allowMainThreadQueries()
            .build()
        val legacyDb: SupportSQLiteDatabase = legacy.openHelper.writableDatabase
        legacyDb.execSQL(
            """INSERT INTO outbox (
                op_id, app_id, record_type, record_id, action, payload_json,
                updated_at, status, attempts, next_attempt_at, last_error, created_at
            ) VALUES (
                'queued-op', 'task-tracker', 'task', 'task-1', 'upsert', '{"title":"unsent"}',
                123, 'queued', 0, 0, NULL, 123
            )"""
        )
        legacy.close()

        val upgraded = Room.databaseBuilder(context, AnchorDatabase::class.java, name)
            .addMigrations(AnchorDatabase.MIGRATION_1_2)
            .allowMainThreadQueries()
            .build()
        val cursor = upgraded.openHelper.readableDatabase.query(
            "SELECT COUNT(*) FROM outbox WHERE op_id='queued-op'"
        )
        cursor.use {
            it.moveToFirst()
            assertEquals(1, it.getInt(0))
        }
        upgraded.close()
        context.deleteDatabase(name)
    }
}
