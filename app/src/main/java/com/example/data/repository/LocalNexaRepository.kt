package com.example.data.repository

import com.example.data.local.GuestAssistantEntity
import com.example.data.local.GuestConversationEntity
import com.example.data.local.GuestDao
import com.example.data.local.GuestImageEntity
import com.example.data.local.GuestMemoryEntity
import com.example.data.local.GuestMessageEntity
import com.example.data.local.GuestPreferencesStore
import com.example.model.Assistant
import com.example.model.ChatMessage
import com.example.model.Conversation
import com.example.model.FeedbackState
import com.example.model.GeneratedImageRecord
import com.example.model.MemoryItem
import com.example.model.ModelTier
import com.example.model.UsageCounter
import com.example.model.UserSettings
import com.google.firebase.Timestamp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.util.Date
import java.util.UUID

private const val FIELD_SEPARATOR = "\u001F"

class LocalNexaRepository(
    private val dao: GuestDao,
    private val prefs: GuestPreferencesStore
) : NexaRepository {

    override val isCloudBacked: Boolean = false

    override fun observeSettings(): Flow<UserSettings> = prefs.settingsFlow

    override suspend fun saveSettings(settings: UserSettings): Result<Unit> = runCatchingResult {
        prefs.saveSettings(settings)
    }

    override fun observeDailyUsage(): Flow<UsageCounter> = prefs.usageFlow

    override suspend fun incrementUsage(
        messagesDelta: Long,
        imagesDelta: Long,
        liveSecondsDelta: Long
    ): Result<Unit> = runCatchingResult {
        prefs.incrementUsage(messagesDelta, imagesDelta, liveSecondsDelta)
    }

    override fun observeConversations(): Flow<List<Conversation>> =
        dao.observeConversations().map { list ->
            list.map {
                Conversation(
                    id = it.id,
                    userId = "guest",
                    title = it.title,
                    pinned = it.pinned,
                    modelTier = it.modelTier,
                    assistantId = it.assistantId,
                    assistantName = it.assistantName,
                    messageCount = it.messageCount,
                    lastMessagePreview = it.lastMessagePreview,
                    createdAt = Timestamp(Date(it.createdAtMs)),
                    updatedAt = Timestamp(Date(it.updatedAtMs))
                )
            }
        }

    override suspend fun createConversation(
        title: String,
        modelTier: ModelTier,
        assistantId: String?,
        assistantName: String?
    ): Result<Conversation> = runCatchingResult {
        val now = System.currentTimeMillis()
        val id = "gconv_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val safeTitle = title.trim().ifBlank { "New Chat" }.take(120)
        val entity = GuestConversationEntity(
            id = id,
            title = safeTitle,
            pinned = false,
            modelTier = modelTier.name,
            assistantId = assistantId,
            assistantName = assistantName,
            messageCount = 0L,
            lastMessagePreview = "",
            createdAtMs = now,
            updatedAtMs = now
        )
        dao.upsertConversation(entity)
        Conversation(
            id = id,
            userId = "guest",
            title = safeTitle,
            pinned = false,
            modelTier = modelTier.name,
            assistantId = assistantId,
            assistantName = assistantName,
            createdAt = Timestamp(Date(now)),
            updatedAt = Timestamp(Date(now))
        )
    }

    override suspend fun updateConversation(
        conversationId: String,
        title: String?,
        pinned: Boolean?,
        modelTier: ModelTier?,
        messageCount: Long?,
        lastMessagePreview: String?
    ): Result<Unit> = runCatchingResult {
        val current = dao.getConversation(conversationId) ?: return@runCatchingResult
        dao.upsertConversation(
            current.copy(
                title = title?.trim()?.ifBlank { "New Chat" }?.take(120) ?: current.title,
                pinned = pinned ?: current.pinned,
                modelTier = modelTier?.name ?: current.modelTier,
                messageCount = messageCount ?: current.messageCount,
                lastMessagePreview = lastMessagePreview?.trim()?.take(300) ?: current.lastMessagePreview,
                updatedAtMs = System.currentTimeMillis()
            )
        )
    }

    override suspend fun deleteConversation(conversationId: String): Result<Unit> = runCatchingResult {
        dao.deleteMessagesForConversation(conversationId)
        dao.deleteConversation(conversationId)
    }

    override suspend fun deleteAllConversations(): Result<Unit> = runCatchingResult {
        dao.deleteAllMessages()
        dao.deleteAllConversations()
    }

    override fun observeMessages(conversationId: String): Flow<List<ChatMessage>> =
        dao.observeMessages(conversationId).map { list ->
            list.map { entity ->
                ChatMessage(
                    id = entity.id,
                    userId = "guest",
                    role = entity.role,
                    content = entity.content,
                    modelUsed = entity.modelUsed,
                    attachmentNames = splitField(entity.attachmentNamesJoined),
                    attachmentPaths = splitField(entity.attachmentPathsJoined),
                    feedback = entity.feedback,
                    followUps = splitField(entity.followUpsJoined),
                    createdAt = Timestamp(Date(entity.createdAtMs)),
                    updatedAt = Timestamp(Date(entity.updatedAtMs))
                )
            }
        }

    override suspend fun addMessage(
        conversationId: String,
        role: String,
        content: String,
        modelUsed: String,
        attachmentNames: List<String>,
        attachmentPaths: List<String>,
        followUps: List<String>
    ): Result<ChatMessage> = runCatchingResult {
        val now = System.currentTimeMillis()
        val id = "gmsg_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val safeRole = if (role == "model") "model" else "user"
        val entity = GuestMessageEntity(
            id = id,
            conversationId = conversationId,
            role = safeRole,
            content = content,
            modelUsed = modelUsed,
            attachmentNamesJoined = attachmentNames.joinToString(FIELD_SEPARATOR),
            attachmentPathsJoined = attachmentPaths.joinToString(FIELD_SEPARATOR),
            feedback = FeedbackState.NONE.name,
            followUpsJoined = followUps.joinToString(FIELD_SEPARATOR),
            createdAtMs = now,
            updatedAtMs = now
        )
        dao.upsertMessage(entity)
        ChatMessage(
            id = id,
            userId = "guest",
            role = safeRole,
            content = content,
            modelUsed = modelUsed,
            attachmentNames = attachmentNames,
            attachmentPaths = attachmentPaths,
            feedback = FeedbackState.NONE.name,
            followUps = followUps,
            createdAt = Timestamp(Date(now)),
            updatedAt = Timestamp(Date(now))
        )
    }

    override suspend fun updateMessage(
        conversationId: String,
        messageId: String,
        content: String?,
        modelUsed: String?,
        feedback: FeedbackState?,
        followUps: List<String>?
    ): Result<Unit> = runCatchingResult {
        val existing = dao.getMessagesOnce(conversationId).firstOrNull { it.id == messageId }
            ?: return@runCatchingResult
        dao.upsertMessage(
            existing.copy(
                content = content ?: existing.content,
                modelUsed = modelUsed ?: existing.modelUsed,
                feedback = feedback?.name ?: existing.feedback,
                followUpsJoined = followUps?.joinToString(FIELD_SEPARATOR) ?: existing.followUpsJoined,
                updatedAtMs = System.currentTimeMillis()
            )
        )
    }

    override suspend fun deleteMessage(conversationId: String, messageId: String): Result<Unit> =
        runCatchingResult {
            dao.deleteMessageById(messageId)
        }

    override fun observeAssistants(): Flow<List<Assistant>> =
        dao.observeAssistants().map { list ->
            list.map {
                Assistant(
                    id = it.id,
                    userId = "guest",
                    name = it.name,
                    iconKey = it.iconKey,
                    instructions = it.instructions,
                    fileNames = splitField(it.fileNamesJoined),
                    knowledgeText = it.knowledgeText,
                    createdAt = Timestamp(Date(it.createdAtMs)),
                    updatedAt = Timestamp(Date(it.updatedAtMs))
                )
            }
        }

    override suspend fun saveAssistant(assistant: Assistant): Result<Assistant> = runCatchingResult {
        val now = System.currentTimeMillis()
        val id = assistant.id.ifBlank { "gast_${UUID.randomUUID().toString().replace("-", "").take(16)}" }
        val safeName = assistant.name.trim().ifBlank { "Assistant" }.take(80)
        val entity = GuestAssistantEntity(
            id = id,
            name = safeName,
            iconKey = assistant.iconKey.ifBlank { "smart_toy" },
            instructions = assistant.instructions.trim().take(4000),
            fileNamesJoined = assistant.fileNames.take(10).joinToString(FIELD_SEPARATOR),
            knowledgeText = assistant.knowledgeText.take(20000),
            createdAtMs = assistant.createdAt?.toDate()?.time ?: now,
            updatedAtMs = now
        )
        dao.upsertAssistant(entity)
        assistant.copy(id = id, userId = "guest", name = safeName)
    }

    override suspend fun deleteAssistant(assistantId: String): Result<Unit> = runCatchingResult {
        dao.deleteAssistant(assistantId)
    }

    override fun observeMemories(): Flow<List<MemoryItem>> =
        dao.observeMemories().map { list ->
            list.map {
                MemoryItem(
                    id = it.id,
                    userId = "guest",
                    content = it.content,
                    category = it.category,
                    createdAt = Timestamp(Date(it.createdAtMs)),
                    updatedAt = Timestamp(Date(it.updatedAtMs))
                )
            }
        }

    override suspend fun addMemory(content: String, category: String): Result<Unit> = runCatchingResult {
        val trimmed = content.trim().take(500)
        if (trimmed.isBlank()) return@runCatchingResult
        val now = System.currentTimeMillis()
        dao.upsertMemory(
            GuestMemoryEntity(
                id = "gmem_${UUID.randomUUID().toString().replace("-", "").take(16)}",
                content = trimmed,
                category = category.trim().ifBlank { "Preference" }.take(40),
                createdAtMs = now,
                updatedAtMs = now
            )
        )
    }

    override suspend fun deleteMemory(memoryId: String): Result<Unit> = runCatchingResult {
        dao.deleteMemory(memoryId)
    }

    override fun observeGeneratedImages(): Flow<List<GeneratedImageRecord>> =
        dao.observeImages().map { list ->
            list.map {
                GeneratedImageRecord(
                    id = it.id,
                    userId = "guest",
                    prompt = it.prompt,
                    aspectRatio = it.aspectRatio,
                    localPath = it.localPath,
                    createdAt = Timestamp(Date(it.createdAtMs)),
                    updatedAt = Timestamp(Date(it.createdAtMs))
                )
            }
        }

    override suspend fun addGeneratedImage(
        prompt: String,
        aspectRatio: String,
        localPath: String
    ): Result<Unit> = runCatchingResult {
        dao.upsertImage(
            GuestImageEntity(
                id = "gimg_${UUID.randomUUID().toString().replace("-", "").take(16)}",
                prompt = prompt.trim().take(1000),
                aspectRatio = aspectRatio,
                localPath = localPath,
                createdAtMs = System.currentTimeMillis()
            )
        )
    }

    override suspend fun deleteGeneratedImage(imageId: String): Result<Unit> = runCatchingResult {
        dao.deleteImage(imageId)
    }

    override suspend fun exportAllDataJson(): Result<String> = runCatchingResult {
        val convs = dao.observeConversations().first()
        val convArray = JSONArray()
        for (c in convs) {
            val cJson = JSONObject().apply {
                put("id", c.id)
                put("title", c.title)
                put("pinned", c.pinned)
            }
            val msgs = dao.getMessagesOnce(c.id)
            val msgArray = JSONArray()
            msgs.forEach { m ->
                msgArray.put(JSONObject().apply {
                    put("role", m.role)
                    put("content", m.content)
                    put("modelUsed", m.modelUsed)
                })
            }
            cJson.put("messages", msgArray)
            convArray.put(cJson)
        }
        val mems = dao.observeMemories().first()
        val memArray = JSONArray()
        mems.forEach { m ->
            memArray.put(JSONObject().apply {
                put("content", m.content)
                put("category", m.category)
            })
        }
        JSONObject().apply {
            put("app", "Nexa")
            put("mode", "guest")
            put("conversations", convArray)
            put("memories", memArray)
        }.toString(2)
    }

    override suspend fun deleteAllUserData(): Result<Unit> = runCatchingResult {
        dao.deleteAllMessages()
        dao.deleteAllConversations()
        dao.deleteAllAssistants()
        dao.deleteAllMemories()
        dao.deleteAllImages()
        prefs.clearAll()
    }

    private fun splitField(raw: String): List<String> =
        if (raw.isBlank()) emptyList() else raw.split(FIELD_SEPARATOR).filter { it.isNotBlank() }

    private inline fun <T> runCatchingResult(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}
