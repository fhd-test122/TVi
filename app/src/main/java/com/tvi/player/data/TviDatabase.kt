package com.tvi.player.data

import android.content.Context
import androidx.room.*

@Entity(tableName = "categories")
data class CategoryEntity(
    @PrimaryKey val categoryId: String,
    val name: String,
    val serverOrder: Int,
    val isHidden: Boolean = false
)

@Entity(
    tableName = "channels",
    indices = [
        Index("categoryId"),
        Index("name"),
        Index("isHidden"),
        Index("isFavorite"),
        Index("isPinnedAudio")
    ]
)
data class ChannelEntity(
    @PrimaryKey val streamId: Int,
    val name: String,
    val streamUrl: String,
    val categoryId: String,
    val serverOrder: Int,
    val manualOrder: Int = 0,
    val isHidden: Boolean = false,
    val isFavorite: Boolean = false,
    val isPinnedAudio: Boolean = false
)

@Entity(tableName = "audio_delay_memory")
data class AudioDelayEntity(
    @PrimaryKey val audioUrl: String,
    val delayMs: Long
)

@Dao
interface TviDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCategories(categories: List<CategoryEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChannels(channels: List<ChannelEntity>)

    @Query("DELETE FROM categories")
    suspend fun clearCategories()

    @Query("DELETE FROM channels")
    suspend fun clearChannels()

    @Query("""
        SELECT * FROM categories
        WHERE isHidden = 0
        ORDER BY
            CASE WHEN :sortMode = 'ALPHA' THEN name END COLLATE NOCASE ASC,
            serverOrder ASC
    """)
    suspend fun getVisibleCategories(sortMode: String): List<CategoryEntity>

    @Query("SELECT * FROM categories ORDER BY serverOrder ASC")
    suspend fun getAllCategories(): List<CategoryEntity>

    @Query("""
        SELECT * FROM channels
        WHERE isHidden = 0 AND categoryId = :categoryId
        ORDER BY
            CASE WHEN :sortMode = 'ALPHA' THEN name END COLLATE NOCASE ASC,
            CASE WHEN :sortMode = 'MANUAL' THEN manualOrder END ASC,
            serverOrder ASC
    """)
    suspend fun getChannelsByCategory(categoryId: String, sortMode: String): List<ChannelEntity>

    @Query("""
        SELECT * FROM channels
        WHERE isHidden = 0 AND name LIKE '%' || :query || '%'
        ORDER BY name COLLATE NOCASE ASC
    """)
    suspend fun searchChannels(query: String): List<ChannelEntity>

    @Query("SELECT * FROM channels WHERE isFavorite = 1 AND isHidden = 0 ORDER BY name COLLATE NOCASE ASC")
    suspend fun getFavoriteChannels(): List<ChannelEntity>

    @Query("SELECT * FROM channels WHERE isHidden = 1 ORDER BY name COLLATE NOCASE ASC")
    suspend fun getHiddenChannels(): List<ChannelEntity>

    @Query("SELECT * FROM channels WHERE isPinnedAudio = 1 ORDER BY name COLLATE NOCASE ASC")
    suspend fun getPinnedAudioChannels(): List<ChannelEntity>

    @Query("UPDATE channels SET isFavorite = :favorite WHERE streamId = :streamId")
    suspend fun setChannelFavorite(streamId: Int, favorite: Boolean)

    @Query("UPDATE channels SET isHidden = :hidden WHERE streamId = :streamId")
    suspend fun setChannelHidden(streamId: Int, hidden: Boolean)

    @Query("UPDATE channels SET isPinnedAudio = :pinned WHERE streamId = :streamId")
    suspend fun setChannelPinnedAudio(streamId: Int, pinned: Boolean)

    @Query("UPDATE categories SET isHidden = :hidden WHERE categoryId = :categoryId")
    suspend fun setCategoryHidden(categoryId: String, hidden: Boolean)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveAudioDelay(entity: AudioDelayEntity)

    @Query("SELECT delayMs FROM audio_delay_memory WHERE audioUrl = :audioUrl")
    suspend fun getAudioDelay(audioUrl: String): Long?

    // استعلامات النسخ الاحتياطي والاستعادة
    @Query("SELECT categoryId FROM categories WHERE isHidden = 1")
    suspend fun getHiddenCategoryIds(): List<String>

    @Query("SELECT streamId FROM channels WHERE isFavorite = 1")
    suspend fun getFavoriteChannelIds(): List<Int>

    @Query("SELECT streamId FROM channels WHERE isHidden = 1")
    suspend fun getHiddenChannelIds(): List<Int>

    @Query("SELECT streamId FROM channels WHERE isPinnedAudio = 1")
    suspend fun getPinnedAudioIds(): List<Int>

    @Query("SELECT * FROM audio_delay_memory")
    suspend fun getAllAudioDelays(): List<AudioDelayEntity>
}

@Database(
    entities = [CategoryEntity::class, ChannelEntity::class, AudioDelayEntity::class],
    version = 3,
    exportSchema = false
)
abstract class TviDatabase : RoomDatabase() {
    abstract fun dao(): TviDao

    companion object {
        @Volatile
        private var INSTANCE: TviDatabase? = null

        fun getInstance(context: Context): TviDatabase {
            return INSTANCE ?: synchronized(this) {
                Room.databaseBuilder(
                    context.applicationContext,
                    TviDatabase::class.java,
                    "tvi_database.db"
                )
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
