package io.github.usernamealreadytakensht.messagesapp

import android.view.inputmethod.EditorInfo
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.view.WindowManager
import androidx.compose.runtime.LaunchedEffect
import io.github.usernamealreadytakensht.messagesapp.ui.LockScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.usernamealreadytakensht.messagesapp.p2p.tor.TorTransport
import io.github.usernamealreadytakensht.messagesapp.ui.AppViewModel
import io.github.usernamealreadytakensht.messagesapp.ui.ChatScreen
import io.github.usernamealreadytakensht.messagesapp.ui.OptionsScreen
import io.github.usernamealreadytakensht.messagesapp.ui.OwnProfile
import io.github.usernamealreadytakensht.messagesapp.ui.PeersScreen
import io.github.usernamealreadytakensht.messagesapp.ui.WelcomeScreen

class MainActivity : ComponentActivity() {
    private val app get() = application as MessagesApplication

    private var permissionMissing by mutableStateOf(false)

    /** Whether Android lets the app run in the background without putting it to sleep. */
    private var batteryUnrestricted by mutableStateOf(false)

    /** Whether the phone has a lock of its own that the app can rely on. */
    private var systemLockAvailable by mutableStateOf(false)

    private val permissionRequest =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            permissionMissing = app.missingPermissions().isNotEmpty()
            // Whatever was granted, start what can now run.
            app.onForeground()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        permissionMissing = app.missingPermissions().isNotEmpty()
        // Someone who has no profile yet is asked once it is created, not before saying hello.
        if (permissionMissing && savedInstanceState == null && app.hasProfile.value) requestPermissions()

        protectScreen(app.lock.kind.value)

