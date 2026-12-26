package com.soham.skydive.storage

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.withTransaction
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executors

@Database(
    entities = [
        RepositoryEntity::class,
        ModelEntity::class,
        ModelFileEntity::class,
        ModelProfileEntity::class,
        InstallationJobEntity::class,
        RuntimeEntity::class,
        ModelSessionEntity::class,
        BenchmarkEntity::class,
        ConversationEntity::class,
        MessageEntity::class,
        MemoryItemEntity::class,
        MemoryFtsEntity::class,
        TaskEntity::class,
        TaskEventEntity::class,
        ActionProposalEntity::class,
        ActionResultEntity::class,
    ],
    version = SkydiveDatabase.SCHEMA_VERSION,
    exportSchema = true,
)
@TypeConverters(SkydiveTypeConverters::class)
abstract class SkydiveDatabase : RoomDatabase() {
    abstract fun repositoryDao(): RepositoryDao
    abstract fun modelDao(): ModelDao
    abstract fun modelFileDao(): ModelFileDao
    abstract fun modelProfileDao(): ModelProfileDao
    abstract fun installationJobDao(): InstallationJobDao
    abstract fun runtimeDao(): RuntimeDao
    abstract fun modelSessionDao(): ModelSessionDao
    abstract fun benchmarkDao(): BenchmarkDao
    abstract fun conversationDao(): ConversationDao
    abstract fun memoryDao(): MemoryDao
    abstract fun taskDao(): TaskDao
    abstract fun actionDao(): ActionDao

    /**
     * Single-writer coroutine transaction discipline to avoid write contention
     * and preserve ordering across concurrent tasks/sessions/memory updates.
     */
    suspend fun <T> withSingleWriterTransaction(block: suspend () -> T): T {
        return withTransaction(block)
    }

    /**
     * Atomically registers a verified model, its file manifest, and its initial runtime profile.
     * Any failure rolls back the entire registration so previously working models remain intact.
     */
    suspend fun registerModelAtomically(
        model: ModelEntity,
        files: List<ModelFileEntity>,
        profile: ModelProfileEntity?,
    ) = withSingleWriterTransaction {
        modelDao().upsert(model)
        modelFileDao().deleteForModel(model.modelKey)
        if (files.isNotEmpty()) {
            modelFileDao().insertAll(files)
        }
        if (profile != null) {
            modelProfileDao().upsert(profile)
        }
    }

    companion object {
        const val SCHEMA_VERSION = 1
        const val DATABASE_NAME = "skydive_mobile.db"

        private val writerExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "skydive-db-writer").apply { isDaemon = true }
        }
        val writerDispatcher = writerExecutor.asCoroutineDispatcher()

        @Volatile
        private var instance: SkydiveDatabase? = null

        fun getInstance(context: Context): SkydiveDatabase {
            return instance ?: synchronized(this) {
                instance ?: buildDatabase(context.applicationContext).also { instance = it }
            }
        }

        private fun buildDatabase(appContext: Context): SkydiveDatabase {
            return Room.databaseBuilder(appContext, SkydiveDatabase::class.java, DATABASE_NAME)
                .setTransactionExecutor(writerExecutor)
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .addMigrations(*SkydiveMigrations.ALL)
                .build()
        }

        fun buildInMemory(context: Context): SkydiveDatabase {
            return Room.inMemoryDatabaseBuilder(context, SkydiveDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        }
    }
}
