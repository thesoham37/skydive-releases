package com.soham.skydive.storage

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface RepositoryDao {
    @Query("SELECT * FROM repositories ORDER BY displayName ASC")
    fun observeAll(): Flow<List<RepositoryEntity>>

    @Query("SELECT * FROM repositories WHERE enabled = 1 ORDER BY displayName ASC")
    suspend fun getEnabled(): List<RepositoryEntity>

    @Query("SELECT * FROM repositories WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): RepositoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: RepositoryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<RepositoryEntity>)

    @Query("UPDATE repositories SET enabled = :enabled, updatedAt = :updatedAt WHERE id = :id")
    suspend fun setEnabled(id: String, enabled: Boolean, updatedAt: Long)

    @Query("DELETE FROM repositories WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface ModelDao {
    @Query("SELECT * FROM models ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<ModelEntity>>

    @Query("SELECT * FROM models ORDER BY updatedAt DESC")
    suspend fun getAll(): List<ModelEntity>

    @Query("SELECT * FROM models WHERE modelKey = :modelKey LIMIT 1")
    fun observeByKey(modelKey: String): Flow<ModelEntity?>

    @Query("SELECT * FROM models WHERE modelKey = :modelKey LIMIT 1")
    suspend fun getByKey(modelKey: String): ModelEntity?

    @Query("SELECT * FROM models WHERE state IN (:states) ORDER BY updatedAt DESC")
    suspend fun getByStates(states: List<ModelState>): List<ModelEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: ModelEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ModelEntity)

    @Update
    suspend fun update(entity: ModelEntity)

    @Query(
        "UPDATE models SET state = :state, revision = revision + 1, updatedAt = :updatedAt " +
            "WHERE modelKey = :modelKey",
    )
    suspend fun updateState(modelKey: String, state: ModelState, updatedAt: Long): Int

    @Query(
        "UPDATE models SET state = :state, licenseAcceptedAt = :acceptedAt, " +
            "revision = revision + 1, updatedAt = :updatedAt WHERE modelKey = :modelKey",
    )
    suspend fun markLicenseAccepted(modelKey: String, state: ModelState, acceptedAt: Long, updatedAt: Long): Int

    @Query("DELETE FROM models WHERE modelKey = :modelKey")
    suspend fun deleteByKey(modelKey: String)
}

@Dao
interface ModelFileDao {
    @Query("SELECT * FROM model_files WHERE modelKey = :modelKey ORDER BY relativePath ASC")
    fun observeForModel(modelKey: String): Flow<List<ModelFileEntity>>

    @Query("SELECT * FROM model_files WHERE modelKey = :modelKey ORDER BY relativePath ASC")
    suspend fun getForModel(modelKey: String): List<ModelFileEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(files: List<ModelFileEntity>)

    @Query("DELETE FROM model_files WHERE modelKey = :modelKey")
    suspend fun deleteForModel(modelKey: String)

    @Query("SELECT SUM(sizeBytes) FROM model_files WHERE modelKey = :modelKey")
    suspend fun getTotalSizeBytes(modelKey: String): Long?
}

@Dao
interface ModelProfileDao {
    @Query("SELECT * FROM model_profiles WHERE modelKey = :modelKey LIMIT 1")
    fun observeByModelKey(modelKey: String): Flow<ModelProfileEntity?>

    @Query("SELECT * FROM model_profiles WHERE modelKey = :modelKey LIMIT 1")
    suspend fun getByModelKey(modelKey: String): ModelProfileEntity?

    @Query("SELECT * FROM model_profiles")
    suspend fun getAll(): List<ModelProfileEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(profile: ModelProfileEntity)

    @Query("DELETE FROM model_profiles WHERE modelKey = :modelKey")
    suspend fun deleteByModelKey(modelKey: String)
}

@Dao
interface InstallationJobDao {
    @Query("SELECT * FROM installation_jobs ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<InstallationJobEntity>>

    @Query("SELECT * FROM installation_jobs WHERE state IN (:states) ORDER BY updatedAt DESC")
    fun observeByStates(states: List<InstallJobState>): Flow<List<InstallationJobEntity>>

    @Query("SELECT * FROM installation_jobs WHERE jobId = :jobId LIMIT 1")
    suspend fun getById(jobId: String): InstallationJobEntity?

    @Query("SELECT * FROM installation_jobs WHERE modelKey = :modelKey ORDER BY updatedAt DESC LIMIT 1")
    suspend fun getLatestForModel(modelKey: String): InstallationJobEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(job: InstallationJobEntity)

    @Query(
        "UPDATE installation_jobs SET state = :state, bytesDownloaded = :bytesDownloaded, " +
            "totalBytes = :totalBytes, updatedAt = :updatedAt WHERE jobId = :jobId",
    )
    suspend fun updateProgress(
        jobId: String,
        state: InstallJobState,
        bytesDownloaded: Long,
        totalBytes: Long,
        updatedAt: Long,
    ): Int

    @Query(
        "UPDATE installation_jobs SET state = :state, errorCode = :errorCode, " +
            "errorMessage = :errorMessage, retryCount = :retryCount, finishedAt = :finishedAt, " +
            "updatedAt = :updatedAt WHERE jobId = :jobId",
    )
    suspend fun updateTerminalOrError(
        jobId: String,
        state: InstallJobState,
        errorCode: String?,
        errorMessage: String?,
        retryCount: Int,
        finishedAt: Long?,
        updatedAt: Long,
    ): Int

    @Query("DELETE FROM installation_jobs WHERE jobId = :jobId")
    suspend fun deleteById(jobId: String)
}

@Dao
interface RuntimeDao {
    @Query("SELECT * FROM runtimes ORDER BY displayName ASC")
    fun observeAll(): Flow<List<RuntimeEntity>>

    @Query("SELECT * FROM runtimes WHERE runtimeId = :runtimeId LIMIT 1")
    suspend fun getById(runtimeId: String): RuntimeEntity?

    @Query("SELECT * FROM runtimes WHERE isAvailable = 1 ORDER BY displayName ASC")
    suspend fun getAvailable(): List<RuntimeEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(runtime: RuntimeEntity)

    @Query("DELETE FROM runtimes WHERE runtimeId = :runtimeId")
    suspend fun deleteById(runtimeId: String)
}

@Dao
interface ModelSessionDao {
    @Query("SELECT * FROM model_sessions ORDER BY priority ASC, lastUsedAt DESC")
    fun observeAll(): Flow<List<ModelSessionEntity>>

    @Query("SELECT * FROM model_sessions WHERE state IN (:states) ORDER BY priority ASC, lastUsedAt DESC")
    suspend fun getByStates(states: List<ModelSessionState>): List<ModelSessionEntity>

    @Query("SELECT * FROM model_sessions WHERE sessionId = :sessionId LIMIT 1")
    suspend fun getById(sessionId: String): ModelSessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(session: ModelSessionEntity)

    @Query(
        "UPDATE model_sessions SET state = :state, measuredPeakMemoryBytes = :peakBytes, " +
            "lastUsedAt = :lastUsedAt, updatedAt = :updatedAt WHERE sessionId = :sessionId",
    )
    suspend fun updateStateAndMemory(
        sessionId: String,
        state: ModelSessionState,
        peakBytes: Long,
        lastUsedAt: Long,
        updatedAt: Long,
    ): Int

    @Query("SELECT COALESCE(SUM(reservationBytes), 0) FROM model_sessions WHERE state IN ('LOADING', 'ACTIVE', 'IDLE_RESIDENT', 'PAUSED')")
    suspend fun getActiveReservedBytes(): Long

    @Query("DELETE FROM model_sessions WHERE sessionId = :sessionId")
    suspend fun deleteById(sessionId: String)

    @Query("DELETE FROM model_sessions WHERE state = 'UNLOADED'")
    suspend fun clearUnloaded(): Int
}

@Dao
interface BenchmarkDao {
    @Query("SELECT * FROM benchmarks ORDER BY recordedAt DESC")
    fun observeAll(): Flow<List<BenchmarkEntity>>

    @Query("SELECT * FROM benchmarks WHERE modelKey = :modelKey ORDER BY recordedAt DESC")
    fun observeForModel(modelKey: String): Flow<List<BenchmarkEntity>>

    @Query("SELECT * FROM benchmarks WHERE modelKey = :modelKey AND isMeasured = 1 ORDER BY recordedAt DESC LIMIT 1")
    suspend fun getLatestMeasuredForModel(modelKey: String): BenchmarkEntity?

    @Insert
    suspend fun insert(entity: BenchmarkEntity): Long

    @Query("DELETE FROM benchmarks WHERE modelKey = :modelKey")
    suspend fun deleteForModel(modelKey: String)

    @Query("DELETE FROM benchmarks")
    suspend fun clearAll()
}
