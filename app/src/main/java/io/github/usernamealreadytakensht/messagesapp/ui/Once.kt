package io.github.usernamealreadytakensht.messagesapp.ui

import androidx.compose.foundation.horizontalScroll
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

/** To be looked at once, for as long as its reader leaves it open. */
internal const val ONCE_UNTIL_CLOSED = 0

/** How long it can stay open, once it is to be looked at once: until closed, or this many seconds. */
internal val ONCE_TIMES = listOf(ONCE_UNTIL_CLOSED, 5, 10, 20, 30)

internal fun onceOf(choice: Int): Once? = when {
    choice < 0 -> null
    choice == 0 -> Once()
    else -> Once(choice * 1000L)
}

/** What a message that is looked at once is called, by what it carries. */
internal fun onceTitle(kind: Attachment.Kind?): Int = when (kind) {
    Attachment.Kind.IMAGE -> R.string.once_image
    Attachment.Kind.VIDEO -> R.string.once_video
    Attachment.Kind.AUDIO -> R.string.once_audio
    Attachment.Kind.FILE -> R.string.once_file
    null -> R.string.once_text
}

/** "View once" and for how long it stays open, as the user picked it. */
@Composable
internal fun onceChoiceLabel(choice: Int, long: Boolean = false): String = when {
    choice <= ONCE_UNTIL_CLOSED -> stringResource(if (long) R.string.once_chip else R.string.once_choice_closed)
    else -> stringResource(if (long) R.string.once_chip_timed else R.string.once_choice_seconds, choice)
}

/**
 * Asked about what was just taken or chosen, before it leaves: whether it is looked at once,
 * and only then for how long it stays open.
 */
@Composable
internal fun OnceChooser(choice: Int, onChoice: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilterChip(
            selected = choice != ONCE_OFF,
            onClick = { onChoice(if (choice == ONCE_OFF) ONCE_UNTIL_CLOSED else ONCE_OFF) },
            label = { Text(stringResource(R.string.once_chip)) },
            leadingIcon = { OnceMark(LocalContentColor.current, Modifier.size(18.dp)) },
        )
        if (choice != ONCE_OFF) {
            for (time in ONCE_TIMES) {
                FilterChip(selected = time == choice, onClick = { onChoice(time) }, label = { Text(onceChoiceLabel(time)) })
            }
        }
    }
}

/** The mark of what is looked at once: a one in a ring. */
@Composable
internal fun OnceMark(color: Color, modifier: Modifier = Modifier) {
    Box(modifier.border(1.5.dp, color, CircleShape), contentAlignment = Alignment.Center) {
        Text("1", color = color, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
    }
}

/**
 * A message that is looked at once, open over the whole screen: until closed, until the app
 * leaves the screen, or until its time runs out. It never shows in a screenshot or a
 * recording, whatever the option says. Whoever shows this takes what it says away when it
 * leaves the screen.
 */
@Composable
internal fun OnceViewer(media: MediaFiles, message: ChatMessage, onClose: () -> Unit) {
    val attachment = message.attachment
    // What takes time to hear or to watch is not cut short by a time shorter than itself.
    val totalMs = message.once?.visibleMs?.let { visible ->
        maxOf(visible, attachment?.takeIf { it.durationMs > 0 }?.let { it.durationMs + PLAYING_MARGIN_MS } ?: 0)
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
                Attachment.Kind.VIDEO -> FilmPlayer(media, attachment)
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
                    // It starts by itself: the time it has is counted from now.
                    LaunchedEffect(Unit) { voice.toggle(attachment) }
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

/** Past the end of a voice or a film, before it closes by itself. */
private const val PLAYING_MARGIN_MS = 2_000L
