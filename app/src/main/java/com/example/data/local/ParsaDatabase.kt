package com.example.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "recent_videos")
data class RecentVideoEntity(
    @PrimaryKey val uriString: String,
    val title: String,
    val durationMs: Long = 0L,
    val lastPositionMs: Long = 0L,
    val subtitleOffsetMs: Long = 0L,
    val lastPlayedAt: Long = System.currentTimeMillis(),
    val aiTranscriptJson: String? = null,
    val aiTranslatedJson: String? = null
)

@Entity(tableName = "studio_jobs")
data class StudioJobEntity(
    @PrimaryKey val id: String,
    val videoUri: String,
    val videoTitle: String,
    val durationMs: Long,
    val translateEnabled: Boolean,
    val targetLanguage: String,
    val status: String,
    val totalChunks: Int,
    val completedTranscribeChunksJson: String = "[]",
    val completedTranslateChunksJson: String = "[]",
    val transcribedCuesJson: String = "[]",
    val translatedCuesJson: String = "[]",
    val lastError: String? = null,
    val lastMetaText: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Dao
interface RecentVideoDao {
    @Query("SELECT * FROM recent_videos ORDER BY lastPlayedAt DESC")
    fun getAllRecentVideos(): Flow<List<RecentVideoEntity>>

    @Query("SELECT * FROM recent_videos WHERE uriString = :uriString LIMIT 1")
    suspend fun getVideoByUri(uriString: String): RecentVideoEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertVideo(video: RecentVideoEntity)

    @Query("UPDATE recent_videos SET lastPositionMs = :positionMs, durationMs = :durationMs, lastPlayedAt = :timestamp WHERE uriString = :uriString")
    suspend fun updatePlaybackProgress(uriString: String, positionMs: Long, durationMs: Long, timestamp: Long = System.currentTimeMillis())

    @Query("UPDATE recent_videos SET subtitleOffsetMs = :offsetMs WHERE uriString = :uriString")
    suspend fun updateSubtitleOffset(uriString: String, offsetMs: Long)

    @Query("UPDATE recent_videos SET aiTranscriptJson = :transcriptJson WHERE uriString = :uriString")
    suspend fun updateAiTranscript(uriString: String, transcriptJson: String)

    @Query("UPDATE recent_videos SET aiTranslatedJson = :translatedJson WHERE uriString = :uriString")
    suspend fun updateAiTranslation(uriString: String, translatedJson: String)

    @Query("UPDATE recent_videos SET aiTranscriptJson = NULL, aiTranslatedJson = NULL WHERE uriString = :uriString")
    suspend fun clearAiCache(uriString: String)

    @Query("DELETE FROM recent_videos WHERE uriString = :uriString")
    suspend fun deleteByUri(uriString: String)
}

@Dao
interface StudioJobDao {
    @Query("SELECT * FROM studio_jobs ORDER BY createdAt DESC")
    fun getAllJobs(): Flow<List<StudioJobEntity>>

    @Query("SELECT * FROM studio_jobs WHERE id = :id LIMIT 1")
    suspend fun getJobById(id: String): StudioJobEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertJob(job: StudioJobEntity)

    @Query("DELETE FROM studio_jobs WHERE id = :id")
    suspend fun deleteJobById(id: String)

    @Query("UPDATE studio_jobs SET status = :newStatus WHERE status = :fromStatus")
    suspend fun transitionStatuses(fromStatus: String, newStatus: String)
}

@Database(
    entities = [RecentVideoEntity::class, StudioJobEntity::class],
    version = 2,
    exportSchema = false
)
abstract class ParsaDatabase : RoomDatabase() {
    abstract fun recentVideoDao(): RecentVideoDao
    abstract fun studioJobDao(): StudioJobDao

    companion object {
        @Volatile
        private var INSTANCE: ParsaDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `studio_jobs` (
                        `id` TEXT NOT NULL,
                        `videoUri` TEXT NOT NULL,
                        `videoTitle` TEXT NOT NULL,
                        `durationMs` INTEGER NOT NULL,
                        `translateEnabled` INTEGER NOT NULL,
                        `targetLanguage` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `totalChunks` INTEGER NOT NULL,
                        `completedTranscribeChunksJson` TEXT NOT NULL DEFAULT '[]',
                        `completedTranslateChunksJson` TEXT NOT NULL DEFAULT '[]',
                        `transcribedCuesJson` TEXT NOT NULL DEFAULT '[]',
                        `translatedCuesJson` TEXT NOT NULL DEFAULT '[]',
                        `lastError` TEXT,
                        `lastMetaText` TEXT,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        fun getInstance(context: Context): ParsaDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    ParsaDatabase::class.java,
                    "parsa_player.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
