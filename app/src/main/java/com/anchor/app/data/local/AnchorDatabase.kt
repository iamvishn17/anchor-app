package com.anchor.app.data.local

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "records", primaryKeys = ["app_id", "record_type", "id"], indices = [Index(value = ["server_seq"])])
data class RecordEntity(
    @ColumnInfo(name="app_id") val appId: String,
    @ColumnInfo(name="record_type") val recordType: String,
    val id: String,
    @ColumnInfo(name="payload_json") val payloadJson: String,
    @ColumnInfo(name="updated_at") val updatedAt: Long,
    val version: Long = 0,
    @ColumnInfo(name="server_seq") val serverSeq: Long = 0,
    val deleted: Boolean = false,
    @ColumnInfo(name="sync_state") val syncState: String = "pending",
    @ColumnInfo(name="last_error") val lastError: String? = null
)

data class RecordStamp(
    @ColumnInfo(name="app_id") val appId: String,
    @ColumnInfo(name="record_type") val recordType: String,
    val id: String,
    @ColumnInfo(name="updated_at") val updatedAt: Long,
    val version: Long,
    @ColumnInfo(name="server_seq") val serverSeq: Long
)

data class RecordKey(
    @ColumnInfo(name="app_id") val appId: String,
    @ColumnInfo(name="record_type") val recordType: String,
    val id: String
)

@Entity(tableName = "outbox", indices = [Index(value = ["status", "next_attempt_at"])])
data class OutboxEntity(
    @PrimaryKey @ColumnInfo(name="op_id") val opId: String,
    @ColumnInfo(name="app_id") val appId: String,
    @ColumnInfo(name="record_type") val recordType: String,
    @ColumnInfo(name="record_id") val recordId: String,
    val action: String,
    @ColumnInfo(name="payload_json") val payloadJson: String?,
    @ColumnInfo(name="updated_at") val updatedAt: Long,
    val status: String = "queued",
    val attempts: Int = 0,
    @ColumnInfo(name="next_attempt_at") val nextAttemptAt: Long = 0,
    @ColumnInfo(name="last_error") val lastError: String? = null,
    @ColumnInfo(name="created_at") val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "sync_state")
data class SyncStateEntity(
    @PrimaryKey @ColumnInfo(name="account_id") val accountId: String,
    @ColumnInfo(name="device_id") val deviceId: String,
    @ColumnInfo(name="last_seq") val lastSeq: Long = 0,
    @ColumnInfo(name="snapshot_done") val snapshotDone: Boolean = false,
    @ColumnInfo(name="snapshot_seq") val snapshotSeq: Long = 0,
    @ColumnInfo(name="last_success_at") val lastSuccessAt: Long? = null,
    @ColumnInfo(name="last_error") val lastError: String? = null,
    @ColumnInfo(name="schema_version") val schemaVersion: Int = 1
)

@Entity(tableName = "package_state")
data class PackageStateEntity(
    @PrimaryKey @ColumnInfo(name = "app_id") val appId: String,
    val version: String,
    val sha256: String,
    @ColumnInfo(name = "local_path") val localPath: String,
    @ColumnInfo(name = "storage_path") val storagePath: String? = null,
    val state: String = "publish_pending",
    @ColumnInfo(name = "last_error") val lastError: String? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: Long = System.currentTimeMillis()
)

@Dao
interface AnchorDao {
    @Query("SELECT * FROM records WHERE app_id=:appId AND record_type=:type AND id=:id LIMIT 1")
    fun observeRecord(appId: String, type: String, id: String): Flow<RecordEntity?>

    @Query("SELECT * FROM records WHERE app_id=:appId AND record_type=:type AND deleted=0 ORDER BY updated_at DESC")
    fun observeRecords(appId: String, type: String): Flow<List<RecordEntity>>

    @Query("SELECT * FROM records WHERE app_id=:appId AND record_type=:type AND deleted=0")
    suspend fun records(appId: String, type: String): List<RecordEntity>

    /** Which records exist and whether they changed, without reading their contents. */
    @Query("SELECT app_id, record_type, id, updated_at, version, server_seq FROM records WHERE deleted=0 AND record_type IN (:types)")
    fun observeStamps(types: List<String>): Flow<List<RecordStamp>>

