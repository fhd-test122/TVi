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
    indices = [Index("categoryId"), Index("name"), Index("isHidden")]
)
data class ChannelEntity(
    @PrimaryKey val streamId: Int,
    val name: String,
    val streamUrl: String,
    val categoryId: String,
    val serverOrder: Int,
    val manualOrder: Int = 0,
    val isHidden: Boolean = false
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

    @Query("SELECT * FROM categories WHERE isHidden = 0 ORDER BY serverOrder ASC")
    suspend fun getVisibleCategories(): List<CategoryEntity>

    @Query("SELECT * FROM categories ORDER BY serverOrder ASC")
    suspend fun getAllCategories(): List<CategoryEntity>

    @Query("""
        SELECT * FROM channels
        WHERE isHidden = 0
        AND (:categoryId IS NULL OR categoryId = :categoryId)
        ORDER BY
            CASE WHEN :sortMode = 'AUTO' THEN serverOrder END ASC,
            CASE WHEN :sortMode = 'ALPHA' THEN name END ASC,
            CASE WHEN :sortMode = 'MANUAL' THEN manualOrder END ASC
        LIMIT 500
    """)
    suspend fun getChannels(categoryId: String?, sortMode: String): List<ChannelEntity>

    @Query("SELECT COUNT(*) FROM channels")
    suspend fun getTotalChannelsCount(): Int

    @Query("UPDATE categories SET isHidden = :hidden WHERE categoryId = :categoryId")
    suspend fun setCategoryHidden(categoryId: String, hidden: Boolean)

    @Query("UPDATE channels SET isHidden = :hidden WHERE streamId = :streamId")
    suspend fun setChannelHidden(streamId: Int, hidden: Boolean)

    @Query("UPDATE channels SET manualOrder = :newOrder WHERE streamId = :streamId")
    suspend fun updateManualOrder(streamId: Int, newOrder: Int)
}

@Database(entities = [CategoryEntity::class, ChannelEntity::class], version = 1, exportSchema = false)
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
                ).build().also { INSTANCE = it }
            }
        }
    }
}
