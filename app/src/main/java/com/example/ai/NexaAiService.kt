package com.example.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Log
import com.example.BuildConfig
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.HttpsURLConnection

private const val TAG = "NexaAiService"
private const val GEMINI_API_BASE = "https://generativelanguage.googleapis.com/v1beta/models"
private const val PLACEHOLDER_KEY = "MY_GEMINI_API_KEY"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L
private const val IMAGE_TIMEOUT_MS = 60_000L
private const val RATE_LIMIT_BACKOFF_MS = 1_200L
private const val MAX_IMAGE_DIMENSION = 1536

private val TRANSIENT_HTTP_STATUS_CODES = setOf(404, 429, 500, 502, 503, 504)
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

class MissingGeminiApiKeyException(message: String) : IllegalStateException(message)

class GeminiApiException(
    val httpCode: Int,
    val status: String,
    override val message: String
) : Exception(message)

class NexaAiService {

    private fun resolveGeminiApiKey(): String {
        val candidates = buildList {
            add(BuildConfig.Gemini_api_key2)
            // Fallback lookup if Secrets injected an alternate casing into BuildConfig
            listOf("Gemini_API_key2", "GEMINI_API_KEY2", "GEMINI_API_KEY").forEach { fieldName ->
                runCatching {
                    BuildConfig::class.java.getField(fieldName).get(null) as? String
                }.getOrNull()?.let { add(it) }
            }
        }
        val resolved = candidates
            .map { it.trim() }
            .firstOrNull { key ->
                key.isNotBlank() &&
                    key != PLACEHOLDER_KEY &&
                    !key.startsWith("YOUR_", ignoreCase = true)
            }
        if (resolved.isNullOrBlank()) {
            throw MissingGeminiApiKeyException(
                "Gemini API key (Gemini_api_key2) is not configured. Add Gemini_api_key2 in the AI Studio Secrets panel and rebuild."
            )
        }
        return resolved
    }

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
        val apiKey = resolveGeminiApiKey()
        val systemPrompt = buildSystemInstruction(settings, assistant, memories, isLiveVoice = false)
        val contents = buildContentsArray(
            historyMessages = historyMessages,
            userPartPayload = buildMultimodalParts(userPrompt, attachments)
        )

        val (primaryName, primaryLevel, fallbackName, fallbackLevel) = if (modelTier == ModelTier.THINKING) {
            listOf("gemini-4-hydrogen", "LOW", "gemini-3.5-flash-lite", "MINIMAL")
        } else {
            listOf("gemini-3.5-flash-lite", "MINIMAL", "gemini-3.8-flash", "LOW")
        }

        var usedModel = primaryName as String
        val fullText = runWithFallback(
            primary = primaryName to (primaryLevel as String),
            fallback = (fallbackName as String) to (fallbackLevel as String),
            onUsingFallback = {
                usedModel = fallbackName
                onResetStream()
            }
        ) { (modelName, thinkingLevel) ->
            val requestBody = buildGenerateRequestBody(
                contents = contents,
                systemInstruction = systemPrompt,
                thinkingLevel = thinkingLevel
            )
            streamGenerateContent(
                apiKey = apiKey,
                modelName = modelName,
                requestBody = requestBody,
                onAccumulated = onChunk
            )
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
        val apiKey = resolveGeminiApiKey()
        val systemPrompt = buildSystemInstruction(settings, assistant, memories, isLiveVoice = true)
        val userParts = JSONArray().apply {
            if (cameraFrame != null) {
                put(bitmapToInlineDataPart(cameraFrame))
            }
            put(JSONObject().put("text", spokenPrompt))
        }
        val contents = buildContentsArray(
            historyMessages = historyMessages.takeLast(12),
            userPartPayload = userParts
        )

        return runWithFallback(
            primary = "gemini-3.5-flash-lite" to "MINIMAL",
            fallback = "gemini-3.8-flash" to "LOW"
        ) { (modelName, thinkingLevel) ->
            val requestBody = buildGenerateRequestBody(
                contents = contents,
                systemInstruction = systemPrompt,
                thinkingLevel = thinkingLevel
            )
            val responseJson = postGenerateContent(apiKey, modelName, requestBody, readTimeoutMs = 30_000)
            extractTextFromResponse(responseJson).trim()
        }
    }

