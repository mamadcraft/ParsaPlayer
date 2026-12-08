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

@Database(entities = [RecentVideoEntity::class], version = 1, exportSchema = false)
abstract class ParsaDatabase : RoomDatabase() {
    abstract fun recentVideoDao(): RecentVideoDao

    companion object {
        @Volatile
        private var INSTANCE: ParsaDatabase? = null

        fun getInstance(context: Context): ParsaDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    ParsaDatabase::class.java,
                    "parsa_player.db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}
