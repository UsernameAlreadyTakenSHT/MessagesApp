package io.github.usernamealreadytakensht.messagesapp.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.usernamealreadytakensht.messagesapp.ProfileFile
import io.github.usernamealreadytakensht.messagesapp.R

/** What takes a profile to or from a file: where the file is, what opens it, and what to do if that fails. */
typealias MoveProfile = (file: Uri, passphrase: String, onFailed: () -> Unit) -> Unit

/**
 * The profile in use leaves for another phone: asks for the passphrase of the file it goes
 * in, then where to put that file. Once the file is written, the profile is erased here.
 *
 * @param onLeave the screen where the file is put is about to take the place of this one.
 */
@Composable
fun MoveOutDialog(onLeave: () -> Unit, onMove: MoveProfile, onDismiss: () -> Unit) {
    // Kept for as long as the dialog is there and no longer: nothing of it is written down.
    var passphrase by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { to ->
        if (to != null && passphrase.length >= ProfileFile.MIN_PASSPHRASE_LENGTH) {
            working = true
            failed = false
            onMove(to, passphrase) {
                working = false
                failed = true
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!working) onDismiss() },
        title = { Text(stringResource(R.string.move_out_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.move_out_help))
                Passphrase(passphrase, { passphrase = it }, R.string.move_passphrase, !working, ImeAction.Next, rule = true)
                Passphrase(again, { again = it }, R.string.move_passphrase_again, !working, ImeAction.Done)
                if (failed) Text(stringResource(R.string.move_out_failed), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            if (working) {
                CircularProgressIndicator(Modifier.size(24.dp))
            } else {
                TextButton(
                    onClick = {
                        onLeave()
                        save.launch("profile.messagesapp")
                    },
                    enabled = passphrase.length >= ProfileFile.MIN_PASSPHRASE_LENGTH && passphrase == again,
                ) { Text(stringResource(R.string.move_out_confirm)) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !working) { Text(stringResource(R.string.cancel)) } },
    )
}

/** A profile arrives from another phone: asks for the passphrase of its file, then for the file. */
@Composable
fun MoveInDialog(onLeave: () -> Unit, onMove: MoveProfile, onDismiss: () -> Unit) {
    var passphrase by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { from ->
        if (from != null && passphrase.isNotEmpty()) {
            working = true
            failed = false
            onMove(from, passphrase) {
                working = false
                failed = true
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!working) onDismiss() },
        title = { Text(stringResource(R.string.move_in_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Passphrase(passphrase, { passphrase = it }, R.string.move_passphrase, !working, ImeAction.Done)
                if (failed) Text(stringResource(R.string.move_in_failed), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            if (working) {
                CircularProgressIndicator(Modifier.size(24.dp))
            } else {
                TextButton(
                    onClick = {
                        onLeave()
                        pick.launch(arrayOf("*/*"))
                    },
                    enabled = passphrase.isNotEmpty(),
                ) { Text(stringResource(R.string.move_in_confirm)) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !working) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun Passphrase(
    value: String,
    onChange: (String) -> Unit,
    label: Int,
    enabled: Boolean,
    action: ImeAction,
    rule: Boolean = false,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(it.take(ProfileFile.MAX_PASSPHRASE_LENGTH)) },
        label = { Text(stringResource(label)) },
        supportingText = if (rule) {
            { Text(stringResource(R.string.move_passphrase_rule)) }
        } else {
            null
        },
        singleLine = true,
        enabled = enabled,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = action),
    )
}
