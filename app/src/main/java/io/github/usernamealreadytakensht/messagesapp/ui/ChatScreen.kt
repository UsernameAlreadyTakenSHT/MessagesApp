package io.github.usernamealreadytakensht.messagesapp.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.FilledTonalButton
import io.github.usernamealreadytakensht.messagesapp.p2p.LiveSession
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material.icons.filled.Call
import io.github.usernamealreadytakensht.messagesapp.p2p.Call
import io.github.usernamealreadytakensht.messagesapp.p2p.CallNote
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.itemsIndexed
import io.github.usernamealreadytakensht.messagesapp.p2p.P2pNode
import android.os.Build
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.onClick
import androidx.compose.foundation.verticalScroll
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
import io.github.usernamealreadytakensht.messagesapp.p2p.Once
import io.github.usernamealreadytakensht.messagesapp.p2p.Reply
import io.github.usernamealreadytakensht.messagesapp.p2p.Transfer
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.text.AnnotatedString
import kotlinx.coroutines.launch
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
import androidx.compose.animation.core.animate
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import android.content.ActivityNotFoundException
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.result.PickVisualMediaRequest
import io.github.usernamealreadytakensht.messagesapp.Imports
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    peer: PeerInfo,
    torOn: Boolean,
    messages: List<ChatMessage>,
    onSend: (String, Once?, Reply?) -> Unit,
    media: MediaFiles,
    transfers: Map<String, Transfer>,
    newCaptureFile: () -> File,
    onExpectReturn: () -> Unit,
    onSendPicture: (jpeg: ByteArray, width: Int, height: Int, Once?, Reply?) -> Unit,
    onSendRecording: (File, Attachment.Kind, durationMs: Long, Once?, Reply?) -> Unit,
    onSendFromPhone: (Uri, Once?, Reply?) -> Unit,
    onSendFile: (Uri, Reply?, anonymize: Boolean) -> Unit,
    onSaveFile: (Attachment, to: Uri) -> Unit,
    liveText: String?,
    liveShown: Boolean,
    onLive: (String) -> Unit,
    onOpenOnce: (ChatMessage) -> ChatMessage?,
    onSpendOnce: (ChatMessage) -> Unit,
    onDelete: (ChatMessage) -> Unit,
    onEdit: (ChatMessage, String) -> Boolean,
    namesake: String?,
    onReact: (ChatMessage, emoji: String?) -> Unit,
    onSetVerified: (Boolean) -> Unit,
    onRemove: () -> Unit,
    onClear: () -> Unit,
    onAccept: () -> Unit,
    onBlock: () -> Unit,
    onRename: (String) -> Unit,
    onSetTimer: (MessageTimer?) -> Unit,
    usualRetention: Retention,
    onSetRetention: (Retention?) -> Unit,
    usualVeil: Boolean,
    onSetVeil: (Boolean?) -> Unit,
    onUnveil: (ChatMessage) -> Unit,
    onVerifyByCode: (scanned: String) -> Boolean?,
    canCall: Boolean,
    onCall: () -> Unit,
    onOpenSession: (ttlMs: Long) -> Unit,
    onBack: () -> Unit,
) {
    var contactOpen by rememberSaveable { mutableStateOf(false) }
    // The contact's page takes the place of the conversation, which keeps what was being typed
    // and where it was scrolled to for the way back.
    val kept = rememberSaveableStateHolder()
    if (contactOpen) {
        ContactScreen(
            peer, stateLabel(peer, torOn), onSetVerified, onRemove, onBlock, onRename, onSetTimer,
            usualRetention, onSetRetention, usualVeil, onSetVeil,
            onVerifyByCode = onVerifyByCode,
            onExpectReturn = onExpectReturn,
            onClear = onClear,
            onBack = { contactOpen = false },
        )
    } else {
        kept.SaveableStateProvider("exchange") {
            Exchange(
                Talk(peer.id, peer.shownName, peer.isRequest, peer.state == LinkState.CONNECTED, nameOf = { peer.shownName }),
                Abilities.ALL,
                {
                    ConversationTitle(peer.shownName, peer.state == LinkState.CONNECTED, stateLabel(peer, torOn), peer.timer) {
                        PeerName(peer, MaterialTheme.typography.titleMedium)
                    }
                },
                messages, onSend, media, transfers, newCaptureFile, onExpectReturn,
                onSendPicture, onSendRecording, onSendFromPhone, onSendFile, onSaveFile,
                veil = peer.veil ?: usualVeil,
                onUnveil = onUnveil,
                liveText = liveText,
                liveShown = liveShown,
                onLive = onLive,
                onOpenOnce = onOpenOnce,
                onSpendOnce = onSpendOnce,
                onDelete = onDelete,
                onEdit = onEdit,
                onReact = onReact,
                footer = if (peer.isRequest) ({ RequestBar(peer.shownName, namesake, onAccept, onBlock) }) else null,
                onBack = onBack,
                onSession = if (peer.isContact) onOpenSession else null,
                actions = {
                    // Only someone who is there can be called: nothing rings later.
                    if (peer.isContact) {
                        IconButton(onClick = onCall, enabled = canCall && peer.state == LinkState.CONNECTED) {
                            Icon(Icons.Filled.Call, contentDescription = stringResource(R.string.call))
                        }
                    }
                },
            ) {
                contactOpen = true
            }
        }
    }
}

/**
 * A conversation and what is opened from it to make a message: the camera. The same for one
 * person and for a group.
 */
