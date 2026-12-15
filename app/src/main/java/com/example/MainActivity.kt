package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.credentials.CredentialManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.local.GuestPreferencesStore
import com.example.firebase.attemptAutoSignIn
import com.example.firebase.configureAppCheck
import com.example.firebase.signOut
import com.example.ui.NexaViewModel
import com.example.ui.screens.AssistantsScreen
import com.example.ui.screens.ChatScreen
import com.example.ui.screens.ImageStudioScreen
import com.example.ui.screens.InfoPageType
import com.example.ui.screens.LegalInfoScreen
import com.example.ui.screens.LiveModeScreen
import com.example.ui.screens.NexaDestination
import com.example.ui.screens.NexaDrawerContent
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.StudyModeScreen
import com.example.ui.screens.UsageLimitsSheet
import com.example.ui.screens.WelcomeScreen
import com.example.ui.theme.NexaTheme
import com.example.util.NetworkMonitor
import com.example.util.VoiceManager
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Configure App Check with launch intent before setContent, ViewModels, or Firebase operations
        configureAppCheck(this, intent)

        enableEdgeToEdge()
        setContent {
            NexaRootApp()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        configureAppCheck(this, intent)
    }
}

@Composable
private fun NexaRootApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val guestPrefs = remember(context) { GuestPreferencesStore(context.applicationContext) }
    val isGuestActiveState by produceState<Boolean?>(initialValue = null, guestPrefs) {
        guestPrefs.isGuestActive.collect { value = it }
    }

    var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }
    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            currentUser = auth.currentUser
        }
        Firebase.auth.addAuthStateListener(listener)
        onDispose { Firebase.auth.removeAuthStateListener(listener) }
    }

    // Always clear guest flag once a Google-authenticated user is active (survives child unmount).
    LaunchedEffect(currentUser?.uid) {
        if (currentUser != null) {
            guestPrefs.setGuestActive(false)
        }
    }

    val credentialManager = remember(context) { CredentialManager.create(context) }
    LaunchedEffect(isGuestActiveState) {
        if (isGuestActiveState == false && Firebase.auth.currentUser == null) {
            attemptAutoSignIn(
                context = context,
                credentialManager = credentialManager,
                onAuthSuccess = { currentUser = Firebase.auth.currentUser },
                onUnauthenticated = { },
                scope = scope
            )
        }
    }

    val user = currentUser
    when {
        user != null -> {
            val uid = user.uid
            key(uid) {
                NexaAuthenticatedShell(
                    userId = uid,
                    displayName = user.displayName ?: "Nexa User",
                    email = user.email.orEmpty(),
                    onSignOut = {
                        signOut(credentialManager, scope) {
                            scope.launch { guestPrefs.setGuestActive(false) }
                            currentUser = null
                        }
                    },
                    onGoogleSignInSuccess = { currentUser = Firebase.auth.currentUser }
                )
            }
        }
        isGuestActiveState == null -> {
            NexaTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {}
            }
        }
        isGuestActiveState == true -> {
            key("guest") {
                NexaAuthenticatedShell(
                    userId = null,
                    displayName = "Guest",
                    email = "",
                    onSignOut = {
                        scope.launch { guestPrefs.setGuestActive(false) }
                    },
                    onGoogleSignInSuccess = {
                        scope.launch { guestPrefs.setGuestActive(false) }
                        currentUser = Firebase.auth.currentUser
                    }
                )
            }
        }
        else -> {
            NexaTheme {
                WelcomeScreen(
                    onGoogleAuthSuccess = {
                        scope.launch { guestPrefs.setGuestActive(false) }
                        currentUser = Firebase.auth.currentUser
                    },
                    onContinueAsGuest = {
                        scope.launch { guestPrefs.setGuestActive(true) }
                    }
                )
            }
        }
    }
}

