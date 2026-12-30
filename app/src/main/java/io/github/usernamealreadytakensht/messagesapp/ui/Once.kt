package io.github.usernamealreadytakensht.messagesapp.ui

import androidx.compose.material3.FilterChip
import androidx.compose.material3.LocalContentColor
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.usernamealreadytakensht.messagesapp.MediaFiles
import io.github.usernamealreadytakensht.messagesapp.R
import io.github.usernamealreadytakensht.messagesapp.p2p.Attachment
import io.github.usernamealreadytakensht.messagesapp.p2p.ChatMessage
import io.github.usernamealreadytakensht.messagesapp.p2p.Once
import kotlinx.coroutines.delay

/** How the next message leaves, as the user picks it: like any other. */
internal const val ONCE_OFF = -1

/** To be looked at once. */
internal const val ONCE_UNTIL_CLOSED = 0

internal fun onceOf(choice: Int): Once? = if (choice < 0) null else Once()

/** What a message that is looked at once is called, by what it carries. */
internal fun onceTitle(kind: Attachment.Kind?): Int = when (kind) {
    Attachment.Kind.IMAGE -> R.string.once_image
    Attachment.Kind.VIDEO -> R.string.once_video
    Attachment.Kind.AUDIO -> R.string.once_audio
    Attachment.Kind.FILE -> R.string.once_file
    null -> R.string.once_text
}

/** Asked about what was just taken or chosen, before it leaves: whether it is looked at once. */
@Composable
internal fun OnceChooser(choice: Int, onChoice: (Int) -> Unit, modifier: Modifier = Modifier) {
    FilterChip(
        selected = choice != ONCE_OFF,
        onClick = { onChoice(if (choice == ONCE_OFF) ONCE_UNTIL_CLOSED else ONCE_OFF) },
        label = { Text(stringResource(R.string.once_chip)) },
        leadingIcon = { OnceMark(LocalContentColor.current, Modifier.size(18.dp)) },
        modifier = modifier,
    )
}

/** The mark of what is looked at once: a one in a ring. */
@Composable
internal fun OnceMark(color: Color, modifier: Modifier = Modifier) {
    Box(modifier.border(1.5.dp, color, CircleShape), contentAlignment = Alignment.Center) {
        Text("1", color = color, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
    }
}

/**
 * A message that is looked at once, open over the whole screen: until closed, or until the
 * app leaves the screen. A voice or a film goes once it was played to its end, with no clock
 * on it; words and a picture after [READING_MS]. Nothing is left open for good on a phone
 * that never sleeps: a voice or a film that is stopped halfway goes in the end too, without
 * that being counted on screen. It never shows in a screenshot or a recording, whatever the
 * option says. Whoever shows this takes what it says away when it leaves the screen.
 */
@Composable
internal fun OnceViewer(media: MediaFiles, message: ChatMessage, onClose: () -> Unit) {
    val attachment = message.attachment
    val played = attachment?.kind == Attachment.Kind.AUDIO || attachment?.kind == Attachment.Kind.VIDEO
    val totalMs: Long? = if (played) null else READING_MS
    if (played) {
        // Of a length nobody told: it closes with the screen, like everything here.
        attachment?.durationMs?.takeIf { it > 0 }?.let { length ->
            LaunchedEffect(Unit) {
                delay(length * STOPPED_TIMES + STOPPED_MARGIN_MS)
                onClose()
            }
        }
    }
    var leftMs by remember { mutableLongStateOf(totalMs ?: 0) }
    if (totalMs != null) {
        LaunchedEffect(Unit) {
            val end = SystemClock.elapsedRealtime() + totalMs
            while (true) {
                leftMs = end - SystemClock.elapsedRealtime()
                if (leftMs <= 0) break
                delay(100)
            }
            onClose()
        }
    }
    // Left behind, it is closed: nobody finds it open on coming back.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { onClose() }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            securePolicy = SecureFlagPolicy.SecureOn,
        ),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            when (attachment?.kind) {
                null -> Text(
                    remember(message.text) { withEmojis(message.text) },
                    Modifier
                        .safeDrawingPadding()
                        .padding(horizontal = 24.dp, vertical = 72.dp)
                        .verticalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.titleLarge,
                    color = Color.White,
                )

                Attachment.Kind.IMAGE -> FullPicture(media, attachment)
                Attachment.Kind.VIDEO -> FilmPlayer(media, attachment, onEnded = onClose)
                Attachment.Kind.AUDIO -> {
                    val voice = remember { VoicePlayer(media) }
                    DisposableEffect(voice) { onDispose { voice.stop() } }
                    val used = LocalUsed.current
                    LaunchedEffect(voice.running) {
                        while (voice.running) {
                            used()
                            voice.tick()
                            delay(100)
                        }
                    }
                    // It starts by itself, and what was heard to its end is gone.
                    LaunchedEffect(Unit) { voice.toggle(attachment) }
                    LaunchedEffect(voice.ended) { if (voice.ended) onClose() }
                    VoiceRow(voice, attachment, Color.White)
                }

                // Not something the app sends this way, and nothing it can show: only what it is called.
                Attachment.Kind.FILE -> Text(
                    attachment.name.ifEmpty { stringResource(R.string.media_file) },
                    Modifier.padding(horizontal = 24.dp),
                    style = MaterialTheme.typography.titleLarge,
                    color = Color.White,
                )
            }
            Row(
                Modifier
                    .align(Alignment.TopStart)
                    .safeDrawingPadding()
                    .padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                IconButton(onClick = onClose, modifier = Modifier.background(Color.Black.copy(alpha = 0.4f), CircleShape)) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.close), tint = Color.White)
                }
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OnceMark(Color.White, Modifier.size(20.dp))
                        Text(stringResource(R.string.once_chip), color = Color.White, style = MaterialTheme.typography.labelLarge)
                    }
                    if (totalMs != null) {
                        Text(
                            stringResource(R.string.once_closes, ((leftMs + 999) / 1000).coerceAtLeast(0).toInt()),
                            color = Color.White.copy(alpha = 0.8f),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }
    }
}

/** A voice or a film left stopped closes after this many times its length, and this much more. */
private const val STOPPED_TIMES = 3
private const val STOPPED_MARGIN_MS = 60_000L

/** How long words or a picture stay open before they close by themselves. */
private const val READING_MS = 30_000L
