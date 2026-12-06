package com.rasto.assistant.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "messages")
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val role: String, // "user" | "assistant"
    val text: String,
    val sources: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "command_log")
data class CommandLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val input: String,
    val tools: String,
    val success: Boolean,
    val response: String,
    val engine: String, // "yerel" | "yapay zekâ"
    val durationMs: Long,
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "memory_facts")
data class MemoryFactEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val text: String,
    val category: String = "genel", // tercih | kişi | genel | takma_ad
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "notes")
data class NoteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val text: String,
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "reminders")
data class ReminderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val text: String,
    val triggerAt: Long,
    val done: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "routines")
data class RoutineEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    /** Sesli tetikleyici: "günaydın rutini" */
    val trigger: String,
    /** Satır satır komutlar */
    val commands: String,
    val enabled: Boolean = true,
)

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages ORDER BY createdAt DESC LIMIT :limit")
    fun recent(limit: Int): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages ORDER BY createdAt DESC LIMIT :limit")
    suspend fun recentOnce(limit: Int): List<MessageEntity>

    @Insert suspend fun insert(m: MessageEntity): Long
    @Query("DELETE FROM messages") suspend fun clear()
}

@Dao
interface CommandLogDao {
    @Query("SELECT * FROM command_log ORDER BY createdAt DESC LIMIT 300")
    fun all(): Flow<List<CommandLogEntity>>

    @Query("SELECT input FROM command_log WHERE success = 1 GROUP BY input ORDER BY COUNT(*) DESC LIMIT :limit")
    suspend fun frequent(limit: Int): List<String>

    @Insert suspend fun insert(e: CommandLogEntity): Long
    @Query("DELETE FROM command_log") suspend fun clear()
}

@Dao
interface MemoryDao {
    @Query("SELECT * FROM memory_facts ORDER BY createdAt DESC")
    fun all(): Flow<List<MemoryFactEntity>>

    @Query("SELECT * FROM memory_facts ORDER BY createdAt DESC")
    suspend fun allOnce(): List<MemoryFactEntity>

    @Insert suspend fun insert(e: MemoryFactEntity): Long
    @Update suspend fun update(e: MemoryFactEntity)
    @Delete suspend fun delete(e: MemoryFactEntity)
    @Query("DELETE FROM memory_facts") suspend fun clear()
}

@Dao
interface NoteDao {
    @Query("SELECT * FROM notes ORDER BY createdAt DESC")
    fun all(): Flow<List<NoteEntity>>

    @Query("SELECT * FROM notes ORDER BY createdAt DESC")
    suspend fun allOnce(): List<NoteEntity>

    @Insert suspend fun insert(e: NoteEntity): Long
    @Update suspend fun update(e: NoteEntity)
    @Delete suspend fun delete(e: NoteEntity)
    @Query("DELETE FROM notes") suspend fun clear()
}

@Dao
interface ReminderDao {
    @Query("SELECT * FROM reminders ORDER BY triggerAt ASC")
    fun all(): Flow<List<ReminderEntity>>

    @Query("SELECT * FROM reminders WHERE done = 0 AND triggerAt > :now ORDER BY triggerAt ASC")
    suspend fun pending(now: Long): List<ReminderEntity>

    @Query("SELECT * FROM reminders WHERE id = :id")
    suspend fun byId(id: Long): ReminderEntity?

    @Insert suspend fun insert(e: ReminderEntity): Long
    @Update suspend fun update(e: ReminderEntity)
    @Delete suspend fun delete(e: ReminderEntity)
    @Query("DELETE FROM reminders") suspend fun clear()
}

@Dao
interface RoutineDao {
    @Query("SELECT * FROM routines ORDER BY name")
    fun all(): Flow<List<RoutineEntity>>

    @Query("SELECT * FROM routines WHERE enabled = 1")
    suspend fun enabledOnce(): List<RoutineEntity>

    @Insert suspend fun insert(e: RoutineEntity): Long
    @Update suspend fun update(e: RoutineEntity)
    @Delete suspend fun delete(e: RoutineEntity)
}

@Database(
    entities = [
        MessageEntity::class, CommandLogEntity::class, MemoryFactEntity::class,
        NoteEntity::class, ReminderEntity::class, RoutineEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class RastoDatabase : RoomDatabase() {
    abstract fun messages(): MessageDao
    abstract fun commands(): CommandLogDao
    abstract fun memory(): MemoryDao
    abstract fun notes(): NoteDao
    abstract fun reminders(): ReminderDao
    abstract fun routines(): RoutineDao

    companion object {
        fun create(context: Context): RastoDatabase =
            Room.databaseBuilder(context, RastoDatabase::class.java, "rasto.db")
                .fallbackToDestructiveMigration()
                .build()
    }
}
