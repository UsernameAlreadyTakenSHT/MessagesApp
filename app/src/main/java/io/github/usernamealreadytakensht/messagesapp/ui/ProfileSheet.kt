package io.github.usernamealreadytakensht.messagesapp.ui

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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.usernamealreadytakensht.messagesapp.Profile
import io.github.usernamealreadytakensht.messagesapp.R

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
    onDelete: (id: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var draftName by rememberSaveable { mutableStateOf(name) }
    val context = LocalContext.current
    var creating by rememberSaveable { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Profile?>(null) }
    var renewingLink by rememberSaveable { mutableStateOf(false) }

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
                                context.getSystemService(ClipboardManager::class.java)
                                    .setPrimaryClip(ClipData.newPlainText("id", id))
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

            Button(
                onClick = { onSave(draftName) },
                shapes = ButtonDefaults.shapes(),
                enabled = draftName.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.save))
            }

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
            FilledTonalButton(onClick = { creating = true }, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.profile_new))
            }
        }
    }
}