    /** Records of several kinds, each written as "app/type". */
    @Query("SELECT * FROM records WHERE deleted=0 AND app_id || '/' || record_type IN (:kinds)")
    fun observeRecordsOf(kinds: List<String>): Flow<List<RecordEntity>>

    @Query("SELECT * FROM records WHERE deleted=0 AND app_id || '/' || record_type IN (:kinds)")
    suspend fun recordsOf(kinds: List<String>): List<RecordEntity>

    @Query("SELECT id FROM records WHERE deleted=1 AND app_id=:appId AND record_type=:type")
    suspend fun deletedIds(appId: String, type: String): List<String>

    @Query("SELECT app_id, record_type, id, updated_at, version, server_seq FROM records WHERE deleted=0 AND app_id=:appId")
    suspend fun stampsOf(appId: String): List<RecordStamp>

    @Query("SELECT * FROM records WHERE app_id=:appId AND record_type=:type AND id=:id LIMIT 1")
    suspend fun record(appId: String, type: String, id: String): RecordEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putRecord(record: RecordEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putOutbox(op: OutboxEntity)

    @Query("SELECT * FROM outbox WHERE status='queued' AND next_attempt_at <= :now ORDER BY created_at LIMIT 100")
    suspend fun queued(now: Long): List<OutboxEntity>

    @Query("UPDATE outbox SET status='queued', attempts=attempts+1 WHERE status='sending'")
    suspend fun resetSending()

    @Query("SELECT COUNT(*) FROM outbox WHERE status IN ('queued','sending')")
    fun observePendingCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM outbox WHERE status='failed'")
    fun observeFailedCount(): Flow<Int>

    @Query("SELECT * FROM outbox WHERE status='failed' ORDER BY created_at")
    fun observeFailedOperations(): Flow<List<OutboxEntity>>

    @Query("SELECT * FROM outbox WHERE op_id=:opId LIMIT 1")
    suspend fun outboxOperation(opId: String): OutboxEntity?

    @Query("UPDATE records SET sync_state='pending', last_error=NULL WHERE app_id=:app AND record_type=:type AND id=:id")
    suspend fun markPending(app: String, type: String, id: String)

    @Transaction
    suspend fun retryFailedOperation(opId: String) {
        val operation = outboxOperation(opId) ?: return
        if (hasOtherActiveOperation(opId, operation.appId, operation.recordType, operation.recordId)) {
            // A newer edit is already queued or sending; it supersedes this rejected operation.
            deleteOutbox(opId)
        } else {
            updateOutbox(opId, "queued", 0, 0, null)
        }
        markPending(operation.appId, operation.recordType, operation.recordId)
    }

    @Transaction
    suspend fun useServerVersionForFailedOperation(opId: String) {
        val operation = outboxOperation(opId) ?: return
        deleteOutbox(opId)
        if (hasPendingFor(operation.appId, operation.recordType, operation.recordId)) {
            markPending(operation.appId, operation.recordType, operation.recordId)
        } else {
            // sync_changes never returns this record again, because its sequence was already
            // passed. A new snapshot brings the server's copy, or removes a record it never had.
            discardLocalEdit(operation.appId, operation.recordType, operation.recordId)
            requestSnapshot()
        }
    }

    @Query("UPDATE records SET sync_state='synced', last_error=NULL WHERE app_id=:app AND record_type=:type AND id=:id")
    suspend fun discardLocalEdit(app: String, type: String, id: String)

    @Query("UPDATE sync_state SET snapshot_done=0")
    suspend fun requestSnapshot()

    @Query("UPDATE outbox SET status=:status, attempts=:attempts, next_attempt_at=:next, last_error=:error WHERE op_id=:opId")
    suspend fun updateOutbox(opId: String, status: String, attempts: Int, next: Long, error: String?)

    @Query("DELETE FROM outbox WHERE op_id=:opId")
    suspend fun deleteOutbox(opId: String)

    @Query("SELECT * FROM sync_state WHERE account_id=:accountId LIMIT 1")
    suspend fun syncState(accountId: String): SyncStateEntity?

    @Query("SELECT MAX(last_success_at) FROM sync_state")
    fun observeLastSuccess(): Flow<Long?>

    @Query("SELECT account_id FROM sync_state ORDER BY COALESCE(last_success_at, 0) DESC LIMIT 1")
    suspend fun lastAccountId(): String?

    @Query("SELECT EXISTS(SELECT 1 FROM records) OR EXISTS(SELECT 1 FROM outbox) OR EXISTS(SELECT 1 FROM package_state)")
    suspend fun hasLocalData(): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putSyncState(state: SyncStateEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putPackageState(state: PackageStateEntity)

    @Query("SELECT * FROM package_state WHERE state='publish_pending' ORDER BY updated_at")
    suspend fun pendingPackageStates(): List<PackageStateEntity>

    @Query("UPDATE package_state SET state=:state, storage_path=:storagePath, last_error=:error, updated_at=:updatedAt WHERE app_id=:appId")
    suspend fun updatePackageState(appId: String, state: String, storagePath: String?, error: String?, updatedAt: Long)

    @Query("DELETE FROM package_state")
    suspend fun clearPackageStates()

    @Query("DELETE FROM package_state WHERE app_id=:appId")
    suspend fun deletePackageState(appId: String)

    @Query("UPDATE records SET sync_state='synced', version=:version, server_seq=:seq, last_error=NULL WHERE app_id=:app AND record_type=:type AND id=:id")
    suspend fun markSynced(app: String, type: String, id: String, version: Long, seq: Long)

    @Query("UPDATE records SET sync_state='failed', last_error=:error WHERE app_id=:app AND record_type=:type AND id=:id")
    suspend fun markFailed(app: String, type: String, id: String, error: String)

    @Query("SELECT EXISTS(SELECT 1 FROM outbox WHERE app_id=:app AND record_type=:type AND record_id=:id AND op_id!=:opId AND status IN ('queued','sending'))")
    suspend fun hasOtherActiveOperation(opId: String, app: String, type: String, id: String): Boolean

    @Transaction
    suspend fun rejectOperation(
        opId: String, app: String, type: String, id: String,
        attempts: Int, error: String
    ) {
        updateOutbox(opId, "failed", attempts, 0, error)
        if (hasOtherActiveOperation(opId, app, type, id)) markPending(app, type, id)
        else markFailed(app, type, id, error)
    }

    @Transaction
    suspend fun acknowledgeOperation(
        opId: String, app: String, type: String, id: String, version: Long, seq: Long
    ) {
        deleteOutbox(opId)
        val local = record(app, type, id) ?: return
        val stillPending = hasPendingFor(app, type, id)
        putRecord(local.copy(
            version = version,
            serverSeq = seq,
            syncState = if (stillPending) "pending" else "synced",
            lastError = if (stillPending) local.lastError else null
        ))
    }

    @Transaction
    suspend fun applyServerRecord(remote: RecordEntity) {
        val pending = hasPendingFor(remote.appId, remote.recordType, remote.id)
        if (pending) {
            updateServerVersion(remote.appId, remote.recordType, remote.id, remote.version, remote.serverSeq)
        } else {
            putRecord(remote)
        }
    }

    @Transaction
    suspend fun applySupersededOperation(opId: String, remote: RecordEntity?) {
        deleteOutbox(opId)
        if (remote != null) applyServerRecord(remote)
    }

    @Query("SELECT COUNT(*) FROM records WHERE app_id=:app AND record_type=:type AND deleted=0")
    suspend fun countRecords(app: String, type: String): Int

    @Query("SELECT COUNT(*) FROM outbox WHERE status IN ('queued','sending','failed')")
    suspend fun pendingCount(): Int

    @Query("SELECT app_id, record_type, id FROM records WHERE sync_state='synced'")
    suspend fun syncedKeys(): List<RecordKey>

    @Query("DELETE FROM records WHERE app_id=:app AND record_type=:type AND id=:id AND sync_state='synced'")
    suspend fun deleteSynced(app: String, type: String, id: String)

    /** Removes synced records that a completed snapshot did not contain. */
    @Transaction
    suspend fun removeSyncedExcept(seen: Set<RecordKey>) {
        syncedKeys().filter { it !in seen }.forEach { deleteSynced(it.appId, it.recordType, it.id) }
    }

    @Query("DELETE FROM records")
    suspend fun clearRecords()

    @Query("DELETE FROM outbox")
    suspend fun clearOutbox()

    @Query("DELETE FROM sync_state")
    suspend fun clearSyncState()

    /** Several changes that belong together: all of them are saved, or none. */
    @Transaction
    suspend fun saveLocalChanges(records: List<RecordEntity>) { records.forEach { saveLocalChange(it, if (it.deleted) "delete" else "upsert") } }

    @Transaction
    suspend fun saveLocalChange(record: RecordEntity, action: String) {
        require(record.recordType.matches(Regex("[a-z][a-z0-9_]{0,47}"))) {
            "This app uses an unsupported record type."
        }
        val payloadBytes = record.payloadJson.toByteArray(Charsets.UTF_8).size
        require(payloadBytes <= 60_000) {
            "This record is too large to sync. Keep it under 60 KB."
        }
        putRecord(record.copy(syncState = "pending", lastError = null))
        deleteFailedFor(record.appId, record.recordType, record.id)
        val existing = queuedFor(record.appId, record.recordType, record.id)
        val now = System.currentTimeMillis()
        if (existing != null && existing.attempts == 0) {
            putOutbox(existing.copy(
                action = action,
                payloadJson = if (action == "delete") null else record.payloadJson,
                updatedAt = record.updatedAt,
                status = "queued",
                nextAttemptAt = 0,
                lastError = null
            ))
        } else {
            // An operation that was sent once may have reached the server even when its answer
            // was lost. Reusing its op_id would make the server ignore this edit as a duplicate.
            existing?.let { deleteOutbox(it.opId) }
            // Never mutate an operation that may already be in flight. A fresh op_id
            // ensures an acknowledgement for an older edit cannot consume this edit.
            putOutbox(OutboxEntity(
                java.util.UUID.randomUUID().toString(), record.appId, record.recordType,
                record.id, action, if (action == "delete") null else record.payloadJson,
                record.updatedAt, createdAt = now
            ))
        }
    }

    @Query("SELECT * FROM outbox WHERE app_id=:app AND record_type=:type AND record_id=:id AND status='queued' ORDER BY created_at DESC LIMIT 1")
    suspend fun queuedFor(app: String, type: String, id: String): OutboxEntity?

    @Query("DELETE FROM outbox WHERE app_id=:app AND record_type=:type AND record_id=:id AND status='failed'")
    suspend fun deleteFailedFor(app: String, type: String, id: String)

    @Query("SELECT EXISTS(SELECT 1 FROM outbox WHERE app_id=:app AND record_type=:type AND record_id=:id AND status IN ('queued','sending','failed'))")
    suspend fun hasPendingFor(app: String, type: String, id: String): Boolean

    @Query("UPDATE records SET version=:version, server_seq=:seq WHERE app_id=:app AND record_type=:type AND id=:id")
    suspend fun updateServerVersion(app: String, type: String, id: String, version: Long, seq: Long)
}

@Database(entities = [RecordEntity::class, OutboxEntity::class, SyncStateEntity::class, PackageStateEntity::class], version = 2, exportSchema = true)
abstract class AnchorDatabase : RoomDatabase() {
    abstract fun dao(): AnchorDao
    companion object {
        @Volatile private var INSTANCE: AnchorDatabase? = null
        internal val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("""
                    CREATE TABLE IF NOT EXISTS package_state (
                        app_id TEXT NOT NULL PRIMARY KEY,
                        version TEXT NOT NULL,
                        sha256 TEXT NOT NULL,
                        local_path TEXT NOT NULL,
                        storage_path TEXT,
                        state TEXT NOT NULL,
                        last_error TEXT,
                        updated_at INTEGER NOT NULL
                    )
                """.trimIndent())
            }
        }
        fun get(context: android.content.Context): AnchorDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(context.applicationContext, AnchorDatabase::class.java, "anchor-sync.sqlite")
                    .addMigrations(MIGRATION_1_2)
                    .build().also { INSTANCE = it }
            }
    }
}
