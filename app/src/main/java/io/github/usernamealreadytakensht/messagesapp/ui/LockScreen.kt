package io.github.usernamealreadytakensht.messagesapp.ui

import io.github.usernamealreadytakensht.messagesapp.Disguise
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.usernamealreadytakensht.messagesapp.AppLock
import io.github.usernamealreadytakensht.messagesapp.LockKind
import io.github.usernamealreadytakensht.messagesapp.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Tells the lock that the app is in use, where no touch on the screen does: while writing with
 * the keyboard, listening, watching or recording.
 */
internal val LocalUsed = staticCompositionLocalOf<() -> Unit> { {} }

/**
 * What stands in place of the whole app while it is locked. [onSubmit] tries a PIN or
 * password and takes its time; [onSystemUnlock] has the phone ask in its own way.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LockScreen(
    kind: LockKind,
    waitMs: () -> Long,
    triesLeft: () -> Int?,
    onSubmit: suspend (String) -> AppLock.Attempt,
    onSystemUnlock: () -> Unit,
) {
    Scaffold { padding ->
        Column(
            Modifier
                .padding(padding)
                .imePadding()
                .fillMaxSize()
                .padding(32.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                Icons.Filled.Lock,
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Text(stringResource(R.string.lock_title, LocalAppName.current), style = MaterialTheme.typography.headlineSmall)

            if (kind == LockKind.SYSTEM) {
                // Asked once on arrival; the button is for who dismissed the question.
                LaunchedEffect(Unit) { onSystemUnlock() }
                Button(onClick = onSystemUnlock, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.lock_unlock))
                }
                return@Column
            }

            val scope = rememberCoroutineScope()
            // Kept out of the saved state on purpose: a PIN half typed is not written anywhere.
            var secret by remember { mutableStateOf("") }
            var wrong by remember { mutableStateOf(false) }
            var checking by remember { mutableStateOf(false) }
            var wait by remember { mutableLongStateOf(waitMs()) }
            var left by remember { mutableStateOf(triesLeft()) }
            LaunchedEffect(wait > 0) {
                while (wait > 0) {
                    delay(1_000)
                    wait = waitMs()
                }
            }
            // Not held back while attempts must wait: a duress code is taken at any time.
            val submit = {
                if (secret.isNotEmpty() && !checking) {
                    checking = true
                    scope.launch {
                        when (val attempt = onSubmit(secret)) {
                            AppLock.Attempt.Opened -> Unit
                            is AppLock.Attempt.Elsewhere -> Unit
                            // The app erases what it holds and stops: nothing more to show.
                            AppLock.Attempt.Erase -> Unit
                            is AppLock.Attempt.Wrong -> {
                                wrong = true
                                wait = attempt.waitMs
                                left = attempt.left
                            }
                            is AppLock.Attempt.TooSoon -> wait = attempt.waitMs
                        }
                        secret = ""
                        checking = false
                    }
                }
            }
            val focus = remember { FocusRequester() }
            // At first, and again after each attempt: the field is off while one is checked,
            // which takes the cursor away from it.
            LaunchedEffect(checking) { if (!checking) focus.requestFocus() }
            OutlinedTextField(
                value = secret,
                onValueChange = { typed ->
                    wrong = false
                    secret = (if (kind == LockKind.PIN) typed.filter { it in '0'..'9' } else typed)
                        .take(AppLock.MAX_SECRET_LENGTH)
                },
                label = { Text(stringResource(if (kind == LockKind.PIN) R.string.lock_pin else R.string.lock_password)) },
                singleLine = true,
                enabled = !checking,
                isError = wrong,
                supportingText = {
                    Column {
                        when {
                            wait > 0 -> Text(stringResource(R.string.lock_wait, formatWait(wait)))
                            wrong -> Text(stringResource(if (kind == LockKind.PIN) R.string.lock_wrong_pin else R.string.lock_wrong_password))
                        }
                        left?.let { Text(pluralStringResource(R.plurals.lock_tries_left, it, it)) }
                    }
                },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (kind == LockKind.PIN) KeyboardType.NumberPassword else KeyboardType.Password,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                modifier = Modifier
                    .widthIn(max = 320.dp)
                    .fillMaxWidth()
                    .focusRequester(focus),
            )
            Button(
                onClick = { submit() },
                enabled = secret.isNotEmpty() && !checking,
                shapes = ButtonDefaults.shapes(),
            ) {
                Text(stringResource(R.string.lock_unlock))
            }
        }
    }
}

/** A wait in words short enough for a line under a field: seconds, then minutes. */
private fun formatWait(ms: Long): String {
    val seconds = (ms + 999) / 1_000
    return if (seconds < 60) "$seconds s" else "${(seconds + 59) / 60} min"
}

