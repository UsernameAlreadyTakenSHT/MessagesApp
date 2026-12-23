package io.github.usernamealreadytakensht.messagesapp.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.text.style.TextAlign
import androidx.core.content.ContextCompat
import io.github.usernamealreadytakensht.messagesapp.MediaFiles
import io.github.usernamealreadytakensht.messagesapp.p2p.Attachment
import io.github.usernamealreadytakensht.messagesapp.p2p.Capture
import io.github.usernamealreadytakensht.messagesapp.p2p.Transfer
import kotlinx.coroutines.delay
import java.io.File
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.foundation.combinedClickable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.usernamealreadytakensht.messagesapp.R
import io.github.usernamealreadytakensht.messagesapp.p2p.ChatMessage
import io.github.usernamealreadytakensht.messagesapp.p2p.LinkState
import io.github.usernamealreadytakensht.messagesapp.p2p.MessageTimer
import io.github.usernamealreadytakensht.messagesapp.p2p.PeerInfo
import io.github.usernamealreadytakensht.messagesapp.p2p.Retention
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    peer: PeerInfo,
    torOn: Boolean,
    relayOnline: Boolean,
    messages: List<ChatMessage>,
    onSend: (String) -> Unit,
    media: MediaFiles,
    transfers: Map<String, Transfer>,
    newCaptureFile: () -> File,
    onExpectReturn: () -> Unit,
    onSendPicture: (jpeg: ByteArray, width: Int, height: Int) -> Unit,
    onSendRecording: (File, Attachment.Kind, durationMs: Long) -> Unit,
    onDelete: (ChatMessage) -> Unit,
    onSetVerified: (Boolean) -> Unit,
    onRemove: () -> Unit,
    onAccept: () -> Unit,
    onBlock: () -> Unit,
    onRename: (String) -> Unit,
    onSetTimer: (MessageTimer?) -> Unit,
    usualRetention: Retention,
    onSetRetention: (Retention?) -> Unit,
    onBack: () -> Unit,
) {
    var contactOpen by rememberSaveable { mutableStateOf(false) }
    var cameraOpen by rememberSaveable { mutableStateOf(false) }
    // The contact's page takes the place of the conversation, which keeps what was being typed
    // and where it was scrolled to for the way back.
    val kept = rememberSaveableStateHolder()
    if (contactOpen) {
        ContactScreen(
            peer, stateLabel(peer, torOn, relayOnline), onSetVerified, onRemove, onBlock, onRename, onSetTimer,
            usualRetention, onSetRetention,
            onBack = { contactOpen = false },
        )
    } else if (cameraOpen) {
        BackHandler { cameraOpen = false }
        CameraScreen(
            newFile = newCaptureFile,
            onAsk = onExpectReturn,
            onPicture = onSendPicture,
            onFilm = { file, durationMs -> onSendRecording(file, Attachment.Kind.VIDEO, durationMs) },
            onClose = { cameraOpen = false },
        )
    } else {
        kept.SaveableStateProvider("conversation") {
            Conversation(
                peer, torOn, relayOnline, messages, media, transfers, newCaptureFile, onExpectReturn, onSend,
                onCamera = { cameraOpen = true },
                onVoice = { file, durationMs -> onSendRecording(file, Attachment.Kind.AUDIO, durationMs) },
                onDelete, onAccept, onBlock, onBack,
            ) {
                contactOpen = true
            }
        }
    }
}

