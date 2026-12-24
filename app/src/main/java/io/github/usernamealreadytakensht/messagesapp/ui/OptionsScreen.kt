package io.github.usernamealreadytakensht.messagesapp.ui

import io.github.usernamealreadytakensht.messagesapp.Disguise
import io.github.usernamealreadytakensht.messagesapp.Unopened
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.usernamealreadytakensht.messagesapp.LockKind
import io.github.usernamealreadytakensht.messagesapp.MessageNotifications
import io.github.usernamealreadytakensht.messagesapp.R
import io.github.usernamealreadytakensht.messagesapp.p2p.MessageTimer
import io.github.usernamealreadytakensht.messagesapp.p2p.Retention

/** The pages of the settings. One with a [parent] is reached from it, and leads back to it. */
private enum class OptionsPage(val title: Int, val parent: OptionsPage? = null) {
    NOTIFICATIONS(R.string.options_notifications),
    PRIVACY(R.string.options_privacy),
    LOCK(R.string.options_lock, PRIVACY),
    BLOCKED(R.string.options_blocked, PRIVACY),
    MESSAGES(R.string.options_history),
    CONNECTION(R.string.options_connection),
    HELP(R.string.options_help),
    JOURNAL(R.string.options_journal, HELP),
}

/**
 * The app's settings: the profile, then a list of pages. A page is made of lines that say what
 * is in force; one that offers a choice opens on it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OptionsScreen(
    profileName: String,
    profileId: String,
    onProfile: () -> Unit,
    messageNotifications: MessageNotifications,
    onMessageNotifications: (MessageNotifications) -> Unit,
    permissionMissing: Boolean,
    onGrantPermission: () -> Unit,
    journal: List<String>,
    nearby: Boolean,
    onNearby: (Boolean) -> Unit,
    screenSecurity: Boolean,
    onScreenSecurity: (Boolean) -> Unit,
    invitations: Boolean,
    onInvitations: (Boolean) -> Unit,
    retention: Retention,
    onRetention: (Retention) -> Unit,
    defaultTimer: MessageTimer?,
    onDefaultTimer: (MessageTimer?) -> Unit,
    veil: Boolean,
    onVeil: (Boolean) -> Unit,
    startAtBoot: Boolean,
    onStartAtBoot: (Boolean) -> Unit,
    batteryUnrestricted: Boolean,
    onAllowBattery: () -> Unit,
    blocked: List<Pair<String, String>>,
    onUnblock: (String) -> Unit,
    lockKind: LockKind,
    systemLockAvailable: Boolean,
    onLock: (LockKind, String) -> Unit,
    disguise: Disguise,
    onDisguise: (Disguise) -> Unit,
    eraseUnopenedMs: Long,
    onEraseUnopened: (Long) -> Unit,
    autoLockMs: Long,
    onAutoLock: (Long) -> Unit,
    eraseAfter: Int,
    onEraseAfter: (Int) -> Unit,
    duress: Boolean,
    onDuress: suspend (String?) -> Boolean,
    onBack: () -> Unit,
) {
    var page by rememberSaveable { mutableStateOf<OptionsPage?>(null) }
    // Back leads one step up: to the page this one was reached from, then to the list, then out.
    BackHandler(enabled = page != null) { page = page?.parent }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(page?.title ?: R.string.options)) },
                navigationIcon = {
                    IconButton(onClick = { if (page == null) onBack() else page = page?.parent }) {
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
                    ProfileRow(profileName, profileId, onProfile)
                    SettingsDivider()
                    SettingsRow(
                        stringResource(R.string.options_notifications),
                        icon = { Icon(Icons.Filled.Notifications, contentDescription = null) },
                    ) { page = OptionsPage.NOTIFICATIONS }
                    SettingsRow(
                        stringResource(R.string.options_privacy),
                        icon = { Icon(Icons.Filled.Lock, contentDescription = null) },
                    ) { page = OptionsPage.PRIVACY }
                    SettingsRow(
                        stringResource(R.string.options_history),
                        icon = { Icon(Icons.Filled.Email, contentDescription = null) },
                    ) { page = OptionsPage.MESSAGES }
                    SettingsRow(
                        stringResource(R.string.options_connection),
                        // Someone who refused a permission is shown where to give it.
                        summary = if (permissionMissing) stringResource(R.string.options_permission_missing) else null,
                        warn = true,
                        icon = { Icon(Icons.Filled.Share, contentDescription = null) },
                    ) { page = OptionsPage.CONNECTION }
                    SettingsDivider()
                    SettingsRow(
                        stringResource(R.string.options_help),
                        icon = { Icon(Icons.Filled.Info, contentDescription = null) },
                    ) { page = OptionsPage.HELP }
                }

                OptionsPage.NOTIFICATIONS -> {
                    val on = messageNotifications != MessageNotifications.OFF
                    SettingsHeader(stringResource(R.string.channel_messages))
                    SettingsSwitch(
                        stringResource(R.string.notifications_title),
                        stringResource(if (on) R.string.notifications_hidden_help else R.string.notifications_off_help),
                        on,
                    ) { onMessageNotifications(if (it) MessageNotifications.HIDDEN else MessageNotifications.OFF) }
                }

                OptionsPage.PRIVACY -> {
                    SettingsHeader(stringResource(R.string.options_security))
                    SettingsRow(
                        stringResource(R.string.options_lock),
                        summary = stringResource(
                            when (lockKind) {
                                LockKind.NONE -> R.string.lock_none
                                LockKind.PIN -> R.string.lock_pin
                                LockKind.PASSWORD -> R.string.lock_password
                                LockKind.SYSTEM -> R.string.lock_system
                            }
                        ),
                    ) { page = OptionsPage.LOCK }
                    // With a lock it is not a choice: the lock would hide nothing from the list of recent apps.
                    SettingsSwitch(
                        stringResource(R.string.screen_security_title),
                        stringResource(
                            if (lockKind == LockKind.NONE) R.string.screen_security_help else R.string.screen_security_locked
                        ),
                        checked = screenSecurity || lockKind != LockKind.NONE,
                        enabled = lockKind == LockKind.NONE,
                        onChange = onScreenSecurity,
                    )
                    // Shown so that it is known, not to be chosen: nothing typed here is for a keyboard's dictionary.
                    SettingsSwitch(
                        stringResource(R.string.incognito_keyboard_title),
                        stringResource(R.string.incognito_keyboard_help),
                        checked = true,
                        enabled = false,
                        onChange = {},
                    )
                    var pickingDisguise by remember { mutableStateOf(false) }
                    SettingsRow(
                        stringResource(R.string.disguise_title),
                        summary = stringResource(disguise.label),
                    ) { pickingDisguise = true }
                    if (pickingDisguise) {
                        ChoiceDialog(
                            title = stringResource(R.string.disguise_title),
                            options = Disguise.entries.map { it to stringResource(it.label) },
                            selected = disguise,
                            onSelect = onDisguise,
                            onDismiss = { pickingDisguise = false },
                        )
                    }
                    var pickingUnopened by remember { mutableStateOf(false) }
                    val never = stringResource(R.string.timer_off)
                    SettingsRow(
                        stringResource(R.string.erase_unopened_title),
                        summary = if (eraseUnopenedMs == 0L) never else durationLabel(eraseUnopenedMs),
                    ) { pickingUnopened = true }
                    if (pickingUnopened) {
                        ChoiceDialog(
                            title = stringResource(R.string.erase_unopened_title),
                            options = (Unopened.CHOICES + eraseUnopenedMs).distinct().sorted()
                                .map { it to if (it == 0L) never else durationLabel(it) },
                            selected = eraseUnopenedMs,
                            onSelect = onEraseUnopened,
                            onDismiss = { pickingUnopened = false },
                        )
                    }
                    SettingsDivider()
                    SettingsHeader(stringResource(R.string.options_contacts))
                    SettingsSwitch(
                        stringResource(R.string.invitations_title),
                        stringResource(R.string.invitations_help),
                        invitations,
                        onChange = onInvitations,
                    )
                    SettingsRow(
                        stringResource(R.string.options_blocked),
                        summary = if (blocked.isEmpty()) stringResource(R.string.blocked_none)
                        else pluralStringResource(R.plurals.blocked_count, blocked.size, blocked.size),
                    ) { page = OptionsPage.BLOCKED }
                }

                OptionsPage.LOCK -> {
                    LockSection(lockKind, systemLockAvailable, onLock)
                    LockExtras(lockKind, autoLockMs, onAutoLock, eraseAfter, onEraseAfter, duress, onDuress)
                }

                OptionsPage.BLOCKED -> {
                    if (blocked.isEmpty()) SettingsNote(stringResource(R.string.blocked_none))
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

                OptionsPage.MESSAGES -> {
                    // What was just picked and would delete messages, until the user says yes or no.
                    var asked by remember { mutableStateOf<Retention?>(null) }
                    // For the conversations that start from now on, as the header says.
                    SettingsHeader(stringResource(R.string.timer_default_title))
                    TimerRows(defaultTimer, onDefaultTimer)
                    SettingsDivider()
                    SettingsHeader(stringResource(R.string.keep_title))
                    KeepRows(retention) { wanted ->
                        // A choice that deletes is asked twice: what it takes is gone for good.
                        if (wanted.isStricterThan(retention)) asked = wanted else onRetention(wanted)
                    }
                    SettingsDivider()
                    SettingsSwitch(
                        stringResource(R.string.veil_title),
                        summary = stringResource(R.string.veil_help),
                        checked = veil,
                        onChange = onVeil,
                    )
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

                OptionsPage.CONNECTION -> {
                    // Only for someone who refused a permission: nothing to say otherwise.
                    if (permissionMissing) {
                        SettingsRow(
                            stringResource(R.string.options_permissions),
                            summary = stringResource(R.string.permission_needed),
                            warn = true,
                            onClick = onGrantPermission,
                        )
                        SettingsDivider()
                    }
                    SettingsHeader(stringResource(R.string.options_startup))
                    SettingsSwitch(
                        stringResource(R.string.start_at_boot_title),
                        stringResource(R.string.start_at_boot_help),
                        startAtBoot,
                        onChange = onStartAtBoot,
                    )
                    SettingsRow(
                        stringResource(R.string.options_battery),
                        summary = stringResource(if (batteryUnrestricted) R.string.battery_allowed else R.string.battery_restricted),
                        onClick = if (batteryUnrestricted) null else onAllowBattery,
                    )
                    SettingsDivider()
                    SettingsHeader(stringResource(R.string.options_nearby))
                    SettingsSwitch(stringResource(R.string.nearby_title), stringResource(R.string.nearby_help), nearby, onChange = onNearby)
                }

                OptionsPage.HELP -> {
                    val context = LocalContext.current
                    val version = remember {
                        try {
                            context.packageManager.getPackageInfo(context.packageName, 0).versionName
                        } catch (_: PackageManager.NameNotFoundException) {
                            null
                        }
                    }
                    SettingsRow(
                        stringResource(R.string.options_journal),
                        summary = stringResource(R.string.journal_help),
                    ) { page = OptionsPage.JOURNAL }
                    SettingsDivider()
                    SettingsRow(stringResource(R.string.about_version), summary = version)
                    // The emoji font asks to be named wherever it is used.
                    SettingsRow(stringResource(R.string.about_emojis), summary = stringResource(R.string.credits_emoji))
                }

                OptionsPage.JOURNAL -> {
                    Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(R.string.journal_help),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val context = LocalContext.current
                        FilledTonalButton(
                            onClick = {
                                Clip.copy(context, journal.joinToString("\n"))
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

/** Who the settings are those of, at the top of them: opens the profile. */
@Composable
private fun ProfileRow(name: String, id: String, onOpen: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = stringResource(R.string.profile), role = Role.Button, onClick = onOpen)
            .padding(horizontal = 24.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        BigAvatar(name, size = 64.dp)
        Column {
            Text(
                name,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // The start of the identifier: enough to tell one profile from another.
            Text(
                groupedId(id.take(8)),
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
