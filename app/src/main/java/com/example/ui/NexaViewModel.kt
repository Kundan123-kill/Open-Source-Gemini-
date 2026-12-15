package com.example.ui

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.ai.NexaAiService
import com.example.data.local.GuestPreferencesStore
import com.example.data.local.NexaDatabase
import com.example.data.repository.FirestoreNexaRepository
import com.example.data.repository.LocalNexaRepository
import com.example.data.repository.NexaRepository
import com.example.model.Assistant
import com.example.model.ChatMessage
import com.example.model.Conversation
import com.example.model.FeedbackState
import com.example.model.GeneratedImageRecord
import com.example.model.MemoryItem
import com.example.model.ModelTier
import com.example.model.PendingAttachment
import com.example.model.StudioAspectRatio
import com.example.model.StudyPack
import com.example.model.UiState
import com.example.model.UsageCounter
import com.example.model.UserSettings
import com.example.util.AttachmentUtils
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

private const val TAG = "NexaViewModel"

data class LiveTurn(
    val id: String = UUID.randomUUID().toString(),
    val role: String,
    val text: String
)

data class NexaUiBanner(
    val message: String,
    val isError: Boolean = false
)

@OptIn(ExperimentalCoroutinesApi::class)
class NexaViewModel(
    private val repository: NexaRepository,
    private val aiService: NexaAiService,
    private val sessionKey: String,
    val displayName: String,
    val email: String
) : ViewModel() {

    init {
        if (repository is FirestoreNexaRepository) {
            viewModelScope.launch {
                repository.ensureUserProfile(displayName, email, null)
            }
        }
    }

    val isGuest: Boolean = !repository.isCloudBacked

    val settings: StateFlow<UserSettings> = repository.observeSettings()
        .catch { error ->
            if (isPureCancellation(error)) throw error
            Log.w(TAG, "Failed to observe settings", error)
            emit(UserSettings(userId = sessionKey))
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), UserSettings(userId = sessionKey))

    val dailyUsage: StateFlow<UsageCounter> = repository.observeDailyUsage()
        .catch { error ->
            if (isPureCancellation(error)) throw error
            Log.w(TAG, "Failed to observe usage", error)
            emit(UsageCounter(userId = sessionKey))
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), UsageCounter(userId = sessionKey))

    val conversationsState: StateFlow<UiState<List<Conversation>>> = repository.observeConversations()
        .map<List<Conversation>, UiState<List<Conversation>>> { UiState.Success(it) }
        .catch { error ->
            val root = unwrapFirestoreError(error)
            if (root == null && error is CancellationException) throw error
            emit(UiState.Error((root ?: error).localizedMessage ?: "Failed to load chats"))
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), UiState.Loading)

    val assistants: StateFlow<List<Assistant>> = repository.observeAssistants()
        .catch { error ->
            if (isPureCancellation(error)) throw error
            Log.w(TAG, "Failed to observe assistants", error)
            emit(emptyList())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    val memories: StateFlow<List<MemoryItem>> = repository.observeMemories()
        .catch { error ->
            if (isPureCancellation(error)) throw error
            Log.w(TAG, "Failed to observe memories", error)
            emit(emptyList())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    val generatedImages: StateFlow<List<GeneratedImageRecord>> = repository.observeGeneratedImages()
        .catch { error ->
            if (isPureCancellation(error)) throw error
            Log.w(TAG, "Failed to observe generated images", error)
            emit(emptyList())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    private val _activeConversationId = MutableStateFlow<String?>(null)
    val activeConversationId: StateFlow<String?> = _activeConversationId.asStateFlow()

    private val _ephemeralMessages = MutableStateFlow<List<ChatMessage>>(emptyList())

    val activeMessages: StateFlow<List<ChatMessage>> = _activeConversationId
        .flatMapLatest { convId ->
            if (convId == null) {
                _ephemeralMessages
            } else {
                repository.observeMessages(convId)
                    .catch { error ->
                        val root = unwrapFirestoreError(error)
                        if (root == null && error is CancellationException) throw error
                        _banner.value = NexaUiBanner(
                            (root ?: error).localizedMessage ?: "Failed to load messages",
                            isError = true
                        )
                        emit(emptyList())
                    }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    private val _selectedModelTier = MutableStateFlow(ModelTier.FAST)
    val selectedModelTier: StateFlow<ModelTier> = _selectedModelTier.asStateFlow()

    private val _activeAssistant = MutableStateFlow<Assistant?>(null)
    val activeAssistant: StateFlow<Assistant?> = _activeAssistant.asStateFlow()

    private val _promptInput = MutableStateFlow("")
    val promptInput: StateFlow<String> = _promptInput.asStateFlow()

    private val _pendingAttachments = MutableStateFlow<List<PendingAttachment>>(emptyList())
    val pendingAttachments: StateFlow<List<PendingAttachment>> = _pendingAttachments.asStateFlow()

    private val _isGenerating = MutableStateFlow(false)
    val isGenerating: StateFlow<Boolean> = _isGenerating.asStateFlow()

    private val _streamingText = MutableStateFlow("")
    val streamingText: StateFlow<String> = _streamingText.asStateFlow()

    private val _chatError = MutableStateFlow<String?>(null)
    val chatError: StateFlow<String?> = _chatError.asStateFlow()

    private val _banner = MutableStateFlow<NexaUiBanner?>(null)
    val banner: StateFlow<NexaUiBanner?> = _banner.asStateFlow()

    private val _imageStudioState = MutableStateFlow<UiState<GeneratedImageRecord>>(UiState.Idle)
    val imageStudioState: StateFlow<UiState<GeneratedImageRecord>> = _imageStudioState.asStateFlow()

    private val _studyState = MutableStateFlow<UiState<StudyPack>>(UiState.Idle)
    val studyState: StateFlow<UiState<StudyPack>> = _studyState.asStateFlow()

    private val _liveTurns = MutableStateFlow<List<LiveTurn>>(emptyList())
    val liveTurns: StateFlow<List<LiveTurn>> = _liveTurns.asStateFlow()

    private val _liveBusy = MutableStateFlow(false)
    val liveBusy: StateFlow<Boolean> = _liveBusy.asStateFlow()

    private var activeGenerationJob: Job? = null
    private var defaultModelApplied = false
    private var lastFailedPrompt: String? = null
    private var lastFailedAttachments: List<PendingAttachment> = emptyList()

    init {
        viewModelScope.launch {
            settings.collect { s ->
                if (!defaultModelApplied && _activeConversationId.value == null) {
                    _selectedModelTier.value = s.parsedDefaultModel()
                    defaultModelApplied = true
                }
            }
        }
    }

    fun dismissBanner() {
        _banner.value = null
    }

    fun dismissChatError() {
        _chatError.value = null
    }

    fun updatePromptInput(value: String) {
        _promptInput.value = value
    }

    fun appendDictatedText(text: String, replacePartial: Boolean = false) {
        _promptInput.value = if (replacePartial) {
            text
        } else {
            val current = _promptInput.value.trimEnd()
            if (current.isBlank()) text else "$current $text"
        }
    }

    fun selectModelTier(tier: ModelTier) {
        _selectedModelTier.value = tier
        val convId = _activeConversationId.value
        if (convId != null) {
            viewModelScope.launch {
                repository.updateConversation(conversationId = convId, modelTier = tier)
            }
        }
    }

    fun startNewChat(assistant: Assistant? = null) {
        stopGeneration()
        _activeConversationId.value = null
        _ephemeralMessages.value = emptyList()
        _activeAssistant.value = assistant
        _selectedModelTier.value = settings.value.parsedDefaultModel()
        _chatError.value = null
        _pendingAttachments.value = emptyList()
    }

    fun openConversation(conversation: Conversation) {
        stopGeneration()
        _activeConversationId.value = conversation.id
        _ephemeralMessages.value = emptyList()
        _selectedModelTier.value = conversation.parsedModelTier()
        _activeAssistant.value = assistants.value.firstOrNull { it.id == conversation.assistantId }
        _chatError.value = null
        _pendingAttachments.value = emptyList()
    }

    fun addAttachmentsFromUris(context: Context, uris: List<Uri>, isImagePicker: Boolean) {
        viewModelScope.launch {
            val currentImages = _pendingAttachments.value.count { it.isImage }
            var addedImages = 0
            for (uri in uris) {
                if (isImagePicker) {
                    if (currentImages + addedImages >= 10) {
                        _banner.value = NexaUiBanner("Up to 10 images allowed per message.", isError = true)
                        break
                    }
                    AttachmentUtils.processImageUri(context, uri).onSuccess { att ->
                        _pendingAttachments.update { it + att }
                        addedImages++
                    }.onFailure { err ->
                        _banner.value = NexaUiBanner(err.localizedMessage ?: "Failed to attach image", isError = true)
                    }
                } else {
                    AttachmentUtils.processDocumentUri(context, uri).onSuccess { list ->
                        _pendingAttachments.update { (it + list).take(10) }
                    }.onFailure { err ->
                        _banner.value = NexaUiBanner(err.localizedMessage ?: "Failed to read file", isError = true)
                    }
                }
            }
        }
    }

    fun addCapturedCameraFile(file: java.io.File) {
        viewModelScope.launch {
            if (_pendingAttachments.value.count { it.isImage } >= 10) {
                _banner.value = NexaUiBanner("Up to 10 images allowed per message.", isError = true)
                return@launch
            }
            AttachmentUtils.processCameraFile(file).onSuccess { att ->
                _pendingAttachments.update { it + att }
            }.onFailure { err ->
                _banner.value = NexaUiBanner(err.localizedMessage ?: "Failed to process photo", isError = true)
            }
        }
    }

    fun removePendingAttachment(id: String) {
        _pendingAttachments.update { list -> list.filterNot { it.id == id } }
    }

    fun sendMessage(overridePrompt: String? = null) {
        if (_isGenerating.value) return
        val rawText = (overridePrompt ?: _promptInput.value).trim()
        val attachments = _pendingAttachments.value
        if (rawText.isBlank() && attachments.isEmpty()) return

        if (overridePrompt == null) {
            _promptInput.value = ""
        }
        _pendingAttachments.value = emptyList()
        _chatError.value = null

        launchGeneration(
            rawText = rawText,
            attachments = attachments,
            existingMessages = activeMessages.value,
            reuseExistingLastUserMessage = false
        )
    }

    fun retryLastMessage() {
        if (_isGenerating.value) return
        _chatError.value = null
        val messages = activeMessages.value
        val lastMessage = messages.lastOrNull()
        if (lastMessage != null && lastMessage.role == "user") {
            launchGeneration(
                rawText = lastMessage.content,
                attachments = lastFailedAttachments,
                existingMessages = messages.dropLast(1),
                reuseExistingLastUserMessage = true
            )
        } else {
            val savedPrompt = lastFailedPrompt
            if (!savedPrompt.isNullOrBlank() || lastFailedAttachments.isNotEmpty()) {
                launchGeneration(
                    rawText = savedPrompt.orEmpty(),
                    attachments = lastFailedAttachments,
                    existingMessages = messages,
                    reuseExistingLastUserMessage = false
                )
            }
        }
    }

    private fun launchGeneration(
        rawText: String,
        attachments: List<PendingAttachment>,
        existingMessages: List<ChatMessage>,
        reuseExistingLastUserMessage: Boolean,
        beforePersist: (suspend () -> Unit)? = null
    ) {
        val tier = _selectedModelTier.value
        val currentSettings = settings.value
        val assistant = _activeAssistant.value
        val currentMemories = memories.value

        activeGenerationJob = viewModelScope.launch {
            _isGenerating.value = true
            _streamingText.value = ""
            try {
                beforePersist?.invoke()

                var convId = _activeConversationId.value
                val shouldPersist = currentSettings.chatHistoryEnabled
                val isFirstTurn = existingMessages.isEmpty()

                val effectivePrompt = rawText.ifBlank {
                    "Analyze the attached ${attachments.joinToString(", ") { it.name }}."
                }
                lastFailedPrompt = effectivePrompt
                lastFailedAttachments = attachments

                if (shouldPersist && convId == null) {
                    val created = repository.createConversation(
                        title = effectivePrompt.take(40).ifBlank { "New Chat" },
                        modelTier = tier,
                        assistantId = assistant?.id,
                        assistantName = assistant?.name
                    ).getOrThrow()
                    convId = created.id
                    _activeConversationId.value = convId
                }

                if (!reuseExistingLastUserMessage) {
                    val attNames = attachments.map { it.name }
                    val attPaths = attachments.map { it.localPath }
                    val storedUserText = buildString {
                        append(effectivePrompt)
                        val docs = attachments.filter { !it.isImage && !it.extractedText.isNullOrBlank() }
                        if (docs.isNotEmpty()) {
                            append("\n\n[Attached files: ${docs.joinToString { it.name }}]")
                        }
                    }

                    if (shouldPersist && convId != null) {
                        repository.addMessage(
                            conversationId = convId,
                            role = "user",
                            content = storedUserText,
                            modelUsed = tier.name,
                            attachmentNames = attNames,
                            attachmentPaths = attPaths
                        ).getOrThrow()
                    } else {
                        _ephemeralMessages.update {
                            it + ChatMessage(
                                id = UUID.randomUUID().toString(),
                                role = "user",
                                content = storedUserText,
                                modelUsed = tier.name,
                                attachmentNames = attNames,
                                attachmentPaths = attPaths
                            )
                        }
                    }
                }

                val (replyText, usedModel) = aiService.streamChatReply(
                    modelTier = tier,
                    historyMessages = existingMessages,
                    userPrompt = effectivePrompt,
                    attachments = attachments,
                    settings = currentSettings,
                    assistant = assistant,
                    memories = currentMemories,
                    onResetStream = { _streamingText.value = "" },
                    onChunk = { partial ->
                        _streamingText.value = partial
                    }
                )

                val finalReply = replyText.trim()
                if (finalReply.isBlank()) {
                    _chatError.value = "The assistant returned an empty response. Please try again."
                    return@launch
                }

                lastFailedPrompt = null
                lastFailedAttachments = emptyList()

                val enrichment = aiService.generatePostTurnEnrichment(
                    userPrompt = effectivePrompt,
                    modelReply = finalReply,
                    memoryEnabled = currentSettings.memoryEnabled
                )

                if (shouldPersist && convId != null) {
                    repository.addMessage(
                        conversationId = convId,
                        role = "model",
                        content = finalReply,
                        modelUsed = usedModel,
                        followUps = enrichment.followUps
                    ).getOrThrow()

                    val updatedTitle = if (isFirstTurn) {
                        aiService.generateChatTitle(effectivePrompt)
                    } else null

                    repository.updateConversation(
                        conversationId = convId,
                        title = updatedTitle,
                        messageCount = (existingMessages.size + 2).toLong(),
                        lastMessagePreview = finalReply.take(160)
                    )
                } else {
                    _ephemeralMessages.update {
                        it + ChatMessage(
                            id = UUID.randomUUID().toString(),
                            role = "model",
                            content = finalReply,
                            modelUsed = usedModel,
                            followUps = enrichment.followUps
                        )
                    }
                }

                if (currentSettings.memoryEnabled && !enrichment.newMemory.isNullOrBlank()) {
                    repository.addMemory(enrichment.newMemory, enrichment.memoryCategory)
                }
                repository.incrementUsage(messagesDelta = 1L)
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Chat generation timed out", e)
                _chatError.value = NexaAiService.formatAiError(
                    e,
                    "Request timed out. Check your connection and tap Retry."
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Chat generation failed", e)
                _chatError.value = NexaAiService.formatAiError(
                    e,
                    "Failed to get a response from Nexa."
                )
            } finally {
                _isGenerating.value = false
                _streamingText.value = ""
            }
        }
    }

    fun stopGeneration() {
        activeGenerationJob?.cancel()
        activeGenerationJob = null
        _isGenerating.value = false
        _streamingText.value = ""
    }

    fun editLastUserMessageAndResend(newText: String) {
        val trimmed = newText.trim()
        if (trimmed.isBlank() || _isGenerating.value) return
        val messages = activeMessages.value
        val lastUserIdx = messages.indexOfLast { it.role == "user" }
        if (lastUserIdx < 0) return

        val convId = _activeConversationId.value
        val historyBefore = messages.subList(0, lastUserIdx).toList()
        val toDelete = messages.subList(lastUserIdx, messages.size).toList()
        _chatError.value = null

        launchGeneration(
            rawText = trimmed,
            attachments = emptyList(),
            existingMessages = historyBefore,
            reuseExistingLastUserMessage = false,
            beforePersist = {
                if (convId != null) {
                    toDelete.forEach { repository.deleteMessage(convId, it.id) }
                } else {
                    _ephemeralMessages.value = historyBefore
                }
            }
        )
    }

    fun regenerateFromMessage(modelMessage: ChatMessage) {
        if (_isGenerating.value) return
        val messages = activeMessages.value
        val idx = messages.indexOfFirst { it.id == modelMessage.id }
        if (idx <= 0) return
        val precedingUser = messages.subList(0, idx).lastOrNull { it.role == "user" } ?: return

        val convId = _activeConversationId.value
        val historyBefore = messages.subList(0, idx - 1).toList()
        val toDelete = messages.subList(idx - 1, messages.size).toList()
        _chatError.value = null

        launchGeneration(
            rawText = precedingUser.content,
            attachments = emptyList(),
            existingMessages = historyBefore,
            reuseExistingLastUserMessage = false,
            beforePersist = {
                if (convId != null) {
                    toDelete.forEach { repository.deleteMessage(convId, it.id) }
                } else {
                    _ephemeralMessages.value = historyBefore
                }
            }
        )
    }

    fun setMessageFeedback(message: ChatMessage, feedback: FeedbackState) {
        val convId = _activeConversationId.value
        val next = if (message.parsedFeedback() == feedback) FeedbackState.NONE else feedback
        if (convId != null) {
            viewModelScope.launch {
                repository.updateMessage(convId, message.id, feedback = next)
            }
        } else {
            _ephemeralMessages.update { list ->
                list.map { if (it.id == message.id) it.copy(feedback = next.name) else it }
            }
        }
    }

    fun renameConversation(conversationId: String, newTitle: String) {
        if (newTitle.isBlank()) return
        viewModelScope.launch {
            repository.updateConversation(conversationId, title = newTitle)
        }
    }

    fun togglePinConversation(conversation: Conversation) {
        viewModelScope.launch {
            repository.updateConversation(conversation.id, pinned = !conversation.pinned)
        }
    }

    fun deleteConversation(conversationId: String) {
        viewModelScope.launch {
            repository.deleteConversation(conversationId)
            if (_activeConversationId.value == conversationId) {
                startNewChat()
            }
        }
    }

    fun deleteAllChats() {
        viewModelScope.launch {
            repository.deleteAllConversations()
            startNewChat()
            _banner.value = NexaUiBanner("All chats deleted.")
        }
    }

    // --- Live Mode ---

    fun resetLiveSession() {
        _liveTurns.value = emptyList()
        _liveBusy.value = false
    }

    fun sendLiveVoiceTurn(
        spokenPrompt: String,
        cameraFrame: Bitmap?,
        onReplyReady: (String) -> Unit
    ) {
        val clean = spokenPrompt.trim()
        if (clean.isBlank()) return
        _liveTurns.update { it + LiveTurn(role = "user", text = clean) }
        viewModelScope.launch {
            _liveBusy.value = true
            try {
                val history = activeMessages.value + _liveTurns.value.dropLast(1).map {
                    ChatMessage(role = it.role, content = it.text)
                }
                val reply = aiService.generateLiveVoiceReply(
                    historyMessages = history,
                    spokenPrompt = clean,
                    cameraFrame = cameraFrame,
                    settings = settings.value,
                    assistant = _activeAssistant.value,
                    memories = memories.value
                )
                val finalReply = reply.ifBlank { "I didn't catch a clear answer for that. Could you rephrase?" }
                _liveTurns.update { it + LiveTurn(role = "model", text = finalReply) }
                repository.incrementUsage(messagesDelta = 1L)
                onReplyReady(finalReply)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Live turn failed", e)
                val msg = NexaAiService.formatAiError(
                    e,
                    "I had trouble connecting just now. Please try speaking again."
                )
                _liveTurns.update { it + LiveTurn(role = "model", text = msg) }
                onReplyReady(msg)
            } finally {
                _liveBusy.value = false
            }
        }
    }

    fun finishLiveSessionAndSave(durationSeconds: Long) {
        val turns = _liveTurns.value
        if (turns.isEmpty()) return
        viewModelScope.launch {
            repository.incrementUsage(liveSecondsDelta = durationSeconds.coerceAtLeast(1L))
            if (!settings.value.chatHistoryEnabled) {
                turns.forEach { t ->
                    _ephemeralMessages.update {
                        it + ChatMessage(id = UUID.randomUUID().toString(), role = t.role, content = t.text, modelUsed = "Live")
                    }
                }
                return@launch
            }
            var convId = _activeConversationId.value
            if (convId == null) {
                val firstUser = turns.firstOrNull { it.role == "user" }?.text ?: "Live Voice Chat"
                val conv = repository.createConversation(
                    title = "Live: ${firstUser.take(36)}",
                    modelTier = ModelTier.FAST,
                    assistantId = _activeAssistant.value?.id,
                    assistantName = _activeAssistant.value?.name
                ).getOrNull() ?: return@launch
                convId = conv.id
                _activeConversationId.value = convId
            }
            turns.forEach { t ->
                repository.addMessage(
                    conversationId = convId,
                    role = t.role,
                    content = t.text,
                    modelUsed = "Live"
                )
            }
            repository.updateConversation(
                conversationId = convId,
                lastMessagePreview = turns.last().text.take(160),
                messageCount = (activeMessages.value.size + turns.size).toLong()
            )
            _banner.value = NexaUiBanner("Live transcript saved to conversation.")
        }
    }

    // --- Custom Assistants ---

    fun saveAssistant(assistant: Assistant, onSaved: () -> Unit = {}) {
        viewModelScope.launch {
            repository.saveAssistant(assistant).onSuccess {
                _banner.value = NexaUiBanner("Assistant \"${it.name}\" saved.")
                onSaved()
            }.onFailure { err ->
                _banner.value = NexaUiBanner(err.localizedMessage ?: "Failed to save assistant", isError = true)
            }
        }
    }

    fun deleteAssistant(assistantId: String) {
        viewModelScope.launch {
            repository.deleteAssistant(assistantId)
            if (_activeAssistant.value?.id == assistantId) {
                _activeAssistant.value = null
            }
        }
    }

    // --- Image Studio ---

    fun generateStudioImage(
        context: Context,
        prompt: String,
        aspectRatio: StudioAspectRatio,
        referenceBitmaps: List<Bitmap>
    ) {
        val clean = prompt.trim()
        if (clean.isBlank()) return
        viewModelScope.launch {
            _imageStudioState.value = UiState.Loading
            try {
                val bitmap = aiService.generateOrEditImage(clean, aspectRatio, referenceBitmaps)
                val path = AttachmentUtils.saveGeneratedBitmap(context, bitmap)
                repository.addGeneratedImage(clean, aspectRatio.label, path)
                repository.incrementUsage(imagesDelta = 1L)
                _imageStudioState.value = UiState.Success(
                    GeneratedImageRecord(
                        id = UUID.randomUUID().toString(),
                        prompt = clean,
                        aspectRatio = aspectRatio.label,
                        localPath = path
                    )
                )
            } catch (e: TimeoutCancellationException) {
                _imageStudioState.value = UiState.Error("Image generation timed out after 60 seconds. Please try again.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Image generation failed", e)
                _imageStudioState.value = UiState.Error(
                    NexaAiService.formatAiError(e, "Image generation failed.")
                )
            }
        }
    }

    fun deleteGeneratedImage(record: GeneratedImageRecord) {
        viewModelScope.launch {
            repository.deleteGeneratedImage(record.id)
        }
    }

    // --- Study Mode ---

    fun generateStudyPack(notesText: String, attachments: List<PendingAttachment>) {
        if (notesText.isBlank() && attachments.isEmpty()) return
        viewModelScope.launch {
            _studyState.value = UiState.Loading
            try {
                val pack = aiService.generateStudyPack(notesText, attachments)
                repository.incrementUsage(messagesDelta = 1L)
                _studyState.value = UiState.Success(pack)
            } catch (e: TimeoutCancellationException) {
                _studyState.value = UiState.Error("Study pack generation timed out. Please try with shorter notes.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Study generation failed", e)
                _studyState.value = UiState.Error(
                    NexaAiService.formatAiError(e, "Failed to generate study tools.")
                )
            }
        }
    }

    fun resetStudyState() {
        _studyState.value = UiState.Idle
    }

    // --- Settings, Memory & Data ---

    fun updateSettings(transform: (UserSettings) -> UserSettings) {
        val next = transform(settings.value)
        viewModelScope.launch {
            repository.saveSettings(next)
        }
    }

    fun addManualMemory(content: String) {
        if (content.isBlank()) return
        viewModelScope.launch {
            repository.addMemory(content, "Custom")
        }
    }

    fun deleteMemory(memoryId: String) {
        viewModelScope.launch {
            repository.deleteMemory(memoryId)
        }
    }

    fun exportData(onReady: (String) -> Unit) {
        viewModelScope.launch {
            repository.exportAllDataJson().onSuccess { json ->
                onReady(json)
            }.onFailure { err ->
                _banner.value = NexaUiBanner(err.localizedMessage ?: "Failed to export data", isError = true)
            }
        }
    }

    fun deleteAllData(onComplete: () -> Unit = {}) {
        viewModelScope.launch {
            repository.deleteAllUserData().onSuccess {
                startNewChat()
                _banner.value = NexaUiBanner("All data deleted.")
                onComplete()
            }.onFailure { err ->
                _banner.value = NexaUiBanner(err.localizedMessage ?: "Failed to delete data", isError = true)
            }
        }
    }

    private fun unwrapFirestoreError(error: Throwable): FirebaseFirestoreException? =
        generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()

    private fun isPureCancellation(error: Throwable): Boolean =
        unwrapFirestoreError(error) == null && error is CancellationException

    companion object {
        fun provideFactory(
            context: Context,
            userId: String?,
            displayName: String,
            email: String
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val appContext = context.applicationContext
                val repo: NexaRepository = if (!userId.isNullOrBlank()) {
                    FirestoreNexaRepository(appContext, userId)
                } else {
                    val dao = NexaDatabase.getInstance(appContext).guestDao()
                    val prefs = GuestPreferencesStore(appContext)
                    LocalNexaRepository(dao, prefs)
                }
                NexaViewModel(
                    repository = repo,
                    aiService = NexaAiService(),
                    sessionKey = userId ?: "guest",
                    displayName = displayName,
                    email = email
                )
            }
        }
    }
}
