package io.github.usernamealreadytakensht.messagesapp.ui

import androidx.compose.foundation.background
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.usernamealreadytakensht.messagesapp.R
import io.github.usernamealreadytakensht.messagesapp.p2p.ChatMessage
import io.github.usernamealreadytakensht.messagesapp.p2p.LinkState
import io.github.usernamealreadytakensht.messagesapp.p2p.PeerInfo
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
    onSetVerified: (Boolean) -> Unit,
    onRemove: () -> Unit,
    onBack: () -> Unit,
) {
    var contactOpen by rememberSaveable { mutableStateOf(false) }
    if (contactOpen) {
        ContactSheet(peer, onSetVerified, onRemove, onDismiss = { contactOpen = false })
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
                            ) { contactOpen = true }
                            .padding(end = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Avatar(peer.name, connected = peer.state == LinkState.CONNECTED)
                        Column {
                            PeerName(peer, MaterialTheme.typography.titleMedium)
                            Text(
                                stateLabel(peer, torOn, relayOnline),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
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
                        Bubble(message)
                    }
                }
            }

            MessageInput(onSend)
        }
    }
}

@Composable
private fun Bubble(message: ChatMessage) {
    val timeFormat = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    val time = timeFormat.format(Date(message.timestamp))
    // What stands after the time, if anything; without a time, the status alone.
    val (showTime, status) = when (message.status) {
        ChatMessage.Status.SENDING -> false to stringResource(R.string.status_sending)
        ChatMessage.Status.SENT -> true to stringResource(R.string.status_sent)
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

    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = if (message.outgoing) Alignment.End else Alignment.Start,
    ) {
        Box(
            Modifier
                .widthIn(max = 300.dp)
                .background(
                    if (message.outgoing) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.surfaceContainerHighest,
                    shape,
                )
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            Text(
                message.text,
                style = MaterialTheme.typography.bodyLarge,
                color = if (message.outgoing) MaterialTheme.colorScheme.onPrimary
                else MaterialTheme.colorScheme.onSurface,
            )
        }
        val footerColor = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outline
        Row(
            Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (showTime) Text(time, style = MaterialTheme.typography.labelSmall, color = footerColor)
            if (locked) {
                Icon(
                    Icons.Filled.Lock,
                    contentDescription = stringResource(R.string.message_encrypted),
                    modifier = Modifier.size(12.dp),
                    tint = footerColor,
                )
            } else if (showTime && status != null) {
                Text("·", style = MaterialTheme.typography.labelSmall, color = footerColor)
            }
            if (status != null) Text(status, style = MaterialTheme.typography.labelSmall, color = footerColor)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MessageInput(onSend: (String) -> Unit) {
    var draft by rememberSaveable { mutableStateOf("") }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            modifier = Modifier.weight(1f),
            placeholder = { Text(stringResource(R.string.message_hint)) },
            shape = RoundedCornerShape(28.dp),
            maxLines = 5,
        )
        FilledIconButton(
            onClick = {
                onSend(draft)
                draft = ""
            },
            shapes = IconButtonDefaults.shapes(),
            enabled = draft.isNotBlank(),
            modifier = Modifier.size(56.dp),
        ) {
            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = stringResource(R.string.send))
        }
    }
}
