package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.VideocamOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.NexaViewModel
import com.example.ui.components.NexaGeometricLogo
import com.example.ui.theme.NexaAccentBlue
import com.example.ui.theme.NexaError
import com.example.util.VoiceManager

@Composable
fun LiveModeScreen(
    viewModel: NexaViewModel,
    voiceManager: VoiceManager,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val liveTurns by viewModel.liveTurns.collectAsStateWithLifecycle()
    val liveBusy by viewModel.liveBusy.collectAsStateWithLifecycle()
    val isListening by voiceManager.isListening.collectAsStateWithLifecycle()
    val isSpeaking by voiceManager.isSpeaking.collectAsStateWithLifecycle()
    val rmsLevel by voiceManager.rmsLevel.collectAsStateWithLifecycle()

    var isMuted by remember { mutableStateOf(false) }
    var isOnHold by remember { mutableStateOf(false) }
    var cameraEnabled by remember { mutableStateOf(false) }
    var showTranscript by remember { mutableStateOf(false) }
    var partialSpeech by remember { mutableStateOf("") }
    var permissionNotice by remember { mutableStateOf<String?>(null) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }
    val sessionStartMs = remember { System.currentTimeMillis() }

    fun captureCameraFrameIfEnabled(): Bitmap? {
        if (!cameraEnabled) return null
        return try {
            previewViewRef?.bitmap
        } catch (_: Exception) {
            null
        }
    }

    fun startMicCycle() {
        if (isMuted || isOnHold) return
        val hasAudio = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasAudio) return

        voiceManager.startListening(
            language = settings.language,
            onResult = { text, isFinal ->
                if (!isFinal) {
                    partialSpeech = text
                    if (isSpeaking) {
                        voiceManager.stopSpeaking()
                    }
                } else {
                    partialSpeech = ""
                    val frame = captureCameraFrameIfEnabled()
                    viewModel.sendLiveVoiceTurn(text, frame) { reply ->
                        if (!isOnHold) {
                            voiceManager.speak(
                                messageId = "live_${System.currentTimeMillis()}",
                                text = reply,
                                speed = settings.voiceSpeed,
                                language = settings.language,
                                onComplete = {
                                    if (!isMuted && !isOnHold) {
                                        startMicCycle()
                                    }
                                }
                            )
                        }
                    }
                }
            },
            onError = { /* Keep session responsive for manual tap/retry */ }
        )
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startMicCycle()
        } else {
            permissionNotice = "Microphone permission is required for Live conversation. Enable it in Settings."
        }
    }

    val camPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            cameraEnabled = true
        } else {
            permissionNotice = "Camera permission was denied. Enable Camera in Settings to share video in Live mode."
        }
    }

    LaunchedEffect(Unit) {
        viewModel.resetLiveSession()
        val hasMic = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (hasMic) {
            startMicCycle()
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            voiceManager.stopListening()
            voiceManager.stopSpeaking()
        }
    }

    fun endLiveSession() {
        voiceManager.stopListening()
        voiceManager.stopSpeaking()
        val secs = ((System.currentTimeMillis() - sessionStartMs) / 1000L).coerceAtLeast(1L)
        viewModel.finishLiveSessionAndSave(secs)
        onClose()
    }

    BackHandler {
        endLiveSession()
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Top bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        NexaGeometricLogo(size = 18.dp)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = when {
                                isOnHold -> "On hold"
                                liveBusy -> "Thinking..."
                                isSpeaking -> "Nexa speaking"
                                isMuted -> "Mic muted"
                                isListening -> "Listening..."
                                else -> "Tap orb to talk"
                            },
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }

                IconButton(
                    onClick = { showTranscript = !showTranscript },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("live_transcript_toggle")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Subtitles,
                        contentDescription = "Toggle transcript",
                        tint = if (showTranscript) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Center visual: Reactive Orb + optional Camera preview + optional transcript
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                AnimatedVisibility(visible = cameraEnabled) {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .size(width = 200.dp, height = 140.dp)
                            .padding(bottom = 16.dp)
                    ) {
                        AndroidView(
                            factory = { ctx ->
                                val previewView = PreviewView(ctx)
                                previewViewRef = previewView
                                val providerFuture = ProcessCameraProvider.getInstance(ctx)
                                providerFuture.addListener({
                                    val provider = providerFuture.get()
                                    val preview = Preview.Builder().build().also {
                                        it.surfaceProvider = previewView.surfaceProvider
                                    }
                                    try {
                                        provider.unbindAll()
                                        provider.bindToLifecycle(
                                            lifecycleOwner,
                                            CameraSelector.DEFAULT_BACK_CAMERA,
                                            preview
                                        )
                                    } catch (_: Exception) {
                                    }
                                }, ContextCompat.getMainExecutor(ctx))
                                previewView
                            },
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(20.dp))
                        )
                    }
                }

                // Reactive solid-color orb (NO gradients!)
                LiveReactiveOrb(
                    isActive = isListening || isSpeaking || liveBusy,
                    isSpeaking = isSpeaking,
                    rmsLevel = rmsLevel,
                    onTapInterrupt = {
                        if (isSpeaking) {
                            voiceManager.stopSpeaking()
                        }
                        isOnHold = false
                        isMuted = false
                        startMicCycle()
                    }
                )

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = partialSpeech.ifBlank {
                        when {
                            isSpeaking -> "Tap orb to interrupt and speak"
                            isListening -> "Speak naturally..."
                            isOnHold -> "Conversation paused"
                            else -> "Tap the orb to start speaking"
                        }
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )

                AnimatedVisibility(visible = showTranscript && liveTurns.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(180.dp)
                            .padding(top = 16.dp)
                    ) {
                        LazyColumn(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(liveTurns, key = { it.id }) { turn ->
                                Text(
                                    text = "${if (turn.role == "user") "You" else "Nexa"}: ${turn.text}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (turn.role == "user") {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onBackground
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // Bottom Controls
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                LiveControlButton(
                    icon = if (isMuted) Icons.Outlined.MicOff else Icons.Outlined.Mic,
                    label = if (isMuted) "Unmute" else "Mute",
                    active = isMuted,
                    testTag = "live_mute_button"
                ) {
                    isMuted = !isMuted
                    if (isMuted) {
                        voiceManager.stopListening()
                    } else if (!isOnHold) {
                        startMicCycle()
                    }
                }

                LiveControlButton(
                    icon = if (isOnHold) Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
                    label = if (isOnHold) "Resume" else "Hold",
                    active = isOnHold,
                    testTag = "live_hold_button"
                ) {
                    isOnHold = !isOnHold
                    if (isOnHold) {
                        voiceManager.stopListening()
                        voiceManager.stopSpeaking()
                    } else if (!isMuted) {
                        startMicCycle()
                    }
                }

                LiveControlButton(
                    icon = if (cameraEnabled) Icons.Outlined.Videocam else Icons.Outlined.VideocamOff,
                    label = "Camera",
                    active = cameraEnabled,
                    testTag = "live_camera_button"
                ) {
                    if (cameraEnabled) {
                        cameraEnabled = false
                    } else {
                        val granted = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.CAMERA
                        ) == PackageManager.PERMISSION_GRANTED
                        if (granted) {
                            cameraEnabled = true
                        } else {
                            camPermissionLauncher.launch(Manifest.permission.CAMERA)
                        }
                    }
                }

                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Surface(
                        onClick = { endLiveSession() },
                        shape = CircleShape,
                        color = NexaError,
                        modifier = Modifier
                            .size(60.dp)
                            .testTag("live_end_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = "End Live conversation",
                                tint = MaterialTheme.colorScheme.onError,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "End",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    if (permissionNotice != null) {
        AlertDialog(
            onDismissRequest = { permissionNotice = null },
            title = { Text("Permission needed") },
            text = { Text(permissionNotice.orEmpty()) },
            confirmButton = {
                TextButton(onClick = { permissionNotice = null }) {
                    Text("OK")
                }
            }
        )
    }
}

@Composable
private fun LiveReactiveOrb(
    isActive: Boolean,
    isSpeaking: Boolean,
    rmsLevel: Float,
    onTapInterrupt: () -> Unit
) {
    val transition = rememberInfiniteTransition(label = "liveOrb")
    val idleBreath by transition.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.06f,
        animationSpec = infiniteRepeatable(tween(1400), RepeatMode.Reverse),
        label = "breath"
    )
    val voiceBoost by animateFloatAsState(
        targetValue = if (isActive) 1f + (rmsLevel * 0.28f) + (if (isSpeaking) 0.12f else 0f) else 0.92f,
        animationSpec = tween(120),
        label = "boost"
    )
    val factor = idleBreath * voiceBoost

    Surface(
        onClick = onTapInterrupt,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier
            .size(210.dp)
            .testTag("live_orb_button")
    ) {
        Box(contentAlignment = Alignment.Center) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val baseRadius = size.minDimension * 0.30f * factor
                drawCircle(
                    color = NexaAccentBlue.copy(alpha = 0.12f),
                    radius = (baseRadius * 1.48f).coerceAtMost(size.minDimension * 0.49f)
                )
                drawCircle(
                    color = NexaAccentBlue.copy(alpha = 0.24f),
                    radius = (baseRadius * 1.24f).coerceAtMost(size.minDimension * 0.44f)
                )
                drawCircle(
                    color = NexaAccentBlue,
                    radius = baseRadius.coerceAtMost(size.minDimension * 0.38f)
                )
            }
            NexaGeometricLogo(
                size = 44.dp,
                tint = MaterialTheme.colorScheme.onPrimary,
                secondaryTint = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f)
            )
        }
    }
}

@Composable
private fun LiveControlButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
            onClick = onClick,
            shape = CircleShape,
            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier
                .size(56.dp)
                .testTag(testTag)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