/**
 * Lets the user choose how the app is locked, on the options page itself. No lock and the
 * phone's own apply as soon as chosen; a PIN or password is typed twice first. Nothing is asked
 * beforehand: whoever is in here already opened the app.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LockSection(current: LockKind, systemAvailable: Boolean, onChoose: (LockKind, String) -> Unit) {
    /** The PIN or password being typed, not in force yet. */
    var pending by rememberSaveable { mutableStateOf<LockKind?>(null) }
    /** What was just saved, until it shows as the lock in force: stretching it takes a moment. */
    var saving by remember { mutableStateOf<LockKind?>(null) }
    LaunchedEffect(current) { saving = null }
    var secret by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    val shown = pending ?: saving ?: current
    val start = { kind: LockKind? ->
        pending = kind
        saving = null
        secret = ""
        again = ""
    }

    Column(Modifier.selectableGroup()) {
        Choice(stringResource(R.string.lock_none), stringResource(R.string.lock_none_help), shown == LockKind.NONE) {
            start(null)
            if (current != LockKind.NONE) onChoose(LockKind.NONE, "")
        }
        Choice(stringResource(R.string.lock_pin), stringResource(R.string.lock_pin_help), shown == LockKind.PIN) {
            start(LockKind.PIN)
        }
        Choice(stringResource(R.string.lock_password), stringResource(R.string.lock_password_help), shown == LockKind.PASSWORD) {
            start(LockKind.PASSWORD)
        }
        Choice(
            stringResource(R.string.lock_system),
            stringResource(if (systemAvailable) R.string.lock_system_help else R.string.lock_system_unavailable),
            shown == LockKind.SYSTEM,
            enabled = systemAvailable,
        ) {
            start(null)
            if (current != LockKind.SYSTEM) onChoose(LockKind.SYSTEM, "")
        }
    }

    val kind = pending ?: return
    val pin = kind == LockKind.PIN
    val keyboard = KeyboardOptions(keyboardType = if (pin) KeyboardType.NumberPassword else KeyboardType.Password)
    val clean = { typed: String ->
        (if (pin) typed.filter { it in '0'..'9' } else typed).take(AppLock.MAX_SECRET_LENGTH)
    }
    Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(
            value = secret,
            onValueChange = { secret = clean(it) },
            label = { Text(stringResource(if (pin) R.string.lock_new_pin else R.string.lock_new_password)) },
            supportingText = {
                Text(stringResource(
                    if (pin) R.string.lock_pin_rule else R.string.lock_password_rule,
                    if (pin) AppLock.MIN_PIN_LENGTH else AppLock.MIN_PASSWORD_LENGTH,
                ))
            },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = keyboard.copy(imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = again,
            onValueChange = { again = clean(it) },
            label = { Text(stringResource(R.string.lock_again)) },
            isError = again.isNotEmpty() && again != secret,
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = keyboard.copy(imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            stringResource(R.string.lock_strict),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )
        Text(
            stringResource(R.string.lock_no_recovery),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = {
                    onChoose(kind, secret)
                    start(null)
                    saving = kind
                },
                enabled = AppLock.isAcceptable(kind, secret) && secret == again,
                shapes = ButtonDefaults.shapes(),
            ) { Text(stringResource(R.string.save)) }
            TextButton(onClick = { start(null) }, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.cancel))
            }
        }
    }
}

@Composable
private fun autoLockLabel(ms: Long): String =
    if (ms == 0L) stringResource(R.string.auto_lock_leaving) else stringResource(R.string.auto_lock_after, durationLabel(ms))

@Composable
private fun eraseLabel(tries: Int): String =
    if (tries == 0) stringResource(R.string.timer_off) else pluralStringResource(R.plurals.erase_after_tries, tries, tries)

/**
 * What goes with a lock, under the choice of one: when the app locks by itself and, with a PIN
 * or password, what erases everything: wrong attempts, and a second secret, the duress code.
 * [onDuress] sets that code, or removes it given null, and says whether it was taken.
 *
 * All of it always shows, greyed where the lock chosen does not allow it: without a lock
 * nothing of it applies, and the phone's own lock counts its own attempts.
 */