/** The conversation itself: who it is with, what was said, and where to write. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Conversation(
    peer: PeerInfo,
    torOn: Boolean,
    relayOnline: Boolean,
    messages: List<ChatMessage>,
    media: MediaFiles,
    transfers: Map<String, Transfer>,
    newCaptureFile: () -> File,
    onExpectReturn: () -> Unit,
    onSend: (String) -> Unit,
    onCamera: () -> Unit,
    onVoice: (File, durationMs: Long) -> Unit,
    onDelete: (ChatMessage) -> Unit,
    onAccept: () -> Unit,
    onBlock: () -> Unit,
    onBack: () -> Unit,
    onOpenContact: () -> Unit,
) {
    // The picture or the film looked at over the whole screen, if any.
    var viewing by remember { mutableStateOf<Attachment?>(null) }
    viewing?.let { MediaViewer(media, it, onClose = { viewing = null }) }
    val voice = remember(media) { VoicePlayer(media) }
    DisposableEffect(voice) { onDispose { voice.stop() } }
    LaunchedEffect(voice.running) {
        while (voice.running) {
            voice.tick()
            delay(100)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        Modifier
                            .clip(MaterialTheme.shapes.large)
                            .clickable(
                                onClickLabel = stringResource(R.string.contact_details),
                                role = Role.Button,
                                onClick = onOpenContact,
                            )
                            .padding(end = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Avatar(peer.shownName, connected = peer.state == LinkState.CONNECTED)
                        Column {
                            PeerName(peer, MaterialTheme.typography.titleMedium)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    stateLabel(peer, torOn, relayOnline),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                // Messages written here from now on will go: said where it shows.
                                peer.timer?.let { timer ->
                                    Text("·", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    TimerMark(MaterialTheme.colorScheme.onSurfaceVariant, Modifier.size(13.dp))
                                    Text(
                                        timerBrief(timer),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
                .fillMaxSize()
        ) {
            val listState = rememberLazyListState()
            LaunchedEffect(messages.size) {
                if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
            }

            if (messages.isEmpty()) {
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(R.string.chat_empty),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(messages, key = { (if (it.outgoing) "out-" else "in-") + it.id }) { message ->
                        val capture = message.capture
                        if (capture != null) {
                            CaptureLine(message, capture, peer.shownName)
                        } else {
                            // Someone who only asked is told nothing: there, a message cannot be
                            // deleted for both, so it is not offered.
                            Bubble(
                                message, peer.shownName, media, voice,
                                transfer = if (message.outgoing) transfers[Transfer.key(peer.id, message.id, true)] else null,
                                onOpen = { viewing = it },
                                onDelete = if (peer.isRequest) null else ({ onDelete(message) }),
                            )
                        }
                    }
                }
            }

            // What is arriving shows once it is all there: until then, only that it is on its way.
            transfers.values.filter { it.peerId == peer.id && !it.outgoing }.forEach { transfer ->
                Text(
                    stringResource(
                        when (transfer.kind) {
                            Attachment.Kind.IMAGE -> R.string.receiving_image
                            Attachment.Kind.VIDEO -> R.string.receiving_video
                            Attachment.Kind.AUDIO -> R.string.receiving_audio
                        },
                        percent(transfer),
                    ),
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }

            // Someone who asked gets an answer first; writing comes after.
            if (peer.isRequest) {
                RequestBar(peer.shownName, onAccept, onBlock)
            } else {
                MessageInput(onSend, newCaptureFile, onExpectReturn, onCamera, onVoice)
            }
        }
    }
}

/**
 * A line in the middle of the conversation saying that a screen was captured while it was on
 * it, and whose. Nothing can be done with it: it goes when messages of its age do.
 */
@Composable
private fun CaptureLine(message: ChatMessage, capture: Capture, peerName: String) {
    val timeFormat = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    val what = if (message.outgoing) {
        stringResource(
            when (capture) {
                Capture.SCREENSHOT -> R.string.capture_screenshot_own
                Capture.RECORDING -> R.string.capture_recording_own
                Capture.SCREENSHOT_BLOCKED -> R.string.capture_screenshot_blocked_own
                Capture.RECORDING_BLOCKED -> R.string.capture_recording_blocked_own
            }
        )
    } else {
        stringResource(
            when (capture) {
                Capture.SCREENSHOT -> R.string.capture_screenshot
                Capture.RECORDING -> R.string.capture_recording
                Capture.SCREENSHOT_BLOCKED -> R.string.capture_screenshot_blocked
                Capture.RECORDING_BLOCKED -> R.string.capture_recording_blocked
            },
            peerName,
        )
    }
    Text(
        stringResource(R.string.capture_line, what, timeFormat.format(Date(message.timestamp))),
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 6.dp),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}

/** How much of an attachment has left or arrived, out of a hundred. */
private fun percent(transfer: Transfer): Int = (transfer.done * 100 / transfer.size.coerceAtLeast(1)).toInt().coerceIn(0, 100)

/**
 * Puts [text] on the clipboard as any app would: the system shows what was copied and the
 * keyboard offers to paste it. Marking it as private hid both, which read as nothing copied.
 */
private fun copy(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("message", text))
}

