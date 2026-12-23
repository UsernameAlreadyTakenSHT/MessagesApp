package io.github.usernamealreadytakensht.messagesapp.ui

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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.usernamealreadytakensht.messagesapp.R
import io.github.usernamealreadytakensht.messagesapp.p2p.LinkState
import io.github.usernamealreadytakensht.messagesapp.p2p.MessageTimer
import io.github.usernamealreadytakensht.messagesapp.p2p.PeerInfo
import io.github.usernamealreadytakensht.messagesapp.p2p.Retention

/** Who a contact is: the id to compare with theirs, whether the user vouches for it, and the way out. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ContactSheet(
    peer: PeerInfo,
    onSetVerified: (Boolean) -> Unit,
    onRemove: () -> Unit,
    onBlock: () -> Unit,
    onRename: (String) -> Unit,
    onSetTimer: (MessageTimer?) -> Unit,
    usualRetention: Retention,
    onSetRetention: (Retention?) -> Unit,
    onDismiss: () -> Unit,
) {
    var renaming by rememberSaveable { mutableStateOf(false) }
    var confirmingRemoval by rememberSaveable { mutableStateOf(false) }
    var confirmingBlock by rememberSaveable { mutableStateOf(false) }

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
                Avatar(peer.shownName, connected = peer.state == LinkState.CONNECTED, modifier = Modifier.size(64.dp))
                Column(Modifier.weight(1f)) {
                    Text(peer.shownName, style = MaterialTheme.typography.headlineMedium)
                    // Under a name of the user's choosing, the one the person goes by.
                    if (peer.nickname != null) {
                        Text(
                            stringResource(R.string.contact_own_name, peer.name),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    VerifiedLabel(peer.isVerified)
                }
                IconButton(onClick = { renaming = true }) {
                    Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.contact_rename))
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                shape = MaterialTheme.shapes.extraLarge,
            ) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.contact_id), style = MaterialTheme.typography.titleMedium)
                    Text(groupedId(peer.id), fontFamily = FontFamily.Monospace)
                    Text(
                        stringResource(if (peer.isVerified) R.string.contact_verified_help else R.string.contact_unverified_help),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Someone who only asked is told nothing, and so cannot be told how long messages stay.
            if (peer.isContact) {
                TimerCard(peer.shownName, peer.timer, onSetTimer)
                KeepCard(peer.retention, usualRetention, onSetRetention)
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
                Button(
                    onClick = { onSetVerified(true) },
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.contact_verify))
                }
            }
            TextButton(
                onClick = { confirmingRemoval = true },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.contact_remove))
            }
            TextButton(
                onClick = { confirmingBlock = true },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.contact_block))
            }
        }
    }

    if (renaming) {
        var typed by rememberSaveable { mutableStateOf(peer.nickname.orEmpty()) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text(stringResource(R.string.contact_rename)) },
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
