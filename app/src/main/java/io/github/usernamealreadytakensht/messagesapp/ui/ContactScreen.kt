package io.github.usernamealreadytakensht.messagesapp.ui

import androidx.compose.material.icons.filled.Clear
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import io.github.usernamealreadytakensht.messagesapp.R
import io.github.usernamealreadytakensht.messagesapp.p2p.MessageTimer
import io.github.usernamealreadytakensht.messagesapp.p2p.PeerInfo
import io.github.usernamealreadytakensht.messagesapp.p2p.Retention

/** What a contact's page leads to. */
private enum class ContactPage(val title: Int?) {
    MAIN(null),
    TIMER(R.string.timer_title),
    KEEP(R.string.keep_title),
    IDENTIFIER(R.string.contact_identity),
}

/**
 * Everything about one contact and the conversation with them: who they are, how long messages
 * stay, what this device keeps, and the ways out. Each line says what is in force and opens on
 * the choice.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ContactScreen(
    peer: PeerInfo,
    state: String,
    onSetVerified: (Boolean) -> Unit,
    onRemove: () -> Unit,
    onBlock: () -> Unit,
    onRename: (String) -> Unit,
    onSetTimer: (MessageTimer?) -> Unit,
    usualRetention: Retention,
    onSetRetention: (Retention?) -> Unit,
    usualVeil: Boolean,
    onSetVeil: (Boolean?) -> Unit,
    onVerifyByCode: (scanned: String) -> Boolean?,
    onExpectReturn: () -> Unit,
    onClear: () -> Unit,
    onBack: () -> Unit,
) {
    var page by rememberSaveable { mutableStateOf(ContactPage.MAIN) }
    // What the last scan of a code said, when it was not this contact's: a string resource.
    var scanTrouble by rememberSaveable { mutableStateOf<Int?>(null) }
    val scanPrompt = stringResource(R.string.contact_scan_prompt, peer.shownName)
    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        // No contents: the user came back without scanning anything.
        val scanned = result.contents ?: return@rememberLauncherForActivityResult
        scanTrouble = when (onVerifyByCode(scanned)) {
            true -> null
            false -> R.string.contact_scan_other
            null -> R.string.scan_invalid
        }
    }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var confirmingRemoval by rememberSaveable { mutableStateOf(false) }
    var confirmingBlock by rememberSaveable { mutableStateOf(false) }
    var confirmingClear by rememberSaveable { mutableStateOf(false) }
    var pickingVeil by rememberSaveable { mutableStateOf(false) }
    val back = { if (page == ContactPage.MAIN) onBack() else page = ContactPage.MAIN }
    BackHandler(onBack = back)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { page.title?.let { Text(stringResource(it)) } },
                navigationIcon = {
                    IconButton(onClick = back) {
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
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp)
        ) {
            when (page) {
                ContactPage.MAIN -> {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        BigAvatar(peer.shownName)
                        Row(Modifier.padding(top = 12.dp)) { PeerName(peer, MaterialTheme.typography.headlineSmall) }
                        // Under a name of the user's choosing, the one the contact gave itself.
                        if (peer.nickname != null) {
                            Text(
                                stringResource(R.string.contact_own_name, peer.name),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(state, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    SettingsDivider()
                    // Someone who only asked is told nothing, and so not how long messages stay.
                    if (peer.isContact) {
                        SettingsRow(
                            stringResource(R.string.timer_title),
                            summary = timerSummary(peer.timer),
                            icon = { TimerMark(LocalContentColor.current, Modifier.size(24.dp), described = false) },
                        ) { page = ContactPage.TIMER }
                        SettingsRow(
                            stringResource(R.string.keep_title),
                            summary = peer.retention?.let { keepSummary(it).replaceFirstChar(Char::uppercase) }
                                ?: stringResource(R.string.keep_usual),
                            icon = { Icon(Icons.Filled.DateRange, contentDescription = null) },
                        ) { page = ContactPage.KEEP }
                        SettingsRow(
                            stringResource(R.string.veil_title),
                            summary = when (peer.veil) {
                                null -> stringResource(R.string.keep_usual)
                                else -> stringResource(if (peer.veil) R.string.veil_on else R.string.timer_off)
                            },
                            icon = { Icon(MediaIcons.Eye, contentDescription = null) },
                        ) { pickingVeil = true }
                    }
                    SettingsRow(
                        stringResource(R.string.contact_nickname),
                        summary = peer.nickname ?: stringResource(R.string.contact_nickname_none),
                        icon = { Icon(Icons.Filled.Edit, contentDescription = null) },
                    ) { renaming = true }
                    SettingsRow(
                        stringResource(R.string.contact_identity),
                        summary = stringResource(if (peer.isVerified) R.string.contact_verified else R.string.contact_unverified),
                        icon = { Icon(Icons.Filled.CheckCircle, contentDescription = null) },
                    ) { page = ContactPage.IDENTIFIER }
                    SettingsDivider()
                    SettingsRow(
                        stringResource(R.string.chat_clear),
                        danger = true,
                        icon = { Icon(Icons.Filled.Clear, contentDescription = null) },
                    ) { confirmingClear = true }
                    SettingsRow(
                        stringResource(R.string.contact_block),
                        danger = true,
                        icon = { Icon(Icons.Filled.Close, contentDescription = null) },
                    ) { confirmingBlock = true }
                    SettingsRow(
                        stringResource(R.string.contact_remove),
                        danger = true,
                        icon = { Icon(Icons.Filled.Delete, contentDescription = null) },
                    ) { confirmingRemoval = true }
                }

                ContactPage.TIMER ->
                    TimerPage(peer.timer, onSetTimer, stringResource(R.string.timer_help_shared, peer.shownName))

                ContactPage.KEEP -> KeepPage(peer.retention, usualRetention, onSetRetention)

                ContactPage.IDENTIFIER -> Column(
                    Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    VerifiedLabel(peer.isVerified)
                    Text(stringResource(R.string.contact_id), style = MaterialTheme.typography.titleMedium)
                    Text(groupedId(peer.id), style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace)
                    Text(
                        stringResource(if (peer.isVerified) R.string.contact_verified_help else R.string.contact_unverified_help),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    scanTrouble?.let {
                        Text(
                            stringResource(it, peer.shownName),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (!peer.isVerified) {
                        Button(
                            onClick = {
                                scanTrouble = null
                                onExpectReturn()
                                scanner.launch(
                                    ScanOptions()
                                        .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                        .setPrompt(scanPrompt)
                                        .setBeepEnabled(false)
                                        .setOrientationLocked(false)
                                )
                            },
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.contact_scan))
                        }
                    }
                    if (peer.isVerified) {
                        FilledTonalButton(
                            onClick = { onSetVerified(false) },
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.contact_unverify))
                        }
                    } else {
                        FilledTonalButton(
                            onClick = { onSetVerified(true) },
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.contact_verify))
                        }
                    }
                }
            }
        }
    }

    if (renaming) {
        var typed by rememberSaveable { mutableStateOf(peer.nickname.orEmpty()) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text(stringResource(R.string.contact_nickname)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.contact_rename_help, peer.name))
                    OutlinedTextField(
                        value = typed,
                        onValueChange = { typed = it.take(40) },
                        singleLine = true,
                        placeholder = { Text(peer.name) },
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onRename(typed)
                    renaming = false
                }) {
                    Text(stringResource(R.string.save))
                }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (confirmingBlock) {
        BlockDialog(peer.shownName, onBlock, onDismiss = { confirmingBlock = false })
    }
    if (pickingVeil) {
        val usual = stringResource(if (usualVeil) R.string.veil_on else R.string.timer_off)
        ChoiceDialog(
            title = stringResource(R.string.veil_title),
            options = listOf(
                0 to "${stringResource(R.string.keep_usual)} (${usual.lowercase()})",
                1 to stringResource(R.string.veil_on),
                2 to stringResource(R.string.timer_off),
            ),
            selected = when (peer.veil) {
                null -> 0
                true -> 1
                false -> 2
            },
            onSelect = {
                onSetVeil(
                    when (it) {
                        1 -> true
                        2 -> false
                        else -> null
                    }
                )
            },
            onDismiss = { pickingVeil = false },
        )
    }
    if (confirmingClear) {
        AlertDialog(
            onDismissRequest = { confirmingClear = false },
            title = { Text(stringResource(R.string.chat_clear_title)) },
            text = { Text(stringResource(R.string.chat_clear_body, peer.shownName)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmingClear = false
                        onClear()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Text(stringResource(R.string.chat_clear_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingClear = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    if (confirmingRemoval) {
        AlertDialog(
            onDismissRequest = { confirmingRemoval = false },
            title = { Text(stringResource(R.string.contact_remove_title, peer.shownName)) },
            text = { Text(stringResource(R.string.contact_remove_body)) },
            confirmButton = {
                TextButton(
                    onClick = onRemove,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Text(stringResource(R.string.contact_remove_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingRemoval = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

/**
 * What this device keeps of one conversation: what it keeps of the others, [usual], or a rule
 * of its own. Nobody else is told, and nobody else's copy is touched.
 */