    suspend fun generatePostTurnEnrichment(
        userPrompt: String,
        modelReply: String,
        memoryEnabled: Boolean
    ): PostTurnEnrichment {
        return try {
            val apiKey = resolveGeminiApiKey()
            val prompt = """
                Based on this conversation turn, provide 2-3 short follow-up prompts and optionally extract ONE durable user preference if the user explicitly shared a personal preference, role, or style instruction.
                Memory enabled: $memoryEnabled
                User: ${userPrompt.take(800)}
                Assistant: ${modelReply.take(1200)}
            """.trimIndent()

            val schema = JSONObject().apply {
                put("type", "OBJECT")
                put("properties", JSONObject().apply {
                    put("followUps", JSONObject().apply {
                        put("type", "ARRAY")
                        put("items", JSONObject().put("type", "STRING"))
                        put("description", "2 or 3 short natural follow-up questions or prompts the user might ask next")
                    })
                    put("newMemory", JSONObject().apply {
                        put("type", "STRING")
                        put("nullable", true)
                        put("description", "A concise personal preference, goal, or fact explicitly stated by the user worth remembering, or empty string if none")
                    })
                    put("memoryCategory", JSONObject().apply {
                        put("type", "STRING")
                        put("description", "Short 1-word category like Style, Work, Goal, or Preference")
                    })
                })
                put("required", JSONArray().put("followUps").put("memoryCategory"))
            }

            val contents = JSONArray().put(
                JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                }
            )
            val body = buildGenerateRequestBody(
                contents = contents,
                systemInstruction = null,
                thinkingLevel = "MINIMAL",
                maxOutputTokens = 2048,
                responseMimeType = "application/json",
                responseSchema = schema
            )

            val rawJson = withTimeout(15_000L) {
                val resp = postGenerateContent(apiKey, "gemini-3.5-flash-lite", body, readTimeoutMs = 15_000)
                extractTextFromResponse(resp)
            }
            val json = JSONObject(rawJson)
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
            val apiKey = resolveGeminiApiKey()
            val contents = JSONArray().put(
                JSONObject().apply {
                    put("role", "user")
                    put(
                        "parts",
                        JSONArray().put(
                            JSONObject().put(
                                "text",
                                "Summarize this user request into a crisp 3 to 5 word title without quotes or punctuation:\n${firstPrompt.take(400)}"
                            )
                        )
                    )
                }
            )
            val body = buildGenerateRequestBody(
                contents = contents,
                systemInstruction = null,
                thinkingLevel = "MINIMAL",
                maxOutputTokens = 64
            )
            val title = withTimeout(10_000L) {
                val resp = postGenerateContent(apiKey, "gemini-3.5-flash-lite", body, readTimeoutMs = 10_000)
                extractTextFromResponse(resp)
            }
            title.trim().replace("\"", "").take(60).ifBlank {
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
        val apiKey = resolveGeminiApiKey()
        val apiAspect = when (aspectRatio) {
            StudioAspectRatio.SQUARE -> "1:1"
            StudioAspectRatio.PORTRAIT_4_5 -> "3:4"
            StudioAspectRatio.LANDSCAPE_16_9 -> "16:9"
            StudioAspectRatio.PORTRAIT_9_16 -> "9:16"
        }

        val parts = JSONArray().apply {
            referenceBitmaps.take(4).forEach { bmp ->
                put(bitmapToInlineDataPart(bmp))
            }
            put(JSONObject().put("text", prompt))
        }
        val contents = JSONArray().put(
            JSONObject().apply {
                put("role", "user")
                put("parts", parts)
            }
        )
        val genConfig = JSONObject().apply {
            put("responseModalities", JSONArray().put("IMAGE"))
            put("imageConfig", JSONObject().put("aspectRatio", apiAspect))
        }
        val body = JSONObject().apply {
            put("contents", contents)
            put("generationConfig", genConfig)
        }

        return withTimeout(IMAGE_TIMEOUT_MS) {
            val responseJson = try {
                postGenerateContent(apiKey, "gemini-nano-banana-2.1", body, readTimeoutMs = 55_000)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isTransientAiFailure(e)) throw e
                Log.w(TAG, "Primary image model failed transiently; falling back to gemini-3.1-flash-lite-image", e)
                postGenerateContent(apiKey, "gemini-3.1-flash-lite-image", body, readTimeoutMs = 55_000)
            }
            extractBitmapFromResponse(responseJson)
                ?: throw IllegalStateException("No image was returned by the model.")
        }
    }

