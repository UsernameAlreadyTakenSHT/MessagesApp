package io.github.usernamealreadytakensht.messagesapp.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.usernamealreadytakensht.messagesapp.MessageNotifications
import io.github.usernamealreadytakensht.messagesapp.R

/** The app's settings. */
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
    startAtBoot: Boolean,
    onStartAtBoot: (Boolean) -> Unit,
    batteryUnrestricted: Boolean,
    onAllowBattery: () -> Unit,
    blocked: List<Pair<String, String>>,
    onUnblock: (String) -> Unit,
    onBack: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.options)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
        ) {
            Section(stringResource(R.string.options_notifications))
            Column(Modifier.selectableGroup()) {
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
                    modifier = Modifier.padding(bottom = 24.dp),
                )
            }
        }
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
private fun Choice(title: String, detail: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = 24.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The row is the control: the button only shows the state.
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.padding(start = 16.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                detail,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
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
