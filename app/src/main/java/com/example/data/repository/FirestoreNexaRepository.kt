package com.example.data.repository

import android.content.Context
import com.example.R
import com.example.data.local.GuestPreferencesStore
import com.example.firebase.OperationType
import com.example.firebase.handleFirestoreError
import com.example.model.Assistant
import com.example.model.ChatMessage
import com.example.model.Conversation
import com.example.model.FeedbackState
import com.example.model.GeneratedImageRecord
import com.example.model.MemoryItem
import com.example.model.ModelTier
import com.example.model.UsageCounter
import com.example.model.UserSettings
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class FirestoreNexaRepository(
    private val db: FirebaseFirestore,
    private val userId: String
) : NexaRepository {

    constructor(context: Context, userId: String) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        ),
        userId
    )

    override val isCloudBacked: Boolean = true

    private val auth = Firebase.auth

    private fun requireUserId(): String {
        val currentUid = auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
        check(currentUid == userId) { "Signed-in user changed; refusing cross-user Firestore access." }
        return currentUid
    }

    private fun userDoc(uid: String) = db.collection("users").document(uid)

    suspend fun ensureUserProfile(displayName: String, email: String, photoUrl: String?): Result<Unit> {
        val uid = requireUserId()
        val docRef = userDoc(uid)
        return try {
            val existing = docRef.get().await()
            val safeName = displayName.trim().ifBlank { "Nexa User" }.take(100)
            val safeEmail = email.trim().take(200)
            val safePhoto = photoUrl?.trim()?.take(1000)?.takeIf { it.isNotBlank() }
            if (!existing.exists()) {
                val payload = mapOf(
                    "userId" to uid,
                    "displayName" to safeName,
                    "email" to safeEmail,
                    "photoUrl" to safePhoto,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                ).filterValues { it != null }
                docRef.set(payload).await()
            } else {
                val payload = mapOf(
                    "displayName" to safeName,
                    "email" to safeEmail,
                    "photoUrl" to safePhoto,
                    "updatedAt" to FieldValue.serverTimestamp()
                ).filterValues { it != null }
                docRef.update(payload).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    override fun observeSettings(): Flow<UserSettings> = flow {
        val uid = requireUserId()
        val docRef = userDoc(uid).collection("settings").document("preferences")
        emitAll(
            docRef.snapshots()
                .map { snapshot ->
                    if (snapshot.exists()) {
                        snapshot.toObject(UserSettings::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                            ?: UserSettings(userId = uid)
                    } else {
                        UserSettings(userId = uid)
                    }
                }
                .catch { error ->
                    handleFlowError(error, OperationType.GET, docRef.path, uid)
                }
        )
    }

    override suspend fun saveSettings(settings: UserSettings): Result<Unit> {
        val uid = requireUserId()
        val docRef = userDoc(uid).collection("settings").document("preferences")
        return try {
            val existing = docRef.get().await()
            val safeVoiceSpeed = settings.voiceSpeed.coerceIn(0.5, 2.0)
            val safeLang = settings.language.trim().ifBlank { "English" }.take(40)
            if (!existing.exists()) {
                docRef.set(
                    mapOf(
                        "userId" to uid,
                        "themeMode" to settings.parsedThemeMode().name,
                        "defaultModel" to settings.parsedDefaultModel().name,
                        "voiceSpeed" to safeVoiceSpeed,
                        "language" to safeLang,
                        "responseStyle" to settings.parsedResponseStyle().name,
                        "memoryEnabled" to settings.memoryEnabled,
                        "chatHistoryEnabled" to settings.chatHistoryEnabled,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            } else {
                docRef.update(
                    mapOf(
                        "themeMode" to settings.parsedThemeMode().name,
                        "defaultModel" to settings.parsedDefaultModel().name,
                        "voiceSpeed" to safeVoiceSpeed,
                        "language" to safeLang,
                        "responseStyle" to settings.parsedResponseStyle().name,
                        "memoryEnabled" to settings.memoryEnabled,
                        "chatHistoryEnabled" to settings.chatHistoryEnabled,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    override fun observeDailyUsage(): Flow<UsageCounter> = flow {
        val uid = requireUserId()
        val dateKey = GuestPreferencesStore.todayKey()
        val docRef = userDoc(uid).collection("usage").document(dateKey)
        emitAll(
            docRef.snapshots()
                .map { snapshot ->
                    if (snapshot.exists()) {
                        snapshot.toObject(UsageCounter::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                            ?: UsageCounter(userId = uid, dateKey = dateKey)
                    } else {
                        UsageCounter(userId = uid, dateKey = dateKey)
                    }
                }
                .catch { error ->
                    handleFlowError(error, OperationType.GET, docRef.path, uid)
                }
        )
    }

    override suspend fun incrementUsage(
        messagesDelta: Long,
        imagesDelta: Long,
        liveSecondsDelta: Long
    ): Result<Unit> {
        val uid = requireUserId()
        val dateKey = GuestPreferencesStore.todayKey()
        val docRef = userDoc(uid).collection("usage").document(dateKey)
        return try {
            db.runTransaction { tx ->
                val snap = tx.get(docRef)
                if (!snap.exists()) {
                    tx.set(
                        docRef,
                        mapOf(
                            "userId" to uid,
                            "dateKey" to dateKey,
                            "messageCount" to messagesDelta.coerceAtLeast(0L),
                            "imageCount" to imagesDelta.coerceAtLeast(0L),
                            "liveSeconds" to liveSecondsDelta.coerceAtLeast(0L),
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                } else {
                    val curMsg = snap.getLong("messageCount") ?: 0L
                    val curImg = snap.getLong("imageCount") ?: 0L
                    val curLive = snap.getLong("liveSeconds") ?: 0L
                    tx.update(
                        docRef,
                        mapOf(
                            "messageCount" to (curMsg + messagesDelta).coerceIn(0L, 100000L),
                            "imageCount" to (curImg + imagesDelta).coerceIn(0L, 10000L),
                            "liveSeconds" to (curLive + liveSecondsDelta).coerceIn(0L, 864000L),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                }
            }.await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    override fun observeConversations(): Flow<List<Conversation>> = flow {
        val uid = requireUserId()
        val path = "users/$uid/conversations"
        emitAll(
            userDoc(uid).collection("conversations")
                .orderBy("updatedAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(Conversation::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        .sortedWith(
                            compareByDescending<Conversation> { it.pinned }
                                .thenByDescending { it.updatedAt?.seconds ?: 0L }
                        )
                }
                .catch { error ->
                    handleFlowError(error, OperationType.LIST, path, uid)
                }
        )
    }

    override suspend fun createConversation(
        title: String,
        modelTier: ModelTier,
        assistantId: String?,
        assistantName: String?
    ): Result<Conversation> {
        val uid = requireUserId()
        val id = newDocId("conv")
        val docRef = userDoc(uid).collection("conversations").document(id)
        return try {
            val safeTitle = title.trim().ifBlank { "New Chat" }.take(120)
            val safeAssistantId = assistantId?.trim()?.take(128)?.takeIf { it.isNotBlank() }
            val safeAssistantName = assistantName?.trim()?.take(80)?.takeIf { it.isNotBlank() }
            val payload = mapOf(
                "userId" to uid,
                "title" to safeTitle,
                "pinned" to false,
                "modelTier" to modelTier.name,
                "assistantId" to safeAssistantId,
                "assistantName" to safeAssistantName,
                "messageCount" to 0L,
                "lastMessagePreview" to "",
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            ).filterValues { it != null }
            docRef.set(payload).await()
            Result.success(
                Conversation(
                    id = id,
                    userId = uid,
                    title = safeTitle,
                    pinned = false,
                    modelTier = modelTier.name,
                    assistantId = safeAssistantId,
                    assistantName = safeAssistantName
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docRef.path)
            Result.failure(e)
        }
    }

    override suspend fun updateConversation(
        conversationId: String,
        title: String?,
        pinned: Boolean?,
        modelTier: ModelTier?,
        messageCount: Long?,
        lastMessagePreview: String?
    ): Result<Unit> {
        val uid = requireUserId()
        val docRef = userDoc(uid).collection("conversations").document(conversationId)
        return try {
            val updates = mutableMapOf<String, Any>(
                "updatedAt" to FieldValue.serverTimestamp()
            )
            title?.let { updates["title"] = it.trim().ifBlank { "New Chat" }.take(120) }
            pinned?.let { updates["pinned"] = it }
            modelTier?.let { updates["modelTier"] = it.name }
            messageCount?.let { updates["messageCount"] = it.coerceIn(0L, 100000L) }
            lastMessagePreview?.let { updates["lastMessagePreview"] = it.trim().take(300) }
            docRef.update(updates).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docRef.path)
            Result.failure(e)
        }
    }

    override suspend fun deleteConversation(conversationId: String): Result<Unit> {
        val uid = requireUserId()
        val convRef = userDoc(uid).collection("conversations").document(conversationId)
        return try {
            val messages = convRef.collection("messages").get().await()
            val batch = db.batch()
            messages.documents.forEach { batch.delete(it.reference) }
            batch.delete(convRef)
            batch.commit().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, convRef.path)
            Result.failure(e)
        }
    }

    override suspend fun deleteAllConversations(): Result<Unit> {
        val uid = requireUserId()
        val path = "users/$uid/conversations"
        return try {
            val convs = userDoc(uid).collection("conversations").get().await()
            for (conv in convs.documents) {
                val msgs = conv.reference.collection("messages").get().await()
                val batch = db.batch()
                msgs.documents.forEach { batch.delete(it.reference) }
                batch.delete(conv.reference)
                batch.commit().await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    override fun observeMessages(conversationId: String): Flow<List<ChatMessage>> = flow {
        val uid = requireUserId()
        val path = "users/$uid/conversations/$conversationId/messages"
        emitAll(
            userDoc(uid).collection("conversations").document(conversationId)
                .collection("messages")
                .orderBy("createdAt", Query.Direction.ASCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(ChatMessage::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                }
                .catch { error ->
                    handleFlowError(error, OperationType.LIST, path, uid)
                }
        )
    }

    override suspend fun addMessage(
        conversationId: String,
        role: String,
        content: String,
        modelUsed: String,
        attachmentNames: List<String>,
        attachmentPaths: List<String>,
        followUps: List<String>
    ): Result<ChatMessage> {
        val uid = requireUserId()
        val id = newDocId("msg")
        val docRef = userDoc(uid).collection("conversations").document(conversationId)
            .collection("messages").document(id)
        return try {
            val safeRole = if (role == "model") "model" else "user"
            val safeContent = content.take(32000)
            val safeModel = modelUsed.take(60)
            val safeNames = attachmentNames.take(10).map { it.take(300) }
            val safePaths = attachmentPaths.take(10).map { it.take(500) }
            val safeFollowUps = followUps.take(5).map { it.take(120) }
            docRef.set(
                mapOf(
                    "userId" to uid,
                    "role" to safeRole,
                    "content" to safeContent,
                    "modelUsed" to safeModel,
                    "attachmentNames" to safeNames,
                    "attachmentPaths" to safePaths,
                    "feedback" to FeedbackState.NONE.name,
                    "followUps" to safeFollowUps,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(
                ChatMessage(
                    id = id,
                    userId = uid,
                    role = safeRole,
                    content = safeContent,
                    modelUsed = safeModel,
                    attachmentNames = safeNames,
                    attachmentPaths = safePaths,
                    feedback = FeedbackState.NONE.name,
                    followUps = safeFollowUps
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docRef.path)
            Result.failure(e)
        }
    }

    override suspend fun updateMessage(
        conversationId: String,
        messageId: String,
        content: String?,
        modelUsed: String?,
        feedback: FeedbackState?,
        followUps: List<String>?
    ): Result<Unit> {
        val uid = requireUserId()
        val docRef = userDoc(uid).collection("conversations").document(conversationId)
            .collection("messages").document(messageId)
        return try {
            val updates = mutableMapOf<String, Any>(
                "updatedAt" to FieldValue.serverTimestamp()
            )
            content?.let { updates["content"] = it.take(32000) }
            modelUsed?.let { updates["modelUsed"] = it.take(60) }
            feedback?.let { updates["feedback"] = it.name }
            followUps?.let { updates["followUps"] = it.take(5).map { s -> s.take(120) } }
            docRef.update(updates).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docRef.path)
            Result.failure(e)
        }
    }

    override suspend fun deleteMessage(conversationId: String, messageId: String): Result<Unit> {
        val uid = requireUserId()
        val docRef = userDoc(uid).collection("conversations").document(conversationId)
            .collection("messages").document(messageId)
        return try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docRef.path)
            Result.failure(e)
        }
    }

    override fun observeAssistants(): Flow<List<Assistant>> = flow {
        val uid = requireUserId()
        val path = "users/$uid/assistants"
        emitAll(
            userDoc(uid).collection("assistants")
                .orderBy("updatedAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(Assistant::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                }
                .catch { error ->
                    handleFlowError(error, OperationType.LIST, path, uid)
                }
        )
    }

    override suspend fun saveAssistant(assistant: Assistant): Result<Assistant> {
        val uid = requireUserId()
        val isNew = assistant.id.isBlank()
        val id = if (isNew) newDocId("ast") else assistant.id
        val docRef = userDoc(uid).collection("assistants").document(id)
        return try {
            val safeName = assistant.name.trim().ifBlank { "Assistant" }.take(80)
            val safeIcon = assistant.iconKey.trim().ifBlank { "smart_toy" }.take(40)
            val safeInstructions = assistant.instructions.trim().take(4000)
            val safeFiles = assistant.fileNames.take(10).map { it.take(200) }
            val safeKnowledge = assistant.knowledgeText.take(20000)
            if (isNew) {
                docRef.set(
                    mapOf(
                        "userId" to uid,
                        "name" to safeName,
                        "iconKey" to safeIcon,
                        "instructions" to safeInstructions,
                        "fileNames" to safeFiles,
                        "knowledgeText" to safeKnowledge,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            } else {
                docRef.update(
                    mapOf(
                        "name" to safeName,
                        "iconKey" to safeIcon,
                        "instructions" to safeInstructions,
                        "fileNames" to safeFiles,
                        "knowledgeText" to safeKnowledge,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }
            Result.success(
                assistant.copy(
                    id = id,
                    userId = uid,
                    name = safeName,
                    iconKey = safeIcon,
                    instructions = safeInstructions,
                    fileNames = safeFiles,
                    knowledgeText = safeKnowledge
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, if (isNew) OperationType.CREATE else OperationType.UPDATE, docRef.path)
            Result.failure(e)
        }
    }

    override suspend fun deleteAssistant(assistantId: String): Result<Unit> {
        val uid = requireUserId()
        val docRef = userDoc(uid).collection("assistants").document(assistantId)
        return try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docRef.path)
            Result.failure(e)
        }
    }

    override fun observeMemories(): Flow<List<MemoryItem>> = flow {
        val uid = requireUserId()
        val path = "users/$uid/memories"
        emitAll(
            userDoc(uid).collection("memories")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(MemoryItem::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                }
                .catch { error ->
                    handleFlowError(error, OperationType.LIST, path, uid)
                }
        )
    }

    override suspend fun addMemory(content: String, category: String): Result<Unit> {
        val uid = requireUserId()
        val id = newDocId("mem")
        val docRef = userDoc(uid).collection("memories").document(id)
        return try {
            val safeContent = content.trim().take(500)
            if (safeContent.isBlank()) return Result.success(Unit)
            val safeCategory = category.trim().ifBlank { "Preference" }.take(40)
            docRef.set(
                mapOf(
                    "userId" to uid,
                    "content" to safeContent,
                    "category" to safeCategory,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docRef.path)
            Result.failure(e)
        }
    }

    override suspend fun deleteMemory(memoryId: String): Result<Unit> {
        val uid = requireUserId()
        val docRef = userDoc(uid).collection("memories").document(memoryId)
        return try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docRef.path)
            Result.failure(e)
        }
    }

    override fun observeGeneratedImages(): Flow<List<GeneratedImageRecord>> = flow {
        val uid = requireUserId()
        val path = "users/$uid/generatedImages"
        emitAll(
            userDoc(uid).collection("generatedImages")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(GeneratedImageRecord::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                }
                .catch { error ->
                    handleFlowError(error, OperationType.LIST, path, uid)
                }
        )
    }

    override suspend fun addGeneratedImage(prompt: String, aspectRatio: String, localPath: String): Result<Unit> {
        val uid = requireUserId()
        val id = newDocId("img")
        val docRef = userDoc(uid).collection("generatedImages").document(id)
        return try {
            docRef.set(
                mapOf(
                    "userId" to uid,
                    "prompt" to prompt.trim().ifBlank { "Generated image" }.take(1000),
                    "aspectRatio" to aspectRatio.take(20),
                    "localPath" to localPath.take(500),
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docRef.path)
            Result.failure(e)
        }
    }

    override suspend fun deleteGeneratedImage(imageId: String): Result<Unit> {
        val uid = requireUserId()
        val docRef = userDoc(uid).collection("generatedImages").document(imageId)
        return try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docRef.path)
            Result.failure(e)
        }
    }

    override suspend fun exportAllDataJson(): Result<String> {
        val uid = requireUserId()
        return try {
            val convs = userDoc(uid).collection("conversations").get().await()
            val convArray = JSONArray()
            for (c in convs.documents) {
                val cJson = JSONObject().apply {
                    put("id", c.id)
                    put("title", c.getString("title") ?: "")
                    put("pinned", c.getBoolean("pinned") ?: false)
                }
                val msgs = c.reference.collection("messages").orderBy("createdAt").get().await()
                val msgArray = JSONArray()
                for (m in msgs.documents) {
                    msgArray.put(JSONObject().apply {
                        put("role", m.getString("role") ?: "")
                        put("content", m.getString("content") ?: "")
                        put("modelUsed", m.getString("modelUsed") ?: "")
                    })
                }
                cJson.put("messages", msgArray)
                convArray.put(cJson)
            }
            val memories = userDoc(uid).collection("memories").get().await()
            val memArray = JSONArray()
            memories.documents.forEach { m ->
                memArray.put(JSONObject().apply {
                    put("content", m.getString("content") ?: "")
                    put("category", m.getString("category") ?: "")
                })
            }
            val root = JSONObject().apply {
                put("app", "Nexa")
                put("userId", uid)
                put("conversations", convArray)
                put("memories", memArray)
            }
            Result.success(root.toString(2))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, "users/$uid")
            Result.failure(e)
        }
    }

    override suspend fun deleteAllUserData(): Result<Unit> {
        val uid = requireUserId()
        return try {
            deleteAllConversations().getOrThrow()
            for (sub in listOf("assistants", "memories", "generatedImages", "settings", "usage")) {
                val docs = userDoc(uid).collection(sub).get().await()
                val batch = db.batch()
                docs.documents.forEach { batch.delete(it.reference) }
                batch.commit().await()
            }
            userDoc(uid).delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, "users/$uid")
            Result.failure(e)
        }
    }

    private fun handleFlowError(error: Throwable, op: OperationType, path: String, uid: String): Nothing {
        val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) throw error
        val exceptionToLog = firestoreError ?: (error as? Exception)
        if (exceptionToLog != null && auth.currentUser?.uid == uid) {
            handleFirestoreError(exceptionToLog, op, path)
        }
        throw error
    }

    private fun newDocId(prefix: String): String =
        "${prefix}_${UUID.randomUUID().toString().replace("-", "").take(20)}"
}
