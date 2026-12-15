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

@Entity(tableName = "guest_conversations")
data class GuestConversationEntity(
    @PrimaryKey val id: String,
    val title: String,
    val pinned: Boolean,
    val modelTier: String,
    val assistantId: String?,
    val assistantName: String?,
    val messageCount: Long,
    val lastMessagePreview: String,
    val createdAtMs: Long,
    val updatedAtMs: Long
)

@Entity(tableName = "guest_messages")
data class GuestMessageEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val role: String,
    val content: String,
    val modelUsed: String,
    val attachmentNamesJoined: String,
    val attachmentPathsJoined: String,
    val feedback: String,
    val followUpsJoined: String,
    val createdAtMs: Long,
    val updatedAtMs: Long
)

@Entity(tableName = "guest_assistants")
data class GuestAssistantEntity(
    @PrimaryKey val id: String,
    val name: String,
    val iconKey: String,
    val instructions: String,
    val fileNamesJoined: String,
    val knowledgeText: String,
    val createdAtMs: Long,
    val updatedAtMs: Long
)

@Entity(tableName = "guest_memories")
data class GuestMemoryEntity(
    @PrimaryKey val id: String,
    val content: String,
    val category: String,
    val createdAtMs: Long,
    val updatedAtMs: Long
)

@Entity(tableName = "guest_images")
data class GuestImageEntity(
    @PrimaryKey val id: String,
    val prompt: String,
    val aspectRatio: String,
    val localPath: String,
    val createdAtMs: Long
)

@Dao
interface GuestDao {
    @Query("SELECT * FROM guest_conversations ORDER BY pinned DESC, updatedAtMs DESC")
    fun observeConversations(): Flow<List<GuestConversationEntity>>

    @Query("SELECT * FROM guest_conversations WHERE id = :id LIMIT 1")
    suspend fun getConversation(id: String): GuestConversationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConversation(entity: GuestConversationEntity)

    @Query("DELETE FROM guest_conversations WHERE id = :id")
    suspend fun deleteConversation(id: String)

    @Query("DELETE FROM guest_conversations")
    suspend fun deleteAllConversations()

    @Query("SELECT * FROM guest_messages WHERE conversationId = :conversationId ORDER BY createdAtMs ASC")
    fun observeMessages(conversationId: String): Flow<List<GuestMessageEntity>>

    @Query("SELECT * FROM guest_messages WHERE conversationId = :conversationId ORDER BY createdAtMs ASC")
    suspend fun getMessagesOnce(conversationId: String): List<GuestMessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMessage(entity: GuestMessageEntity)

    @Query("DELETE FROM guest_messages WHERE conversationId = :conversationId")
    suspend fun deleteMessagesForConversation(conversationId: String)

    @Query("DELETE FROM guest_messages WHERE id = :messageId")
    suspend fun deleteMessageById(messageId: String)

    @Query("DELETE FROM guest_messages")
    suspend fun deleteAllMessages()

    @Query("SELECT * FROM guest_assistants ORDER BY updatedAtMs DESC")
    fun observeAssistants(): Flow<List<GuestAssistantEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAssistant(entity: GuestAssistantEntity)

    @Query("DELETE FROM guest_assistants WHERE id = :id")
    suspend fun deleteAssistant(id: String)

    @Query("DELETE FROM guest_assistants")
    suspend fun deleteAllAssistants()

    @Query("SELECT * FROM guest_memories ORDER BY createdAtMs DESC")
    fun observeMemories(): Flow<List<GuestMemoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMemory(entity: GuestMemoryEntity)

    @Query("DELETE FROM guest_memories WHERE id = :id")
    suspend fun deleteMemory(id: String)

    @Query("DELETE FROM guest_memories")
    suspend fun deleteAllMemories()

    @Query("SELECT * FROM guest_images ORDER BY createdAtMs DESC")
    fun observeImages(): Flow<List<GuestImageEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertImage(entity: GuestImageEntity)

    @Query("DELETE FROM guest_images WHERE id = :id")
    suspend fun deleteImage(id: String)

    @Query("DELETE FROM guest_images")
    suspend fun deleteAllImages()
}

@Database(
    entities = [
        GuestConversationEntity::class,
        GuestMessageEntity::class,
        GuestAssistantEntity::class,
        GuestMemoryEntity::class,
        GuestImageEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class NexaDatabase : RoomDatabase() {
    abstract fun guestDao(): GuestDao

    companion object {
        @Volatile
        private var instance: NexaDatabase? = null

        fun getInstance(context: Context): NexaDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    NexaDatabase::class.java,
                    "nexa_guest.db"
                ).build().also { instance = it }
            }
    }
}
