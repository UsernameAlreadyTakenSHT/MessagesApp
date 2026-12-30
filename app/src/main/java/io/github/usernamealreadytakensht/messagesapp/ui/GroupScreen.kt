package io.github.usernamealreadytakensht.messagesapp.ui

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
import io.github.usernamealreadytakensht.messagesapp.p2p.LinkState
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
    onSend: (String) -> Unit,
    onDelete: (ChatMessage) -> Unit,
    onJoin: () -> Unit,
    onLeave: () -> Unit,
    onInvite: (Set<String>) -> Unit,
    onRemove: (String) -> Unit,
    onRename: (String) -> Unit,
    onBack: () -> Unit,
) {
    var membersOpen by rememberSaveable { mutableStateOf(false) }
    var held by remember { mutableStateOf<ChatMessage?>(null) }
    // The name the user gave a contact comes before the one the group knows them by.
    val known = remember(peers) { peers.associateBy { it.id } }
    val nameOf = { id: String -> known[id]?.takeIf { it.isContact }?.shownName ?: group.member(id)?.name ?: id.take(8) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
                title = {
                    Row(
                        Modifier.clickable { membersOpen = true },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Avatar(group.name, connected = false)
                        Column {
                            Text(group.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                pluralStringResource(R.plurals.group_members, group.members.size, group.members.size),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { membersOpen = true }) {
                        Icon(Icons.Filled.Info, contentDescription = stringResource(R.string.group_info))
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
            val list = rememberLazyListState()
            // What was just written, here or by someone else, is what there is to read. A message
            // that goes leaves the list where it is.
            val shown = remember { IntArray(1) }
            LaunchedEffect(messages.size) {
                val more = messages.size > shown[0]
                shown[0] = messages.size
                if (more) list.scrollToItem(messages.lastIndex)
            }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                state = list,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                itemsIndexed(messages, key = { _, message -> (if (message.outgoing) "o" else "i") + message.id }) { index, message ->
                    val author = message.author
                    if (message.deleted) {
                        val what = if (message.outgoing || author == null) {
                            stringResource(R.string.deleted_line_own)
                        } else {
                            stringResource(R.string.deleted_line, nameOf(author))
                        }
                        Line(what, message, onHold = { onDelete(message) })
                    } else {
                        // Named once for several in a row from the same person.
                        val before = messages.getOrNull(index - 1)
                        val named = author != null && (before == null || before.deleted || before.author != author)
                        GroupBubble(message, if (named && author != null) nameOf(author) else null, onHold = { held = message })
                    }
                }
            }
            if (group.joined) {
                GroupInput(onSend)
            } else {
                Invitation(nameOf(group.admin), onJoin = onJoin, onDecline = onLeave)
            }
        }
    }

    held?.let { message ->
        val context = LocalContext.current
        ModalBottomSheet(onDismissRequest = { held = null }) {
            Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.message_copy)) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable {
                        Clip.copy(context, message.text)
                        held = null
                    },
                )
                ListItem(
                    headlineContent = { Text(stringResource(R.string.message_delete), color = MaterialTheme.colorScheme.error) },
                    supportingContent = if (message.outgoing) null else {
                        { Text(stringResource(R.string.message_delete_body_theirs)) }
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable {
                        onDelete(message)
                        held = null
                    },
                )
            }
        }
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
            onLeave = {
                membersOpen = false
                onLeave()
            },
            onDismiss = { membersOpen = false },
        )
    }
}

@Composable
private fun GroupBubble(message: ChatMessage, author: String?, onHold: () -> Unit) {
    val timeFormat = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    val mine = message.outgoing
    // Round everywhere except the corner that points at whoever is speaking.
    val shape = if (mine) {
        RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 24.dp, bottomEnd = 6.dp)
    } else {
        RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 6.dp, bottomEnd = 24.dp)
    }
    val container = if (mine) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest
    val content = if (mine) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    val status = when (message.status) {
        ChatMessage.Status.SENDING -> stringResource(R.string.status_sending)
        ChatMessage.Status.SENT -> stringResource(R.string.status_sent)
        ChatMessage.Status.DELIVERED -> stringResource(R.string.status_delivered)
        else -> null
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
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
        Column(
            Modifier
                .widthIn(max = 300.dp)
                .clip(shape)
                .background(container)
                .combinedClickable(onLongClick = onHold, onClick = {})
                .padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.End,
        ) {
            Text(
                remember(message.text) { withEmojis(message.text) },
                Modifier.align(Alignment.Start),
                style = MaterialTheme.typography.bodyLarge,
                color = content,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                val faint = content.copy(alpha = 0.7f)
                Text(timeFormat.format(Date(message.timestamp)), style = MaterialTheme.typography.labelSmall, color = faint)
                if (message.encrypted == true) {
                    Icon(
                        Icons.Filled.Lock,
                        contentDescription = stringResource(R.string.message_encrypted),
                        modifier = Modifier.size(12.dp),
                        tint = faint,
                    )
                }
                if (mine && status != null) Text(status, style = MaterialTheme.typography.labelSmall, color = faint)
            }
        }
    }
}

@Composable
private fun GroupInput(onSend: (String) -> Unit) {
    var draft by rememberSaveable { mutableStateOf("") }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BasicTextField(
            value = draft,
            onValueChange = { draft = it.take(P2pNode.MAX_TEXT) },
            modifier = Modifier.weight(1f),
            visualTransformation = EmojiTransformation,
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
                    if (draft.isEmpty()) {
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
        FilledIconButton(
            onClick = {
                onSend(draft)
                draft = ""
            },
            enabled = draft.isNotBlank(),
        ) {
            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = stringResource(R.string.send))
        }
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
    onLeave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val own = group.admin == selfId
    var adding by rememberSaveable { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var leaving by rememberSaveable { mutableStateOf(false) }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    val linked = remember(peers) { peers.filter { it.state == LinkState.CONNECTED }.map { it.id }.toSet() }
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
            TextButton(onClick = { leaving = true }, modifier = Modifier.padding(horizontal = 8.dp)) {
                Text(
                    stringResource(if (own) R.string.group_delete else R.string.group_leave),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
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
