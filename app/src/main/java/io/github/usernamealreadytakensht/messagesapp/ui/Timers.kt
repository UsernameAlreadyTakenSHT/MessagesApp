package io.github.usernamealreadytakensht.messagesapp.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.usernamealreadytakensht.messagesapp.R
import io.github.usernamealreadytakensht.messagesapp.p2p.MessageTimer
import io.github.usernamealreadytakensht.messagesapp.p2p.Retention

private const val MINUTE = 60_000L
private const val HOUR = 60 * MINUTE
private const val DAY = 24 * HOUR

/** The times offered for a message to stay, see [MessageTimer]. */
private val TIMER_CHOICES = listOf(30_000L, 5 * MINUTE, HOUR, 8 * HOUR, DAY, 7 * DAY, 28 * DAY)

/** The ages offered past which a message is no longer kept on this device. */
internal val KEEP_AGES = listOf(DAY, 7 * DAY, 30 * DAY, 90 * DAY, 365 * DAY)

/** How many messages a conversation can be told to keep. */
internal val KEEP_COUNTS = listOf(100, 500, 1000, 5000)

/** A length of time in words, in the largest unit that says it exactly: "5 minutes", "1 week". */
@Composable
internal fun durationLabel(ms: Long): String {
    val seconds = ms / 1000
    val units = listOf(
        365 * 86_400L to R.plurals.duration_years,
        7 * 86_400L to R.plurals.duration_weeks,
        86_400L to R.plurals.duration_days,
        3_600L to R.plurals.duration_hours,
        60L to R.plurals.duration_minutes,
    )
    val (unit, name) = units.firstOrNull { (unit, _) -> seconds >= unit && seconds % unit == 0L }
        ?: (1L to R.plurals.duration_seconds)
    val count = (seconds / unit).toInt()
    return pluralStringResource(name, count, count)
}

/** A small stopwatch: the mark of a message that will go, and of a conversation where they do. */
@Composable
internal fun TimerMark(color: Color, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.timer_mark)
    Canvas(modifier.semantics { contentDescription = label }) {
        val line = size.minDimension / 9
        val radius = size.minDimension * 0.36f
        val middle = Offset(size.width / 2, size.height * 0.58f)
        drawCircle(color, radius, middle, style = Stroke(line))
        // The hand, then the button on top.
        drawLine(color, middle, middle + Offset(radius * 0.45f, -radius * 0.45f), line, StrokeCap.Round)
        val top = size.height * 0.07f
        drawLine(color, Offset(middle.x - radius * 0.4f, top), Offset(middle.x + radius * 0.4f, top), line, StrokeCap.Round)
    }
}

/** The times a message can be given to stay, and what they are counted from. */
@Composable
internal fun TimerChoice(timer: MessageTimer?, onSetTimer: (MessageTimer?) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = timer == null,
            onClick = { onSetTimer(null) },
            label = { Text(stringResource(R.string.timer_off)) },
        )
        // A time chosen by a contact on another version still shows as the one in use.
        for (ms in (TIMER_CHOICES + listOfNotNull(timer?.ms)).distinct().sorted()) {
            FilterChip(
                selected = timer?.ms == ms,
                onClick = { onSetTimer(MessageTimer(ms, timer?.afterSeen == true)) },
                label = { Text(durationLabel(ms)) },
            )
        }
    }
    if (timer != null) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = !timer.afterSeen,
                onClick = { onSetTimer(timer.copy(afterSeen = false)) },
                label = { Text(stringResource(R.string.timer_after_sent)) },
            )
            FilterChip(
                selected = timer.afterSeen,
                onClick = { onSetTimer(timer.copy(afterSeen = true)) },
                label = { Text(stringResource(R.string.timer_after_seen)) },
            )
        }
    }
}

/** What a timer does, in a sentence. */
@Composable
internal fun timerHelp(timer: MessageTimer?): String = when {
    timer == null -> stringResource(R.string.timer_help_off)
    timer.afterSeen -> stringResource(R.string.timer_help_seen, durationLabel(timer.ms))
    else -> stringResource(R.string.timer_help_sent, durationLabel(timer.ms))
}

/**
 * Where the two people of a conversation choose how long their messages stay: for how long,
 * and counted from what. One choice for both, which either can change.
 */
