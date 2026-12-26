package io.github.usernamealreadytakensht.messagesapp.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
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
import io.github.usernamealreadytakensht.messagesapp.R
import io.github.usernamealreadytakensht.messagesapp.p2p.MessageTimer
import io.github.usernamealreadytakensht.messagesapp.p2p.Retention

private const val MINUTE = 60_000L
private const val HOUR = 60 * MINUTE
private const val DAY = 24 * HOUR

/** The times offered for a message to stay, see [MessageTimer]. */
private val TIMER_CHOICES = listOf(
    30_000L, 5 * MINUTE, HOUR, 6 * HOUR, 12 * HOUR, DAY, 2 * DAY, 3 * DAY, 7 * DAY, 14 * DAY,
    30 * DAY, 60 * DAY, 90 * DAY, 180 * DAY, 365 * DAY, 2 * 365 * DAY, 3 * 365 * DAY, 5 * 365 * DAY,
)

/** The ages offered past which a message is no longer kept on this device: the same times. */
internal val KEEP_AGES = TIMER_CHOICES

/** How many messages a conversation can be told to keep. */
internal val KEEP_COUNTS = listOf(
    5, 10, 50, 100, 500, 1_000, 5_000, 10_000, 50_000, 100_000, 500_000, 1_000_000, 5_000_000,
)

/** A length of time in words, in the largest unit that says it exactly: "5 minutes", "1 week". */
@Composable
internal fun durationLabel(ms: Long): String {
    val seconds = ms / 1000
    val units = listOf(
        365 * 86_400L to R.plurals.duration_years,
        // A month is thirty days here, wherever it is counted.
        30 * 86_400L to R.plurals.duration_months,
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
internal fun TimerMark(color: Color, modifier: Modifier = Modifier, described: Boolean = true) {
    val label = stringResource(R.string.timer_mark)
    Canvas(if (described) modifier.semantics { contentDescription = label } else modifier) {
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

/** A timer in a few words: "Off", "1 week after sending, 5 minutes after seen". */
@Composable
internal fun timerSummary(timer: MessageTimer?): String = listOfNotNull(
    timer?.sentMs?.let { stringResource(R.string.timer_summary_sent, durationLabel(it)) },
    timer?.seenMs?.let { stringResource(R.string.timer_summary_seen, durationLabel(it)) },
).ifEmpty { listOf(stringResource(R.string.timer_off)) }.joinToString(", ")

/** A timer in as little room as it takes: "1 week", "5 minutes after seen". */
@Composable
internal fun timerBrief(timer: MessageTimer): String = listOfNotNull(
    timer.sentMs?.let { durationLabel(it) },
    timer.seenMs?.let { stringResource(R.string.timer_summary_seen, durationLabel(it)) },
).joinToString(", ")

/** The page where the timer of one conversation is set. [note] says whose messages it is about. */
@Composable
internal fun TimerPage(timer: MessageTimer?, onSetTimer: (MessageTimer?) -> Unit, note: String) {
    TimerRows(timer, onSetTimer)
    SettingsNote(note)
}

/** Where a timer is set: two clocks, each off or on a time of its own. */
@Composable
internal fun TimerRows(timer: MessageTimer?, onSetTimer: (MessageTimer?) -> Unit) {
    var picking by remember { mutableStateOf(0) }
    val off = stringResource(R.string.timer_off)
    SettingsRow(
        stringResource(R.string.timer_after_sent),
        summary = timer?.sentMs?.let { durationLabel(it) } ?: off,
        onClick = { picking = 1 },
    )
    SettingsRow(
        stringResource(R.string.timer_after_seen),
        summary = timer?.seenMs?.let { durationLabel(it) } ?: off,
        onClick = { picking = 2 },
    )
    if (picking != 0) {
        val sent = picking == 1
        val current = if (sent) timer?.sentMs else timer?.seenMs
        // A time chosen by a contact on another version still shows as the one in use.
        val times = (TIMER_CHOICES + listOfNotNull(current)).distinct().sorted()
        ChoiceDialog(
            title = stringResource(if (sent) R.string.timer_after_sent else R.string.timer_after_seen),
            options = listOf<Pair<Long?, String>>(null to off) + times.map { it to durationLabel(it) },
            selected = current,
            onSelect = { onSetTimer(if (sent) MessageTimer.of(it, timer?.seenMs) else MessageTimer.of(timer?.sentMs, it)) },
            onDismiss = { picking = 0 },
        )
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
 * The two lines of a rule on what is kept: up to what age, and how many messages. Each opens on
 * its choices; [onChoose] gets the rule as it would then be.
 */
@Composable
internal fun KeepRows(retention: Retention, onChoose: (Retention) -> Unit) {
    var picking by remember { mutableStateOf(0) }
    SettingsRow(
        stringResource(R.string.keep_age),
        summary = retention.maxAgeMs?.let { durationLabel(it) } ?: stringResource(R.string.history_forever),
        onClick = { picking = 1 },
    )
    SettingsRow(
        stringResource(R.string.keep_limit),
        summary = retention.maxCount?.let { stringResource(R.string.history_last, it) } ?: stringResource(R.string.history_all),
        onClick = { picking = 2 },
    )
    if (picking == 1) {
        val ages = (KEEP_AGES + listOfNotNull(retention.maxAgeMs)).distinct().sortedDescending()
        ChoiceDialog(
            title = stringResource(R.string.keep_age),
            options = listOf<Pair<Long?, String>>(null to stringResource(R.string.history_forever)) + ages.map { it to durationLabel(it) },
            selected = retention.maxAgeMs,
            onSelect = { onChoose(retention.copy(maxAgeMs = it)) },
            onDismiss = { picking = 0 },
        )
    }
    if (picking == 2) {
        val counts = (KEEP_COUNTS + listOfNotNull(retention.maxCount)).distinct().sortedDescending()
        ChoiceDialog(
            title = stringResource(R.string.keep_limit),
            options = listOf<Pair<Int?, String>>(null to stringResource(R.string.history_all)) +
                counts.map { it to stringResource(R.string.history_last, it) },
            selected = retention.maxCount,
            onSelect = { onChoose(retention.copy(maxCount = it)) },
            onDismiss = { picking = 0 },
        )
    }
}
