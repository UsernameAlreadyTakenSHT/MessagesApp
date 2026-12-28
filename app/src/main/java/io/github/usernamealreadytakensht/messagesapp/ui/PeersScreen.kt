package io.github.usernamealreadytakensht.messagesapp.ui

import androidx.compose.ui.res.pluralStringResource
import io.github.usernamealreadytakensht.messagesapp.p2p.Group
import io.github.usernamealreadytakensht.messagesapp.p2p.Groups
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FloatingActionButtonMenu
import androidx.compose.material3.FloatingActionButtonMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleFloatingActionButton
import androidx.compose.material3.ToggleFloatingActionButtonDefaults.animateIcon
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import io.github.usernamealreadytakensht.messagesapp.R
import io.github.usernamealreadytakensht.messagesapp.p2p.LinkState
import io.github.usernamealreadytakensht.messagesapp.p2p.PeerInfo
import io.github.usernamealreadytakensht.messagesapp.p2p.Transport
import io.github.usernamealreadytakensht.messagesapp.p2p.bluetooth.BluetoothTransport
import io.github.usernamealreadytakensht.messagesapp.p2p.tor.TorTransport
import kotlinx.coroutines.launch

private enum class Dialog { NONE, ADD_BY_ID, NEW_GROUP }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PeersScreen(
    viewModel: AppViewModel,
    peers: List<PeerInfo>,
    groups: List<Group>,
) {
    val name by viewModel.name.collectAsState()
    val port by viewModel.port.collectAsState()
    val bluetooth by viewModel.bluetooth.collectAsState()
    val tor by viewModel.tor.collectAsState()
    // Read here so that the QR code is redrawn when the onion address arrives.
    val onion by viewModel.onion.collectAsState()
    val nearby by viewModel.nearby.collectAsState()
    val unread by viewModel.unread.collectAsState()

    var dialog by rememberSaveable { mutableStateOf(Dialog.NONE) }
    var profileOpen by rememberSaveable { mutableStateOf(false) }
    var menuOpen by rememberSaveable { mutableStateOf(false) }

    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val scanInvalid = stringResource(R.string.scan_invalid)
    val addSelf = stringResource(R.string.add_self)
    val scanPrompt = stringResource(R.string.scan_prompt)
    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        // No contents: the user came back without scanning anything.
        val scanned = result.contents ?: return@rememberLauncherForActivityResult
        when (viewModel.addContact(scanned)) {
            AddResult.ADDED -> Unit
            AddResult.INVALID -> scope.launch { snackbar.showSnackbar(scanInvalid) }
            AddResult.SELF -> scope.launch { snackbar.showSnackbar(addSelf) }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.app_name), fontWeight = FontWeight.Bold)
                        Text(
                            name,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = viewModel::openOptions) {
                        Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.options))
                    }
                    FilledTonalIconButton(
                        onClick = { profileOpen = true },
                        shapes = IconButtonDefaults.shapes(),
                        modifier = Modifier.padding(end = 8.dp),
                    ) {
                        Icon(Icons.Filled.Person, contentDescription = stringResource(R.string.profile))
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButtonMenu(
                expanded = menuOpen,
                button = {
                    ToggleFloatingActionButton(checked = menuOpen, onCheckedChange = { menuOpen = it }) {
                        val icon by remember {
                            derivedStateOf { if (checkedProgress > 0.5f) Icons.Filled.Close else Icons.Filled.Add }
                        }
                        Icon(
                            painter = rememberVectorPainter(icon),
                            contentDescription = stringResource(if (menuOpen) R.string.close else R.string.add),
                            modifier = Modifier.animateIcon({ checkedProgress }),
                        )
                    }
                },
            ) {
                FloatingActionButtonMenuItem(
                    onClick = {
                        menuOpen = false
                        viewModel.expectReturn()
                        scanner.launch(
                            ScanOptions()
                                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                .setPrompt(scanPrompt)
                                .setBeepEnabled(false)
                                .setOrientationLocked(false)
                        )
                    },
                    text = { Text(stringResource(R.string.scan_qr)) },
                    icon = { Icon(painterResource(R.drawable.ic_qr), contentDescription = null) },
                )
                FloatingActionButtonMenuItem(
                    onClick = {
                        menuOpen = false
                        dialog = Dialog.ADD_BY_ID
                    },
                    text = { Text(stringResource(R.string.add_by_id)) },
                    icon = { Icon(Icons.Filled.Person, contentDescription = null) },
                )
                FloatingActionButtonMenuItem(
                    onClick = {
                        menuOpen = false
                        dialog = Dialog.NEW_GROUP
                    },
                    text = { Text(stringResource(R.string.group_new)) },
                    icon = { Icon(painterResource(R.drawable.ic_group), contentDescription = null) },
                )
            }
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
        ) {
            TransportRow(
                nearby = nearby,
                lan = port != null,
                bluetooth = bluetooth == BluetoothTransport.Status.ON,
                tor = tor,
            )

            if (peers.isEmpty() && groups.isEmpty()) {
                Searching(Modifier.weight(1f))
            } else {
                LazyColumn(
                    Modifier.weight(1f),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
                ) {
                    val count = groups.size + peers.size
                    itemsIndexed(groups, key = { _, group -> group.id }) { index, group ->
                        val from = peers.firstOrNull { it.id == group.admin }?.shownName ?: group.member(group.admin)?.name.orEmpty()
                        GroupRow(group, from, group.id in unread, index, count, onClick = { viewModel.openChat(group.id) })
                    }
                    itemsIndexed(peers, key = { _, peer -> peer.id }) { index, peer ->
                        PeerRow(peer, peer.id in unread, groups.size + index, count, tor == TorTransport.Status.ON, onClick = { viewModel.openChat(peer.id) })
                    }
                }
            }
        }
    }

    if (profileOpen) OwnProfile(viewModel, onDismiss = { profileOpen = false })

    when (dialog) {
        Dialog.ADD_BY_ID -> AddByIdDialog(
            onAdd = { typed ->
                viewModel.addContact(typed).also { result -> if (result == AddResult.ADDED) dialog = Dialog.NONE }
            },
            onDismiss = { dialog = Dialog.NONE },
        )

        Dialog.NEW_GROUP -> GroupDialog(
            title = stringResource(R.string.group_new),
            confirm = stringResource(R.string.group_create),
            named = true,
            contacts = peers.filter { it.isContact },
            // Whoever makes it is one of them.
            room = Groups.MAX_MEMBERS - 1,
            onConfirm = { groupName, ids -> if (viewModel.createGroup(groupName, ids)) dialog = Dialog.NONE },
            onDismiss = { dialog = Dialog.NONE },
        )

        Dialog.NONE -> Unit
    }
}

