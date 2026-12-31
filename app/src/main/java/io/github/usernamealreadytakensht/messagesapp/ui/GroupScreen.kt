package io.github.usernamealreadytakensht.messagesapp.ui

import android.net.Uri
import io.github.usernamealreadytakensht.messagesapp.p2p.Attachment
import io.github.usernamealreadytakensht.messagesapp.p2p.MessageTimer
import io.github.usernamealreadytakensht.messagesapp.p2p.Once
import io.github.usernamealreadytakensht.messagesapp.p2p.Reply
import io.github.usernamealreadytakensht.messagesapp.MediaFiles
import io.github.usernamealreadytakensht.messagesapp.p2p.Transfer
import java.io.File
import io.github.usernamealreadytakensht.messagesapp.p2p.P2pNode
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.usernamealreadytakensht.messagesapp.R
import io.github.usernamealreadytakensht.messagesapp.p2p.ChatMessage
import io.github.usernamealreadytakensht.messagesapp.p2p.Group
import io.github.usernamealreadytakensht.messagesapp.p2p.Groups
import io.github.usernamealreadytakensht.messagesapp.p2p.Retention
import io.github.usernamealreadytakensht.messagesapp.p2p.PeerInfo
import java.text.DateFormat
import java.util.Date

/**
 * A group: what was written in it, by whom, and a field to write more; for someone who was
 * asked into it and has yet to answer, the question instead of the field.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun GroupScreen(
    group: Group,
    selfId: String,
    messages: List<ChatMessage>,
    peers: List<PeerInfo>,
    media: MediaFiles,
    transfers: Map<String, Transfer>,
    newCaptureFile: () -> File,
    onExpectReturn: () -> Unit,
    onSend: (String, Once?, Reply?) -> Unit,
    onSendPicture: (jpeg: ByteArray, width: Int, height: Int, Once?, Reply?) -> Unit,
    onSendRecording: (File, Attachment.Kind, durationMs: Long, Once?, Reply?) -> Unit,
    onSendFromPhone: (Uri, Once?, Reply?) -> Unit,
    onSendFile: (Uri, Reply?, anonymize: Boolean) -> Unit,
    onSaveFile: (Attachment, to: Uri) -> Unit,
    onOpenOnce: (ChatMessage) -> ChatMessage?,
    onSpendOnce: (ChatMessage) -> Unit,
    onDelete: (ChatMessage) -> Unit,
    onEdit: (ChatMessage, String) -> Boolean,
    onReact: (ChatMessage, String?) -> Unit,
    onJoin: () -> Unit,
    onLeave: () -> Unit,
    onInvite: (Set<String>) -> Unit,
    onRemove: (String) -> Unit,
    onRename: (String) -> Unit,
    onSetTimer: (MessageTimer?) -> Unit,
    usualVeil: Boolean,
    onSetVeil: (Boolean?) -> Unit,
    usualRetention: Retention,
    onSetRetention: (Retention?) -> Unit,
    onClear: () -> Unit,
    /** Who a link is up with, those of the group who are not contacts included. */
    linked: Set<String>,
    onUnveil: (ChatMessage) -> Unit,
    onBack: () -> Unit,
) {
    var membersOpen by rememberSaveable { mutableStateOf(false) }
    // The name the user gave a contact comes before the one the group knows them by.
    val known = remember(peers) { peers.associateBy { it.id } }
    val nameOf = { id: String -> known[id]?.takeIf { it.isContact }?.shownName ?: group.member(id)?.name ?: id.take(8) }
    val talk = Talk(group.id, group.name, group = true, nameOf = { message -> message.author?.let(nameOf) ?: group.name }, memberName = nameOf)

    Exchange(
        talk,
        Abilities.GROUP,
        {
            ConversationTitle(
                group.name, connected = false,
                state = pluralStringResource(R.plurals.group_members, group.members.size, group.members.size),
                timer = group.timer,
            ) {
                Text(group.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
        messages, onSend, media, transfers, newCaptureFile, onExpectReturn,
        onSendPicture = onSendPicture,
        onSendRecording = onSendRecording,
        onSendFromPhone = onSendFromPhone,
        onSendFile = onSendFile,
        onSaveFile = onSaveFile,
        veil = group.veil ?: usualVeil,
        onUnveil = onUnveil,
        liveText = null,
        liveShown = false,
        onLive = {},
        onOpenOnce = onOpenOnce,
        onSpendOnce = onSpendOnce,
        onDelete = onDelete,
        onEdit = onEdit,
        onReact = onReact,
        // Someone who was asked in answers first; writing comes after.
        footer = if (group.joined) null else ({ Invitation(nameOf(group.admin), onJoin = onJoin, onDecline = onLeave) }),
        onBack = onBack,
    ) {
        membersOpen = true
    }

    if (membersOpen) {
        Members(
            group = group,
            selfId = selfId,
            peers = peers,
            nameOf = nameOf,
            onInvite = onInvite,
            onRemove = onRemove,
            onRename = onRename,
            onSetTimer = onSetTimer,
            usualVeil = usualVeil,
            onSetVeil = onSetVeil,
            usualRetention = usualRetention,
            onSetRetention = onSetRetention,
            onClear = onClear,
            linked = linked,
            onLeave = {
                membersOpen = false
                onLeave()
            },
            onDismiss = { membersOpen = false },
        )
    }
}

/** What stands in place of the message field for someone who has yet to say yes or no. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Invitation(from: String, onJoin: () -> Unit, onDecline: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.group_invited, from), style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onDecline, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.group_decline)) }
            Button(onClick = onJoin, modifier = Modifier.weight(1f), shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.group_join))
            }
        }
    }
}

/** Who is in the group, and what whoever made it can change about that. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Members(
    group: Group,
    selfId: String,
    peers: List<PeerInfo>,
    nameOf: (String) -> String,
    onInvite: (Set<String>) -> Unit,
    onRemove: (String) -> Unit,
    onRename: (String) -> Unit,
    onSetTimer: (MessageTimer?) -> Unit,
    usualVeil: Boolean,
    onSetVeil: (Boolean?) -> Unit,
    usualRetention: Retention,
    onSetRetention: (Retention?) -> Unit,
    onClear: () -> Unit,
    linked: Set<String>,
    onLeave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val own = group.admin == selfId
    var adding by rememberSaveable { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var leaving by rememberSaveable { mutableStateOf(false) }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    var pickingVeil by rememberSaveable { mutableStateOf(false) }
    var clearing by rememberSaveable { mutableStateOf(false) }
    val room = Groups.MAX_MEMBERS - group.members.size
    val candidates = remember(peers, group) { peers.filter { it.isContact && group.member(it.id) == null } }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp)
        ) {
            Row(Modifier.padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    group.name,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (own) {
                    IconButton(onClick = { renaming = true }) {
                        Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.group_rename))
                    }
                }
            }
            for (member in group.members) {
                val self = member.id == selfId
                val name = if (self) stringResource(R.string.group_you) else nameOf(member.id)
                val role = when {
                    member.id == group.admin -> stringResource(R.string.group_admin)
                    !member.joined -> stringResource(R.string.group_member_invited)
                    else -> null
                }
                ListItem(
                    headlineContent = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = role?.let { { Text(it) } },
                    leadingContent = { Avatar(name, connected = self || member.id in linked) },
                    trailingContent = if (own && !self) {
                        {
                            IconButton(onClick = { removing = member.id }) {
                                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.group_remove))
                            }
                        }
                    } else {
                        null
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                )
            }
            if (own && room > 0 && candidates.isNotEmpty()) {
                TextButton(onClick = { adding = true }, modifier = Modifier.padding(horizontal = 8.dp)) {
                    Text(stringResource(R.string.group_add_members))
                }
            }
            // How long messages stay is whoever made the group's to choose, and everyone's to know.
            SettingsHeader(stringResource(R.string.timer_title))
            if (own) TimerRows(group.timer, onSetTimer)
            else SettingsRow(timerSummary(group.timer), summary = stringResource(R.string.group_timer_admin))
            // What this device keeps of the group and shows of it: its own business, for anyone in it.
            SettingsHeader(stringResource(R.string.keep_title))
            KeepPage(group.retention, usualRetention, onSetRetention)
            SettingsDivider()
            SettingsRow(
                stringResource(R.string.veil_title),
                summary = when (group.veil) {
                    null -> stringResource(R.string.keep_usual)
                    else -> stringResource(if (group.veil) R.string.veil_on else R.string.timer_off)
                },
            ) { pickingVeil = true }
            SettingsRow(stringResource(R.string.chat_clear), danger = true) { clearing = true }
            TextButton(onClick = { leaving = true }, modifier = Modifier.padding(horizontal = 8.dp)) {
                Text(
                    stringResource(if (own) R.string.group_delete else R.string.group_leave),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }

    if (pickingVeil) {
        val usual = stringResource(if (usualVeil) R.string.veil_on else R.string.timer_off)
        ChoiceDialog(
            title = stringResource(R.string.veil_title),
            options = listOf(
                0 to "${stringResource(R.string.keep_usual)} (${usual.lowercase()})",
                1 to stringResource(R.string.veil_on),
                2 to stringResource(R.string.timer_off),
            ),
            selected = when (group.veil) {
                null -> 0
                true -> 1
                false -> 2
            },
            onSelect = {
                onSetVeil(
                    when (it) {
                        1 -> true
                        2 -> false
                        else -> null
                    }
                )
            },
            onDismiss = { pickingVeil = false },
        )
    }
    if (clearing) {
        AlertDialog(
            onDismissRequest = { clearing = false },
            title = { Text(stringResource(R.string.chat_clear_title)) },
            text = { Text(stringResource(R.string.group_clear_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        clearing = false
                        onClear()
                    },
                ) { Text(stringResource(R.string.chat_clear_confirm), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { clearing = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (adding) {
        GroupDialog(
            title = stringResource(R.string.group_add_members),
            confirm = stringResource(R.string.add),
            named = false,
            contacts = candidates,
            room = room,
            onConfirm = { _, ids ->
                onInvite(ids)
                adding = false
            },
            onDismiss = { adding = false },
        )
    }
    if (renaming) {
        var name by rememberSaveable { mutableStateOf(group.name) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text(stringResource(R.string.group_rename)) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(Groups.MAX_NAME_LENGTH) },
                    label = { Text(stringResource(R.string.group_name)) },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRename(name)
                        renaming = false
                    },
                    enabled = name.isNotBlank(),
                ) { Text(stringResource(R.string.save)) }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    removing?.let { memberId ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.group_remove_title, nameOf(memberId))) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRemove(memberId)
                        removing = null
                    },
                ) { Text(stringResource(R.string.group_remove), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (leaving) {
        AlertDialog(
            onDismissRequest = { leaving = false },
            title = { Text(stringResource(if (own) R.string.group_delete_title else R.string.group_leave_title, group.name)) },
            text = { Text(stringResource(if (own) R.string.group_delete_body else R.string.contact_remove_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        leaving = false
                        onLeave()
                    },
                ) {
                    Text(
                        stringResource(if (own) R.string.contact_remove_confirm else R.string.group_leave_confirm),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = { TextButton(onClick = { leaving = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/**
 * Picks contacts for a group, at most [room] of them; with [named], asks for its name too.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun GroupDialog(
    title: String,
    confirm: String,
    named: Boolean,
    contacts: List<PeerInfo>,
    room: Int,
    onConfirm: (name: String, ids: Set<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    var picked by rememberSaveable { mutableStateOf(listOf<String>()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (named) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it.take(Groups.MAX_NAME_LENGTH) },
                        label = { Text(stringResource(R.string.group_name)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    )
                }
                if (contacts.isEmpty()) Text(stringResource(R.string.group_no_contacts))
                for (contact in contacts) {
                    val on = contact.id in picked
                    val free = on || picked.size < room
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .toggleable(
                                value = on,
                                enabled = free,
                                role = Role.Checkbox,
                                onValueChange = { picked = if (it) picked + contact.id else picked - contact.id },
                            )
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = on, onCheckedChange = null, enabled = free)
                        Text(
                            contact.shownName,
                            Modifier.padding(start = 12.dp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(name, picked.toSet()) },
                shapes = ButtonDefaults.shapes(),
                enabled = picked.isNotEmpty() && (!named || name.isNotBlank()),
            ) {
                Text(confirm)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
