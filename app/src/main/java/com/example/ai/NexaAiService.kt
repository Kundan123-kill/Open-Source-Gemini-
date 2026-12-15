package com.example.ai

import android.graphics.Bitmap
import android.util.Log
import com.example.model.Assistant
import com.example.model.ChatMessage
import com.example.model.FlashcardItem
import com.example.model.MemoryItem
import com.example.model.ModelTier
import com.example.model.PendingAttachment
import com.example.model.QuizQuestion
import com.example.model.StudioAspectRatio
import com.example.model.StudyPack
import com.example.model.UserSettings
import com.example.util.AttachmentUtils
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.AspectRatio
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.ImageConfig
import com.google.firebase.ai.type.ImagePart
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

private const val TAG = "NexaAiService"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L
private const val IMAGE_TIMEOUT_MS = 60_000L
private const val RATE_LIMIT_BACKOFF_MS = 1_200L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

data class PostTurnEnrichment(
    val followUps: List<String>,
    val newMemory: String?,
    val memoryCategory: String
)

class NexaAiService {

    private val fastUtilityModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.MINIMAL
                }
            }
        )
    }

    private val enrichmentSchema = Schema.obj(
        properties = mapOf(
            "followUps" to Schema.array(
                items = Schema.string(),
                description = "2 or 3 short natural follow-up questions or prompts the user might ask next"
            ),
            "newMemory" to Schema.string(
                description = "A concise personal preference, goal, or fact explicitly stated by the user worth remembering, or empty string if none",
                nullable = true
            ),
            "memoryCategory" to Schema.string(
                description = "Short 1-word category like Style, Work, Goal, or Preference"
            )
        ),
        optionalProperties = listOf("newMemory")
    )

    private val primaryEnrichmentModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = enrichmentSchema
                maxOutputTokens = 2048
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.MINIMAL
                }
            }
        )
    }

    private val studySchema = Schema.obj(
        properties = mapOf(
            "title" to Schema.string(description = "Short descriptive title for this study pack"),
            "summaryMarkdown" to Schema.string(description = "Clear structured study summary in Markdown with key concepts and bullet points"),
            "quiz" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "question" to Schema.string(),
                        "options" to Schema.array(items = Schema.string()),
                        "correctIndex" to Schema.integer(description = "0-based index of the correct option"),
                        "explanation" to Schema.string(description = "Short explanation of why this answer is correct")
                    )
                ),
                description = "5 multiple-choice questions with 4 options each"
            ),
            "flashcards" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "front" to Schema.string(description = "Prompt, term, or question"),
                        "back" to Schema.string(description = "Concise clear answer or definition")
                    )
                ),
                description = "6 to 8 concise flashcards"
            )
        )
    )

    private val primaryStudyModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = studySchema
                maxOutputTokens = 8192
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.LOW
                }
            }
        )
    }

    private val fallbackStudyModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = studySchema
                maxOutputTokens = 8192
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.MINIMAL
                }
            }
        )
    }

    private fun buildChatModel(
        modelName: String,
        level: ThinkingLevel,
        systemPromptText: String
    ): GenerativeModel = Firebase.ai.generativeModel(
        modelName = modelName,
        generationConfig = generationConfig {
            thinkingConfig = thinkingConfig {
                thinkingLevel = level
            }
        },
        systemInstruction = content { text(systemPromptText) }
    )

    private fun buildSystemInstruction(
        settings: UserSettings,
        assistant: Assistant?,
        memories: List<MemoryItem>,
        isLiveVoice: Boolean = false
    ): String {
        val sb = StringBuilder()
        sb.append("You are Nexa, a helpful, accurate, respectful AI assistant built by Kundan Sharma. ")
        sb.append("Never produce harmful, illegal, or abusive content; politely refuse unsafe requests. ")
        if (isLiveVoice) {
            sb.append("This is a real-time spoken voice conversation. Keep replies natural, conversational, warm, and concise (2-4 spoken sentences unless asked for detail), without markdown tables or code fences. ")
        } else {
            sb.append(settings.parsedResponseStyle().promptDirective).append(" ")
            sb.append("Respond in ${settings.language}. Use clean Markdown formatting (headings, bullet lists, tables, and fenced code blocks with language tags) when helpful. ")
        }
        if (assistant != null) {
            sb.append("\n\nActive Custom Assistant: ${assistant.name}\n")
            if (assistant.instructions.isNotBlank()) {
                sb.append("Assistant Instructions: ${assistant.instructions}\n")
            }
            if (assistant.knowledgeText.isNotBlank()) {
                sb.append("Reference Knowledge:\n${assistant.knowledgeText.take(12000)}\n")
            }
        }
        if (settings.memoryEnabled && memories.isNotEmpty()) {
            sb.append("\nUser Preferences & Context to keep in mind:\n")
            memories.take(15).forEach { sb.append("- ${it.content}\n") }
        }
        return sb.toString()
    }

    suspend fun streamChatReply(
        modelTier: ModelTier,
        historyMessages: List<ChatMessage>,
        userPrompt: String,
        attachments: List<PendingAttachment>,
        settings: UserSettings,
        assistant: Assistant?,
        memories: List<MemoryItem>,
        onResetStream: () -> Unit = {},
        onChunk: (String) -> Unit
    ): Pair<String, String> {
        val systemPrompt = buildSystemInstruction(settings, assistant, memories, isLiveVoice = false)
        val historyContents = buildHistoryContents(historyMessages)
        val userContent = buildMultimodalContent(userPrompt, attachments)

        val (primaryName, primaryLevel, fallbackName, fallbackLevel) = if (modelTier == ModelTier.THINKING) {
            listOf("gemini-4-hydrogen", ThinkingLevel.LOW, "gemini-3.5-flash-lite", ThinkingLevel.MINIMAL)
        } else {
            listOf("gemini-3.5-flash-lite", ThinkingLevel.MINIMAL, "gemini-3.8-flash", ThinkingLevel.LOW)
        }

        val primary = buildChatModel(primaryName as String, primaryLevel as ThinkingLevel, systemPrompt)
        val fallback = buildChatModel(fallbackName as String, fallbackLevel as ThinkingLevel, systemPrompt)

        var usedModel = primaryName
        val fullText = runWithFallback(
            primary = primary,
            fallback = fallback,
            onUsingFallback = {
                usedModel = fallbackName
                onResetStream()
            }
        ) { model ->
            val chat = model.startChat(history = historyContents)
            val acc = StringBuilder()
            chat.sendMessageStream(userContent).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    acc.append(delta)
                    onChunk(acc.toString())
                }
            }
            acc.toString()
        }
        return fullText to usedModel
    }

    suspend fun generateLiveVoiceReply(
        historyMessages: List<ChatMessage>,
        spokenPrompt: String,
        cameraFrame: Bitmap?,
        settings: UserSettings,
        assistant: Assistant?,
        memories: List<MemoryItem>
    ): String {
        val systemPrompt = buildSystemInstruction(settings, assistant, memories, isLiveVoice = true)
        val primary = buildChatModel("gemini-3.5-flash-lite", ThinkingLevel.MINIMAL, systemPrompt)
        val fallback = buildChatModel("gemini-3.8-flash", ThinkingLevel.LOW, systemPrompt)
        val historyContents = buildHistoryContents(historyMessages.takeLast(12))
        val userContent = content("user") {
            if (cameraFrame != null) {
                image(cameraFrame)
            }
            text(spokenPrompt)
        }
        return runWithFallback(
            primary = primary,
            fallback = fallback
        ) { model ->
            val chat = model.startChat(history = historyContents)
            val response = chat.sendMessage(userContent)
            response.text.orEmpty().trim()
        }
    }

    suspend fun generatePostTurnEnrichment(
        userPrompt: String,
        modelReply: String,
        memoryEnabled: Boolean
    ): PostTurnEnrichment {
        return try {
            val prompt = """
                Based on this conversation turn, provide 2-3 short follow-up prompts and optionally extract ONE durable user preference if the user explicitly shared a personal preference, role, or style instruction.
                Memory enabled: $memoryEnabled
                User: ${userPrompt.take(800)}
                Assistant: ${modelReply.take(1200)}
            """.trimIndent()
            val buffer = StringBuilder()
            withTimeout(15_000L) {
                primaryEnrichmentModel.generateContentStream(prompt).collect { chunk ->
                    buffer.append(chunk.text.orEmpty())
                }
            }
            val json = JSONObject(buffer.toString())
            val followUpsArr = json.optJSONArray("followUps")
            val followUps = if (followUpsArr != null) {
                (0 until followUpsArr.length()).mapNotNull {
                    followUpsArr.optString(it).trim().takeIf { s -> s.isNotBlank() }
                }.take(3)
            } else emptyList()
            val memory = if (memoryEnabled) {
                json.optString("newMemory", "").trim().takeIf { it.isNotBlank() && it != "null" }
            } else null
            val category = json.optString("memoryCategory", "Preference").ifBlank { "Preference" }
            PostTurnEnrichment(followUps, memory, category)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Post-turn enrichment skipped: ${e.message}")
            PostTurnEnrichment(emptyList(), null, "Preference")
        }
    }

    suspend fun generateChatTitle(firstPrompt: String): String {
        return try {
            val response = withTimeout(10_000L) {
                fastUtilityModel.generateContent(
                    "Summarize this user request into a crisp 3 to 5 word title without quotes or punctuation:\n${firstPrompt.take(400)}"
                )
            }
            response.text.orEmpty().trim().replace("\"", "").take(60).ifBlank {
                firstPrompt.trim().take(40)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            firstPrompt.trim().take(40).ifBlank { "New Chat" }
        }
    }

    suspend fun generateOrEditImage(
        prompt: String,
        aspectRatio: StudioAspectRatio,
        referenceBitmaps: List<Bitmap>
    ): Bitmap {
        val sdkAspect = when (aspectRatio) {
            StudioAspectRatio.SQUARE -> AspectRatio.SQUARE_1x1
            StudioAspectRatio.PORTRAIT_4_5 -> AspectRatio.PORTRAIT_3x4
            StudioAspectRatio.LANDSCAPE_16_9 -> AspectRatio.LANDSCAPE_16x9
            StudioAspectRatio.PORTRAIT_9_16 -> AspectRatio.PORTRAIT_9x16
        }
        val config = generationConfig {
            responseModalities = listOf(ResponseModality.IMAGE)
            imageConfig = ImageConfig.builder()
                .setAspectRatio(sdkAspect)
                .build()
        }
        val model = Firebase.ai.generativeModel(
            modelName = "gemini-nano-banana-2.1",
            generationConfig = config
        )
        return withTimeout(IMAGE_TIMEOUT_MS) {
            val response = if (referenceBitmaps.isEmpty()) {
                model.generateContent(prompt)
            } else {
                model.generateContent(
                    content {
                        referenceBitmaps.take(4).forEach { image(it) }
                        text(prompt)
                    }
                )
            }
            val imagePart = response.candidates.firstOrNull()
                ?.content?.parts?.filterIsInstance<ImagePart>()
                ?.firstOrNull()
            imagePart?.image ?: throw IllegalStateException("No image was returned by the model.")
        }
    }

    suspend fun generateStudyPack(
        notesText: String,
        attachments: List<PendingAttachment>
    ): StudyPack {
        val promptContent = content {
            text(
                "Create a comprehensive study pack from these materials. " +
                    "Produce a clear Markdown summary, 5 multiple-choice questions (4 options each), and 6-8 concise flashcards.\n\n" +
                    notesText.take(14000)
            )
            attachments.forEach { att ->
                if (att.isImage) {
                    AttachmentUtils.loadBitmapFromPath(att.localPath)?.let { bmp ->
                        image(bmp)
                    }
                } else if (!att.extractedText.isNullOrBlank()) {
                    text("\n--- Attached Document: ${att.name} ---\n${att.extractedText.take(12000)}")
                }
            }
        }
        val jsonString = runWithFallback(
            primary = primaryStudyModel,
            fallback = fallbackStudyModel
        ) { model ->
            val buffer = StringBuilder()
            model.generateContentStream(promptContent).collect { chunk ->
                buffer.append(chunk.text.orEmpty())
            }
            buffer.toString()
        }
        if (jsonString.isBlank()) {
            throw IllegalStateException("Study generator returned an empty response.")
        }
        val json = JSONObject(jsonString)
        val title = json.optString("title", "Study Guide").ifBlank { "Study Guide" }
        val summary = json.optString("summaryMarkdown", "")
        val quizArray = json.optJSONArray("quiz")
        val quiz = if (quizArray != null) {
            (0 until quizArray.length()).mapNotNull { idx ->
                val obj = quizArray.optJSONObject(idx) ?: return@mapNotNull null
                val optsArr = obj.optJSONArray("options")
                val opts = if (optsArr != null) {
                    (0 until optsArr.length()).map { optsArr.optString(it) }
                } else emptyList()
                if (opts.isEmpty()) return@mapNotNull null
                QuizQuestion(
                    question = obj.optString("question", ""),
                    options = opts,
                    correctIndex = obj.optInt("correctIndex", 0).coerceIn(0, opts.lastIndex),
                    explanation = obj.optString("explanation", "")
                )
            }
        } else emptyList()

        val cardsArray = json.optJSONArray("flashcards")
        val flashcards = if (cardsArray != null) {
            (0 until cardsArray.length()).mapNotNull { idx ->
                val obj = cardsArray.optJSONObject(idx) ?: return@mapNotNull null
                val front = obj.optString("front", "").trim()
                val back = obj.optString("back", "").trim()
                if (front.isBlank() || back.isBlank()) return@mapNotNull null
                FlashcardItem(front = front, back = back)
            }
        } else emptyList()

        return StudyPack(
            title = title,
            summaryMarkdown = summary,
            quiz = quiz,
            flashcards = flashcards
        )
    }

    private fun buildHistoryContents(messages: List<ChatMessage>): List<Content> {
        val normalized = mutableListOf<Pair<String, String>>()
        for (msg in messages.takeLast(24)) {
            val role = if (msg.role == "model") "model" else "user"
            val text = msg.content.ifBlank { "[Attachment]" }
            if (normalized.isEmpty() && role == "model") {
                // Gemini chat history must start with a user turn.
                continue
            }
            val last = normalized.lastOrNull()
            if (last != null && last.first == role) {
                normalized[normalized.lastIndex] = role to "${last.second}\n\n$text"
            } else {
                normalized.add(role to text)
            }
        }
        // Remove trailing unanswered user turn so the upcoming sendMessageStream starts cleanly.
        if (normalized.lastOrNull()?.first == "user") {
            normalized.removeAt(normalized.lastIndex)
        }
        return normalized.map { (role, text) ->
            content(role) { text(text) }
        }
    }

    private fun buildMultimodalContent(
        userPrompt: String,
        attachments: List<PendingAttachment>
    ): Content = content("user") {
        val docTextBuilder = StringBuilder()
        attachments.forEach { att ->
            if (att.isImage) {
                AttachmentUtils.loadBitmapFromPath(att.localPath)?.let { bmp ->
                    image(bmp)
                }
            } else if (!att.extractedText.isNullOrBlank()) {
                docTextBuilder.append("\n\n[Attached File: ${att.name}]\n")
                docTextBuilder.append(att.extractedText.take(14000))
            }
        }
        val combined = buildString {
            append(userPrompt)
            if (docTextBuilder.isNotEmpty()) {
                append(docTextBuilder.toString())
            }
        }
        text(combined.ifBlank { "Please describe or analyze the attached items." })
    }

    private fun isRateLimitError(e: Exception): Boolean {
        if (e is QuotaExceededException) return true
        val message = e.message.orEmpty().lowercase()
        return "429" in message ||
            "resource_exhausted" in message ||
            "resource exhausted" in message ||
            "rate limit" in message ||
            "too many requests" in message
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || "appcheck" in message || "attestation" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        onUsingFallback: () -> Unit = {},
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model hit transient error; falling back", e)
            if (isRateLimitError(e)) {
                delay(RATE_LIMIT_BACKOFF_MS)
            }
        }
        onUsingFallback()
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
    }

    companion object {
        fun formatAiError(error: Throwable, fallback: String): String {
            val chain = generateSequence(error) { it.cause }.toList()
            val combinedMessage = chain.mapNotNull { it.message }.joinToString(" | ")
            val lower = combinedMessage.lowercase()

            if ("app check" in lower || "appcheck" in lower || "attestation" in lower || Regex("\\b403\\b").containsMatchIn(lower)) {
                val detail = error.localizedMessage?.takeIf { it.isNotBlank() } ?: "HTTP 403"
                return "Firebase App Check verification failed ($detail). If running a debug APK outside AI Studio, add the device's App Check debug token from Logcat in Firebase Console > App Check, or test a Release build."
            }
            if (chain.any { it is QuotaExceededException } ||
                Regex("\\b429\\b").containsMatchIn(lower) ||
                "resource_exhausted" in lower ||
                "resource exhausted" in lower ||
                "rate limit" in lower ||
                "too many requests" in lower ||
                "quota" in lower
            ) {
                return "Gemini free-tier rate limit or quota reached. Please wait a few seconds and tap Retry."
            }
            if ("billing" in lower || "blaze" in lower) {
                return "This Gemini feature requires the Firebase Blaze (pay-as-you-go) plan on your Firebase project."
            }
            if (error is TimeoutCancellationException ||
                chain.any { it is RequestTimeoutException || it is SocketTimeoutException } ||
                "deadline exceeded" in lower
            ) {
                return "Request timed out. Check your connection and tap Retry."
            }
            if (chain.any { it is UnknownHostException || it is ConnectException } ||
                "unable to resolve host" in lower ||
                "network" in lower
            ) {
                return "Network connection error. Check your internet connection and try again."
            }
            return error.localizedMessage?.takeIf { it.isNotBlank() } ?: fallback
        }
    }
}