@Composable
internal fun Exchange(
    talk: Talk,
    can: Abilities,
    title: @Composable () -> Unit,
    messages: List<ChatMessage>,
    onSend: (String, Once?, Reply?) -> Unit,
    media: MediaFiles,
    transfers: Map<String, Transfer>,
    newCaptureFile: () -> File,
    onExpectReturn: () -> Unit,
    onSendPicture: (jpeg: ByteArray, width: Int, height: Int, Once?, Reply?) -> Unit,
    onSendRecording: (File, Attachment.Kind, durationMs: Long, Once?, Reply?) -> Unit,
    onSendFromPhone: (Uri, Once?, Reply?) -> Unit,
    onSendFile: (Uri, Reply?, anonymize: Boolean) -> Unit,
    onSaveFile: (Attachment, to: Uri) -> Unit,
    veil: Boolean,
    onUnveil: (ChatMessage) -> Unit,
    liveText: String?,
    liveShown: Boolean,
    onLive: (String) -> Unit,
    onOpenOnce: (ChatMessage) -> ChatMessage?,
    onSpendOnce: (ChatMessage) -> Unit,
    onDelete: (ChatMessage) -> Unit,
    onEdit: (ChatMessage, String) -> Boolean,
    onReact: (ChatMessage, emoji: String?) -> Unit,
    footer: (@Composable () -> Unit)?,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    onSession: ((ttlMs: Long) -> Unit)? = null,
    onOpenDetails: () -> Unit,
) {
    var cameraOpen by rememberSaveable { mutableStateOf(false) }
    // Which message the next one answers, whatever it is made of. None once it left. Whether
    // it is looked at once is asked where each kind is made: once taken, chosen or written.
    var answering by rememberSaveable(talk.id) { mutableStateOf<Pair<String, Boolean>?>(null) }
    val reply = answering?.let { Reply(it.first, it.second) }
    fun sent() {
        answering = null
    }
    // The camera takes the place of the conversation, which keeps what was being typed and
    // where it was scrolled to for the way back.
    val kept = rememberSaveableStateHolder()
    if (cameraOpen) {
        BackHandler { cameraOpen = false }
        CameraScreen(
            newFile = newCaptureFile,
            onAsk = onExpectReturn,
            onPicture = { jpeg, width, height, once ->
                onSendPicture(jpeg, width, height, once, reply)
                sent()
            },
            onFilm = { file, durationMs, once ->
                onSendRecording(file, Attachment.Kind.VIDEO, durationMs, once, reply)
                sent()
            },
            onClose = { cameraOpen = false },
        )
    } else {
        kept.SaveableStateProvider("conversation") {
            Conversation(
                talk, can, title,
                messages, media, transfers, newCaptureFile, onExpectReturn,
                onSend = { text, once ->
                    onSend(text, once, reply)
                    sent()
                },
                onCamera = { cameraOpen = true },
                onVoice = { file, durationMs, once ->
                    onSendRecording(file, Attachment.Kind.AUDIO, durationMs, once, reply)
                    sent()
                },
                onPickMedia = { uri, once ->
                    onSendFromPhone(uri, once, reply)
                    sent()
                },
                onPickFile = { uri, anonymize ->
                    onSendFile(uri, reply, anonymize)
                    sent()
                },
                onSaveFile = onSaveFile,
                veil = veil,
                onUnveil = onUnveil,
                liveText = liveText,
                liveShown = liveShown,
                onLive = onLive,
                answering = reply,
                onAnswer = { asked -> answering = asked?.let { it.msgId to it.outgoing } },
                onOpenOnce = onOpenOnce,
                onSpendOnce = onSpendOnce,
                onDelete = onDelete,
                onEdit = onEdit,
                onReact = onReact,
                footer = footer,
                onBack = onBack,
                actions = actions,
                onSession = onSession,
                onOpenContact = onOpenDetails,
            )
        }
    }
}

/** Who a conversation is with, as its screen needs to know it: one person, or a group. */
internal class Talk(
    val id: String,
    val name: String,
    /** Someone who asked to be a contact and has no answer yet: nothing is done with what they wrote. */
    val isRequest: Boolean = false,
    val connected: Boolean = true,
    val group: Boolean = false,
    /** Who wrote a message that was not written here, as the user knows them. */
    val nameOf: (ChatMessage) -> String,
    /** In a group, what the user calls the member with this id. */
    val memberName: (String) -> String = { it },
)

/** What can be done in a conversation besides writing words and deleting them. */
internal class Abilities(
    val reply: Boolean,
    val react: Boolean,
    val edit: Boolean,
    val once: Boolean,
    val attach: Boolean,
    val voice: Boolean,
    val live: Boolean,
) {
    companion object {
        val ALL = Abilities(reply = true, react = true, edit = true, once = true, attach = true, voice = true, live = true)
        /** What a group can do so far: words that can be changed, answers to them, and an emoji on them. */
        val GROUP = Abilities(reply = true, react = true, edit = true, once = true, attach = true, voice = true, live = false)
    }
}

