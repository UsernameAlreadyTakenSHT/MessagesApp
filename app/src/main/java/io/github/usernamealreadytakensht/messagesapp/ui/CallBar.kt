package io.github.usernamealreadytakensht.messagesapp.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.usernamealreadytakensht.messagesapp.R
import io.github.usernamealreadytakensht.messagesapp.p2p.Call
import kotlinx.coroutines.delay

/** How long the way a call ended stays on screen before it goes by itself. */
private const val OVER_MS = 4_000L

/**
 * The app, with the call there is above it, whatever page is open. Nothing rings and nothing
 * is notified: a call is asked for and answered here, by two who are in the app.
 */
@Composable
internal fun CallHost(
    call: Call?,
    name: String,
    muted: Boolean,
    loud: Boolean,
    onAnswer: () -> Unit,
    onEnd: () -> Unit,
    onDismiss: () -> Unit,
    onMuted: (Boolean) -> Unit,
    onLoud: (Boolean) -> Unit,
    onOpen: () -> Unit,
    extra: (@Composable (top: Boolean) -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        if (call != null) CallBar(call, name, muted, loud, onAnswer, onEnd, onDismiss, onMuted, onLoud, onOpen)
        // Another bar under that of the call, or in its place: the first one has the top of the screen.
        if (extra != null) extra(call == null)
        // A bar took the top of the screen: what is under it starts right below.
        val covered = call != null || extra != null
        val top = if (covered) Modifier.consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)) else Modifier
        Box(Modifier.weight(1f).fillMaxWidth().then(top)) { content() }
    }
}

@Composable
private fun CallBar(
    call: Call,
    name: String,
    muted: Boolean,
    loud: Boolean,
    onAnswer: () -> Unit,
    onEnd: () -> Unit,
    onDismiss: () -> Unit,
    onMuted: (Boolean) -> Unit,
    onLoud: (Boolean) -> Unit,
    onOpen: () -> Unit,
) {
    val dismiss by rememberUpdatedState(onDismiss)
    if (call.isOver) {
        LaunchedEffect(call.id) {
            delay(OVER_MS)
            dismiss()
        }
    } else {
        // The screen that shows the call does not go dark while it is on.
        val view = LocalView.current
        DisposableEffect(view) {
            view.keepScreenOn = true
            onDispose { view.keepScreenOn = false }
        }
    }
    Surface(color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
        Column(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Column(
                    Modifier
                        .weight(1f)
                        .clip(MaterialTheme.shapes.small)
                        .clickable(onClick = onOpen),
                ) {
                    Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(callState(call), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                when {
                    call.isOver -> IconButton(onClick = onDismiss) {
                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.close))
                    }
                    call.state == Call.State.RINGING && !call.outgoing -> {
                        HangUp(R.string.call_decline, onEnd)
                        FilledIconButton(onClick = onAnswer) {
                            Icon(Icons.Filled.Call, contentDescription = stringResource(R.string.call_answer))
                        }
                    }
                    call.state == Call.State.OPEN -> {
                        FilledTonalIconToggleButton(checked = muted, onCheckedChange = onMuted) {
                            Icon(if (muted) MediaIcons.MicOff else MediaIcons.Mic, contentDescription = stringResource(R.string.call_mute))
                        }
                        FilledTonalIconToggleButton(checked = loud, onCheckedChange = onLoud) {
                            Icon(MediaIcons.Speaker, contentDescription = stringResource(R.string.call_speaker))
                        }
                        HangUp(R.string.call_hang_up, onEnd)
                    }
                    else -> HangUp(R.string.call_hang_up, onEnd)
                }
            }
            // What the two read to each other: the same on both screens, or someone sits between.
            val code = call.code
            if (call.state == Call.State.OPEN && code != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(14.dp))
                    Text(code, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(stringResource(R.string.call_code_hint), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun HangUp(label: Int, onClick: () -> Unit) {
    FilledIconButton(
        onClick = onClick,
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
        ),
    ) {
        Icon(Icons.Filled.Call, contentDescription = stringResource(label), modifier = Modifier.rotate(135f))
    }
}

/** Where a call is at, in a few words. */
@Composable
private fun callState(call: Call): String = when (call.state) {
    Call.State.RINGING -> stringResource(if (call.outgoing) R.string.call_outgoing else R.string.call_incoming)
    Call.State.ANSWERED -> stringResource(R.string.call_connecting)
    Call.State.OPEN -> {
        val started = call.startedAt ?: System.currentTimeMillis()
        val lasted by produceState(0L, started) {
            while (true) {
                value = System.currentTimeMillis() - started
                delay(1_000)
            }
        }
        clock(lasted)
    }
    Call.State.OVER -> stringResource(
        when (call.end) {
            Call.End.DECLINED -> R.string.call_line_declined
            Call.End.BUSY -> R.string.call_line_busy
            Call.End.NO_ANSWER -> R.string.call_line_no_answer
            Call.End.MISSED -> R.string.call_line_missed
            Call.End.LOST -> R.string.call_line_lost
            Call.End.UNREACHABLE -> R.string.call_unreachable
            Call.End.UNSAFE -> R.string.call_line_unsafe
            Call.End.HUNG_UP, null -> R.string.call_ended
        },
    )
}
