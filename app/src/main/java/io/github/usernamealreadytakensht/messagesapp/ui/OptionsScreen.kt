package io.github.usernamealreadytakensht.messagesapp.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import io.github.usernamealreadytakensht.messagesapp.LockKind
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.usernamealreadytakensht.messagesapp.MessageNotifications
import io.github.usernamealreadytakensht.messagesapp.R
import io.github.usernamealreadytakensht.messagesapp.p2p.MessageTimer
import io.github.usernamealreadytakensht.messagesapp.p2p.Retention

/** The pages the options are sorted into. */
private enum class OptionsPage(val title: Int, val detail: Int, val icon: ImageVector) {
    NOTIFICATIONS(R.string.options_notifications, R.string.options_notifications_detail, Icons.Filled.Notifications),
    PRIVACY(R.string.options_privacy, R.string.options_privacy_detail, Icons.Filled.Lock),
    HISTORY(R.string.options_history, R.string.options_history_detail, Icons.Filled.DateRange),
    CONNECTION(R.string.options_connection, R.string.options_connection_detail, Icons.Filled.Share),
    TROUBLESHOOTING(R.string.options_troubleshooting, R.string.options_troubleshooting_detail, Icons.Filled.Build),
}

/** The app's settings: a list of pages, each opening on what it holds. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OptionsScreen(
    messageNotifications: MessageNotifications,
    onMessageNotifications: (MessageNotifications) -> Unit,
    permissionMissing: Boolean,
    onGrantPermission: () -> Unit,
    journal: List<String>,
    nearby: Boolean,
    onNearby: (Boolean) -> Unit,
    invitations: Boolean,
    onInvitations: (Boolean) -> Unit,
    retention: Retention,
    onRetention: (Retention) -> Unit,
    defaultTimer: MessageTimer?,
    onDefaultTimer: (MessageTimer?) -> Unit,
    startAtBoot: Boolean,
    onStartAtBoot: (Boolean) -> Unit,
    batteryUnrestricted: Boolean,
    onAllowBattery: () -> Unit,
    blocked: List<Pair<String, String>>,
    onUnblock: (String) -> Unit,
    lockKind: LockKind,
    systemLockAvailable: Boolean,
    onLock: (LockKind, String) -> Unit,
    onBack: () -> Unit,
) {
    var page by rememberSaveable { mutableStateOf<OptionsPage?>(null) }
    // From a page, back leads to the list; from the list, out of the options.
    BackHandler(enabled = page != null) { page = null }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(page?.title ?: R.string.options)) },
                navigationIcon = {
                    IconButton(onClick = { if (page == null) onBack() else page = null }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .consumeWindowInsets(padding)
                // Room for the keyboard: what is typed here must stay in sight.
                .imePadding()
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp)
        ) {
            when (page) {
                null -> {
                    for (entry in OptionsPage.entries) {
                        // Someone who refused a permission is shown where to give it.
                        val warn = entry == OptionsPage.CONNECTION && permissionMissing
                        PageRow(entry, warn) { page = entry }
                    }
                    // The emoji font asks to be named wherever it is used.
                    Text(
                        stringResource(R.string.credits_emoji),
                        Modifier.padding(horizontal = 24.dp, vertical = 24.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                OptionsPage.NOTIFICATIONS -> Column(Modifier.selectableGroup()) {
                    Choice(
                        title = stringResource(R.string.notifications_hidden),
                        detail = stringResource(R.string.notifications_hidden_help),
                        selected = messageNotifications == MessageNotifications.HIDDEN,
                        onSelect = { onMessageNotifications(MessageNotifications.HIDDEN) },
                    )
                    Choice(
                        title = stringResource(R.string.notifications_off),
                        detail = stringResource(R.string.notifications_off_help),
                        selected = messageNotifications == MessageNotifications.OFF,
                        onSelect = { onMessageNotifications(MessageNotifications.OFF) },
                    )
                }

                OptionsPage.PRIVACY -> {
                    Section(stringResource(R.string.options_lock))
                    LockSection(lockKind, systemLockAvailable, onLock)

                    Section(stringResource(R.string.options_invitations))
                    Toggle(
                        stringResource(R.string.invitations_title),
                        stringResource(R.string.invitations_help),
                        invitations,
                        onInvitations,
                    )

                    Section(stringResource(R.string.options_blocked))
                    if (blocked.isEmpty()) {
                        Text(
                            stringResource(R.string.blocked_none),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                        )
                    }
                    for ((id, name) in blocked) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).padding(end = 16.dp)) {
                                Text(name, style = MaterialTheme.typography.bodyLarge)
                                // The start of the id: two people can go by the same name.
                                Text(
                                    groupedId(id.take(8)),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(onClick = { onUnblock(id) }) { Text(stringResource(R.string.blocked_unblock)) }
                        }
                    }
                }

                OptionsPage.HISTORY -> HistoryPage(retention, onRetention, defaultTimer, onDefaultTimer)
                OptionsPage.CONNECTION -> {
                    // Only for someone who refused a permission: nothing to say otherwise.
                    if (permissionMissing) {
                        Section(stringResource(R.string.options_permissions))
                        Column(
                            Modifier.padding(horizontal = 24.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                stringResource(R.string.permission_needed),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FilledTonalButton(onClick = onGrantPermission) {
                                Text(stringResource(R.string.permission_grant))
                            }
                        }
                    }

                    Section(stringResource(R.string.options_startup))
                    Toggle(
                        stringResource(R.string.start_at_boot_title),
                        stringResource(R.string.start_at_boot_help),
                        startAtBoot,
                        onStartAtBoot,
                    )

                    Section(stringResource(R.string.options_battery))
                    Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(if (batteryUnrestricted) R.string.battery_allowed else R.string.battery_restricted),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (!batteryUnrestricted) {
                            FilledTonalButton(onClick = onAllowBattery) { Text(stringResource(R.string.battery_allow)) }
                        }
                    }

                    Section(stringResource(R.string.options_nearby))
                    Toggle(stringResource(R.string.nearby_title), stringResource(R.string.nearby_help), nearby, onNearby)
                }

                OptionsPage.TROUBLESHOOTING -> {
                    Section(stringResource(R.string.options_journal))
                    Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(R.string.journal_help),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val context = LocalContext.current
                        FilledTonalButton(
                            onClick = {
                                context.getSystemService(ClipboardManager::class.java)
                                    .setPrimaryClip(ClipData.newPlainText("journal", journal.joinToString("\n")))
                            },
                            enabled = journal.isNotEmpty(),
                        ) {
                            Text(stringResource(R.string.copy))
                        }
                        // Newest first: what just failed is what someone comes here for.
                        Text(
                            journal.asReversed().joinToString("\n"),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }
    }
}

/**
 * What applies to messages unless a conversation says otherwise: how long they stay in those
 * that start, for both sides, and what this device keeps of them all. A choice that deletes is
 * asked twice, since what it takes is gone for good.
 */