/** What stands at the top of a conversation: who it is with, how they are reached, how long messages stay. */
@Composable
internal fun ConversationTitle(avatar: String, connected: Boolean, state: String, timer: MessageTimer?, name: @Composable () -> Unit) {
    Avatar(avatar, connected = connected)
    Column {
        name()
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                state,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // Messages written here from now on will go: said where it shows.
            if (timer != null) {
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

/**
 * The conversation itself: who it is with, what was said, and where to write. The same for
 * one person and for a group. [footer], when there is one, takes the place of the field.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Conversation(
    talk: Talk,
    can: Abilities,
    title: @Composable () -> Unit,
    messages: List<ChatMessage>,
    media: MediaFiles,
    transfers: Map<String, Transfer>,
    newCaptureFile: () -> File,
    onExpectReturn: () -> Unit,
    onSend: (String, Once?) -> Unit,
    onCamera: () -> Unit,
    onVoice: (File, durationMs: Long, Once?) -> Unit,
    onPickMedia: (Uri, Once?) -> Unit,
    onPickFile: (Uri, anonymize: Boolean) -> Unit,
    onSaveFile: (Attachment, to: Uri) -> Unit,
    veil: Boolean,
    onUnveil: (ChatMessage) -> Unit,
    liveText: String?,
    liveShown: Boolean,
    onLive: (String) -> Unit,
    answering: Reply?,
    onAnswer: (Reply?) -> Unit,
    onOpenOnce: (ChatMessage) -> ChatMessage?,
    onSpendOnce: (ChatMessage) -> Unit,
    onDelete: (ChatMessage) -> Unit,
    onEdit: (ChatMessage, String) -> Boolean,
    onReact: (ChatMessage, emoji: String?) -> Unit,
    footer: (@Composable () -> Unit)?,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit,
    onSession: ((ttlMs: Long) -> Unit)?,
    onOpenContact: () -> Unit,
) {
    // The message whose words are being changed, if any: it is in the field until sent or given up.
    var editingId by rememberSaveable(talk.id) { mutableStateOf<String?>(null) }
    val editing = editingId?.let { id -> messages.firstOrNull { it.outgoing && it.id == id } }
    // The message of a group about which more is asked: who has yet to get it, who put what on it.
    var infoOf by remember { mutableStateOf<ChatMessage?>(null) }
    infoOf?.let { asked -> messages.firstOrNull { it.id == asked.id && it.outgoing == asked.outgoing } }?.let { message ->
        MessageInfo(message, talk, onDismiss = { infoOf = null })
    }
    // The picture or the film looked at over the whole screen, if any.
    var viewing by remember { mutableStateOf<Attachment?>(null) }
    viewing?.let { MediaViewer(media, it, onClose = { viewing = null }) }
    // The message that is looked at once, while it is: as it was when it was opened, since the
    // conversation no longer counts on what it says.
    var revealing by remember { mutableStateOf<ChatMessage?>(null) }
    revealing?.let { shown ->
        OnceViewer(media, shown, onClose = { revealing = null })
        // However it leaves the screen, what it says goes with it.
        DisposableEffect(shown.id) {
            onDispose {
                onSpendOnce(shown)
                shown.attachment?.let(Pictures::forget)
            }
        }
    }
    // The message whose file is being saved, from when the phone is asked where until it answers.
    val context = LocalContext.current
    val unnamed = stringResource(R.string.media_file)
    var saving by rememberSaveable { mutableStateOf<Pair<String, Boolean>?>(null) }
    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { to ->
        val asked = saving
        saving = null
        val attachment = messages.firstOrNull { asked != null && it.id == asked.first && it.outgoing == asked.second }?.attachment
        if (to != null && attachment != null) onSaveFile(attachment, to)
    }
    // What came with a message stays inside the app, where nothing else reads it. A copy of a
    // file is written elsewhere only when asked for, after saying what that means.
    var exporting by rememberSaveable { mutableStateOf<Pair<String, Boolean>?>(null) }
    exporting?.let { asked ->
        val attachment = messages.firstOrNull { it.id == asked.first && it.outgoing == asked.second }?.attachment
        if (attachment != null) {
            AlertDialog(
                onDismissRequest = { exporting = null },
                title = { Text(attachment.name.ifEmpty { unnamed }, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                text = { Text(stringResource(R.string.file_export_body)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            exporting = null
                            // Where to put the copy is the phone's to ask: under its name, wherever the user says.
                            saving = asked
                            onExpectReturn()
                            try {
                                saveAs.launch(attachment.name.ifEmpty { unnamed })
                            } catch (_: ActivityNotFoundException) {
                                saving = null
                                Toast.makeText(context, R.string.file_save_failed, Toast.LENGTH_LONG).show()
                            }
                        },
                        shapes = ButtonDefaults.shapes(),
                    ) { Text(stringResource(R.string.file_export)) }
                },
                dismissButton = {
                    TextButton(onClick = { exporting = null }, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.cancel))
                    }
                },
            )
        }
    }
    val scope = rememberCoroutineScope()
    val voice = remember(media) { VoicePlayer(media) }
    DisposableEffect(voice) { onDispose { voice.stop() } }
    val used = LocalUsed.current
    LaunchedEffect(voice.running) {
        while (voice.running) {
            used()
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
                        title()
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
                actions = actions,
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
            // What was just written, here or there, is what there is to read. A message that
            // goes leaves the list where it is: whoever deletes one is still reading there.
            val shown = remember { IntArray(1) }
            LaunchedEffect(messages.size) {
                val more = messages.size > shown[0]
                shown[0] = messages.size
                if (more) listState.animateScrollToItem(messages.lastIndex)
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
                    itemsIndexed(messages, key = { _, it -> (if (it.outgoing) "out-" else "in-") + it.id }) { index, message ->
                        val capture = message.capture
                        if (capture != null) {
                            CaptureLine(message, capture, talk.nameOf(message))
                        } else if (message.timerNote) {
                            TimerLine(message, talk.nameOf(message))
                        } else if (message.movedNote) {
                            Line(stringResource(R.string.moved_line, talk.nameOf(message)), message, onDelete = { onDelete(message) })
                        } else if (message.call != null) {
                            Line(callLine(message.outgoing, message.call), message, onDelete = { onDelete(message) })
                        } else if (message.deleted) {
                            Line(
                                if (message.outgoing) stringResource(R.string.deleted_line_own)
                                else stringResource(R.string.deleted_line, talk.nameOf(message)),
                                message,
                                onDelete = { onDelete(message) },
                            )
                        } else {
                            // Someone who only asked is told nothing: there, a message cannot be
                            // deleted for both, so it is not offered.
                            val answered = message.reply?.let { asked ->
                                messages.firstOrNull { it.id == asked.msgId && it.outgoing == asked.outgoing }
                            }
                            // Hidden until touched: nothing can be done with it before that.
                            val veiled = veil && message.hides && !message.seen
                            // In a group, who wrote it: said once for several in a row from the same person.
                            val before = messages.getOrNull(index - 1)
                            val named = talk.group && !message.outgoing &&
                                (before == null || before.isLine || before.outgoing || before.author != message.author)
                            Bubble(
                                message, talk.name, if (named) talk.nameOf(message) else null,
                                answered?.let(talk.nameOf).orEmpty(), media, voice,
                                onUnveil = if (veiled) ({ onUnveil(message) }) else null,
                                transfer = if (message.outgoing) transfers[Transfer.key(talk.id, message.id, true)] else null,
                                quoted = answered,
                                onJump = {
                                    val index = messages.indexOf(answered)
                                    if (index >= 0) scope.launch { listState.animateScrollToItem(index) }
                                },
                                onOpen = {
                                    if (it.kind == Attachment.Kind.FILE) {
                                        exporting = message.id to message.outgoing
                                    } else {
                                        viewing = it
                                    }
                                },
                                // Opened by whoever it was written to, and by a contact's reader alone.
                                onReveal = if (!talk.isRequest && !message.outgoing && message.once?.opened == false) {
                                    { revealing = onOpenOnce(message) }
                                } else {
                                    null
                                },
                                onReply = if (talk.isRequest || veiled || !can.reply) null else ({ onAnswer(Reply(message.id, message.outgoing)) }),
                                onDelete = if (talk.isRequest) null else ({ onDelete(message) }),
                                onEdit = if (talk.isRequest || !message.outgoing || !can.edit) null else ({ editingId = message.id }),
                                onReact = if (talk.isRequest || veiled || !can.react) null else ({ emoji -> onReact(message, emoji) }),
                                // In a group, where "delivered" and one emoji say too little.
                                onInfo = if (talk.group && (message.outgoing || message.reaction != null || message.reactions.isNotEmpty())) {
                                    { infoOf = message }
                                } else {
                                    null
                                },
                            )
                        }
                    }
                }
            }

            // What is arriving shows once it is all there: until then, only that it is on its way.
            transfers.values.filter { it.peerId == talk.id && !it.outgoing }.forEach { transfer ->
                Text(
                    stringResource(
                        when (transfer.kind) {
                            Attachment.Kind.IMAGE -> R.string.receiving_image
                            Attachment.Kind.VIDEO -> R.string.receiving_video
                            Attachment.Kind.AUDIO -> R.string.receiving_audio
                            Attachment.Kind.FILE -> R.string.receiving_file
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
            if (footer != null) {
                footer()
            } else {
                // What they are writing right now and show without sending: under the last message.
                if (liveText != null) LiveBubble(liveText)
                MessageInput(
                    onSend, newCaptureFile, onExpectReturn, onCamera, onVoice,
                    connected = talk.connected,
                    can = can,
                    liveShown = liveShown,
                    onLive = onLive,
                    onSession = onSession,
                    onPickMedia = onPickMedia,
                    onPickFile = onPickFile,
                    answered = answering?.let { asked -> messages.firstOrNull { it.id == asked.msgId && it.outgoing == asked.outgoing } },
                    peerName = answering?.let { asked ->
                        messages.firstOrNull { it.id == asked.msgId && it.outgoing == asked.outgoing }
                    }?.let(talk.nameOf) ?: talk.name,
                    onCancelAnswer = { onAnswer(null) },
                    editing = editing,
                    onEdit = { text ->
                        editingId = null
                        if (editing != null && !onEdit(editing, text)) Toast.makeText(context, R.string.edit_late, Toast.LENGTH_SHORT).show()
                    },
                    onCancelEdit = { editingId = null },
                )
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
    Line(what, message)
}

/**
 * A line in the middle of the conversation saying that how long messages stay was changed, to
 * what, and by whom. Like any line, it goes when messages written then do.
 */
@Composable
private fun TimerLine(message: ChatMessage, peerName: String) {
    val timer = message.timer
    Line(
        when {
            timer == null && message.outgoing -> stringResource(R.string.timer_note_off_own)
            timer == null -> stringResource(R.string.timer_note_off, peerName)
            message.outgoing -> stringResource(R.string.timer_note_own, timerSummary(timer))
            else -> stringResource(R.string.timer_note, peerName, timerSummary(timer))
        },
        message,
    )
}

/** What a line says and when, with the mark of what goes in time if it does. */
@Composable
internal fun Line(what: String, message: ChatMessage, onDelete: (() -> Unit)? = null) {
    val timeFormat = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    // Held, a line that can go asks first: it goes from this device alone, and nobody is told.
    var menuOpen by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Row(
            Modifier
                .fillMaxWidth()
                .then(if (onDelete == null) Modifier else Modifier.combinedClickable(onLongClick = { menuOpen = true }, onClick = {}))
                .padding(horizontal = 24.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.capture_line, what, timeFormat.format(Date(message.timestamp))),
                Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (message.timer != null) TimerMark(MaterialTheme.colorScheme.onSurfaceVariant, Modifier.size(12.dp))
        }
        if (onDelete != null) {
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.message_delete)) },
                    onClick = {
                        menuOpen = false
                        onDelete()
                    },
                )
            }
        }
    }
}

