package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.Policy
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.firebase.onGoogleSignInClicked
import com.example.model.ModelTier
import com.example.model.ResponseStyle
import com.example.model.ThemeMode
import com.example.model.UsageCounter
import com.example.ui.NexaViewModel
import com.example.ui.components.NexaGeometricLogo
import com.example.util.AttachmentUtils
import kotlin.math.roundToInt

enum class InfoPageType(val title: String) {
    PRIVACY("Privacy Policy"),
    TERMS("Terms of Service"),
    ABOUT("About Nexa")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: NexaViewModel,
    onBack: () -> Unit,
    onSignOut: () -> Unit,
    onGoogleSignInSuccess: () -> Unit,
    onOpenInfoPage: (InfoPageType) -> Unit,
    onOpenUsageSheet: () -> Unit
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val memories by viewModel.memories.collectAsStateWithLifecycle()

    var showMemorySheet by remember { mutableStateOf(false) }
    var confirmDeleteAllChats by remember { mutableStateOf(false) }
    var confirmDeleteAllData by remember { mutableStateOf(false) }
    var authError by remember { mutableStateOf<String?>(null) }
    var isSigningIn by remember { mutableStateOf(false) }

    val languages = listOf("English", "Hindi", "Spanish", "French", "German", "Japanese")

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Account Card
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(text = "Account", style = MaterialTheme.typography.titleMedium)
                    if (viewModel.isGuest) {
                        Text(
                            text = "Guest Mode — chats and assistants are stored on this device only.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (authError != null) {
                            Text(
                                text = authError.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        Button(
                            onClick = {
                                authError = null
                                isSigningIn = true
                                onGoogleSignInClicked(
                                    context = context,
                                    credentialManager = credentialManager,
                                    onAuthSuccess = {
                                        isSigningIn = false
                                        onGoogleSignInSuccess()
                                    },
                                    onAuthError = { msg ->
                                        isSigningIn = false
                                        authError = msg
                                    },
                                    scope = scope,
                                    onAuthCancelled = {
                                        isSigningIn = false
                                    }
                                )
                            },
                            enabled = !isSigningIn,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_google_sign_in_button")
                        ) {
                            if (isSigningIn) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    strokeWidth = 2.dp
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Signing in...")
                            } else {
                                Text("Sign in with Google to sync")
                            }
                        }
                    } else {
                        Text(
                            text = viewModel.displayName,
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)
                        )
                        if (viewModel.email.isNotBlank()) {
                            Text(
                                text = viewModel.email,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedButton(
                                onClick = onOpenUsageSheet,
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text("Daily limits")
                            }
                            OutlinedButton(
                                onClick = onSignOut,
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Outlined.Logout, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Sign out")
                            }
                        }
                    }
                }
            }

            // Appearance & Model
            SettingsCard(title = "Appearance & Model") {
                Text(text = "Theme", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThemeMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.parsedThemeMode() == mode,
                            onClick = {
                                viewModel.updateSettings { it.copy(themeMode = mode.name) }
                            },
                            label = { Text(mode.label) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
                Text(text = "Default Model", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ModelTier.entries.forEach { tier ->
                        FilterChip(
                            selected = settings.parsedDefaultModel() == tier,
                            onClick = {
                                viewModel.updateSettings { it.copy(defaultModel = tier.name) }
                            },
                            label = { Text(tier.label) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
                Text(text = "Response Style", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ResponseStyle.entries.forEach { style ->
                        FilterChip(
                            selected = settings.parsedResponseStyle() == style,
                            onClick = {
                                viewModel.updateSettings { it.copy(responseStyle = style.name) }
                            },
                            label = { Text(style.label) }
                        )
                    }
                }
            }

            // Voice & Language
            SettingsCard(title = "Voice & Language") {
                val roundedSpeed = ((settings.voiceSpeed * 10).roundToInt() / 10.0)
                Text(
                    text = "Read-aloud speed (${roundedSpeed}x)",
                    style = MaterialTheme.typography.labelLarge
                )
                Slider(
                    value = settings.voiceSpeed.toFloat().coerceIn(0.5f, 2.0f),
                    onValueChange = { v ->
                        viewModel.updateSettings { it.copy(voiceSpeed = v.toDouble()) }
                    },
                    valueRange = 0.5f..2.0f
                )

                Text(text = "Language", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    languages.take(3).forEach { lang ->
                        FilterChip(
                            selected = settings.language == lang,
                            onClick = { viewModel.updateSettings { it.copy(language = lang) } },
                            label = { Text(lang) }
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    languages.drop(3).forEach { lang ->
                        FilterChip(
                            selected = settings.language == lang,
                            onClick = { viewModel.updateSettings { it.copy(language = lang) } },
                            label = { Text(lang) }
                        )
                    }
                }
            }

            // Memory & Data Controls
            SettingsCard(title = "Memory & Privacy") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Memory", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Let Nexa remember stated preferences",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.memoryEnabled,
                        onCheckedChange = { enabled ->
                            viewModel.updateSettings { it.copy(memoryEnabled = enabled) }
                        }
                    )
                }

                OutlinedButton(
                    onClick = { showMemorySheet = true },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.testTag("manage_memory_button")
                ) {
                    Icon(Icons.Outlined.Psychology, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Manage memory (${memories.size})")
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outline)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Chat history", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Save conversations across sessions",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.chatHistoryEnabled,
                        onCheckedChange = { enabled ->
                            viewModel.updateSettings { it.copy(chatHistoryEnabled = enabled) }
                        }
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            viewModel.exportData { json ->
                                AttachmentUtils.shareText(context, json, "Export Nexa Data")
                            }
                        },
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Export data")
                    }
                    OutlinedButton(
                        onClick = { confirmDeleteAllChats = true },
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Delete all chats", color = MaterialTheme.colorScheme.error)
                    }
                }

                Button(
                    onClick = { confirmDeleteAllData = true },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
                        contentColor = MaterialTheme.colorScheme.error
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Outlined.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Delete all data")
                }
            }

            // About & Legal
            SettingsCard(title = "About & Legal") {
                InfoRow(Icons.Outlined.Policy, "Privacy Policy") { onOpenInfoPage(InfoPageType.PRIVACY) }
                InfoRow(Icons.Outlined.Policy, "Terms of Service") { onOpenInfoPage(InfoPageType.TERMS) }
                InfoRow(Icons.Outlined.Info, "About Nexa") { onOpenInfoPage(InfoPageType.ABOUT) }
                InfoRow(Icons.Outlined.MailOutline, "Contact Developer (Kundan Sharma)") {
                    val mailIntent = Intent(Intent.ACTION_SENDTO).apply {
                        data = Uri.parse("mailto:kundangameing1@gmail.com")
                        putExtra(Intent.EXTRA_SUBJECT, "Nexa AI Assistant Feedback")
                    }
                    try {
                        context.startActivity(mailIntent)
                    } catch (_: Exception) {
                    }
                }
                Text(
                    text = "AI can make mistakes, double-check important info.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }
    }

    if (showMemorySheet) {
        var newMemText by remember { mutableStateOf("") }
        ModalBottomSheet(
            onDismissRequest = { showMemorySheet = false },
            containerColor = MaterialTheme.colorScheme.background
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Saved Memories", style = MaterialTheme.typography.headlineSmall)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = newMemText,
                        onValueChange = { newMemText = it.take(500) },
                        label = { Text("Add a preference") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = {
                            if (newMemText.isNotBlank()) {
                                viewModel.addManualMemory(newMemText)
                                newMemText = ""
                            }
                        }
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = "Add memory")
                    }
                }

                if (memories.isEmpty()) {
                    Text(
                        text = "No memories saved yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 16.dp)
                    )
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.height(260.dp)
                    ) {
                        items(memories, key = { it.id }) { mem ->
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = mem.category,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Text(text = mem.content, style = MaterialTheme.typography.bodyMedium)
                                    }
                                    IconButton(onClick = { viewModel.deleteMemory(mem.id) }) {
                                        Icon(
                                            Icons.Outlined.Delete,
                                            contentDescription = "Delete memory",
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }

    if (confirmDeleteAllChats) {
        AlertDialog(
            onDismissRequest = { confirmDeleteAllChats = false },
            title = { Text("Delete all chats?") },
            text = { Text("This permanently deletes all conversations and messages.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteAllChats = false
                    viewModel.deleteAllChats()
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteAllChats = false }) { Text("Cancel") }
            }
        )
    }

    if (confirmDeleteAllData) {
        AlertDialog(
            onDismissRequest = { confirmDeleteAllData = false },
            title = { Text("Delete all account data?") },
            text = { Text("This removes all chats, assistants, memories, generated images, and preferences.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteAllData = false
                    viewModel.deleteAllData {
                        onSignOut()
                    }
                }) { Text("Delete everything", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteAllData = false }) { Text("Cancel") }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsageLimitsSheet(
    usage: UsageCounter,
    isGuest: Boolean,
    onDismiss: () -> Unit
) {
    val msgLimit = 100L
    val imgLimit = 20L
    val liveMinLimit = 30L
    val liveMins = (usage.liveSeconds / 60L)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                NexaGeometricLogo(size = 28.dp)
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text("Daily Usage & Limits", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        text = if (isGuest) "Guest device quota" else "Synced account quota",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            UsageRow("Messages today", usage.messageCount, msgLimit)
            UsageRow("Images generated today", usage.imageCount, imgLimit)
            UsageRow("Live voice minutes", liveMins, liveMinLimit)

            Text(
                text = "Nexa is completely ad-free. Daily limits reset automatically each day.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Button(
                onClick = onDismiss,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp)
            ) {
                Text("Done")
            }
        }
    }
}

@Composable
private fun UsageRow(label: String, used: Long, limit: Long) {
    val ratio = (used.toFloat() / limit.toFloat()).coerceIn(0f, 1f)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = "$used / $limit",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
        }
        LinearProgressIndicator(
            progress = { ratio },
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp),
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceVariant
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LegalInfoScreen(
    pageType: InfoPageType,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    val bodyText = when (pageType) {
        InfoPageType.PRIVACY -> """
            Nexa Privacy Policy
            Developer: Kundan Sharma

            1. Zero Ads & Zero Trackers
            Nexa contains no advertising SDKs, no third-party tracking libraries, and no behavioral analytics.

            2. Data Storage
            • Guest Mode: Conversations, assistants, memories, and preferences stay strictly on your device.
            • Google Sign-In: Conversations, assistants, memories, and preferences are securely stored under your personal Firebase account with strict user-only access rules.

            3. AI Processing
            Prompts, attachments, and voice inputs are sent securely to Gemini via Firebase AI Logic with App Check attestation to generate your responses.

            4. Your Controls
            You can toggle Memory or Chat History off at any time, export your data as JSON, or permanently delete all chats and account data from Settings.
        """.trimIndent()

        InfoPageType.TERMS -> """
            Nexa Terms of Service
            Developer: Kundan Sharma

            1. Acceptable Use
            Use Nexa responsibly and lawfully. Do not use Nexa to generate harmful, abusive, or illegal content.

            2. Accuracy Notice
            AI can make mistakes, double-check important info before relying on outputs for medical, legal, financial, or safety-critical decisions.

            3. User Content
            You retain ownership of the prompts, documents, and creations you manage in Nexa.
        """.trimIndent()

        InfoPageType.ABOUT -> """
            Nexa AI Assistant
            Built by Kundan Sharma

            Nexa is a clean, ad-free AI workspace for Android featuring streaming chat, multimodal document & image understanding, hands-free Live voice conversation with camera support, Image Studio, Custom Assistants, and Study Mode.

            AI can make mistakes, double-check important info.
        """.trimIndent()
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(pageType.title) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp)
        ) {
            if (pageType == InfoPageType.ABOUT) {
                Box(modifier = Modifier.padding(bottom = 16.dp)) {
                    NexaGeometricLogo(size = 48.dp)
                }
            }
            Text(
                text = bodyText,
                style = MaterialTheme.typography.bodyLarge
            )
        }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
            )
            content()
        }
    }
}

@Composable
private fun InfoRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(text = label, style = MaterialTheme.typography.bodyLarge)
    }
}