@Composable
internal fun TimerCard(peerName: String, timer: MessageTimer?, onSetTimer: (MessageTimer?) -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.timer_title), style = MaterialTheme.typography.titleMedium)
            TimerChoice(timer, onSetTimer)
            Text(
                timerHelp(timer) + " " + stringResource(R.string.timer_help_shared, peerName),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Whether [wanted] would delete, now or sooner, what [current] keeps. */
internal fun Retention.isStricterThan(current: Retention) =
    (maxAgeMs ?: Long.MAX_VALUE) < (current.maxAgeMs ?: Long.MAX_VALUE) ||
        (maxCount ?: Int.MAX_VALUE) < (current.maxCount ?: Int.MAX_VALUE)

/** What a rule keeps, in a few words: "nothing older than 1 week, the last 500 messages". */
@Composable
internal fun keepSummary(retention: Retention): String = listOfNotNull(
    retention.maxAgeMs?.let { stringResource(R.string.keep_summary_age, durationLabel(it)) },
    retention.maxCount?.let { stringResource(R.string.keep_summary_count, it) },
).ifEmpty { listOf(stringResource(R.string.keep_summary_all)) }.joinToString(", ")

/** Asks before a rule that deletes is applied: what it takes is gone for good. */
@Composable
internal fun KeepConfirmDialog(wanted: Retention, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.history_confirm_title)) },
        text = {
            Text(
                listOfNotNull(
                    wanted.maxAgeMs?.let { stringResource(R.string.history_confirm_age, durationLabel(it)) },
                    wanted.maxCount?.let { stringResource(R.string.history_confirm_count, it) },
                    stringResource(R.string.history_confirm_body),
                ).joinToString(" ")
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text(stringResource(R.string.message_delete)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * What this device keeps of one conversation: what it keeps of the others, [usual], or a rule
 * of its own. Nobody else is told, and nobody else's copy is touched.
 */
@Composable
internal fun KeepCard(retention: Retention?, usual: Retention, onSet: (Retention?) -> Unit) {
    // What was just picked and would delete messages, until the user says yes or no.
    var asked by remember { mutableStateOf<Retention?>(null) }
    var askedOwn by remember { mutableStateOf(false) }
    fun choose(wanted: Retention?) {
        if ((wanted ?: usual).isStricterThan(retention ?: usual)) {
            asked = wanted ?: usual
            askedOwn = wanted != null
        } else {
            onSet(wanted)
        }
    }
    asked?.let { wanted ->
        KeepConfirmDialog(
            wanted,
            onConfirm = {
                asked = null
                onSet(if (askedOwn) wanted else null)
            },
            onDismiss = { asked = null },
        )
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.keep_title), style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = retention == null,
                    onClick = { choose(null) },
                    label = { Text(stringResource(R.string.keep_usual)) },
                )
                FilterChip(
                    selected = retention != null,
                    // Starts from what applied so far: nothing goes until something stricter is picked.
                    onClick = { if (retention == null) onSet(usual) },
                    label = { Text(stringResource(R.string.keep_own)) },
                )
            }
            if (retention != null) {
                Text(stringResource(R.string.history_age), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = retention.maxAgeMs == null,
                        onClick = { choose(retention.copy(maxAgeMs = null)) },
                        label = { Text(stringResource(R.string.history_forever)) },
                    )
                    for (age in (KEEP_AGES + listOfNotNull(retention.maxAgeMs)).distinct().sorted()) {
                        FilterChip(
                            selected = retention.maxAgeMs == age,
                            onClick = { choose(retention.copy(maxAgeMs = age)) },
                            label = { Text(durationLabel(age)) },
                        )
                    }
                }
                Text(stringResource(R.string.keep_count), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = retention.maxCount == null,
                        onClick = { choose(retention.copy(maxCount = null)) },
                        label = { Text(stringResource(R.string.history_all)) },
                    )
                    for (count in (KEEP_COUNTS + listOfNotNull(retention.maxCount)).distinct().sorted()) {
                        FilterChip(
                            selected = retention.maxCount == count,
                            onClick = { choose(retention.copy(maxCount = count)) },
                            label = { Text(stringResource(R.string.keep_last_short, count)) },
                        )
                    }
                }
            }
            Text(
                if (retention == null) stringResource(R.string.keep_help_usual, keepSummary(usual))
                else stringResource(R.string.keep_help_own, keepSummary(retention)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