/** Which transports are up right now. */
@Composable
private fun TransportRow(nearby: Boolean, lan: Boolean, bluetooth: Boolean, tor: TorTransport.Status) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Scrolls rather than wrap: with a large font they do not fit side by side.
        // Wi-Fi and Bluetooth only show for someone who turned them on.
        if (nearby) {
            TransportPill(stringResource(R.string.transport_lan), lan)
            TransportPill(stringResource(R.string.transport_bluetooth), bluetooth)
        }
        TransportPill(
            stringResource(if (tor == TorTransport.Status.STARTING) R.string.transport_tor_starting else R.string.transport_tor),
            tor == TorTransport.Status.ON,
        )
    }
}

@Composable
private fun TransportPill(label: String, active: Boolean) {
    val container = if (active) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh
    val content = if (active) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.outline
    Row(
        Modifier
            .background(container, CircleShape)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier
                .size(8.dp)
                .background(if (active) ConnectedGreen else content, CircleShape)
        )
        Text(label, style = MaterialTheme.typography.labelLarge, color = content, maxLines = 1, softWrap = false)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Searching(modifier: Modifier) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            LoadingIndicator(Modifier.size(72.dp))
            Text(stringResource(R.string.searching_title), style = MaterialTheme.typography.titleLarge)
            Text(
                stringResource(R.string.searching_body),
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** A group in the list: its name, and how many are in it or who asks this device into it. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun GroupRow(group: Group, from: String, unread: Boolean, index: Int, count: Int, onClick: () -> Unit) {
    SegmentedListItem(
        onClick = onClick,
        shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
        leadingContent = {
            Box(
                Modifier.size(44.dp).background(MaterialTheme.colorScheme.secondaryContainer, MaterialShapes.Cookie9Sided.toShape()),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(R.drawable.ic_group),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        },
        supportingContent = {
            Text(
                if (group.joined) {
                    pluralStringResource(R.plurals.group_members, group.members.size, group.members.size)
                } else {
                    stringResource(R.string.group_invitation, from)
                }
            )
        },
        trailingContent = {
            // An invitation waits for an answer as a message waits to be read.
            if (unread || !group.joined) {
                val label = stringResource(R.string.unread)
                Box(
                    Modifier
                        .size(12.dp)
                        .background(MaterialTheme.colorScheme.primary, CircleShape)
                        .semantics { contentDescription = label }
                )
            }
        },
    ) {
        Text(group.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PeerRow(peer: PeerInfo, unread: Boolean, index: Int, count: Int, torOn: Boolean, onClick: () -> Unit) {
    SegmentedListItem(
        onClick = onClick,
        shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
        leadingContent = { Avatar(peer.shownName, connected = peer.state == LinkState.CONNECTED) },
        supportingContent = { Text(stateLabel(peer, torOn)) },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (peer.state == LinkState.CONNECTING) LoadingIndicator(Modifier.size(32.dp))
                // A dot and nothing else: neither how many messages wait nor what they say.
                if (unread) {
                    val label = stringResource(R.string.unread)
                    Box(
                        Modifier
                            .size(12.dp)
                            .background(MaterialTheme.colorScheme.primary, CircleShape)
                            .semantics { contentDescription = label }
                    )
                }
            }
        },
    ) {
        PeerName(peer, MaterialTheme.typography.bodyLarge)
    }
}

/** A peer's name, ticked if the user vouches for it. */
@Composable
internal fun PeerName(peer: PeerInfo, style: TextStyle) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            peer.shownName,
            style = style,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (peer.isVerified) VerifiedTick(Modifier.size(18.dp))
    }
}

/** The user's own profile, from wherever it is asked for: the contacts or the options. */
@Composable
fun OwnProfile(viewModel: AppViewModel, onDismiss: () -> Unit) {
    val name by viewModel.name.collectAsState()
    val onion by viewModel.onion.collectAsState()
    ProfileSheet(
        name = name,
        id = viewModel.selfId,
        contactLink = remember(name, onion) { viewModel.contactLink() },
        invitations = viewModel.invitations.collectAsState().value,
        onSave = { newName ->
            viewModel.rename(newName)
            onDismiss()
        },
        otherProfiles = viewModel.otherProfiles.collectAsState().value,
        onSwitch = viewModel::switchProfile,
        onNew = viewModel::newProfile,
        suggestName = viewModel::suggestName,
        onNewLink = viewModel::newLink,
        torReady = viewModel.tor.collectAsState().value == TorTransport.Status.ON,
        oneTimeLinks = viewModel.oneTimeLinks.collectAsState().value,
        oneTimeLink = viewModel::oneTimeLink,
        onNewOneTimeLink = viewModel::newOneTimeLink,
        onCancelOneTimeLink = viewModel::cancelOneTimeLink,
        onDelete = viewModel::deleteProfile,
        hidden = viewModel.hidden.collectAsState().value,
        lockKind = viewModel.lockKind.collectAsState().value,
        onHide = viewModel::hideProfile,
        onLeave = viewModel::expectReturn,
        onMoveOut = viewModel::moveOut,
        onMoveIn = viewModel::moveIn,
        onDismiss = onDismiss,
    )
}

/** A peer's initial on one of the expressive shapes; filled in when the link is up. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Avatar(name: String, connected: Boolean, modifier: Modifier = Modifier) {
    val container = if (connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer
    val content = if (connected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer
    Box(
        modifier
            .size(44.dp)
            .background(container, MaterialShapes.Cookie9Sided.toShape()),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            name.trim().take(1).uppercase().ifEmpty { "?" },
            color = content,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
internal fun transportLabel(transport: Transport): String = stringResource(
    when (transport) {
        Transport.LAN -> R.string.transport_lan
        Transport.BLUETOOTH -> R.string.transport_bluetooth
        Transport.TOR -> R.string.transport_tor
    }
)

@Composable
internal fun stateLabel(peer: PeerInfo, torOn: Boolean): String {
    val linkedVia = peer.linkedVia
    return when {
        peer.isRequest -> stringResource(R.string.state_request)
        peer.state == LinkState.CONNECTED && linkedVia != null ->
            stringResource(R.string.state_connected, transportLabel(linkedVia))

        peer.state == LinkState.CONNECTING -> stringResource(R.string.state_connecting)
        peer.routes.isNotEmpty() -> {
            val transports = peer.routes.keys.sorted().map { transportLabel(it) }
            stringResource(R.string.state_available, transports.joinToString(", "))
        }

        torOn && peer.onion != null -> stringResource(R.string.state_tor)
        else -> stringResource(R.string.state_offline)
    }
}

internal val ConnectedGreen = Color(0xFF2E9E5B)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AddByIdDialog(onAdd: (String) -> AddResult, onDismiss: () -> Unit) {
    var id by rememberSaveable { mutableStateOf("") }
    var refusal by rememberSaveable { mutableStateOf(AddResult.ADDED) }
    val invalid = refusal != AddResult.ADDED

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.add_by_id)) },
        text = {
            OutlinedTextField(
                value = id,
                onValueChange = {
                    id = it
                    refusal = AddResult.ADDED
                },
                label = { Text(stringResource(R.string.add_by_id_field)) },
                isError = invalid,
                supportingText = if (invalid) {
                    {
                        Text(
                            stringResource(
                                if (refusal == AddResult.SELF) R.string.add_self else R.string.add_by_id_invalid
                            )
                        )
                    }
                } else {
                    null
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
            )
        },
        confirmButton = {
            Button(
                onClick = { refusal = onAdd(id) },
                shapes = ButtonDefaults.shapes(),
                enabled = id.isNotBlank(),
            ) {
                Text(stringResource(R.string.add))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}