/** What a line says of a call that is over: how long it lasted, or why there was none. */
@Composable
private fun callLine(outgoing: Boolean, call: CallNote): String = when {
    call.lastedMs != null -> stringResource(R.string.call_line_lasted, clock(call.lastedMs))
    call.end == Call.End.UNSAFE -> stringResource(R.string.call_line_unsafe)
    call.end == Call.End.DECLINED -> stringResource(R.string.call_line_declined)
    !outgoing -> stringResource(R.string.call_line_missed)
    call.end == Call.End.BUSY -> stringResource(R.string.call_line_busy)
    call.end == Call.End.NO_ANSWER -> stringResource(R.string.call_line_no_answer)
    call.end == Call.End.LOST -> stringResource(R.string.call_line_lost)
    else -> stringResource(R.string.call_line_cancelled)
}

/** How much of an attachment has left or arrived, out of a hundred. */
private fun percent(transfer: Transfer): Int = (transfer.done * 100 / transfer.size.coerceAtLeast(1)).toInt().coerceIn(0, 100)

/** What stands in place of the message field for someone who is not a contact yet. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RequestBar(name: String, namesake: String?, onAccept: () -> Unit, onBlock: () -> Unit) {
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
        // Anyone can take any name: the key is what tells two people apart, and this one is new.
        if (namesake != null) {
            Text(
                stringResource(R.string.request_namesake, namesake),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.error,
            )
        }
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

/** A few words for a message where another one answers it: never more than it shows itself. */
@Composable
private fun excerpt(message: ChatMessage?): AnnotatedString {
    val attachment = message?.attachment
    return when {
        message == null -> AnnotatedString(stringResource(R.string.reply_gone))
        message.once != null -> AnnotatedString(stringResource(onceTitle(attachment?.kind)))
        attachment != null -> AnnotatedString(
            when (attachment.kind) {
                Attachment.Kind.IMAGE -> stringResource(R.string.media_image)
                Attachment.Kind.VIDEO -> stringResource(R.string.media_video)
                Attachment.Kind.AUDIO -> stringResource(R.string.media_audio)
                Attachment.Kind.FILE -> attachment.name.ifEmpty { stringResource(R.string.media_file) }
            }
        )
        else -> remember(message.text) { withEmojis(message.text.take(EXCERPT_LENGTH)) }
    }
}

private const val EXCERPT_LENGTH = 200