    suspend fun generateStudyPack(
        notesText: String,
        attachments: List<PendingAttachment>
    ): StudyPack {
        val apiKey = resolveGeminiApiKey()
        val parts = JSONArray().apply {
            put(
                JSONObject().put(
                    "text",
                    "Create a comprehensive study pack from these materials. " +
                        "Produce a clear Markdown summary, 5 multiple-choice questions (4 options each), and 6-8 concise flashcards.\n\n" +
                        notesText.take(14000)
                )
            )
            attachments.forEach { att ->
                if (att.isImage) {
                    AttachmentUtils.loadBitmapFromPath(att.localPath)?.let { bmp ->
                        put(bitmapToInlineDataPart(bmp))
                    }
                } else if (!att.extractedText.isNullOrBlank()) {
                    put(
                        JSONObject().put(
                            "text",
                            "\n--- Attached Document: ${att.name} ---\n${att.extractedText.take(12000)}"
                        )
                    )
                }
            }
        }
        val contents = JSONArray().put(
            JSONObject().apply {
                put("role", "user")
                put("parts", parts)
            }
        )

        val studySchema = JSONObject().apply {
            put("type", "OBJECT")
            put("properties", JSONObject().apply {
                put("title", JSONObject().apply {
                    put("type", "STRING")
                    put("description", "Short descriptive title for this study pack")
                })
                put("summaryMarkdown", JSONObject().apply {
                    put("type", "STRING")
                    put("description", "Clear structured study summary in Markdown with key concepts and bullet points")
                })
                put("quiz", JSONObject().apply {
                    put("type", "ARRAY")
                    put("description", "5 multiple-choice questions with 4 options each")
                    put("items", JSONObject().apply {
                        put("type", "OBJECT")
                        put("properties", JSONObject().apply {
                            put("question", JSONObject().put("type", "STRING"))
                            put("options", JSONObject().apply {
                                put("type", "ARRAY")
                                put("items", JSONObject().put("type", "STRING"))
                            })
                            put("correctIndex", JSONObject().apply {
                                put("type", "INTEGER")
                                put("description", "0-based index of the correct option")
                            })
                            put("explanation", JSONObject().apply {
                                put("type", "STRING")
                                put("description", "Short explanation of why this answer is correct")
                            })
                        })
                        put("required", JSONArray().put("question").put("options").put("correctIndex").put("explanation"))
                    })
                })
                put("flashcards", JSONObject().apply {
                    put("type", "ARRAY")
                    put("description", "6 to 8 concise flashcards")
                    put("items", JSONObject().apply {
                        put("type", "OBJECT")
                        put("properties", JSONObject().apply {
                            put("front", JSONObject().apply {
                                put("type", "STRING")
                                put("description", "Prompt, term, or question")
                            })
                            put("back", JSONObject().apply {
                                put("type", "STRING")
                                put("description", "Concise clear answer or definition")
                            })
                        })
                        put("required", JSONArray().put("front").put("back"))
                    })
                })
            })
            put("required", JSONArray().put("title").put("summaryMarkdown").put("quiz").put("flashcards"))
        }

        val jsonString = runWithFallback(
            primary = "gemini-4-hydrogen" to "LOW",
            fallback = "gemini-3.5-flash-lite" to "MINIMAL"
        ) { (modelName, thinkingLevel) ->
            val body = buildGenerateRequestBody(
                contents = contents,
                systemInstruction = null,
                thinkingLevel = thinkingLevel,
                maxOutputTokens = 8192,
                responseMimeType = "application/json",
                responseSchema = studySchema
            )
            streamGenerateContent(
                apiKey = apiKey,
                modelName = modelName,
                requestBody = body,
                onAccumulated = {}
            )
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

    private fun buildContentsArray(
        historyMessages: List<ChatMessage>,
        userPartPayload: JSONArray
    ): JSONArray {
        val normalized = mutableListOf<Pair<String, String>>()
        for (msg in historyMessages.takeLast(24)) {
            val role = if (msg.role == "model") "model" else "user"
            val text = msg.content.ifBlank { "[Attachment]" }
            if (normalized.isEmpty() && role == "model") {
                continue
            }
            val last = normalized.lastOrNull()
            if (last != null && last.first == role) {
                normalized[normalized.lastIndex] = role to "${last.second}\n\n$text"
            } else {
                normalized.add(role to text)
            }
        }
        if (normalized.lastOrNull()?.first == "user") {
            normalized.removeAt(normalized.lastIndex)
        }

        val contents = JSONArray()
        for ((role, text) in normalized) {
            contents.put(
                JSONObject().apply {
                    put("role", role)
                    put("parts", JSONArray().put(JSONObject().put("text", text)))
                }
            )
        }
        contents.put(
            JSONObject().apply {
                put("role", "user")
                put("parts", userPartPayload)
            }
        )
        return contents
    }

    private fun buildMultimodalParts(
        userPrompt: String,
        attachments: List<PendingAttachment>
    ): JSONArray {
        val parts = JSONArray()
        val docTextBuilder = StringBuilder()
        attachments.forEach { att ->
            if (att.isImage) {
                AttachmentUtils.loadBitmapFromPath(att.localPath)?.let { bmp ->
                    parts.put(bitmapToInlineDataPart(bmp))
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
        parts.put(JSONObject().put("text", combined.ifBlank { "Please describe or analyze the attached items." }))
        return parts
    }

    private fun bitmapToInlineDataPart(bitmap: Bitmap): JSONObject {
        val scaled = scaleDownIfNeeded(bitmap, MAX_IMAGE_DIMENSION)
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)
        val base64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        return JSONObject().put(
            "inlineData",
            JSONObject().apply {
                put("mimeType", "image/jpeg")
                put("data", base64)
            }
        )
    }

    private fun scaleDownIfNeeded(bitmap: Bitmap, maxDim: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= maxDim && h <= maxDim) return bitmap
        val ratio = maxDim.toFloat() / maxOf(w, h).toFloat()
        val targetW = (w * ratio).toInt().coerceAtLeast(1)
        val targetH = (h * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
    }

    private fun buildGenerateRequestBody(
        contents: JSONArray,
        systemInstruction: String?,
        thinkingLevel: String,
        maxOutputTokens: Int? = null,
        responseMimeType: String? = null,
        responseSchema: JSONObject? = null
    ): JSONObject = JSONObject().apply {
        if (!systemInstruction.isNullOrBlank()) {
            put(
                "systemInstruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", systemInstruction))
                )
            )
        }
        put("contents", contents)
        put(
            "generationConfig",
            JSONObject().apply {
                put("thinkingConfig", JSONObject().put("thinkingLevel", thinkingLevel))
                if (maxOutputTokens != null) put("maxOutputTokens", maxOutputTokens)
                if (!responseMimeType.isNullOrBlank()) put("responseMimeType", responseMimeType)
                if (responseSchema != null) put("responseSchema", responseSchema)
            }
        )
    }

    private suspend fun streamGenerateContent(
        apiKey: String,
        modelName: String,
        requestBody: JSONObject,
        onAccumulated: (String) -> Unit
    ): String = withContext(Dispatchers.IO) {
        val url = URL("$GEMINI_API_BASE/$modelName:streamGenerateContent?alt=sse")
        val conn = (url.openConnection() as HttpsURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 45_000
            doInput = true
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("Accept", "text/event-stream")
            setRequestProperty("x-goog-api-key", apiKey)
        }
        try {
            conn.outputStream.use { os ->
                os.write(requestBody.toString().toByteArray(Charsets.UTF_8))
                os.flush()
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                throw parseApiError(conn, code)
            }

            val accumulated = StringBuilder()
            val eventData = StringBuilder()
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val line = reader.readLine() ?: break
                    if (line.isBlank()) {
                        if (eventData.isNotEmpty()) {
                            processSsePayload(eventData.toString(), accumulated, onAccumulated)
                            eventData.setLength(0)
                        }
                    } else if (line.startsWith("data:")) {
                        val payload = line.removePrefix("data:").trimStart()
                        if (eventData.isNotEmpty()) eventData.append('\n')
                        eventData.append(payload)
                    }
                }
                if (eventData.isNotEmpty()) {
                    processSsePayload(eventData.toString(), accumulated, onAccumulated)
                }
            }
            accumulated.toString()
        } finally {
            conn.disconnect()
        }
    }

    private fun processSsePayload(
        payload: String,
        accumulated: StringBuilder,
        onAccumulated: (String) -> Unit
    ) {
        val trimmed = payload.trim()
        if (trimmed.isEmpty() || trimmed == "[DONE]") return
        val json = JSONObject(trimmed)
        val delta = extractTextFromResponse(json)
        if (delta.isNotEmpty()) {
            accumulated.append(delta)
            onAccumulated(accumulated.toString())
        }
    }

    private suspend fun postGenerateContent(
        apiKey: String,
        modelName: String,
        requestBody: JSONObject,
        readTimeoutMs: Int
    ): JSONObject = withContext(Dispatchers.IO) {
        val url = URL("$GEMINI_API_BASE/$modelName:generateContent")
        val conn = (url.openConnection() as HttpsURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = readTimeoutMs
            doInput = true
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("x-goog-api-key", apiKey)
        }
        try {
            conn.outputStream.use { os ->
                os.write(requestBody.toString().toByteArray(Charsets.UTF_8))
                os.flush()
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                throw parseApiError(conn, code)
            }
            val bodyStr = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            JSONObject(bodyStr)
        } finally {
            conn.disconnect()
        }
    }

    private fun parseApiError(conn: HttpURLConnection, code: Int): GeminiApiException {
        val raw = runCatching {
            val stream = conn.errorStream ?: conn.inputStream
            stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        }.getOrDefault("")
        val errObj = runCatching { JSONObject(raw).optJSONObject("error") }.getOrNull()
        val status = errObj?.optString("status").orEmpty()
        val msg = errObj?.optString("message").orEmpty().ifBlank {
            raw.take(300).ifBlank { "HTTP $code error from Gemini API" }
        }
        return GeminiApiException(httpCode = code, status = status, message = msg)
    }

    private fun extractTextFromResponse(responseJson: JSONObject): String {
        val candidates = responseJson.optJSONArray("candidates") ?: return ""
        val parts = candidates.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts")
            ?: return ""
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            if (part.optBoolean("thought", false)) continue
            val text = part.optString("text", "")
            if (text.isNotEmpty()) sb.append(text)
        }
        return sb.toString()
    }

    private fun extractBitmapFromResponse(responseJson: JSONObject): Bitmap? {
        val candidates = responseJson.optJSONArray("candidates") ?: return null
        val parts = candidates.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts")
            ?: return null
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            val inlineData = part.optJSONObject("inlineData") ?: part.optJSONObject("inline_data") ?: continue
            val b64 = inlineData.optString("data", "")
            if (b64.isNotBlank()) {
                val bytes = Base64.decode(b64, Base64.DEFAULT)
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                if (bmp != null) return bmp
            }
        }
        return null
    }

    private fun isRateLimitError(e: Exception): Boolean {
        if (e is GeminiApiException && e.httpCode == 429) return true
        val message = e.message.orEmpty().lowercase()
        return "429" in message ||
            "resource_exhausted" in message ||
            "resource exhausted" in message ||
            "rate limit" in message ||
            "too many requests" in message
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is GeminiApiException) {
            val lower = "${e.status} ${e.message}".lowercase()
            if ("api key" in lower || "api_key" in lower || "permission_denied" in lower || e.httpCode == 400 || e.httpCode == 401 || e.httpCode == 403) {
                return false
            }
            return e.httpCode in TRANSIENT_HTTP_STATUS_CODES ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in lower }
        }
        return e is SocketTimeoutException
    }

    private suspend fun <T> runWithFallback(
        primary: Pair<String, String>,
        fallback: Pair<String, String>,
        onUsingFallback: () -> Unit = {},
        block: suspend (Pair<String, String>) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model (${primary.first}) timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model (${primary.first}) hit transient error; falling back", e)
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
            val missingKey = chain.filterIsInstance<MissingGeminiApiKeyException>().firstOrNull()
            if (missingKey != null) {
                return missingKey.message ?: "Gemini_api_key2 is missing in AI Studio Secrets."
            }

            val apiErr = chain.filterIsInstance<GeminiApiException>().firstOrNull()
            val combinedMessage = chain.mapNotNull { it.message }.joinToString(" | ")
            val lower = combinedMessage.lowercase()

            if (apiErr != null) {
                if ("api key" in lower || "api_key_invalid" in lower || apiErr.httpCode == 401 || apiErr.httpCode == 403) {
                    return "Gemini API key (Gemini_api_key2) was rejected (${apiErr.message}). Verify the key in AI Studio Secrets."
                }
                if (apiErr.httpCode == 429 || "resource_exhausted" in lower || "quota" in lower || "rate limit" in lower) {
                    return "Gemini free-tier rate limit or quota reached. Please wait a few seconds and tap Retry."
                }
                if ("billing" in lower || "blaze" in lower) {
                    return "This Gemini feature requires billing to be enabled on your Google AI Studio API key."
                }
                if (apiErr.httpCode == 404) {
                    return "Selected Gemini model was not found for your API key (${apiErr.message})."
                }
            }

            if (Regex("\\b429\\b").containsMatchIn(lower) ||
                "resource_exhausted" in lower ||
                "resource exhausted" in lower ||
                "rate limit" in lower ||
                "too many requests" in lower ||
                "quota" in lower
            ) {
                return "Gemini free-tier rate limit or quota reached. Please wait a few seconds and tap Retry."
            }
            if (error is TimeoutCancellationException ||
                chain.any { it is SocketTimeoutException } ||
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