/** What stands in place of the message field for someone who is not a contact yet. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RequestBar(name: String, onAccept: () -> Unit, onBlock: () -> Unit) {
    var confirmingBlock by rememberSaveable { mutableStateOf(false) }
    if (confirmingBlock) BlockDialog(name, onBlock, onDismiss = { confirmingBlock = false })
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            stringResource(R.string.request_text, name),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                onClick = { confirmingBlock = true },
                shapes = ButtonDefaults.shapes(),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.contact_block))
            }
            Button(onClick = onAccept, shapes = ButtonDefaults.shapes(), modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.request_accept))
            }
        }
    }
}

/**
 * One message. Held down, it offers to be copied or, with [onDelete], deleted, which always
 * means for both sides. A picture or a film opens when touched, see [onOpen].
 *
 * @param transfer how far its attachment is on its way out, while it is.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Bubble(
    message: ChatMessage,
    peerName: String,
    media: MediaFiles,
    voice: VoicePlayer,
    transfer: Transfer?,
    onOpen: (Attachment) -> Unit,
    onDelete: (() -> Unit)?,
) {
    val attachment = message.attachment
    // A picture or a film fills its bubble; words and a voice sit inside it.
    val visual = attachment != null && attachment.kind != Attachment.Kind.AUDIO
    val context = LocalContext.current
    var menuOpen by remember { mutableStateOf(false) }
    var confirmingDelete by rememberSaveable { mutableStateOf(false) }
    if (confirmingDelete && onDelete != null) {
        AlertDialog(
            onDismissRequest = { confirmingDelete = false },
            title = { Text(stringResource(R.string.message_delete_title)) },
            text = { Text(stringResource(R.string.message_delete_body, peerName)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmingDelete = false
                        onDelete()
                    },
                    shapes = ButtonDefaults.shapes(),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(stringResource(R.string.message_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmingDelete = false }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    val timeFormat = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    val time = timeFormat.format(Date(message.timestamp))
    // What stands after the time, if anything; without a time, the status alone.
    val (showTime, status) = when (message.status) {
        ChatMessage.Status.SENDING -> false to stringResource(R.string.status_sending)
        // Announced, and its bytes still to arrive: not there yet.
        ChatMessage.Status.SENT -> if (attachment != null) {
            false to (transfer?.let { stringResource(R.string.status_sending_percent, percent(it)) }
                ?: stringResource(R.string.status_sending))
        } else {
            true to stringResource(R.string.status_sent)
        }
        ChatMessage.Status.DELIVERED -> true to stringResource(R.string.status_delivered)
        ChatMessage.Status.FAILED -> false to stringResource(R.string.status_failed)
        ChatMessage.Status.RECEIVED -> true to null
    }
    // The padlock only stands on a message that did travel, and did so encrypted.
    val locked = showTime && message.encrypted == true
    val failed = message.status == ChatMessage.Status.FAILED
    // Round everywhere except the corner that points at whoever is speaking.
    val shape = if (message.outgoing) {
        RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 24.dp, bottomEnd = 6.dp)
    } else {
        RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 6.dp, bottomEnd = 24.dp)
    }

    // One that did not leave says so by its colour, as well as in words.
    val container = when {
        failed -> MaterialTheme.colorScheme.errorContainer
        message.outgoing -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val content = when {
        failed -> MaterialTheme.colorScheme.onErrorContainer
        message.outgoing -> MaterialTheme.colorScheme.onPrimary
        else -> MaterialTheme.colorScheme.onSurface
    }
    // When it was written, whether it travelled encrypted and where it is: inside the bubble,
    // under what it says.
    val footer: @Composable (Color, Modifier) -> Unit = { color, modifier ->
        Row(
            modifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (showTime) Text(time, style = MaterialTheme.typography.labelSmall, color = color, maxLines = 1)
            if (locked) {
                Icon(
                    Icons.Filled.Lock,
                    contentDescription = stringResource(R.string.message_encrypted),
                    modifier = Modifier.size(12.dp),
                    tint = color,
                )
            } else if (showTime && status != null) {
                Text("·", style = MaterialTheme.typography.labelSmall, color = color)
            }
            if (status != null) Text(status, style = MaterialTheme.typography.labelSmall, color = color)
            if (message.timer != null) TimerMark(color, Modifier.size(12.dp))
        }
    }

    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = if (message.outgoing) Alignment.End else Alignment.Start,
    ) {
        Box(
            Modifier
                .widthIn(max = 300.dp)
                .clip(shape)
                .background(container)
                .combinedClickable(
                    onLongClickLabel = stringResource(R.string.message_actions),
                    onLongClick = { menuOpen = true },
                    onClick = { if (visual && attachment != null) onOpen(attachment) },
                )
                .then(if (visual) Modifier else Modifier.padding(start = 16.dp, end = 14.dp, top = 10.dp, bottom = 8.dp))
        ) {
            DropdownMenu(expanded = menuOpen && (attachment == null || onDelete != null), onDismissRequest = { menuOpen = false }) {
                if (attachment == null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.message_copy)) },
                        onClick = {
                            menuOpen = false
                            copy(context, message.text)
                        },
                    )
                }
                if (onDelete != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.message_delete)) },
                        onClick = {
                            menuOpen = false
                            confirmingDelete = true
                        },
                    )
                }
            }
            if (visual && attachment != null) {
                Box {
                    Thumbnail(media, attachment)
                    // Over the picture, on a shade of its own so that it reads on anything.
                    footer(
                        Color.White,
                        Modifier
                            .align(Alignment.BottomEnd)
                            .padding(8.dp)
                            .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                            .padding(horizontal = 7.dp, vertical = 3.dp),
                    )
                }
            } else {
                Column {
                    if (attachment == null) {
                        Text(
                            remember(message.text) { withEmojis(message.text) },
                            style = MaterialTheme.typography.bodyLarge,
                            color = content,
                        )
                    } else {
                        VoiceRow(voice, attachment, content)
                    }
                    footer(
                        content.copy(alpha = 0.75f),
                        Modifier
                            .align(Alignment.End)
                            .padding(top = 2.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MessageInput(
    onSend: (String) -> Unit,
    newCaptureFile: () -> File,
    onExpectReturn: () -> Unit,
    onCamera: () -> Unit,
    onVoice: (File, durationMs: Long) -> Unit,
) {
    val context = LocalContext.current
    // The voice message being recorded, if any: it takes the place of the field.
    var recorder by remember { mutableStateOf<VoiceRecorder?>(null) }
    DisposableEffect(Unit) { onDispose { recorder?.cancel() } }
    fun record() {
        val made = VoiceRecorder(context, newCaptureFile())
        if (made.start()) recorder = made else Toast.makeText(context, R.string.voice_failed, Toast.LENGTH_SHORT).show()
    }
    val askMicrophone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) record() else Toast.makeText(context, R.string.voice_denied, Toast.LENGTH_LONG).show()
    }

    var draft by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    // The emojis take the place of the keyboard: one or the other, never both.
    var emojiOpen by rememberSaveable { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = remember { FocusRequester() }
    val touches = remember { MutableInteractionSource() }
    LaunchedEffect(touches) {
        // Touching the field asks for the keyboard, which the system then brings up.
        touches.interactions.collect { if (it is PressInteraction.Press) emojiOpen = false }
    }
    BackHandler(enabled = emojiOpen) { emojiOpen = false }

    Column {
    val recording = recorder
    if (recording != null) {
        RecordingBar(
            recording,
            onSend = {
                val durationMs = recording.stop()
                recorder = null
                if (durationMs > 0) {
                    onVoice(recording.file, durationMs)
                } else {
                    recording.cancel()
                    Toast.makeText(context, R.string.voice_empty, Toast.LENGTH_SHORT).show()
                }
            },
            onCancel = {
                recording.cancel()
                recorder = null
            },
        )
    } else Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        EmojiButton(
            open = emojiOpen,
            onClick = {
                if (emojiOpen) {
                    emojiOpen = false
                    focus.requestFocus()
                    keyboard?.show()
                } else {
                    keyboard?.hide()
                    emojiOpen = true
                }
            },
        )
        // Drawn by hand: the ready-made field is never less than 56 dp high, a lot for one line.
        BasicTextField(
            value = draft,
            onValueChange = { draft = it },
            modifier = Modifier.weight(1f).padding(end = 4.dp).focusRequester(focus),
            visualTransformation = EmojiTransformation,
            interactionSource = touches,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            maxLines = 5,
            decorationBox = { field ->
                Box(
                    Modifier
                        .heightIn(min = 44.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(22.dp))
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (draft.text.isEmpty()) {
                        Text(
                            stringResource(R.string.message_hint),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    field()
                }
            },
        )
        // Nothing written: a picture, a film or a voice can be taken instead.
        if (draft.text.isBlank()) {
            IconButton(
                onClick = {
                    keyboard?.hide()
                    emojiOpen = false
                    onCamera()
                },
                modifier = Modifier.size(44.dp),
            ) {
                Icon(MediaIcons.Camera, contentDescription = stringResource(R.string.camera_open))
            }
            IconButton(
                onClick = {
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        record()
                    } else {
                        onExpectReturn()
                        askMicrophone.launch(Manifest.permission.RECORD_AUDIO)
                    }
                },
                modifier = Modifier.size(44.dp),
            ) {
                Icon(MediaIcons.Mic, contentDescription = stringResource(R.string.voice_record))
            }
        } else {
            FilledIconButton(
                onClick = {
                    onSend(draft.text)
                    draft = TextFieldValue()
                },
                shapes = IconButtonDefaults.shapes(),
                modifier = Modifier.size(44.dp),
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.Send,
                    contentDescription = stringResource(R.string.send),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
    if (emojiOpen && recording == null) {
        EmojiPanel(
            onPick = { emoji ->
                // In place of what is selected, or where the cursor is; the cursor ends after it.
                val start = draft.selection.min
                draft = TextFieldValue(
                    draft.text.replaceRange(start, draft.selection.max, emoji),
                    TextRange(start + emoji.length),
                )
            },
        )
    }
    }
}
