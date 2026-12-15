package com.example.data.repository

import com.example.model.Assistant
import com.example.model.ChatMessage
import com.example.model.Conversation
import com.example.model.FeedbackState
import com.example.model.GeneratedImageRecord
import com.example.model.MemoryItem
import com.example.model.ModelTier
import com.example.model.UsageCounter
import com.example.model.UserSettings
import kotlinx.coroutines.flow.Flow

interface NexaRepository {
    val isCloudBacked: Boolean

    fun observeSettings(): Flow<UserSettings>
    suspend fun saveSettings(settings: UserSettings): Result<Unit>

    fun observeDailyUsage(): Flow<UsageCounter>
    suspend fun incrementUsage(
        messagesDelta: Long = 0L,
        imagesDelta: Long = 0L,
        liveSecondsDelta: Long = 0L
    ): Result<Unit>

    fun observeConversations(): Flow<List<Conversation>>
    suspend fun createConversation(
        title: String,
        modelTier: ModelTier,
        assistantId: String? = null,
        assistantName: String? = null
    ): Result<Conversation>

    suspend fun updateConversation(
        conversationId: String,
        title: String? = null,
        pinned: Boolean? = null,
        modelTier: ModelTier? = null,
        messageCount: Long? = null,
        lastMessagePreview: String? = null
    ): Result<Unit>

    suspend fun deleteConversation(conversationId: String): Result<Unit>
    suspend fun deleteAllConversations(): Result<Unit>

    fun observeMessages(conversationId: String): Flow<List<ChatMessage>>
    suspend fun addMessage(
        conversationId: String,
        role: String,
        content: String,
        modelUsed: String,
        attachmentNames: List<String> = emptyList(),
        attachmentPaths: List<String> = emptyList(),
        followUps: List<String> = emptyList()
    ): Result<ChatMessage>

    suspend fun updateMessage(
        conversationId: String,
        messageId: String,
        content: String? = null,
        modelUsed: String? = null,
        feedback: FeedbackState? = null,
        followUps: List<String>? = null
    ): Result<Unit>

    suspend fun deleteMessage(conversationId: String, messageId: String): Result<Unit>

    fun observeAssistants(): Flow<List<Assistant>>
    suspend fun saveAssistant(assistant: Assistant): Result<Assistant>
    suspend fun deleteAssistant(assistantId: String): Result<Unit>

    fun observeMemories(): Flow<List<MemoryItem>>
    suspend fun addMemory(content: String, category: String): Result<Unit>
    suspend fun deleteMemory(memoryId: String): Result<Unit>

    fun observeGeneratedImages(): Flow<List<GeneratedImageRecord>>
    suspend fun addGeneratedImage(prompt: String, aspectRatio: String, localPath: String): Result<Unit>
    suspend fun deleteGeneratedImage(imageId: String): Result<Unit>

    suspend fun exportAllDataJson(): Result<String>
    suspend fun deleteAllUserData(): Result<Unit>
}