/** The message another one answers, above it in its bubble: who wrote it, and a few words of it. */
@Composable
private fun Quote(quoted: ChatMessage?, peerName: String, content: Color, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(content.copy(alpha = 0.12f))
            .clickable(enabled = quoted != null, onClickLabel = stringResource(R.string.reply_show), onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        if (quoted != null) {
            Text(
                if (quoted.outgoing) stringResource(R.string.reply_self) else peerName,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = content,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            excerpt(quoted),
            style = MaterialTheme.typography.bodyMedium,
            color = content.copy(alpha = 0.85f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** About a message of a group: who has yet to get it if it was written here, and who put what on it. */
@Composable
private fun MessageInfo(message: ChatMessage, talk: Talk, onDismiss: () -> Unit) {
    val you = stringResource(R.string.group_you)
    val put = listOfNotNull(message.reaction?.let { you to it }) + message.reactions.map { (member, emoji) -> talk.memberName(member) to emoji }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.message_info)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (message.outgoing) {
                    Text(
                        if (message.waiting.isEmpty()) {
                            stringResource(R.string.info_received_all)
                        } else {
                            stringResource(R.string.info_waiting, message.waiting.map(talk.memberName).sorted().joinToString(", "))
                        }
                    )
                }
                for ((name, emoji) in put) Text(remember(name, emoji) { withEmojis("$emoji  $name") })
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

/** What stands in a bubble in place of a message that is looked at once: what it is, never what it says. */
@Composable
private fun OnceRow(message: ChatMessage, once: Once, content: Color, canOpen: Boolean) {
    val detail = when {
        !message.outgoing && once.opened -> stringResource(R.string.once_opened)
        !message.outgoing && canOpen -> stringResource(R.string.once_tap)
        else -> null
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OnceMark(content.copy(alpha = if (once.opened) 0.6f else 1f), Modifier.size(28.dp))
        Column {
            Text(stringResource(onceTitle(message.attachment?.kind)), style = MaterialTheme.typography.bodyLarge, color = content)
            if (detail != null) Text(detail, style = MaterialTheme.typography.labelMedium, color = content.copy(alpha = 0.75f))
            // Known before it is opened: whether it was taken for this, or was already on the phone.
            message.attachment?.takeIf { it.shows }?.let {
                Text(sourceLabel(it), style = MaterialTheme.typography.labelMedium, color = content.copy(alpha = 0.75f))
            }
        }
    }
}

/**
 * One message. Held down, it offers an emoji to put on it, to be answered, copied or, with
 * [onDelete], deleted, which always means for both sides; pulled to the right, it is answered.
 * A picture or a film opens when touched, see [onOpen]; one that is looked at once stays closed
 * until touched, see [onReveal].
 *
 * @param transfer how far its attachment is on its way out, while it is.
 * @param quoted the message it answers, when it answers one that is still there.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun Bubble(
    message: ChatMessage,
    peerName: String,
    /** Who wrote it, where that has to be said: above the first of theirs in a row, in a group. */
    author: String?,
    quotedName: String,
    media: MediaFiles,
    voice: VoicePlayer,
    onUnveil: (() -> Unit)?,
    transfer: Transfer?,
    quoted: ChatMessage?,
    onJump: () -> Unit,
    onOpen: (Attachment) -> Unit,
    onReveal: (() -> Unit)?,
    onReply: (() -> Unit)?,
    onDelete: (() -> Unit)?,
    onEdit: (() -> Unit)?,
    onReact: ((emoji: String?) -> Unit)?,
    onInfo: (() -> Unit)? = null,
) {
    val attachment = message.attachment
    val once = message.once
    // A picture or a film fills its bubble; words, a voice and what is looked at once sit inside it.
    val visual = once == null && attachment != null && attachment.shows
    val context = LocalContext.current
    var menuOpen by remember { mutableStateOf(false) }
    var confirmingDelete by rememberSaveable { mutableStateOf(false) }
    // Any emoji, for when none of the few offered at hand will do.
    var pickingReaction by remember { mutableStateOf(false) }
    if (pickingReaction && onReact != null) {
        ModalBottomSheet(onDismissRequest = { pickingReaction = false }) {
            EmojiPanel(
                onPick = {
                    pickingReaction = false
                    onReact(it)
                },
            )
        }
    }
    if (confirmingDelete && onDelete != null) {
        AlertDialog(
            onDismissRequest = { confirmingDelete = false },
            title = { Text(stringResource(R.string.message_delete_title)) },
            text = {
                Text(
                    if (message.outgoing) stringResource(R.string.message_delete_body, peerName)
                    else stringResource(R.string.message_delete_body_theirs)
                )
            },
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
        ChatMessage.Status.DELIVERED ->
            true to stringResource(if (once?.opened == true) R.string.once_opened else R.string.status_delivered)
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
            if (message.edited || message.unedited != null) {
                Text(stringResource(R.string.message_edited), style = MaterialTheme.typography.labelSmall, color = color, maxLines = 1)
            }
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

    // Pulled to the right far enough and let go, it is the message the next one answers.
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val answer by rememberUpdatedState(onReply)
    val reach = with(LocalDensity.current) { REPLY_PULL.toPx() }
    var pulled by remember { mutableFloatStateOf(0f) }
    val pull = if (onReply == null) Modifier else Modifier.pointerInput(message.id, message.outgoing) {
        var far = false
        fun letGo() {
            scope.launch { animate(pulled, 0f) { value, _ -> pulled = value } }
        }
        detectHorizontalDragGestures(
            onDragStart = { far = false },
            onDragEnd = {
                if (pulled >= reach) answer?.invoke()
                letGo()
            },
            onDragCancel = ::letGo,
        ) { change, amount ->
            change.consume()
            pulled = (pulled + amount).coerceIn(0f, reach * 1.3f)
            // Felt under the finger where letting go starts to count.
            if (pulled >= reach && !far) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            far = pulled >= reach
        }
    }
    Box(Modifier.fillMaxWidth().then(pull)) {
        Icon(
            MediaIcons.Reply,
            contentDescription = null,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 6.dp)
                .size(22.dp)
                .graphicsLayer {
                    val shown = (pulled / reach).coerceIn(0f, 1f)
                    alpha = shown
                    scaleX = 0.6f + 0.4f * shown
                    scaleY = 0.6f + 0.4f * shown
                },
            tint = MaterialTheme.colorScheme.primary,
        )
    Column(
        Modifier
            .fillMaxWidth()
            .offset { IntOffset(pulled.roundToInt(), 0) },
        horizontalAlignment = if (message.outgoing) Alignment.End else Alignment.Start,
    ) {
        if (author != null) {
            Text(
                author,
                Modifier.padding(start = 12.dp, top = 6.dp, bottom = 2.dp),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            Modifier
                .widthIn(max = 300.dp)
                .clip(shape)
                .background(container)
                .combinedClickable(
                    onLongClickLabel = stringResource(R.string.message_actions),
                    onLongClick = { if (onUnveil == null) menuOpen = true },
                    onClick = {
                        if (onUnveil != null) {
                            onUnveil()
                        } else if (once != null) {
                            onReveal?.invoke()
                        } else if (attachment != null && (visual || attachment.kind == Attachment.Kind.FILE)) {
                            onOpen(attachment)
                        }
                    },
                )
        ) {
            // What it says can be copied when it shows: not what is looked at once.
            val copies = attachment == null && once == null
            DropdownMenu(
                expanded = menuOpen && (copies || onReply != null || onDelete != null || onReact != null || onInfo != null),
                onDismissRequest = { menuOpen = false },
            ) {
                if (onReact != null) {
                    Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        for (emoji in QUICK_REACTIONS) {
                            // The one already put there is marked, and touching it takes it off.
                            val chosen = emoji == message.reaction
                            Box(
                                Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(if (chosen) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                                    .clickable(
                                        onClickLabel = stringResource(if (chosen) R.string.reaction_remove else R.string.reaction_add),
                                        role = Role.Button,
                                    ) {
                                        menuOpen = false
                                        onReact(if (chosen) null else emoji)
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(remember(emoji) { withEmojis(emoji) }, fontSize = 22.sp)
                            }
                        }
                        Box(
                            Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .clickable(role = Role.Button) {
                                    menuOpen = false
                                    pickingReaction = true
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Filled.Add,
                                contentDescription = stringResource(R.string.reaction_more),
                                modifier = Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                }
                if (onReply != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.message_reply)) },
                        onClick = {
                            menuOpen = false
                            onReply()
                        },
                    )
                }
                // Only for a moment after it was written: looked at when the menu opens.
                if (onEdit != null && message.canEditAt(System.currentTimeMillis())) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.message_edit)) },
                        onClick = {
                            menuOpen = false
                            onEdit()
                        },
                    )
                }
                if (copies) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.message_copy)) },
                        onClick = {
                            menuOpen = false
                            Clip.copy(context, message.text)
                        },
                    )
                }
                if (onInfo != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.message_info)) },
                        onClick = {
                            menuOpen = false
                            onInfo()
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
            // Hidden until touched: blurred where the phone can blur, not drawn at all where it
            // cannot, and in both cases said to nothing that reads the screen.
            Column(
                if (onUnveil == null) {
                    Modifier
                } else {
                    Modifier
                        .clearAndSetSemantics {}
                        .then(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Modifier.blur(VEIL_BLUR) else Modifier.alpha(0f))
                }
            ) {
                val answers = message.reply != null
                if (answers) {
                    Quote(
                        quoted, quotedName, content,
                        Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = if (visual) 8.dp else 0.dp),
                        onJump,
                    )
                }
                if (visual && attachment != null) {
                    Box {
                        Thumbnail(media, attachment)
                        Text(
                            sourceLabel(attachment),
                            Modifier
                                .align(Alignment.TopEnd)
                                .padding(8.dp)
                                .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                        )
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
                    Column(Modifier.padding(start = 16.dp, end = 14.dp, top = if (answers) 6.dp else 10.dp, bottom = 8.dp)) {
                        if (once != null) {
                            OnceRow(message, once, content, canOpen = onReveal != null)
                        } else if (attachment == null) {
                            Text(
                                remember(message.text) { withEmojis(message.text) },
                                style = MaterialTheme.typography.bodyLarge,
                                color = content,
                            )
                        } else if (attachment.kind == Attachment.Kind.FILE) {
                            FileRow(attachment, content)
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
            if (onUnveil != null) {
                // Over all of it: what is underneath, a voice to play or a file to open, is out of reach.
                val label = stringResource(R.string.veil_hidden)
                Box(
                    Modifier
                        .matchParentSize()
                        .clickable(onClickLabel = label, role = Role.Button, onClick = onUnveil)
                        .semantics { contentDescription = label },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        MediaIcons.Eye,
                        contentDescription = null,
                        modifier = Modifier
                            .size(28.dp)
                            .background(container.copy(alpha = 0.85f), CircleShape)
                            .padding(4.dp),
                        tint = content,
                    )
                }
            }
        }
        if (message.reaction != null || message.peerReaction != null || message.reactions.isNotEmpty()) {
            // Over the lower edge of the bubble, as if pinned to it.
            Reactions(
                message.reaction, listOfNotNull(message.peerReaction) + message.reactions.values, onReact,
                Modifier
                    .padding(horizontal = 12.dp)
                    .offset(y = (-6).dp),
            )
        }
    }
    }
}

