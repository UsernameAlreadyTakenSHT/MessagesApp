package io.github.usernamealreadytakensht.messagesapp

import androidx.compose.runtime.DisposableEffect
import io.github.usernamealreadytakensht.messagesapp.p2p.LiveSession
import io.github.usernamealreadytakensht.messagesapp.ui.SessionBar
import io.github.usernamealreadytakensht.messagesapp.ui.SessionScreen
import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.core.content.ContextCompat
import io.github.usernamealreadytakensht.messagesapp.ui.CallHost
import io.github.usernamealreadytakensht.messagesapp.ui.GroupScreen
import io.github.usernamealreadytakensht.messagesapp.p2p.Names
import androidx.compose.runtime.CompositionLocalProvider
import kotlinx.coroutines.delay
import io.github.usernamealreadytakensht.messagesapp.ui.LocalUsed
import android.view.inputmethod.EditorInfo
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.app.Activity
import android.util.Log
import android.view.WindowManager
import java.util.function.Consumer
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

    /** What waits for the microphone to be allowed, if anything does. */
    private var afterMicrophone: (() -> Unit)? = null

    private val microphoneRequest =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
            val then = afterMicrophone
            afterMicrophone = null
            if (allowed) {
                // Allowed so late that the app locked meanwhile: whoever holds the phone calls nobody.
                if (!app.lock.locked.value) then?.invoke()
            } else Toast.makeText(this, R.string.call_denied, Toast.LENGTH_LONG).show()
        }

    /** A call needs the microphone: asked for the first time one is made or answered. */
    private fun withMicrophone(then: () -> Unit) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            then()
        } else {
            afterMicrophone = then
            app.lock.expectReturn()
            microphoneRequest.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        permissionMissing = app.missingPermissions().isNotEmpty()
        // Someone who has no profile yet is asked once it is created, not before saying hello.
        if (permissionMissing && savedInstanceState == null && app.hasProfile.value) requestPermissions()

        protectScreen(app.lock.kind.value, app.screenSecurity.value)

        setContent {
            // Whatever is done in the app tells the lock that it is in use.
            CompositionLocalProvider(LocalUsed provides app.lock::used) {
            AppTheme {
                // Left unused for longer than the user allows, the app locks by itself.
                LaunchedEffect(Unit) {
                    while (true) {
                        delay(5_000)
                        // Talking is using the app, with no finger on it.
                        if (app.inCall) app.lock.used()
                        app.lock.checkIdle()
                    }
                }
                val lockKind by app.lock.kind.collectAsState()
                val locked by app.lock.locked.collectAsState()
                val screenSecurity by app.screenSecurity.collectAsState()
                LaunchedEffect(lockKind, screenSecurity) { protectScreen(lockKind, screenSecurity) }
                if (locked) {
                    // Nothing of a call or of a live session goes on behind the lock.
                    LaunchedEffect(Unit) {
                        app.leaveCall()
                        app.leaveSession()
                    }
                    LockScreen(
                        kind = lockKind,
                        waitMs = app.lock::waitMs,
                        triesLeft = app.lock::triesLeft,
                        onSubmit = { secret ->
                            // Made slow on purpose: off the thread that draws.
                            withContext(Dispatchers.Default) {
                                app.lock.open(secret, here = app.activeProfile.takeIf { app.hidden.value })
                            }
                                .also {
                                    when (it) {
                                        AppLock.Attempt.Opened -> {
                                            app.onUnlocked()
                                            app.opened()
                                        }
                                        is AppLock.Attempt.Elsewhere -> app.openElsewhere(it)
                                        AppLock.Attempt.Erase -> app.eraseEverything()
                                        else -> Unit
                                    }
                                }
                        },
                        onSystemUnlock = {
                            askSystem {
                                app.lock.openedBySystem()
                                app.onUnlocked()
                                app.opened()
                            }
                        },
                    )
                    return@AppTheme
                }

                val hasProfile by app.hasProfile.collectAsState()
                if (!hasProfile) {
                    WelcomeScreen(app.suggestedName, onLeave = app.lock::expectReturn, onMoveIn = app::moveIn) { name ->
                        app.createProfile(name)
                        if (permissionMissing) requestPermissions()
                    }
                    return@AppTheme
                }

                val viewModel: AppViewModel = viewModel()
                val peers by viewModel.peers.collectAsState()
                val messages by viewModel.messages.collectAsState()
                val tor by viewModel.tor.collectAsState()
                val openPeer = viewModel.openPeerId?.let { id -> peers.firstOrNull { it.id == id } }

                val groups by viewModel.groups.collectAsState()
                val openGroup = viewModel.openPeerId?.let { id -> groups.firstOrNull { it.id == id } }

                val call by viewModel.call.collectAsState()
                val session by viewModel.session.collectAsState()
                // Asked into one, or told how the last one ended: a bar. In one: nothing but it.
                val asked = session?.takeIf { it.isOver || (!it.outgoing && it.state == LiveSession.State.ASKED) }
                val live = session?.takeIf { it.state == LiveSession.State.OPEN || (it.outgoing && it.state == LiveSession.State.ASKED) }
                val nameOf = { id: String -> peers.firstOrNull { it.id == id }?.shownName.orEmpty() }
                CallHost(
                    call = call,
                    name = call?.let { live -> peers.firstOrNull { it.id == live.peerId }?.shownName }.orEmpty(),
                    muted = viewModel.callMuted.collectAsState().value,
                    loud = viewModel.callLoud.collectAsState().value,
                    onAnswer = { call?.id?.let { id -> withMicrophone { viewModel.answerCall(id) } } },
                    onEnd = viewModel::endCall,
                    onDismiss = viewModel::dismissCall,
                    onMuted = viewModel::setCallMuted,
                    onLoud = viewModel::setCallLoud,
                    onOpen = { call?.let { viewModel.openChat(it.peerId) } },
                    extra = if (asked == null) null else { top ->
                        SessionBar(asked, nameOf(asked.peerId), top, onJoin = { viewModel.joinSession(asked.id) }, onClose = viewModel::closeSession)
                    },
                ) {
                    if (live != null) {
                        BackHandler(onBack = viewModel::closeSession)
                        // Android keeps a picture of the last screen on disk: not of this one, whatever is set.
                        DisposableEffect(Unit) {
                            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                            onDispose { protectScreen(app.lock.kind.value, app.screenSecurity.value) }
                        }
                        SessionScreen(live, nameOf(live.peerId), onSay = viewModel::sayInSession, onClose = viewModel::closeSession)
                    } else if (openGroup != null) {
                        BackHandler(onBack = viewModel::closeChat)
                        GroupScreen(
                            group = openGroup,
                            selfId = viewModel.selfId,
                            messages = messages[openGroup.id].orEmpty(),
                            peers = peers,
                            media = viewModel.media,
                            transfers = viewModel.transfers.collectAsState().value,
                            newCaptureFile = viewModel::captureFile,
                            onExpectReturn = viewModel::expectReturn,
                            onSend = viewModel::send,
                            onSendPicture = viewModel::sendPicture,
                            onSendRecording = viewModel::sendRecording,
                            onSendFromPhone = viewModel::sendFromPhone,
                            onSendFile = viewModel::sendFile,
                            onSaveFile = viewModel::saveFile,
                            onOpenOnce = viewModel::openOnce,
                            onSpendOnce = viewModel::spendOnce,
                            onDelete = viewModel::deleteMessage,
                            onEdit = viewModel::editMessage,
                            onReact = viewModel::react,
                            onJoin = { viewModel.joinGroup(openGroup.id) },
                            onLeave = { viewModel.leaveGroup(openGroup.id) },
                            onInvite = { viewModel.inviteToGroup(openGroup.id, it) },
                            onRemove = { viewModel.removeFromGroup(openGroup.id, it) },
                            onRename = { viewModel.renameGroup(openGroup.id, it) },
                            onSetTimer = { viewModel.setGroupTimer(openGroup.id, it) },
                            usualVeil = viewModel.veil.collectAsState().value,
                            onSetVeil = { viewModel.setVeil(openGroup.id, it) },
                            usualRetention = viewModel.retention.collectAsState().value,
                            onSetRetention = { viewModel.setRetention(openGroup.id, it) },
                            onClear = { viewModel.clearChat(openGroup.id) },
                            linked = viewModel.linked.collectAsState().value,
                            onUnveil = viewModel::unveil,
                            onBack = viewModel::closeChat,
                        )
                    } else if (openPeer != null) {
                        BackHandler(onBack = viewModel::closeChat)
                        ChatScreen(
                            peer = openPeer,
                            torOn = tor == TorTransport.Status.ON,
                            messages = messages[openPeer.id].orEmpty(),
                            onSend = viewModel::send,
                            media = viewModel.media,
                            transfers = viewModel.transfers.collectAsState().value,
                            newCaptureFile = viewModel::captureFile,
                            onExpectReturn = viewModel::expectReturn,
                            onSendPicture = viewModel::sendPicture,
                            onSendRecording = viewModel::sendRecording,
                            onSendFromPhone = viewModel::sendFromPhone,
                            onSendFile = viewModel::sendFile,
                            onSaveFile = viewModel::saveFile,
                            liveText = viewModel.liveFrom.collectAsState().value[openPeer.id],
                            liveShown = openPeer.id in viewModel.liveShownTo.collectAsState().value,
                            onLive = { text -> viewModel.showLive(openPeer.id, text) },
                            onOpenOnce = viewModel::openOnce,
                            onSpendOnce = viewModel::spendOnce,
                            onDelete = viewModel::deleteMessage,
                            onEdit = viewModel::editMessage,
                            namesake = Names.namesake(peers, openPeer)?.takeIf { openPeer.isRequest }?.shownName,
                            onReact = viewModel::react,
                            onSetVerified = { viewModel.setVerified(openPeer.id, it) },
                            onRemove = { viewModel.removeContact(openPeer.id) },
                            onClear = { viewModel.clearChat(openPeer.id) },
                            onAccept = { viewModel.acceptRequest(openPeer.id) },
                            onBlock = { viewModel.block(openPeer.id) },
                            onRename = { viewModel.setNickname(openPeer.id, it) },
                            onSetTimer = { viewModel.setTimer(openPeer.id, it) },
                            usualRetention = viewModel.retention.collectAsState().value,
                            onSetRetention = { viewModel.setRetention(openPeer.id, it) },
                            usualVeil = viewModel.veil.collectAsState().value,
                            onSetVeil = { viewModel.setVeil(openPeer.id, it) },
                            onUnveil = viewModel::unveil,
                            onVerifyByCode = { viewModel.verifyByCode(openPeer.id, it) },
                        canCall = call?.isOver != false,
                        onCall = { withMicrophone { viewModel.call(openPeer.id) } },
                        onOpenSession = { viewModel.openSession(openPeer.id, it) },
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
                            bridges = viewModel.bridges.collectAsState().value,
                            customBridges = viewModel::customBridges,
                            bridgesFailed = viewModel.bridgesFailed,
                            onBridges = viewModel::setBridges,
                            torReady = viewModel.tor.collectAsState().value == TorTransport.Status.ON,
                            onNewTorIdentity = viewModel::newTorIdentity,
                            cover = viewModel.cover.collectAsState().value,
                            onCover = viewModel::setCover,
                            screenSecurity = screenSecurity,
                            onScreenSecurity = viewModel::setScreenSecurity,
                            invitations = viewModel.invitations.collectAsState().value,
                            onInvitations = viewModel::setInvitations,
                            retention = viewModel.retention.collectAsState().value,
                            onRetention = viewModel::setRetention,
                            defaultTimer = viewModel.defaultTimer.collectAsState().value,
                            onDefaultTimer = viewModel::setDefaultTimer,
                            veil = viewModel.veil.collectAsState().value,
                            onVeil = viewModel::setVeil,
                            startAtBoot = viewModel.startAtBoot.collectAsState().value,
                            onStartAtBoot = viewModel::setStartAtBoot,
                            batteryUnrestricted = batteryUnrestricted,
                            onAllowBattery = ::askBatteryExemption,
                            blocked = viewModel.blocked.collectAsState().value,
                            onUnblock = viewModel::unblock,
                            lockKind = lockKind,
                            systemLockAvailable = systemLockAvailable,
                            onLock = ::chooseLock,
                            eraseUnopenedMs = app.eraseUnopenedMs.collectAsState().value,
                            onEraseUnopened = app::setEraseUnopened,
                            autoLockMs = app.lock.autoLockMs.collectAsState().value,
                            onAutoLock = app.lock::setAutoLock,
                            eraseAfter = app.lock.eraseAfter.collectAsState().value,
                            onEraseAfter = app.lock::setEraseAfter,
                            duress = app.lock.duress.collectAsState().value,
                            onDuress = { secret ->
                                // Stretching it takes a moment: off the thread that draws.
                                withContext(Dispatchers.Default) {
                                    if (secret == null) true.also { app.lock.clearDuress() } else app.lock.setDuress(secret)
                                }
                            },
                            onBack = viewModel::closeOptions,
                        )
                    } else {
                        PeersScreen(
                            viewModel = viewModel,
                            peers = peers,
                            groups = groups,
                        )
                    }
                }
            }
            }
        }
    }

    /** A touch or a key anywhere in the app: it is in use. */
    override fun onUserInteraction() {
        super.onUserInteraction()
        app.lock.used()
    }

    /**
     * Unless the user chose otherwise, what the app shows stays out of screenshots, screen
     * recordings and the picture Android keeps for the list of recent apps. With a lock it
     * always does: the lock would hide nothing from that list otherwise.
     */
    private fun protectScreen(kind: LockKind, secure: Boolean) {
        if (kind == LockKind.NONE && !secure) {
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

    /** What Android calls when a picture of the screen is taken with the app on it; Android 14 on. */
    private val screenshots: Any? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) Activity.ScreenCaptureCallback { app.onScreenshot() } else null

    /** What Android calls when the app comes in or out of a screen recording; Android 15 on. */
    private val recordings: Any? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            Consumer<Int> { state -> app.onScreenRecording(state == WindowManager.SCREEN_RECORDING_STATE_VISIBLE) }
        } else {
            null
        }

    /**
     * Has Android say when the screen is captured, so that the contact whose conversation is
     * on it can be told. Older versions of Android say nothing of it.
     */
    private fun watchCaptures(on: Boolean) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val callback = screenshots as Activity.ScreenCaptureCallback
                if (on) registerScreenCaptureCallback(mainExecutor, callback) else unregisterScreenCaptureCallback(callback)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                @Suppress("UNCHECKED_CAST")
                val callback = recordings as Consumer<Int>
                if (on) {
                    val state = windowManager.addScreenRecordingCallback(mainExecutor, callback)
                    app.onScreenRecording(state == WindowManager.SCREEN_RECORDING_STATE_VISIBLE)
                } else {
                    windowManager.removeScreenRecordingCallback(callback)
                    app.onScreenRecording(false)
                }
            }
        } catch (e: RuntimeException) {
            // A phone whose Android does not let apps know.
            Log.w("MainActivity", "Cannot watch for captures of the screen", e)
        }
    }

    override fun onStart() {
        super.onStart()
        watchCaptures(true)
        app.lock.onReturn()
        if (!app.lock.locked.value) app.opened()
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
        watchCaptures(false)
        // Turning the phone round is not leaving.
        if (!isChangingConfigurations) {
            app.leaveCall()
            app.leaveSession()
            app.lock.onLeave()
        }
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
