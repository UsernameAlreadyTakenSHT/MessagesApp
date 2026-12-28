package io.github.usernamealreadytakensht.messagesapp.ui

import io.github.usernamealreadytakensht.messagesapp.LockKind
import androidx.compose.ui.draw.alpha
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.usernamealreadytakensht.messagesapp.Profile
import io.github.usernamealreadytakensht.messagesapp.R
import io.github.usernamealreadytakensht.messagesapp.p2p.tor.TorTransport

/** The user's profile: name and identity. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ProfileSheet(
    name: String,
    id: String,
    contactLink: String,
    invitations: Boolean,
    onSave: (name: String) -> Unit,
    otherProfiles: List<Profile>,
    onSwitch: (id: String) -> Unit,
    onNew: (name: String) -> Unit,
    suggestName: () -> String,
    onNewLink: () -> Unit,
    torReady: Boolean,
    oneTimeLinks: List<TorTransport.OneTimeLink>,
    oneTimeLink: (onion: String) -> String,
    onNewOneTimeLink: (onMade: (String?) -> Unit) -> Unit,
    onCancelOneTimeLink: (onion: String) -> Unit,
    onDelete: (id: String) -> Unit,
    hidden: Boolean,
    lockKind: LockKind,
    onHide: suspend (String?) -> Boolean,
    onLeave: () -> Unit,
    onMoveOut: MoveProfile,
    onMoveIn: MoveProfile,
    onDismiss: () -> Unit,
) {
    var movingOut by rememberSaveable { mutableStateOf(false) }
    var movingIn by rememberSaveable { mutableStateOf(false) }
    if (movingOut) MoveOutDialog(onLeave, onMoveOut, onDismiss = { movingOut = false })
    if (movingIn) MoveInDialog(onLeave, onMoveIn, onDismiss = { movingIn = false })
    var hiding by rememberSaveable { mutableStateOf(false) }
    val coded = lockKind == LockKind.PIN || lockKind == LockKind.PASSWORD
    if (hiding && coded) {
        CodeDialog(
            pin = lockKind == LockKind.PIN,
            set = hidden,
            title = stringResource(R.string.profile_hidden),
            help = stringResource(R.string.profile_hidden_help),
            onCode = onHide,
            onDismiss = { hiding = false },
        )
    }
    var draftName by rememberSaveable { mutableStateOf(name) }
    val context = LocalContext.current
    var creating by rememberSaveable { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Profile?>(null) }
    var renewingLink by rememberSaveable { mutableStateOf(false) }
    // The address of the one-time link whose code is on screen, if any.
    var shownOnce by rememberSaveable { mutableStateOf<String?>(null) }
    var onceFailed by rememberSaveable { mutableStateOf(false) }

    // Gone from the list: it was used, cancelled, or its time ran out. Nothing left to show.
    shownOnce?.takeIf { shown -> oneTimeLinks.any { it.onion == shown } }?.let { onion ->
        val link = oneTimeLink(onion)
        val shareText = stringResource(R.string.share_text, link)
        AlertDialog(
            onDismissRequest = { shownOnce = null },
            title = { Text(stringResource(R.string.invite_once_shown_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    QrCode(
                        link,
                        description = stringResource(R.string.invite_once_qr),
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .size(220.dp),
                    )
                    Text(stringResource(R.string.invite_once_shown_body))
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val send = Intent(Intent.ACTION_SEND)
                            .setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, shareText)
                        context.startActivity(Intent.createChooser(send, null))
                    },
                    shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(R.string.share)) }
            },
            dismissButton = {
                TextButton(onClick = { shownOnce = null }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.close))
                }
            },
        )
    }

    if (renewingLink) {
        AlertDialog(
            onDismissRequest = { renewingLink = false },
            title = { Text(stringResource(R.string.link_new_title)) },
            text = { Text(stringResource(R.string.link_new_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        renewingLink = false
                        onNewLink()
                    },
                    shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(R.string.link_new)) }
            },
            dismissButton = {
                TextButton(onClick = { renewingLink = false }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    if (creating) {
        var newName by rememberSaveable { mutableStateOf(suggestName()) }
        AlertDialog(
            onDismissRequest = { creating = false },
            title = { Text(stringResource(R.string.profile_new)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.profile_new_help))
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it.take(40) },
                        label = { Text(stringResource(R.string.profile_name)) },
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { onNew(newName) }, enabled = newName.isNotBlank()) {
                    Text(stringResource(R.string.profile_new_confirm))
                }
            },
            dismissButton = { TextButton(onClick = { creating = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    deleting?.let { profile ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.contact_remove_title, profile.name)) },
            text = { Text(stringResource(R.string.profile_delete_body)) },
            confirmButton = {
                TextButton(onClick = {
                    onDelete(profile.id)
                    deleting = null
                }) {
                    Text(stringResource(R.string.contact_remove_confirm))
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Avatar(draftName, connected = true, modifier = Modifier.size(64.dp))
                Text(stringResource(R.string.profile), style = MaterialTheme.typography.headlineMedium)
            }

            OutlinedTextField(
                value = draftName,
                onValueChange = { draftName = it.take(40) },
                label = { Text(stringResource(R.string.profile_name)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                shape = MaterialTheme.shapes.extraLarge,
            ) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.profile_id), style = MaterialTheme.typography.titleMedium)
                    if (!invitations) {
                        // A code that leads nowhere is not shown: it would be scanned for nothing.
                        Text(groupedId(id), fontFamily = FontFamily.Monospace)
                        Text(
                            stringResource(R.string.profile_invitations_off),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                    QrCode(
                        contactLink,
                        description = stringResource(R.string.profile_qr),
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .padding(vertical = 8.dp)
                            .size(220.dp),
                    )
                    Text(groupedId(id), fontFamily = FontFamily.Monospace)
                    Text(
                        stringResource(R.string.profile_id_help),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = {
                                Clip.copy(context, id)
                            },
                            shapes = ButtonDefaults.shapes(),
                        ) {
                            Text(stringResource(R.string.copy))
                        }
                        val shareText = stringResource(R.string.share_text, contactLink)
                        FilledTonalButton(
                            onClick = {
                                val send = Intent(Intent.ACTION_SEND)
                                    .setType("text/plain")
                                    .putExtra(Intent.EXTRA_TEXT, shareText)
                                context.startActivity(Intent.createChooser(send, null))
                            },
                            shapes = ButtonDefaults.shapes(),
                        ) {
                            Text(stringResource(R.string.share))
                        }
                    }
                    // For a code or link that went where it should not have.
                    TextButton(onClick = { renewingLink = true }, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.link_new))
                    }
                    }
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                shape = MaterialTheme.shapes.extraLarge,
            ) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.invite_once_title), style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(R.string.invite_once_help),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    oneTimeLinks.forEachIndexed { index, waiting ->
                        val onion = waiting.onion
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    stringResource(R.string.invite_once_waiting, index + 1),
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                                Text(
                                    expiryLabel(waiting.expiresAt - System.currentTimeMillis()),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(onClick = { shownOnce = onion }, shapes = ButtonDefaults.shapes()) {
                                Text(stringResource(R.string.invite_once_show))
                            }
                            IconButton(onClick = { onCancelOneTimeLink(onion) }) {
                                Icon(
                                    Icons.Filled.Close,
                                    contentDescription = stringResource(R.string.invite_once_cancel, index + 1),
                                )
                            }
                        }
                    }
                    val full = oneTimeLinks.size >= TorTransport.MAX_ONE_TIME_LINKS
                    FilledTonalButton(
                        onClick = {
                            onceFailed = false
                            onNewOneTimeLink { onion ->
                                shownOnce = onion
                                onceFailed = onion == null
                            }
                        },
                        enabled = torReady && !full,
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text(stringResource(R.string.invite_once_new))
                    }
                    val note = when {
                        !torReady -> stringResource(R.string.invite_once_tor)
                        full -> stringResource(R.string.invite_once_full, TorTransport.MAX_ONE_TIME_LINKS)
                        onceFailed -> stringResource(R.string.invite_once_failed)
                        else -> null
                    }
                    if (note != null) {
                        Text(
                            note,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Button(
                onClick = { onSave(draftName) },
                shapes = ButtonDefaults.shapes(),
                enabled = draftName.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.save))
            }

            // Hidden, it is in no list and opens with a code of its own on the lock screen.
            val canHide = hidden || (coded && otherProfiles.isNotEmpty())
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.large)
                    .alpha(if (canHide) 1f else 0.38f)
                    .clickable(enabled = canHide, role = Role.Button) { hiding = true }
                    .padding(vertical = 4.dp),
            ) {
                Text(stringResource(R.string.profile_hidden), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(
                        when {
                            hidden -> R.string.veil_on
                            !coded -> R.string.profile_hidden_needs_lock
                            otherProfiles.isEmpty() -> R.string.profile_hidden_needs_other
                            else -> R.string.timer_off
                        }
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Text(
                stringResource(R.string.move_out_title),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.large)
                    .clickable(role = Role.Button) { movingOut = true }
                    .padding(vertical = 12.dp),
            )

            Text(stringResource(R.string.profiles_other), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.profiles_help),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            for (profile in otherProfiles) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.large)
                        .clickable(
                            onClickLabel = stringResource(R.string.profile_switch),
                            role = Role.Button,
                        ) { onSwitch(profile.id) }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Avatar(profile.name, connected = false)
                    Text(profile.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    IconButton(onClick = { deleting = profile }) {
                        Icon(
                            Icons.Filled.Delete,
                            contentDescription = stringResource(R.string.profile_delete, profile.name),
                        )
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { creating = true }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.profile_new))
                }
                TextButton(onClick = { movingIn = true }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.move_in_title))
                }
            }
        }
    }
}

/** How long a link made to be used once still works, in words. */
@Composable
private fun expiryLabel(leftMs: Long): String {
    val hours = (leftMs / 3_600_000).toInt()
    return when {
        hours >= 24 -> pluralStringResource(R.plurals.invite_once_expires_days, hours / 24, hours / 24)
        hours >= 1 -> pluralStringResource(R.plurals.invite_once_expires_hours, hours, hours)
        else -> stringResource(R.string.invite_once_expires_soon)
    }
}