/**
 * What the people of a conversation put on a message: each emoji once, with how many of them
 * chose it when several did. Touched, an emoji becomes one's own, or stops being it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Reactions(own: String?, theirs: List<String>, onReact: ((emoji: String?) -> Unit)?, modifier: Modifier) {
    FlowRow(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (emoji in (theirs + listOfNotNull(own)).distinct()) {
            val mine = emoji == own
            val count = theirs.count { it == emoji } + if (mine) 1 else 0
            val shape = RoundedCornerShape(14.dp)
            Surface(
                modifier = Modifier
                    .clip(shape)
                    .clickable(
                        enabled = onReact != null,
                        onClickLabel = stringResource(if (mine) R.string.reaction_remove else R.string.reaction_add),
                        role = Role.Button,
                    ) { onReact?.invoke(if (mine) null else emoji) },
                shape = shape,
                color = if (mine) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.5.dp, if (mine) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.background),
            ) {
                Row(
                    Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(remember(emoji) { withEmojis(emoji) }, fontSize = 15.sp)
                    if (count > 1) {
                        Text(
                            count.toString(),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (mine) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/**
 * A picture or a film chosen among those of the phone, shown once more before it leaves: this
 * is where it is said whether it is to be looked at once.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PickedMedia(uri: Uri, onSend: (Once?) -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val film = remember(uri) { Imports.type(context, uri).startsWith("video/") }
    val preview by produceState<Bitmap?>(null, uri) { value = withContext(Dispatchers.IO) { Imports.preview(context, uri) } }
    var onceChoice by rememberSaveable(uri) { mutableIntStateOf(ONCE_OFF) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(if (film) R.string.media_send_video else R.string.media_send_image)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                preview?.let {
                    Image(
                        it.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp)
                            .clip(RoundedCornerShape(16.dp)),
                        contentScale = ContentScale.Fit,
                    )
                }
                OnceChooser(onceChoice, { onceChoice = it })
            }
        },
        confirmButton = {
            TextButton(onClick = { onSend(onceOf(onceChoice)) }, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.send))
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/**
 * The file that was chosen, shown once more before it leaves: what it looks like when that can
 * be shown, its name and size, and whether it leaves cleaned and under a name that says nothing.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PickedFile(uri: Uri, onSend: (anonymize: Boolean) -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val described = remember(uri) { Imports.describe(context, uri) }
    val name = described.name.ifEmpty { stringResource(R.string.media_file) }
    val tooLarge = (described.size ?: 0) > Attachment.MAX_BYTES
    val preview by produceState<Bitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) {
            if (!tooLarge && Imports.hasPreview(Imports.type(context, uri))) Imports.preview(context, uri) else null
        }
    }
    var anonymize by rememberSaveable(uri) { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(if (tooLarge) R.string.file_too_large_title else R.string.file_send_title)) },
        text = {
            if (tooLarge) {
                val label = described.size?.let { "$name (${Formatter.formatShortFileSize(context, it)})" } ?: name
                Text(stringResource(R.string.file_too_large, label, Formatter.formatShortFileSize(context, Attachment.MAX_BYTES)))
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    preview?.let {
                        Image(
                            it.asImageBitmap(),
                            contentDescription = null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 240.dp)
                                .clip(RoundedCornerShape(16.dp)),
                            contentScale = ContentScale.Fit,
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(MediaIcons.File, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Column(Modifier.weight(1f)) {
                            Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurface)
                            described.size?.let {
                                Text(Formatter.formatShortFileSize(context, it), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .toggleable(anonymize, role = Role.Checkbox) { anonymize = it },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Checkbox(checked = anonymize, onCheckedChange = null, modifier = Modifier.padding(start = 2.dp))
                        Column(Modifier.padding(vertical = 6.dp)) {
                            Text(stringResource(R.string.file_anonymize), color = MaterialTheme.colorScheme.onSurface)
                            Text(stringResource(R.string.file_anonymize_help), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (!tooLarge) {
                TextButton(onClick = { onSend(anonymize) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.send)) }
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/**
 * What the other side is writing right now and shows without sending: on this screen only, in
 * no conversation and kept nowhere. The end of it is what shows when it is long.
 */
@Composable
private fun LiveBubble(text: String) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = Color.Transparent,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.widthIn(max = 300.dp),
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                Text(
                    stringResource(R.string.live_title),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    remember(text) { withEmojis(text) },
                    Modifier
                        .heightIn(max = 160.dp)
                        .verticalScroll(rememberScrollState(), reverseScrolling = true),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
    }
}

/** Whether it is something to look at, which the app shows: a picture or a film. */
private val Attachment.shows: Boolean get() = kind == Attachment.Kind.IMAGE || kind == Attachment.Kind.VIDEO

/** Where a picture or a film came from, as whoever sent it says: taken in the app, or already on the phone. */
@Composable
private fun sourceLabel(attachment: Attachment): String =
    stringResource(if (attachment.imported) R.string.source_phone else R.string.source_app)