@Composable
internal fun KeepPage(retention: Retention?, usual: Retention, onSet: (Retention?) -> Unit) {
    // What was just picked and would delete messages, until the user says yes or no; and whether
    // it was picked as this conversation's own rule, or by going back to that of the others.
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
    SettingsSwitch(
        stringResource(R.string.keep_own),
        if (retention == null) stringResource(R.string.keep_help_usual, keepSummary(usual))
        else stringResource(R.string.keep_help_own),
        retention != null,
        // Starts from what applied so far: nothing goes until something stricter is picked.
    ) { on -> if (on) onSet(usual) else choose(null) }
    if (retention != null) {
        SettingsDivider()
        KeepRows(retention) { choose(it) }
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
}

/** Asks before shutting someone out: the conversation goes with it. */
@Composable
internal fun BlockDialog(name: String, onBlock: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.contact_block_title, name)) },
        text = { Text(stringResource(R.string.contact_block_body)) },
        confirmButton = {
            TextButton(
                onClick = onBlock,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) {
                Text(stringResource(R.string.contact_block))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/** "Verified" with its tick, or "Not verified". */
@Composable
private fun VerifiedLabel(verified: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (verified) VerifiedTick(Modifier.size(18.dp))
        Text(
            stringResource(if (verified) R.string.contact_verified else R.string.contact_unverified),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = if (verified) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** The mark of a contact whose id came from the person. */
@Composable
internal fun VerifiedTick(modifier: Modifier = Modifier) {
    Icon(
        Icons.Filled.CheckCircle,
        contentDescription = stringResource(R.string.contact_verified),
        tint = MaterialTheme.colorScheme.primary,
        modifier = modifier,
    )
}
