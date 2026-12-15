package com.example.model

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

enum class ThemeMode(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark");

    companion object {
        fun fromRaw(raw: String?): ThemeMode =
            entries.firstOrNull { it.name == raw } ?: SYSTEM
    }
}

enum class ModelTier(val label: String, val modelName: String, val subtitle: String) {
    FAST("Fast", "gemini-3.5-flash-lite", "Instant answers for everyday tasks"),
    THINKING("Thinking", "gemini-4-hydrogen", "Deep reasoning and complex tasks");

    companion object {
        fun fromRaw(raw: String?): ModelTier =
            entries.firstOrNull { it.name == raw } ?: FAST
    }
}

enum class ResponseStyle(val label: String, val promptDirective: String) {
    CONCISE("Concise", "Be concise, direct, and scannable."),
    BALANCED("Balanced", "Provide a balanced, clear, and well-structured response."),
    DETAILED("Detailed", "Provide a thorough, comprehensive explanation with examples.");

    companion object {
        fun fromRaw(raw: String?): ResponseStyle =
            entries.firstOrNull { it.name == raw } ?: BALANCED
    }
}

enum class FeedbackState {
    NONE,
    LIKE,
    DISLIKE;

    companion object {
        fun fromRaw(raw: String?): FeedbackState =
            entries.firstOrNull { it.name == raw } ?: NONE
    }
}

enum class StudioAspectRatio(val label: String) {
    SQUARE("1:1"),
    PORTRAIT_4_5("4:5"),
    LANDSCAPE_16_9("16:9"),
    PORTRAIT_9_16("9:16")
}

@Keep
@IgnoreExtraProperties
data class UserProfile(
    @DocumentId val id: String = "",
    val userId: String = "",
    val displayName: String = "",
    val email: String = "",
    val photoUrl: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class UserSettings(
    @DocumentId val id: String = "",
    val userId: String = "",
    val themeMode: String = ThemeMode.SYSTEM.name,
    val defaultModel: String = ModelTier.FAST.name,
    val voiceSpeed: Double = 1.0,
    val language: String = "English",
    val responseStyle: String = ResponseStyle.BALANCED.name,
    val memoryEnabled: Boolean = true,
    val chatHistoryEnabled: Boolean = true,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun parsedThemeMode(): ThemeMode = ThemeMode.fromRaw(themeMode)
    fun parsedDefaultModel(): ModelTier = ModelTier.fromRaw(defaultModel)
    fun parsedResponseStyle(): ResponseStyle = ResponseStyle.fromRaw(responseStyle)
}

@Keep
@IgnoreExtraProperties
data class UsageCounter(
    @DocumentId val id: String = "",
    val userId: String = "",
    val dateKey: String = "",
    val messageCount: Long = 0L,
    val imageCount: Long = 0L,
    val liveSeconds: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class Conversation(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "New Chat",
    val pinned: Boolean = false,
    val modelTier: String = ModelTier.FAST.name,
    val assistantId: String? = null,
    val assistantName: String? = null,
    val messageCount: Long = 0L,
    val lastMessagePreview: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun parsedModelTier(): ModelTier = ModelTier.fromRaw(modelTier)
}

@Keep
@IgnoreExtraProperties
data class ChatMessage(
    @DocumentId val id: String = "",
    val userId: String = "",
    val role: String = "user",
    val content: String = "",
    val modelUsed: String = "",
    val attachmentNames: List<String> = emptyList(),
    val attachmentPaths: List<String> = emptyList(),
    val feedback: String = FeedbackState.NONE.name,
    val followUps: List<String> = emptyList(),
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun parsedFeedback(): FeedbackState = FeedbackState.fromRaw(feedback)
}

@Keep
@IgnoreExtraProperties
data class Assistant(
    @DocumentId val id: String = "",
    val userId: String = "",
    val name: String = "",
    val iconKey: String = "smart_toy",
    val instructions: String = "",
    val fileNames: List<String> = emptyList(),
    val knowledgeText: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class MemoryItem(
    @DocumentId val id: String = "",
    val userId: String = "",
    val content: String = "",
    val category: String = "Preference",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class GeneratedImageRecord(
    @DocumentId val id: String = "",
    val userId: String = "",
    val prompt: String = "",
    val aspectRatio: String = "1:1",
    val localPath: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

data class PendingAttachment(
    val id: String,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long,
    val localPath: String,
    val extractedText: String? = null,
    val isImage: Boolean = false
)

data class QuizQuestion(
    val question: String,
    val options: List<String>,
    val correctIndex: Int,
    val explanation: String
)

data class FlashcardItem(
    val front: String,
    val back: String
)

data class StudyPack(
    val title: String,
    val summaryMarkdown: String,
    val quiz: List<QuizQuestion>,
    val flashcards: List<FlashcardItem>
)

sealed interface UiState<out T> {
    data object Idle : UiState<Nothing>
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}