/** A file in its bubble: what it is called and how large it is. It stays in the app unless a copy is asked for. */
@Composable
private fun FileRow(attachment: Attachment, content: Color) {
    val context = LocalContext.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(
            Modifier
                .size(40.dp)
                .background(content.copy(alpha = 0.14f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(MediaIcons.File, contentDescription = null, tint = content, modifier = Modifier.size(22.dp))
        }
        Column {
            Text(
                attachment.name.ifEmpty { stringResource(R.string.media_file) },
                style = MaterialTheme.typography.bodyLarge,
                color = content,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                stringResource(R.string.file_kept, Formatter.formatShortFileSize(context, attachment.size)),
                style = MaterialTheme.typography.labelMedium,
                color = content.copy(alpha = 0.75f),
            )
        }
    }
}

/** How far a message is pulled to the right before letting go answers it. */
private val REPLY_PULL = 64.dp

/** Held down for less than this, the microphone was only touched. */
private const val HOLD_MS = 400L

/** How far to the left the finger slides, from where it came down, to give a recording up. */
private val GIVE_UP_PULL = 72.dp

/** How much what is hidden until touched is blurred: nothing of it reads, picture or words. */
private val VEIL_BLUR = 24.dp

/** The emojis offered at hand when a message is held down: heart, thumbs up and down, joy, surprise, tears. */
private val QUICK_REACTIONS = listOf("\u2764\uFE0F", "\uD83D\uDC4D", "\uD83D\uDC4E", "\uD83D\uDE02", "\uD83D\uDE2E", "\uD83D\uDE22")

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun MessageInput(
    onSend: (String, Once?) -> Unit,
    newCaptureFile: () -> File,
    onExpectReturn: () -> Unit,
    onCamera: () -> Unit,
    onVoice: (File, durationMs: Long, Once?) -> Unit,
    connected: Boolean,
    can: Abilities,
    liveShown: Boolean,
    onLive: (String) -> Unit,
    onSession: ((ttlMs: Long) -> Unit)?,
    onPickMedia: (Uri, Once?) -> Unit,
    onPickFile: (Uri, anonymize: Boolean) -> Unit,
    answered: ChatMessage?,
    peerName: String,
    onCancelAnswer: () -> Unit,
    editing: ChatMessage?,
    onEdit: (String) -> Unit,
    onCancelEdit: () -> Unit,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    // Whether the words or the voice about to leave are looked at once: asked by holding the
    // arrow down, or beside it while a voice is recorded. Back to not, once they left.
    var onceChoice by rememberSaveable { mutableIntStateOf(ONCE_OFF) }
    // What can be sent besides words, and how: behind one button.
    var attachOpen by remember { mutableStateOf(false) }
    // A live session is about to be asked for: how long what is said in it stays.
    var sessionOpen by remember { mutableStateOf(false) }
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
    // Held down, the microphone records for as long as it is held: let go, what was said can
    // be listened to, then sent or not; slid to the left first, nothing is left of it. Only
    // touched, it goes on recording by itself, with the bar that ends it.
    var held by remember { mutableStateOf(false) }
    var givingUp by remember { mutableStateOf(false) }
    val press by rememberUpdatedState<() -> Boolean>({
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            onExpectReturn()
            askMicrophone.launch(Manifest.permission.RECORD_AUDIO)
            false
        } else {
            record()
            (recorder != null).also { started ->
                if (started) {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    held = true
                }
            }
        }
    })
    val letGo by rememberUpdatedState<(Boolean, Boolean, Boolean) -> Unit>({ lifted, away, touched ->
        val made = recorder
        held = false
        givingUp = false
        // Taken away rather than let go, or only touched: it goes on, for the bar to decide.
        if (made != null && lifted && (away || !touched)) {
            // Stopped, it stays for the bar to play it and to send it or not.
            if (away || made.stop() == 0L) {
                recorder = null
                made.cancel()
                if (!away) Toast.makeText(context, R.string.voice_empty, Toast.LENGTH_SHORT).show()
                onceChoice = ONCE_OFF
            }
        }
    })
    val used = LocalUsed.current

    // A picture or a film among those the phone holds: the phone shows them, and hands over the one chosen.
    // Shown again before it leaves, which is also where it is said whether it is looked at once.
    var pendingMedia by rememberSaveable { mutableStateOf<Uri?>(null) }
    val pickMedia = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) pendingMedia = uri
    }
    pendingMedia?.let { uri ->
        PickedMedia(
            uri,
            onSend = { once ->
                pendingMedia = null
                onPickMedia(uri, once)
            },
            onCancel = { pendingMedia = null },
        )
    }
    // A file of any sort: shown once more before it leaves, cleaned unless told not to.
    var pendingFile by rememberSaveable { mutableStateOf<Uri?>(null) }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) pendingFile = uri
    }
    pendingFile?.let { uri ->
        PickedFile(
            uri,
            onSend = { anonymize ->
                pendingFile = null
                onPickFile(uri, anonymize)
            },
            onCancel = { pendingFile = null },
        )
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

    // Live: what is written shows on the other side as it is typed, and is never sent. It is
    // only ever on a screen: off theirs as soon as this one is left, erased, or out of sight.
    var live by rememberSaveable { mutableStateOf(false) }
    var returns by remember { mutableIntStateOf(0) }
    val showLive by rememberUpdatedState(onLive)
    LaunchedEffect(live && connected, draft.text, returns) { showLive(if (live && connected) draft.text else "") }
    DisposableEffect(Unit) { onDispose { showLive("") } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { showLive("") }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { returns++ }
    // Writing with the keyboard touches nothing of the app: said here, for the lock.
    LaunchedEffect(draft.text) { used() }
    // The message being changed is in the field as it was written, ready to be written over.
    LaunchedEffect(editing?.id) {
        if (editing != null) draft = TextFieldValue(editing.text, TextRange(editing.text.length))
    }
    fun stopLive() {
        live = false
        draft = TextFieldValue()
    }

    Column {
    if (live) {
        ComposeNote(
            title = stringResource(R.string.live_title),
            text = AnnotatedString(
                when {
                    !connected -> stringResource(R.string.live_offline)
                    liveShown && draft.text.isNotEmpty() -> stringResource(R.string.live_seen, peerName)
                    else -> stringResource(R.string.live_help)
                }
            ),
            closeLabel = stringResource(R.string.live_stop),
            onClose = ::stopLive,
        )
    }
    // What the next message answers, and whether it is looked at once: said above where it is written.
    if (answered != null) {
        ComposeNote(
            title = stringResource(R.string.reply_to, if (answered.outgoing) stringResource(R.string.reply_self) else peerName),
            text = excerpt(answered),
            closeLabel = stringResource(R.string.reply_cancel),
            onClose = onCancelAnswer,
        )
    }
    if (editing != null) {
        ComposeNote(
            title = stringResource(R.string.edit_title),
            text = excerpt(editing),
            closeLabel = stringResource(R.string.edit_cancel),
            onClose = {
                onCancelEdit()
                draft = TextFieldValue()
            },
        )
    }
    if (onceChoice != ONCE_OFF && editing == null) OnceBar(onCancel = { onceChoice = ONCE_OFF })
    if (sessionOpen && onSession != null) {
        ModalBottomSheet(onDismissRequest = { sessionOpen = false }) {
            Column(
                Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(stringResource(R.string.session_pick), style = MaterialTheme.typography.titleMedium)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (ttl in LiveSession.TTLS) {
                        FilledTonalButton(
                            onClick = {
                                sessionOpen = false
                                onSession(ttl)
                            },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 4.dp),
                        ) { Text(sessionTime(ttl), maxLines = 1) }
                    }
                }
            }
        }
    }
    if (attachOpen) {
        ModalBottomSheet(onDismissRequest = { attachOpen = false }) {
            Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 28.dp)) {
                Row(Modifier.fillMaxWidth()) {
                    AttachTile(
                        stringResource(R.string.attach_camera),
                        Modifier.weight(1f),
                        onClick = {
                            attachOpen = false
                            emojiOpen = false
                            onCamera()
                        },
                    ) { Icon(MediaIcons.Camera, contentDescription = null, tint = it) }
                    AttachTile(
                        stringResource(R.string.attach_voice),
                        Modifier.weight(1f),
                        onClick = {
                            attachOpen = false
                            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                record()
                            } else {
                                onExpectReturn()
                                askMicrophone.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                    ) { Icon(MediaIcons.Mic, contentDescription = null, tint = it) }
                    AttachTile(
                        stringResource(R.string.attach_gallery),
                        Modifier.weight(1f),
                        onClick = {
                            attachOpen = false
                            onExpectReturn()
                            try {
                                pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                            } catch (_: ActivityNotFoundException) {
                                Toast.makeText(context, R.string.import_failed, Toast.LENGTH_LONG).show()
                            }
                        },
                    ) { Icon(MediaIcons.Image, contentDescription = null, tint = it) }
                }
                Row(Modifier.fillMaxWidth()) {
                    AttachTile(
                        stringResource(R.string.attach_file),
                        Modifier.weight(1f),
                        onClick = {
                            attachOpen = false
                            onExpectReturn()
                            try {
                                pickFile.launch(arrayOf("*/*"))
                            } catch (_: ActivityNotFoundException) {
                                Toast.makeText(context, R.string.import_failed, Toast.LENGTH_LONG).show()
                            }
                        },
                    ) { Icon(MediaIcons.File, contentDescription = null, tint = it) }
                    AttachTile(
                        stringResource(R.string.attach_live),
                        Modifier.weight(1f),
                        onClick = {
                            attachOpen = false
                            if (live) {
                                stopLive()
                            } else if (!connected) {
                                // Nothing waits for later: there is nobody to show it to.
                                Toast.makeText(context, R.string.live_needs_link, Toast.LENGTH_SHORT).show()
                            } else {
                                live = true
                                onceChoice = ONCE_OFF
                                emojiOpen = false
                                focus.requestFocus()
                                keyboard?.show()
                            }
                        },
                    ) { Icon(MediaIcons.Eye, contentDescription = null, tint = it) }
                    if (onSession != null) {
                        AttachTile(
                            stringResource(R.string.attach_session),
                            Modifier.weight(1f),
                            onClick = {
                                attachOpen = false
                                if (connected) {
                                    keyboard?.hide()
                                    sessionOpen = true
                                } else {
                                    // Nothing waits for later: there is nobody to be in it with.
                                    Toast.makeText(context, R.string.live_needs_link, Toast.LENGTH_SHORT).show()
                                }
                            },
                        ) { Icon(MediaIcons.Bolt, contentDescription = null, tint = it) }
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
    val recording = recorder
    if (recording != null && !held) {
        RecordingBar(
            recording,
            onSend = {
                val durationMs = recording.stop()
                recorder = null
                if (durationMs > 0) {
                    onVoice(recording.file, durationMs, onceOf(onceChoice))
                } else {
                    recording.cancel()
                    Toast.makeText(context, R.string.voice_empty, Toast.LENGTH_SHORT).show()
                }
                onceChoice = ONCE_OFF
            },
            onCancel = {
                recording.cancel()
                recorder = null
                onceChoice = ONCE_OFF
            },
            onEmpty = {
                recording.cancel()
                recorder = null
                onceChoice = ONCE_OFF
                Toast.makeText(context, R.string.voice_empty, Toast.LENGTH_SHORT).show()
            },
            once = onceChoice != ONCE_OFF,
            onToggleOnce = { onceChoice = if (onceChoice == ONCE_OFF) ONCE_UNTIL_CLOSED else ONCE_OFF },
        )
    } else {
    if (recording != null) HeldLine(recording, givingUp, onEnd = { held = false })
    Row(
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
            // No more than can leave in one message.
            onValueChange = { draft = if (it.text.length > P2pNode.MAX_TEXT) it.copy(text = it.text.take(P2pNode.MAX_TEXT)) else it },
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
        // A picture, a film, a file or a voice in place of words.
        if (can.attach) {
            IconButton(
                onClick = {
                    keyboard?.hide()
                    attachOpen = true
                },
                modifier = Modifier.size(44.dp),
            ) {
                Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.attach_open))
            }
        }
        // Live, there is nothing to send: what is written is already where it goes.
        if ((draft.text.isNotBlank() || !can.voice) && !live) {
            // Touched, it sends. Held down, it makes what is written a message looked at once,
            // or an ordinary one again: the arrow changes colour, and the choice shows above.
            val armed = onceChoice != ONCE_OFF && editing == null
            Box(
                Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(if (armed) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary)
                    .combinedClickable(
                        role = Role.Button,
                        onLongClickLabel = stringResource(if (armed) R.string.once_cancel else R.string.once_chip),
                        onLongClick = {
                            // What is already there is not made one to be looked at once.
                            if (editing == null && can.once) {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                onceChoice = if (armed) ONCE_OFF else ONCE_UNTIL_CLOSED
                            }
                        },
                        onClick = {
                            if (draft.text.isNotBlank()) {
                                if (editing != null) onEdit(draft.text) else onSend(draft.text, onceOf(onceChoice))
                                draft = TextFieldValue()
                                onceChoice = ONCE_OFF
                            }
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.Send,
                    contentDescription = stringResource(R.string.send),
                    tint = if (armed) MaterialTheme.colorScheme.onTertiary else MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(20.dp),
                )
            }
        } else if (!live) {
            // Nothing written: in place of the arrow, the microphone.
            val label = stringResource(R.string.voice_hold)
            val reach = with(LocalDensity.current) { GIVE_UP_PULL.toPx() }
            Box(
                Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(if (held) MaterialTheme.colorScheme.primary else Color.Transparent)
                    .semantics {
                        contentDescription = label
                        role = Role.Button
                        // For who cannot hold it down: as if only touched.
                        onClick {
                            if (press()) letGo(false, false, true)
                            true
                        }
                    }
                    .pointerInput(reach) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            if (!press()) return@awaitEachGesture
                            var lifted = false
                            var away = false
                            var heldMs = 0L
                            try {
                                while (true) {
                                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                    away = down.position.x - change.position.x > reach
                                    givingUp = away
                                    heldMs = change.uptimeMillis - down.uptimeMillis
                                    if (!change.pressed) {
                                        lifted = true
                                        break
                                    }
                                    change.consume()
                                }
                            } finally {
                                letGo(lifted, away, heldMs < HOLD_MS)
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    MediaIcons.Mic,
                    contentDescription = null,
                    tint = if (held) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    }
    // The emojis stay where they are while the microphone is held: nothing moves under the finger.
    if (emojiOpen && (recording == null || held)) {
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

/** A line above where messages are written, about the one that is next to leave; closed, it no longer holds. */
@Composable
private fun ComposeNote(title: String, text: AnnotatedString, closeLabel: String, onClose: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 4.dp, top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onClose, modifier = Modifier.size(40.dp)) {
            Icon(Icons.Filled.Close, contentDescription = closeLabel, modifier = Modifier.size(18.dp))
        }
    }
}

/** One of the things behind the button next to the field: a round mark, and its name under it. */
@Composable
private fun AttachTile(label: String, modifier: Modifier = Modifier, onClick: () -> Unit, mark: @Composable (Color) -> Unit) {
    val container = MaterialTheme.colorScheme.secondaryContainer
    val content = MaterialTheme.colorScheme.onSecondaryContainer
    Column(
        modifier
            .clip(RoundedCornerShape(24.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier
                .size(64.dp)
                .background(container, CircleShape),
            contentAlignment = Alignment.Center,
        ) { mark(content) }
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Above the field while the next message is to be looked at once: that it is, and a way out. */
@Composable
private fun OnceBar(onCancel: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 4.dp, top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OnceMark(MaterialTheme.colorScheme.primary, Modifier.size(20.dp))
        Text(
            stringResource(R.string.once_chip),
            Modifier.weight(1f),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
        )
        IconButton(onClick = onCancel, modifier = Modifier.size(40.dp)) {
            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.once_cancel), modifier = Modifier.size(18.dp))
        }
    }
}
