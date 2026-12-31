package io.github.usernamealreadytakensht.messagesapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.usernamealreadytakensht.messagesapp.R
import io.github.usernamealreadytakensht.messagesapp.p2p.LiveSession
import io.github.usernamealreadytakensht.messagesapp.p2p.P2pNode
import kotlinx.coroutines.delay

/** How long the way a session ended stays on screen before it goes by itself. */
private const val OVER_MS = 4_000L

/** How long what is said in a session stays, in a word or two. */
@Composable
internal fun sessionTime(ms: Long): String =
    if (ms < 60_000) stringResource(R.string.session_seconds, (ms / 1000).toInt())
    else stringResource(R.string.session_minutes, (ms / 60_000).toInt())

/**
 * A live session, in place of everything else for as long as it is on: what the two say,
 * each thing with the time it has left, and where to write. Nothing of it is anywhere but
 * here and in memory, what is being written included.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SessionScreen(session: LiveSession, name: String, onSay: (String) -> Unit, onClose: () -> Unit) {
    // Not what Android keeps of a screen to bring it back later: that can end up on disk.
    var draft by remember { mutableStateOf(TextFieldValue()) }
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(500)
            value = System.currentTimeMillis()
        }
    }
    val open = session.state == LiveSession.State.OPEN
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            stringResource(R.string.session_state, sessionTime(session.ttlMs)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.session_close))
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
            if (session.said.isEmpty()) {
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (open) stringResource(R.string.session_empty)
                        else stringResource(R.string.session_waiting, name),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                val listState = rememberLazyListState()
                // What was just said, here or there, is what there is to read.
                LaunchedEffect(session.said.last().id) { listState.animateScrollToItem(session.said.lastIndex) }
                LazyColumn(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.Bottom),
                ) {
                    items(session.said, key = { it.id }) { said -> SaidBubble(said, leftMs = said.goesAt - now) }
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                BasicTextField(
                    value = draft,
                    onValueChange = { draft = if (it.text.length > P2pNode.MAX_TEXT) it.copy(text = it.text.take(P2pNode.MAX_TEXT)) else it },
                    modifier = Modifier.weight(1f),
                    enabled = open,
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
                FilledIconButton(
                    onClick = {
                        val text = draft.text.trim()
                        if (text.isNotEmpty()) {
                            onSay(text)
                            draft = TextFieldValue()
                        }
                    },
                    enabled = open && draft.text.isNotBlank(),
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = stringResource(R.string.send))
                }
            }
        }
    }
}

/** One thing said in a session, with the time it has left. Not to be selected, hence not copied. */
@Composable
private fun SaidBubble(said: LiveSession.Said, leftMs: Long) {
    Box(Modifier.fillMaxWidth(), contentAlignment = if (said.outgoing) Alignment.CenterEnd else Alignment.CenterStart) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = if (said.outgoing) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.widthIn(max = 320.dp),
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Text(withEmojis(said.text), style = MaterialTheme.typography.bodyLarge)
                Text(
                    clock(leftMs, up = true),
                    Modifier.align(Alignment.End),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Above every page: a live session someone asks this device into, to join or not, and how
 * the last one ended. Nothing rings and nothing is notified. [top] when no other bar is
 * above it, and the top of the screen is its own.
 */
@Composable
internal fun SessionBar(
    session: LiveSession,
    name: String,
    top: Boolean,
    onJoin: () -> Unit,
    onClose: () -> Unit,
) {
    val close by rememberUpdatedState(onClose)
    if (session.isOver) {
        LaunchedEffect(session.id) {
            delay(OVER_MS)
            close()
        }
    }
    val sides = if (top) WindowInsetsSides.Top + WindowInsetsSides.Horizontal else WindowInsetsSides.Horizontal
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
        Row(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(sides))
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    when (session.end) {
                        null -> stringResource(R.string.session_state, sessionTime(session.ttlMs))
                        LiveSession.End.CLOSED -> stringResource(R.string.session_ended)
                        LiveSession.End.DECLINED -> stringResource(R.string.session_declined)
                        LiveSession.End.BUSY -> stringResource(R.string.session_busy)
                        LiveSession.End.NO_ANSWER -> stringResource(R.string.session_no_answer)
                        LiveSession.End.LOST -> stringResource(R.string.session_lost)
                        LiveSession.End.UNREACHABLE -> stringResource(R.string.call_unreachable)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (session.isOver) {
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.close)) }
            } else {
                TextButton(onClick = onClose) { Text(stringResource(R.string.call_decline)) }
                Button(onClick = onJoin) { Text(stringResource(R.string.session_join)) }
            }
        }
    }
}