@Composable
fun LockExtras(
    kind: LockKind,
    autoLockMs: Long,
    onAutoLock: (Long) -> Unit,
    eraseAfter: Int,
    onEraseAfter: (Int) -> Unit,
    duress: Boolean,
    onDuress: suspend (String?) -> Boolean,
) {
    val locked = kind != LockKind.NONE
    val secret = kind == LockKind.PIN || kind == LockKind.PASSWORD
    var picking by remember { mutableIntStateOf(0) }
    SettingsDivider()
    SettingsRow(
        stringResource(R.string.auto_lock_title),
        summary = autoLockLabel(autoLockMs),
        enabled = locked,
        onClick = { picking = 1 },
    )
    if (picking == 1 && locked) {
        ChoiceDialog(
            title = stringResource(R.string.auto_lock_title),
            options = (AppLock.AUTO_LOCK_CHOICES + autoLockMs).distinct().sorted().map { it to autoLockLabel(it) },
            selected = autoLockMs,
            onSelect = onAutoLock,
            onDismiss = { picking = 0 },
        )
    }
    val pin = kind != LockKind.PASSWORD
    SettingsRow(
        stringResource(R.string.erase_after_title),
        summary = eraseLabel(eraseAfter),
        enabled = secret,
        onClick = { picking = 2 },
    )
    if (picking == 2 && secret) {
        ChoiceDialog(
            title = stringResource(R.string.erase_after_title),
            options = (AppLock.ERASE_CHOICES + eraseAfter).distinct().sorted().map { it to eraseLabel(it) },
            selected = eraseAfter,
            onSelect = onEraseAfter,
            onDismiss = { picking = 0 },
        )
    }
    SettingsRow(
        stringResource(if (pin) R.string.duress_pin else R.string.duress_password),
        summary = stringResource(if (duress) R.string.duress_on else R.string.timer_off),
        enabled = secret,
        onClick = { picking = 3 },
    )
    if (picking == 3 && secret) {
        CodeDialog(
            pin, duress,
            title = stringResource(if (pin) R.string.duress_pin else R.string.duress_password),
            help = stringResource(R.string.duress_help),
            onCode = onDuress,
            onDismiss = { picking = 0 },
        )
    }
}

/**
 * Where a second code is typed, twice, or removed: the duress code, or the one of a hidden
 * profile. [onCode] says whether it will do; null takes away the one there is.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun CodeDialog(
    pin: Boolean,
    set: Boolean,
    title: String,
    help: String,
    onCode: suspend (String?) -> Boolean,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val kind = if (pin) LockKind.PIN else LockKind.PASSWORD
    var secret by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    /** It already opens something. */
    var refused by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val keyboard = KeyboardOptions(keyboardType = if (pin) KeyboardType.NumberPassword else KeyboardType.Password)
    val clean = { typed: String ->
        (if (pin) typed.filter { it in '0'..'9' } else typed).take(AppLock.MAX_SECRET_LENGTH)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(help, Modifier.padding(bottom = 8.dp))
                OutlinedTextField(
                    value = secret,
                    onValueChange = {
                        secret = clean(it)
                        refused = false
                    },
                    label = { Text(stringResource(if (pin) R.string.lock_pin else R.string.lock_password)) },
                    isError = refused,
                    supportingText = {
                        Text(
                            if (refused) {
                                stringResource(R.string.duress_same)
                            } else {
                                stringResource(
                                    if (pin) R.string.lock_pin_rule else R.string.lock_password_rule,
                                    if (pin) AppLock.MIN_PIN_LENGTH else AppLock.MIN_PASSWORD_LENGTH,
                                )
                            }
                        )
                    },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = keyboard.copy(imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = again,
                    onValueChange = { again = clean(it) },
                    label = { Text(stringResource(R.string.lock_again)) },
                    isError = again.isNotEmpty() && again != secret,
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = keyboard.copy(imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    saving = true
                    scope.launch {
                        if (onCode(secret)) {
                            onDismiss()
                        } else {
                            refused = true
                            saving = false
                        }
                    }
                },
                enabled = !saving && AppLock.isAcceptable(kind, secret) && secret == again,
                shapes = ButtonDefaults.shapes(),
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            Row {
                if (set) {
                    TextButton(
                        onClick = {
                            scope.launch {
                                onCode(null)
                                onDismiss()
                            }
                        },
                        shapes = ButtonDefaults.shapes(),
                    ) { Text(stringResource(R.string.duress_remove)) }
                }
                TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}

/** The name the app goes by on this phone: its own, or the one it passes for, see [Disguise]. */
internal val LocalAppName = staticCompositionLocalOf { "MessagesApp" }
