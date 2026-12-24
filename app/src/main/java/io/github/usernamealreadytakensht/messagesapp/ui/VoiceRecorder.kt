package io.github.usernamealreadytakensht.messagesapp.ui

import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.usernamealreadytakensht.messagesapp.R
import kotlinx.coroutines.delay
import java.io.File
import java.io.IOException

/**
 * Records a voice message from the microphone into [file], which is only there for as long as
 * it takes to be kept encrypted, or given up.
 */
internal class VoiceRecorder(context: Context, val file: File) {
    private val recorder: MediaRecorder =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
    private var startedAt = 0L
    private var lasted: Long? = null
    private var released = false

    /** How long it has been recording, or did record. */
    val elapsedMs: Long get() = lasted ?: if (startedAt == 0L) 0 else SystemClock.elapsedRealtime() - startedAt

    val stopped: Boolean get() = lasted != null

    /** False when the microphone cannot be had: nothing is recorded then, and nothing is left. */
    fun start(): Boolean {
        try {
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.OGG)
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
            recorder.setAudioChannels(1)
            recorder.setAudioSamplingRate(48_000)
            recorder.setAudioEncodingBitRate(32_000)
            recorder.setOutputFile(file)
            recorder.prepare()
            recorder.start()
            startedAt = SystemClock.elapsedRealtime()
            return true
        } catch (_: IOException) {
        } catch (_: RuntimeException) {
        }
        cancel()
        return false
    }

    /** Ends the recording, which stays in [file]. Returns how long it is; 0 when it is of no use. */
    fun stop(): Long {
        lasted?.let { return it }
        val length = elapsedMs
        val kept = try {
            recorder.stop()
            true
        } catch (_: RuntimeException) {
            // Stopped before anything was recorded.
            false
        }
        release()
        return (if (kept && file.length() > 0) length else 0L).also { lasted = it }
    }

    /** Ends the recording and leaves nothing of it. */
    fun cancel() {
        if (!stopped && startedAt != 0L) {
            try {
                recorder.stop()
            } catch (_: RuntimeException) {
            }
        }
        lasted = 0
        release()
        file.delete()
    }

    private fun release() {
        if (released) return
        released = true
        recorder.release()
    }

    companion object {
        /** A voice message is not longer than this: recording ends there by itself. */
        const val MAX_MS = 5 * 60_000L
    }
}

/**
 * What stands in place of the message field while a voice message is recorded: how long it is
 * so far, and whether to send it or to give it up.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun RecordingBar(
    recorder: VoiceRecorder,
    onSend: () -> Unit,
    onCancel: () -> Unit,
    once: Boolean,
    onToggleOnce: () -> Unit,
) {
    var elapsed by remember(recorder) { mutableLongStateOf(0L) }
    val used = LocalUsed.current
    LaunchedEffect(recorder) {
        while (true) {
            elapsed = recorder.elapsedMs
            if (!recorder.stopped) used()
            if (!recorder.stopped && elapsed >= VoiceRecorder.MAX_MS) recorder.stop()
            delay(200)
        }
    }
    // Off screen, Android cuts the microphone: what was said so far is kept, to send or not.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { recorder.stop() }

    val label = stringResource(if (once) R.string.once_cancel else R.string.once_chip)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        IconButton(onClick = onCancel, modifier = Modifier.size(44.dp)) {
            Icon(
                Icons.Filled.Delete,
                contentDescription = stringResource(R.string.voice_cancel),
                tint = MaterialTheme.colorScheme.error,
            )
        }
        Box(
            Modifier
                .size(10.dp)
                // Blinks for as long as it records.
                .alpha(if (recorder.stopped || elapsed / 600 % 2 == 0L) 1f else 0.25f)
                .background(MaterialTheme.colorScheme.error, CircleShape)
        )
        Text(clock(elapsed), style = MaterialTheme.typography.bodyLarge)
        Text(
            stringResource(if (recorder.stopped) R.string.voice_recorded else R.string.voice_recording),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.weight(1f))
        // Whether what is said leaves to be listened to once: for how long shows above, once it is on.
        IconToggleButton(
            checked = once,
            onCheckedChange = { onToggleOnce() },
            modifier = Modifier.size(44.dp),
            colors = IconButtonDefaults.iconToggleButtonColors(
                checkedContainerColor = MaterialTheme.colorScheme.tertiaryContainer,
                checkedContentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            ),
        ) {
            Box(Modifier.semantics { contentDescription = label }) { OnceMark(LocalContentColor.current, Modifier.size(24.dp)) }
        }
        FilledIconButton(onClick = onSend, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(44.dp)) {
            Icon(
                Icons.AutoMirrored.Filled.Send,
                contentDescription = stringResource(R.string.send),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/**
 * What shows above the field while a voice message is recorded with the microphone held down:
 * how long it is so far, and what letting go does. [onEnd] when it stopped by itself, at the
 * length a voice message may have or with the app out of sight: it is then to be sent or not.
 */
@Composable
internal fun HeldLine(recorder: VoiceRecorder, givingUp: Boolean, onEnd: () -> Unit) {
    var elapsed by remember(recorder) { mutableLongStateOf(0L) }
    val used = LocalUsed.current
    LaunchedEffect(recorder) {
        while (true) {
            elapsed = recorder.elapsedMs
            used()
            if (elapsed >= VoiceRecorder.MAX_MS) {
                recorder.stop()
                onEnd()
                break
            }
            delay(200)
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        recorder.stop()
        onEnd()
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 16.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier
                .size(10.dp)
                .alpha(if (elapsed / 600 % 2 == 0L) 1f else 0.25f)
                .background(MaterialTheme.colorScheme.error, CircleShape)
        )
        Text(clock(elapsed), style = MaterialTheme.typography.bodyLarge)
        Text(
            stringResource(if (givingUp) R.string.voice_release_cancel else R.string.voice_release),
            style = MaterialTheme.typography.bodyMedium,
            color = if (givingUp) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