@Composable
private fun NexaAuthenticatedShell(
    userId: String?,
    displayName: String,
    email: String,
    onSignOut: () -> Unit,
    onGoogleSignInSuccess: () -> Unit
) {
    val context = LocalContext.current
    val sessionKey = userId ?: "guest"

    val viewModel: NexaViewModel = viewModel(
        key = sessionKey,
        factory = NexaViewModel.provideFactory(
            context = context,
            userId = userId,
            displayName = displayName,
            email = email
        )
    )

    val voiceManager = remember(context) { VoiceManager(context) }
    val networkMonitor = remember(context) { NetworkMonitor(context) }
    DisposableEffect(Unit) {
        onDispose {
            voiceManager.release()
            networkMonitor.release()
        }
    }

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val dailyUsage by viewModel.dailyUsage.collectAsStateWithLifecycle()
    val activeConvId by viewModel.activeConversationId.collectAsStateWithLifecycle()
    val isOnline by networkMonitor.isOnline.collectAsStateWithLifecycle()
    val banner by viewModel.banner.collectAsStateWithLifecycle()

    var destination by remember { mutableStateOf(NexaDestination.CHAT) }
    var activeInfoPage by remember { mutableStateOf(InfoPageType.PRIVACY) }
    var showUsageSheet by remember { mutableStateOf(false) }

    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(banner) {
        val current = banner
        if (current != null) {
            snackbarHostState.showSnackbar(current.message)
            viewModel.dismissBanner()
        }
    }

    NexaTheme(themeMode = settings.parsedThemeMode()) {
        Box(modifier = Modifier.fillMaxSize()) {
            ModalNavigationDrawer(
                drawerState = drawerState,
                gesturesEnabled = destination == NexaDestination.CHAT,
                drawerContent = {
                    NexaDrawerContent(
                        viewModel = viewModel,
                        activeConversationId = activeConvId,
                        onNewChat = {
                            viewModel.startNewChat()
                            destination = NexaDestination.CHAT
                            scope.launch { drawerState.close() }
                        },
                        onSelectConversation = { conv ->
                            viewModel.openConversation(conv)
                            destination = NexaDestination.CHAT
                            scope.launch { drawerState.close() }
                        },
                        onNavigate = { dest ->
                            destination = dest
                            scope.launch { drawerState.close() }
                        },
                        onOpenUsageSheet = {
                            showUsageSheet = true
                            scope.launch { drawerState.close() }
                        }
                    )
                }
            ) {
                Scaffold(
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    containerColor = MaterialTheme.colorScheme.background
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        when (destination) {
                            NexaDestination.CHAT -> ChatScreen(
                                viewModel = viewModel,
                                voiceManager = voiceManager,
                                isOnline = isOnline,
                                onOpenDrawer = { scope.launch { drawerState.open() } },
                                onOpenLiveMode = { destination = NexaDestination.LIVE },
                                onOpenUsageSheet = { showUsageSheet = true }
                            )
                            NexaDestination.LIVE -> LiveModeScreen(
                                viewModel = viewModel,
                                voiceManager = voiceManager,
                                onClose = { destination = NexaDestination.CHAT }
                            )
                            NexaDestination.ASSISTANTS -> AssistantsScreen(
                                viewModel = viewModel,
                                onBack = { destination = NexaDestination.CHAT },
                                onStartChatWithAssistant = { assistant ->
                                    viewModel.startNewChat(assistant = assistant)
                                    destination = NexaDestination.CHAT
                                }
                            )
                            NexaDestination.IMAGE_STUDIO -> ImageStudioScreen(
                                viewModel = viewModel,
                                onBack = { destination = NexaDestination.CHAT }
                            )
                            NexaDestination.STUDY_MODE -> StudyModeScreen(
                                viewModel = viewModel,
                                onBack = { destination = NexaDestination.CHAT }
                            )
                            NexaDestination.SETTINGS -> SettingsScreen(
                                viewModel = viewModel,
                                onBack = { destination = NexaDestination.CHAT },
                                onSignOut = onSignOut,
                                onGoogleSignInSuccess = onGoogleSignInSuccess,
                                onOpenInfoPage = { page ->
                                    activeInfoPage = page
                                    destination = NexaDestination.INFO
                                },
                                onOpenUsageSheet = { showUsageSheet = true }
                            )
                            NexaDestination.INFO -> LegalInfoScreen(
                                pageType = activeInfoPage,
                                onBack = { destination = NexaDestination.SETTINGS }
                            )
                        }
                    }
                }
            }

            if (showUsageSheet) {
                UsageLimitsSheet(
                    usage = dailyUsage,
                    isGuest = viewModel.isGuest,
                    onDismiss = { showUsageSheet = false }
                )
            }
        }
    }
}
