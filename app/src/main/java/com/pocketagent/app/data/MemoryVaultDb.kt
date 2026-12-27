package com.pocketagent.app.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase

@Entity(tableName = "memory_notes")
data class MemoryEntry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val tag: String,
    val content: String,
    val sourceApp: String,
    val timestamp: Long = System.currentTimeMillis(),
)

@Dao
interface MemoryDao {
    @Insert
    suspend fun insert(entry: MemoryEntry): Long

    @Query("SELECT * FROM memory_notes WHERE tag LIKE '%' || :q || '%' OR content LIKE '%' || :q || '%' ORDER BY timestamp DESC LIMIT 15")
    suspend fun search(q: String): List<MemoryEntry>

    @Query("SELECT * FROM memory_notes ORDER BY timestamp DESC LIMIT 50")
    suspend fun recent(): List<MemoryEntry>

    @Query("DELETE FROM memory_notes WHERE id = :id")
    suspend fun deleteById(id: Long): Int

    @Query("DELETE FROM memory_notes")
    suspend fun deleteAll(): Int

    @Query("SELECT COUNT(*) FROM memory_notes")
    suspend fun count(): Int
}

/** Local Room database for saving and searching personal memory notes on device. */
@Database(entities = [MemoryEntry::class], version = 1, exportSchema = false)
abstract class MemoryVaultDb : RoomDatabase() {
    abstract fun memoryDao(): MemoryDao

    companion object {
        @Volatile private var INSTANCE: MemoryVaultDb? = null

        fun get(context: Context): MemoryVaultDb =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    MemoryVaultDb::class.java,
                    "pocket_agent_memory.db",
                ).build().also { INSTANCE = it }
            }
    }
}