@Composable
private fun HistoryPage(
    retention: Retention,
    onRetention: (Retention) -> Unit,
    defaultTimer: MessageTimer?,
    onDefaultTimer: (MessageTimer?) -> Unit,
) {
    // What was just picked and would delete messages, until the user says yes or no.
    var asked by remember { mutableStateOf<Retention?>(null) }
    fun choose(wanted: Retention) {
        if (wanted.isStricterThan(retention)) asked = wanted else onRetention(wanted)
    }
    Section(stringResource(R.string.timer_title))
    Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        TimerChoice(defaultTimer, onDefaultTimer)
        Text(
            stringResource(R.string.timer_default_help),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Section(stringResource(R.string.keep_title))
    Text(
        stringResource(R.string.history_help),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 24.dp),
    )
    Section(stringResource(R.string.history_age))
    Column(Modifier.selectableGroup()) {
        Choice(stringResource(R.string.history_forever), null, retention.maxAgeMs == null) {
            choose(retention.copy(maxAgeMs = null))
        }
        for (age in (KEEP_AGES + listOfNotNull(retention.maxAgeMs)).distinct().sorted()) {
            Choice(durationLabel(age), null, retention.maxAgeMs == age) { choose(retention.copy(maxAgeMs = age)) }
        }
    }
    Section(stringResource(R.string.history_count))
    Column(Modifier.selectableGroup()) {
        Choice(stringResource(R.string.history_all), null, retention.maxCount == null) {
            choose(retention.copy(maxCount = null))
        }
        for (count in (KEEP_COUNTS + listOfNotNull(retention.maxCount)).distinct().sorted()) {
            Choice(stringResource(R.string.history_last, count), null, retention.maxCount == count) {
                choose(retention.copy(maxCount = count))
            }
        }
    }
    asked?.let { wanted ->
        KeepConfirmDialog(
            wanted,
            onConfirm = {
                asked = null
                onRetention(wanted)
            },
            onDismiss = { asked = null },
        )
    }
}

/** One line of the list of pages: what it is about, and a hint of what is inside. */
@Composable
private fun PageRow(page: OptionsPage, warn: Boolean, onOpen: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(horizontal = 24.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(page.icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f).padding(horizontal = 24.dp)) {
            Text(stringResource(page.title), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(if (warn) R.string.options_permission_missing else page.detail),
                style = MaterialTheme.typography.bodyMedium,
                color = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Section(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 8.dp),
    )
}

@Composable
internal fun Choice(title: String, detail: String?, selected: Boolean, enabled: Boolean = true, onSelect: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = 24.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The row is the control: the button only shows the state.
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Column(Modifier.padding(start = 16.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (detail != null) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun Toggle(title: String, help: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 24.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(help, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}
