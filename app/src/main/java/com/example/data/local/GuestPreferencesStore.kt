package com.example.data.local

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.ModelTier
import com.example.model.ResponseStyle
import com.example.model.ThemeMode
import com.example.model.UsageCounter
import com.example.model.UserSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Context.nexaDataStore by preferencesDataStore(name = "nexa_prefs")

class GuestPreferencesStore(private val context: Context) {

    private object Keys {
        val IS_GUEST_ACTIVE = booleanPreferencesKey("is_guest_active")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DEFAULT_MODEL = stringPreferencesKey("default_model")
        val VOICE_SPEED = doublePreferencesKey("voice_speed")
        val LANGUAGE = stringPreferencesKey("language")
        val RESPONSE_STYLE = stringPreferencesKey("response_style")
        val MEMORY_ENABLED = booleanPreferencesKey("memory_enabled")
        val CHAT_HISTORY_ENABLED = booleanPreferencesKey("chat_history_enabled")
        val USAGE_DATE = stringPreferencesKey("usage_date")
        val USAGE_MESSAGES = longPreferencesKey("usage_messages")
        val USAGE_IMAGES = longPreferencesKey("usage_images")
        val USAGE_LIVE_SECONDS = longPreferencesKey("usage_live_seconds")
    }

    val isGuestActive: Flow<Boolean> = context.nexaDataStore.data.map { prefs ->
        prefs[Keys.IS_GUEST_ACTIVE] ?: false
    }

    val settingsFlow: Flow<UserSettings> = context.nexaDataStore.data.map { prefs ->
        UserSettings(
            userId = "guest",
            themeMode = prefs[Keys.THEME_MODE] ?: ThemeMode.SYSTEM.name,
            defaultModel = prefs[Keys.DEFAULT_MODEL] ?: ModelTier.FAST.name,
            voiceSpeed = prefs[Keys.VOICE_SPEED] ?: 1.0,
            language = prefs[Keys.LANGUAGE] ?: "English",
            responseStyle = prefs[Keys.RESPONSE_STYLE] ?: ResponseStyle.BALANCED.name,
            memoryEnabled = prefs[Keys.MEMORY_ENABLED] ?: true,
            chatHistoryEnabled = prefs[Keys.CHAT_HISTORY_ENABLED] ?: true
        )
    }

    val usageFlow: Flow<UsageCounter> = context.nexaDataStore.data.map { prefs ->
        val today = todayKey()
        val storedDate = prefs[Keys.USAGE_DATE] ?: today
        if (storedDate == today) {
            UsageCounter(
                userId = "guest",
                dateKey = today,
                messageCount = prefs[Keys.USAGE_MESSAGES] ?: 0L,
                imageCount = prefs[Keys.USAGE_IMAGES] ?: 0L,
                liveSeconds = prefs[Keys.USAGE_LIVE_SECONDS] ?: 0L
            )
        } else {
            UsageCounter(userId = "guest", dateKey = today)
        }
    }

    suspend fun setGuestActive(active: Boolean) {
        context.nexaDataStore.edit { it[Keys.IS_GUEST_ACTIVE] = active }
    }

    suspend fun saveSettings(settings: UserSettings) {
        context.nexaDataStore.edit { prefs ->
            prefs[Keys.THEME_MODE] = settings.themeMode
            prefs[Keys.DEFAULT_MODEL] = settings.defaultModel
            prefs[Keys.VOICE_SPEED] = settings.voiceSpeed.coerceIn(0.5, 2.0)
            prefs[Keys.LANGUAGE] = settings.language
            prefs[Keys.RESPONSE_STYLE] = settings.responseStyle
            prefs[Keys.MEMORY_ENABLED] = settings.memoryEnabled
            prefs[Keys.CHAT_HISTORY_ENABLED] = settings.chatHistoryEnabled
        }
    }

    suspend fun incrementUsage(messagesDelta: Long = 0L, imagesDelta: Long = 0L, liveSecondsDelta: Long = 0L) {
        val today = todayKey()
        context.nexaDataStore.edit { prefs ->
            val currentDate = prefs[Keys.USAGE_DATE]
            val msgCount = if (currentDate == today) (prefs[Keys.USAGE_MESSAGES] ?: 0L) else 0L
            val imgCount = if (currentDate == today) (prefs[Keys.USAGE_IMAGES] ?: 0L) else 0L
            val liveSecs = if (currentDate == today) (prefs[Keys.USAGE_LIVE_SECONDS] ?: 0L) else 0L
            prefs[Keys.USAGE_DATE] = today
            prefs[Keys.USAGE_MESSAGES] = msgCount + messagesDelta
            prefs[Keys.USAGE_IMAGES] = imgCount + imagesDelta
            prefs[Keys.USAGE_LIVE_SECONDS] = liveSecs + liveSecondsDelta
        }
    }

    suspend fun clearAll() {
        context.nexaDataStore.edit { it.clear() }
    }

    companion object {
        fun todayKey(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    }
}
