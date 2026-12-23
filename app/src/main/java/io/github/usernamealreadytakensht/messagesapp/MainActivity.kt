package io.github.usernamealreadytakensht.messagesapp

import android.os.Build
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.usernamealreadytakensht.messagesapp.p2p.tor.TorTransport
import io.github.usernamealreadytakensht.messagesapp.ui.AppViewModel
import io.github.usernamealreadytakensht.messagesapp.ui.ChatScreen
import io.github.usernamealreadytakensht.messagesapp.ui.OptionsScreen
import io.github.usernamealreadytakensht.messagesapp.ui.PeersScreen
import io.github.usernamealreadytakensht.messagesapp.ui.WelcomeScreen

class MainActivity : ComponentActivity() {
    private val app get() = application as MessagesApplication

    private var permissionMissing by mutableStateOf(false)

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

        setContent {
            AppTheme {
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
                        onSetVerified = { viewModel.setVerified(openPeer.id, it) },
                        onRemove = { viewModel.removeContact(openPeer.id) },
                        onAccept = { viewModel.acceptRequest(openPeer.id) },
                        onBlock = { viewModel.block(openPeer.id) },
                        onBack = viewModel::closeChat,
                    )
                } else if (viewModel.optionsOpen) {
                    val messageNotifications by viewModel.messageNotifications.collectAsState()
                    BackHandler(onBack = viewModel::closeOptions)
                    OptionsScreen(
                        messageNotifications = messageNotifications,
                        onMessageNotifications = viewModel::setMessageNotifications,
                        permissionMissing = permissionMissing,
                        onGrantPermission = ::requestPermissions,
                        journal = viewModel.journal.collectAsState().value,
                        nearby = viewModel.nearby.collectAsState().value,
                        onNearby = viewModel::setNearby,
                        startAtBoot = viewModel.startAtBoot.collectAsState().value,
                        onStartAtBoot = viewModel::setStartAtBoot,
                        blocked = viewModel.blocked.collectAsState().value,
                        onUnblock = viewModel::unblock,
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

    override fun onStart() {
        super.onStart()
        permissionMissing = app.missingPermissions().isNotEmpty()
        app.onForeground()
    }

    override fun onStop() {
        super.onStop()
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
        content = content,
    )
}