        setContent {
            AppTheme {
                val lockKind by app.lock.kind.collectAsState()
                val locked by app.lock.locked.collectAsState()
                LaunchedEffect(lockKind) { protectScreen(lockKind) }
                if (locked) {
                    LockScreen(
                        kind = lockKind,
                        waitMs = app.lock::waitMs,
                        onSubmit = { secret ->
                            // Made slow on purpose: off the thread that draws.
                            withContext(Dispatchers.Default) { app.lock.open(secret) }
                                .also { if (it == AppLock.Attempt.Opened) app.onUnlocked() }
                        },
                        onSystemUnlock = {
                            askSystem {
                                app.lock.openedBySystem()
                                app.onUnlocked()
                            }
                        },
                    )
                    return@AppTheme
                }

                val hasProfile by app.hasProfile.collectAsState()
                if (!hasProfile) {
                    WelcomeScreen(app.suggestedName) { name ->
                        app.createProfile(name)
                        if (permissionMissing) requestPermissions()
                    }
                    return@AppTheme
                }

                val viewModel: AppViewModel = viewModel()
                val peers by viewModel.peers.collectAsState()
                val messages by viewModel.messages.collectAsState()
                val relayOnline by viewModel.relayOnline.collectAsState()
                val tor by viewModel.tor.collectAsState()
                val openPeer = viewModel.openPeerId?.let { id -> peers.firstOrNull { it.id == id } }

                if (openPeer != null) {
                    BackHandler(onBack = viewModel::closeChat)
                    ChatScreen(
                        peer = openPeer,
                        torOn = tor == TorTransport.Status.ON,
                        relayOnline = relayOnline,
                        messages = messages[openPeer.id].orEmpty(),
                        onSend = viewModel::send,
                        media = viewModel.media,
                        transfers = viewModel.transfers.collectAsState().value,
                        newCaptureFile = viewModel::captureFile,
                        onExpectReturn = viewModel::expectReturn,
                        onSendPicture = viewModel::sendPicture,
                        onSendRecording = viewModel::sendRecording,
                        onDelete = viewModel::deleteMessage,
                        onSetVerified = { viewModel.setVerified(openPeer.id, it) },
                        onRemove = { viewModel.removeContact(openPeer.id) },
                        onAccept = { viewModel.acceptRequest(openPeer.id) },
                        onBlock = { viewModel.block(openPeer.id) },
                        onRename = { viewModel.setNickname(openPeer.id, it) },
                        onSetTimer = { viewModel.setTimer(openPeer.id, it) },
                        usualRetention = viewModel.retention.collectAsState().value,
                        onSetRetention = { viewModel.setRetention(openPeer.id, it) },
                        onBack = viewModel::closeChat,
                    )
                } else if (viewModel.optionsOpen) {
                    val messageNotifications by viewModel.messageNotifications.collectAsState()
                    var profileOpen by rememberSaveable { mutableStateOf(false) }
                    if (profileOpen) OwnProfile(viewModel, onDismiss = { profileOpen = false })
                    BackHandler(onBack = viewModel::closeOptions)
                    OptionsScreen(
                        profileName = viewModel.name.collectAsState().value,
                        profileId = viewModel.selfId,
                        onProfile = { profileOpen = true },
                        messageNotifications = messageNotifications,
                        onMessageNotifications = viewModel::setMessageNotifications,
                        permissionMissing = permissionMissing,
                        onGrantPermission = ::requestPermissions,
                        journal = viewModel.journal.collectAsState().value,
                        nearby = viewModel.nearby.collectAsState().value,
                        onNearby = viewModel::setNearby,
                        invitations = viewModel.invitations.collectAsState().value,
                        onInvitations = viewModel::setInvitations,
                        retention = viewModel.retention.collectAsState().value,
                        onRetention = viewModel::setRetention,
                        defaultTimer = viewModel.defaultTimer.collectAsState().value,
                        onDefaultTimer = viewModel::setDefaultTimer,
                        startAtBoot = viewModel.startAtBoot.collectAsState().value,
                        onStartAtBoot = viewModel::setStartAtBoot,
                        batteryUnrestricted = batteryUnrestricted,
                        onAllowBattery = ::askBatteryExemption,
                        blocked = viewModel.blocked.collectAsState().value,
                        onUnblock = viewModel::unblock,
                        lockKind = lockKind,
                        systemLockAvailable = systemLockAvailable,
                        onLock = ::chooseLock,
                        onBack = viewModel::closeOptions,
                    )
                } else {
                    PeersScreen(
                        viewModel = viewModel,
                        peers = peers,
                    )
                }
            }
        }
    }

    /**
     * With a lock, what the app shows stays out of screenshots, screen recordings and the
     * picture Android keeps for the list of recent apps.
     */
    private fun protectScreen(kind: LockKind) {
        if (kind == LockKind.NONE) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    /** Applies the lock the user chose in the options. */
    private fun chooseLock(kind: LockKind, secret: String) {
        when (kind) {
            LockKind.NONE -> app.lock.clear()
            // Only once the phone's own lock is seen to work here: no locking oneself out.
            LockKind.SYSTEM -> askSystem { app.lock.setSystem() }
            // Stretching the secret takes a moment.
            else -> app.scope.launch { app.lock.setSecret(kind, secret) }
        }
    }

    /**
     * Has the phone check who holds it, with fingerprint or face where set up and its own PIN,
     * pattern or password otherwise, and calls [onSuccess] if it vouches for them.
     */
    private fun askSystem(onSuccess: () -> Unit) {
        val prompt = BiometricPrompt.Builder(this).setTitle(getString(R.string.lock_system_prompt))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            prompt.setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
        } else {
            @Suppress("DEPRECATION")
            prompt.setDeviceCredentialAllowed(true)
        }
        prompt.build().authenticate(CancellationSignal(), mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) = onSuccess()
        })
    }

    override fun onStart() {
        super.onStart()
        app.lock.onReturn()
        systemLockAvailable = getSystemService(KeyguardManager::class.java).isDeviceSecure
        permissionMissing = app.missingPermissions().isNotEmpty()
        app.onForeground()
    }

    override fun onResume() {
        super.onResume()
        // Read here too: Android's own question shows on top of this screen without stopping it.
        batteryUnrestricted = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
    }

    /** Has Android ask whether the app may run in the background without restriction. */
    @SuppressLint("BatteryLife")
    private fun askBatteryExemption() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (_: ActivityNotFoundException) {
            // No such question on this phone: the list where the user can do it by hand.
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: ActivityNotFoundException) {
            }
        }
    }

    override fun onStop() {
        super.onStop()
        // Turning the phone round is not leaving.
        if (!isChangingConfigurations) app.lock.onLeave()
        app.onBackground()
    }

    private fun requestPermissions() = permissionRequest.launch(app.missingPermissions().toTypedArray())
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)

        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialExpressiveTheme(
        colorScheme = colors,
        motionScheme = MotionScheme.expressive(),
        content = { NoKeyboardLearning(content) },
    )
}

/**
 * Asks the keyboard, for every field in [content], not to learn from what is typed nor to keep
 * it for its suggestions: messages, names and passwords are not for its dictionary. A request
 * only: keyboards that care about it honour it, Gboard by going incognito.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun NoKeyboardLearning(content: @Composable () -> Unit) {
    InterceptPlatformTextInput(
        interceptor = { request, next ->
            next.startInputMethod(PlatformTextInputMethodRequest { attributes ->
                request.createInputConnection(attributes).also {
                    attributes.imeOptions = attributes.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                }
            })
        },
        content = content,
    )
}
