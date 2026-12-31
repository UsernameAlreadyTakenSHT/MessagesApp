package io.github.usernamealreadytakensht.messagesapp

import io.github.usernamealreadytakensht.messagesapp.p2p.LiveSession
import io.github.usernamealreadytakensht.messagesapp.p2p.Call
import android.provider.Settings
import android.net.Uri
import io.github.usernamealreadytakensht.messagesapp.p2p.PeerInfo
import io.github.usernamealreadytakensht.messagesapp.p2p.Succession
import io.github.usernamealreadytakensht.messagesapp.p2p.Groups
import androidx.core.content.edit
import io.github.usernamealreadytakensht.messagesapp.p2p.tor.Bridges
import android.app.ActivityManager
import android.os.Process
import android.os.SystemClock
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import io.github.usernamealreadytakensht.messagesapp.p2p.KeyPairSigner
import io.github.usernamealreadytakensht.messagesapp.p2p.Capture
import io.github.usernamealreadytakensht.messagesapp.p2p.ChatMessage
import io.github.usernamealreadytakensht.messagesapp.p2p.Deletion
import io.github.usernamealreadytakensht.messagesapp.p2p.Keys
import io.github.usernamealreadytakensht.messagesapp.p2p.MessageTimer
import io.github.usernamealreadytakensht.messagesapp.p2p.Retention
import io.github.usernamealreadytakensht.messagesapp.p2p.P2pNode
import io.github.usernamealreadytakensht.messagesapp.p2p.Signer
import io.github.usernamealreadytakensht.messagesapp.p2p.Transport
import io.github.usernamealreadytakensht.messagesapp.p2p.bluetooth.BluetoothTransport
import io.github.usernamealreadytakensht.messagesapp.p2p.lan.LanDiscovery
import io.github.usernamealreadytakensht.messagesapp.p2p.tor.TorTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.spec.ECGenParameterSpec
import java.util.UUID

/** A profile one can change to, as the list shows it. */
data class Profile(val id: String, val name: String)

/** What a message that arrives while the app is off screen puts in the notifications. */
enum class MessageNotifications {
    /** Nothing: the message waits in the app. */
    OFF,

    /** That a message arrived, without saying from whom or what it says. */
    HIDDEN,
}

/**
 * Owns the profile and the network side of the app, which live as long as the process, not as
 * a screen: the identity key, the node, and the transports that feed it.
 */
class MessagesApplication : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** What belongs to the app whoever uses it: the list of profiles and the settings. */
    private val appPrefs by lazy { getSharedPreferences("app", Context.MODE_PRIVATE) }

    /**
     * The profile in use. Each profile is a separate identity: its own key, name, contacts,
     * conversations and Tor address. One is in use at a time, for the life of the process:
     * changing it restarts the app, so that nothing of one profile lingers into another.
     */
    val activeProfile: String by lazy { appPrefs.getString(KEY_ACTIVE, null) ?: FIRST_PROFILE }

    private val prefs by lazy { getSharedPreferences(prefsName(activeProfile), Context.MODE_PRIVATE) }

    private fun profileIds(): List<String> {
        val saved = appPrefs.getString(KEY_PROFILES, null) ?: return listOf(FIRST_PROFILE)
        return try {
            JSONArray(saved).let { ids -> List(ids.length(), ids::getString) }
        } catch (_: JSONException) {
            listOf(FIRST_PROFILE)
        }
    }

    private val _otherProfiles by lazy { MutableStateFlow(readOtherProfiles()) }

    /** The profiles one can change to: all but the one in use. */
    val otherProfiles: StateFlow<List<Profile>> get() = _otherProfiles.asStateFlow()

    /** The profiles that only open with a code of their own, and show in no list, see [hideProfile]. */
    private val hiddenProfiles get() = lock.doors.value

    /** Whether the profile in use is one of those. */
    val hidden: StateFlow<Boolean> by lazy {
        lock.doors.map { activeProfile in it }.stateIn(scope, SharingStarted.Eagerly, activeProfile in lock.doors.value)
    }

    /**
     * Hides the profile in use behind [secret], a code of the same sort as the app's lock:
     * from then on it is in no list, and opens when that code is given on the lock screen in
     * place of the usual one. With null, it is a profile like the others again. False if the
     * code will not do, or if no other profile would be left for the usual code to open.
     *
     * It hides from whoever looks at the app, not from whoever reads its files.
     */
    fun hideProfile(secret: String?): Boolean {
        if (secret == null) {
            lock.removeDoor(activeProfile)
        } else {
            if (profileIds().none { it != activeProfile && it !in hiddenProfiles }) return false
            if (!lock.setDoor(activeProfile, secret)) return false
        }
        _otherProfiles.value = readOtherProfiles()
        return true
    }

    /** The profile the usual code opens when a hidden one is in use: the last one used that is not. */
    private fun shownProfile(): String? {
        val shown = profileIds().filter { it !in hiddenProfiles }
        return appPrefs.getString(KEY_SHOWN, null)?.takeIf { it in shown } ?: shown.firstOrNull()
    }

    /**
     * The right code was given for another profile than the one in use: the app starts again
     * on that one, open, without anything of this one having shown.
     */
    fun openElsewhere(attempt: AppLock.Attempt.Elsewhere) {
        val target = attempt.door ?: shownProfile()
        if (target == null || target !in profileIds()) return
        handOver(attempt.master)
        appPrefs.edit().putString(KEY_ACTIVE, target).commit()
        restart()
    }

    /**
     * Leaves the master key for the run of the app that starts next, for a few seconds and
     * under a key of this phone: starting again then does not ask who is there once more.
     */
    private fun handOver(master: ByteArray?) {
        val until = System.currentTimeMillis() + HANDOVER_MS
        val sealed = master?.let { Base64.encodeToString(StorageKey.wrap(MASTER_KEY_ALIAS, it), Base64.NO_WRAP) }
        appPrefs.edit().putLong(KEY_HANDOVER_UNTIL, until).putString(KEY_HANDOVER, sealed).commit()
    }

    /** Takes what [handOver] left, once: it is gone from the phone before anything is done with it. */
    private fun takeOver(lock: AppLock) {
        if (!appPrefs.contains(KEY_HANDOVER_UNTIL)) return
        val left = appPrefs.getLong(KEY_HANDOVER_UNTIL, 0) - System.currentTimeMillis()
        val sealed = appPrefs.getString(KEY_HANDOVER, null)
        appPrefs.edit().remove(KEY_HANDOVER_UNTIL).remove(KEY_HANDOVER).commit()
        if (left !in 0..HANDOVER_MS) return
        val master = try {
            sealed?.let { StorageKey.unwrap(MASTER_KEY_ALIAS, Base64.decode(it, Base64.NO_WRAP)) }
        } catch (_: IllegalArgumentException) {
            null
        }
        lock.takeOver(master)
        master?.fill(0)
    }

    private fun readOtherProfiles() = profileIds().filter { it != activeProfile && it !in hiddenProfiles }.map { id ->
        Profile(id, getSharedPreferences(prefsName(id), Context.MODE_PRIVATE).getString(KEY_NAME, null) ?: id)
    }

    /** Creates a profile called [name] and changes to it. Its key is made on first use. */
    fun newProfile(name: String) {
        val clean = name.trim().take(MAX_NAME_LENGTH)
        if (clean.isEmpty()) return
        val id = UUID.randomUUID().toString().take(8)
        getSharedPreferences(prefsName(id), Context.MODE_PRIVATE).edit().putString(KEY_NAME, clean).commit()
        appPrefs.edit().putString(KEY_PROFILES, JSONArray(profileIds() + id).toString()).commit()
        switchProfile(id)
    }

    /** Changes to the profile [id], which restarts the app. */
    fun switchProfile(id: String) {
        if (id == activeProfile || id !in profileIds()) return
        appPrefs.edit().putString(KEY_PROFILES, JSONArray(profileIds()).toString()).putString(KEY_ACTIVE, id)
            // Where the usual code leads back to from a hidden profile.
            .apply { if (activeProfile !in hiddenProfiles) putString(KEY_SHOWN, activeProfile) }
            .commit()
        restart()
    }

    /** Erases the profile [id] for good: key, contacts, conversations, Tor address. */
    fun deleteProfile(id: String) {
        if (id == activeProfile) return
        // The usual code must have a profile to open.
        if (profileIds().none { it != id && it !in hiddenProfiles }) return
        lock.removeDoor(id)
        appPrefs.edit().putString(KEY_PROFILES, JSONArray(profileIds() - id).toString()).commit()
        wipe(id)
        _otherProfiles.value = readOtherProfiles()
    }

    /** Erases what the profile [id] keeps on this phone. The keys go first: without them the rest cannot be read. */
    private fun wipe(id: String) {
        deleteKeys(id)
        deleteSharedPreferences(prefsName(id))
        deleteSharedPreferences(torPrefsName(id))
        deleteDatabase(databaseName(id))
        File(filesDir, mediaDirName(id)).deleteRecursively()
    }

    private fun deleteKeys(id: String) {
        StorageKey.delete(storageKeyAlias(id))
        try {
            KeyStore.getInstance(KEYSTORE).apply { load(null) }.deleteEntry(keyAlias(id))
        } catch (e: Exception) {
            Log.w(TAG, "Cannot delete the key of a profile", e)
        }
    }

    /**
     * Saves the profile in use to [to], a file that [passphrase] opens on another phone, then
     * erases it from this one: the app starts again without it. [onFailed] is called, and
     * nothing is erased, if the file could not be written and read back as it should be.
     *
     * The key of a profile never leaves the phone that made it. What goes in the file is its
     * word that the phone the file is opened on comes next, see [Succession]: contacts, groups
     * and addresses follow; conversations stay behind and go with the rest.
     */
    fun moveOut(to: Uri, passphrase: String, onFailed: () -> Unit) {
        scope.launch(Dispatchers.IO) {
            val saved = try {
                val profile = exported()
                val file = ProfileFile.seal(profile, passphrase)
                contentResolver.openOutputStream(to, "wt")?.use { it.write(file) } ?: throw IOException("No file to write to")
                // Read back and opened: once this profile is erased, that file is all there is of it.
                val back = contentResolver.openInputStream(to)?.use { it.readBytes() } ?: throw IOException("No file to read")
                back.contentEquals(file) && ProfileFile.open(back, passphrase) == profile
            } catch (e: Exception) {
                Log.w(TAG, "Cannot save the profile to a file", e)
                false
            }
            if (!saved) {
                note("The profile could not be saved to a file: nothing was erased")
                launch(Dispatchers.Main) { onFailed() }
                return@launch
            }
            val gone = activeProfile
            val next = profileIds().filter { it != gone && it !in hiddenProfiles }
                .let { shown -> appPrefs.getString(KEY_SHOWN, null)?.takeIf { it in shown } ?: shown.firstOrNull() }
            lock.removeDoor(gone)
            appPrefs.edit().putString(KEY_ERASING, gone).apply { if (next != null) putString(KEY_ACTIVE, next) }.commit()
            // At once, whatever becomes of the rest: from here on this phone cannot speak for it.
            deleteKeys(gone)
            restart()
        }
    }

    /** Finishes, when the app starts, what [moveOut] began: the profile that left is erased. */
    private fun finishErasing() {
        val gone = appPrefs.getString(KEY_ERASING, null) ?: return
        wipe(gone)
        val edit = appPrefs.edit().remove(KEY_ERASING)
        // With no other profile to go to, it stays as an empty one, to be named anew.
        if (gone != activeProfile) edit.putString(KEY_PROFILES, JSONArray(profileIds() - gone).toString())
        edit.commit()
    }

    /** What [moveOut] writes of the profile in use. */
    private fun exported(): String {
        val keys = JSONObject()
        for (name in torKeys.names()) torKeys.load(name)?.let { keys.put(name, it) }
        val settings = JSONObject()
        for ((name, value) in prefs.all) {
            if (name !in MOVED_SETTINGS) continue
            when (value) {
                is Boolean -> settings.put(name, JSONObject().put("b", value))
                is Int -> settings.put(name, JSONObject().put("i", value))
                is Long -> settings.put(name, JSONObject().put("l", value))
                else -> Unit
            }
        }
        val contacts = node.peers.value.values.filter { it.isContact }
        val profile = JSONObject()
            .put("v", 1)
            .put("name", profileName.value)
            .put("contacts", contactsJson(contacts.map(::saved)))
            .put("blocked", blockedJson(node.blocked.value))
            .put("groups", Groups.encode(node.groups.value.values.filter { it.isShown }))
            .put("tor", keys)
            .put("settings", settings)
            .put("ticket", Succession.ticket(signer))
        // A profile that already came from another phone keeps what it showed for that.
        readSealed(KEY_MOVED)?.let { before ->
            try {
                JSONObject(before).optJSONArray("chain")?.let { profile.put("chain", it) }
            } catch (e: JSONException) {
                Log.w(TAG, "Unreadable record of a move", e)
            }
        }
        return profile.toString()
    }

    /**
     * Takes the profile kept in the file [from], which [passphrase] opens: the app starts
     * again on it, as one more profile, or as the first if this phone has none yet.
     * [onFailed] is called if the file is not one, or the passphrase not its own.
     */
    fun moveIn(from: Uri, passphrase: String, onFailed: () -> Unit) {
        scope.launch(Dispatchers.IO) {
            val staged = try {
                val file = contentResolver.openInputStream(from)?.use { input ->
                    // No more than a profile can weigh is read of whatever was picked.
                    val read = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(64 * 1024)
                    while (read.size() <= ProfileFile.MAX_BYTES) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        read.write(buffer, 0, count)
                    }
                    read.toByteArray().takeIf { it.size <= ProfileFile.MAX_BYTES }
                }
                val profile = file?.let { ProfileFile.open(it, passphrase) }
                val name = profile?.let { JSONObject(it) }?.takeIf { it.has("ticket") && it.has("contacts") && it.has("tor") }
                    ?.getString("name")?.trim()?.take(MAX_NAME_LENGTH)?.ifEmpty { null }
                if (profile == null || name == null) {
                    false
                } else {
                    val first = !_hasProfile.value
                    val id = if (first) activeProfile else UUID.randomUUID().toString().take(8)
                    // Until the app starts again on it, under a key of this phone.
                    val kept = Base64.encodeToString(StorageKey.wrap(IMPORT_KEY_ALIAS, profile.toByteArray()), Base64.NO_WRAP)
                    getSharedPreferences(prefsName(id), Context.MODE_PRIVATE).edit()
                        .putString(KEY_NAME, name).putString(KEY_IMPORT, kept).commit()
                    if (first) {
                        restart()
                    } else {
                        appPrefs.edit().putString(KEY_PROFILES, JSONArray(profileIds() + id).toString()).commit()
                        switchProfile(id)
                    }
                    true
                }
            } catch (e: Exception) {
                Log.w(TAG, "Cannot take a profile from a file", e)
                false
            }
            if (!staged) launch(Dispatchers.Main) { onFailed() }
        }
    }

    /**
     * The profile in use was just taken from a file, see [moveIn]: writes down what came with
     * it, under the keys of this phone, before anything is read of it. The key of this phone
     * takes the place of the one the profile had, and what proves it is kept to be shown.
     */
    private fun takeImport() {
        val kept = prefs.getString(KEY_IMPORT, null) ?: return
        try {
            val bytes = StorageKey.unwrap(IMPORT_KEY_ALIAS, Base64.decode(kept, Base64.NO_WRAP)) ?: throw JSONException("Cannot be opened")
            val profile = JSONObject(String(bytes))
            val ticket = profile.getJSONObject("ticket")
            val oldId = Keys.fingerprint(Keys.decode(ticket.getString("key")) ?: throw JSONException("No key"))
            val step = Succession.claim(ticket, signer.publicKey) ?: throw JSONException("The ticket does not hold")
            val ownId = Keys.fingerprint(signer.publicKey)

            val contacts = profile.getString("contacts")
            writeSealed(KEY_CONTACTS, contacts, now = true)
            writeSealed(KEY_BLOCKED, profile.getString("blocked"), now = true)
            val groups = Groups.decode(profile.getString("groups")).map { it.replacing(oldId, ownId) }
            writeSealed(KEY_GROUPS, Groups.encode(groups), now = true)

            // The addresses contacts and groups reach this profile at: they stay the same.
            val torPrefs = getSharedPreferences(torPrefsName(activeProfile), Context.MODE_PRIVATE)
            val keys = profile.getJSONObject("tor")
            val others = JSONObject()
            for (name in keys.keys()) {
                if (name == TorTransport.INVITE || name == TorTransport.SHARED) writeSealed(name, keys.getString(name), now = true, to = torPrefs)
                else others.put(name, keys.getString(name))
            }
            writeSealed(KEY_TOR_KEYS, others.toString(), now = true, to = torPrefs)

            val settings = profile.optJSONObject("settings") ?: JSONObject()
            val edit = prefs.edit()
            for (name in settings.keys()) {
                if (name !in MOVED_SETTINGS) continue
                val value = settings.getJSONObject(name)
                when {
                    value.has("b") -> edit.putBoolean(name, value.getBoolean("b"))
                    value.has("i") -> edit.putInt(name, value.getInt("i"))
                    value.has("l") -> edit.putLong(name, value.getLong("l"))
                }
            }
            edit.commit()

            // Contacts and the others of its groups know this profile under the key it had:
            // each is shown the proof. So is whoever comes by a way given out before.
            val untold = HashSet<String>()
            val list = JSONArray(contacts)
            for (i in 0 until list.length()) {
                list.getJSONObject(i).takeIf { !it.optBoolean("request") }?.let { untold += it.getString("id") }
            }
            for (group in groups) untold += group.members.map { it.id } + group.admin
            untold -= ownId
            val doors = keys.keys().asSequence().filterNot { it.startsWith(TorTransport.PEER) }.toList()
            val moved = JSONObject()
                .put("chain", Succession.extend(profile.optJSONArray("chain"), step))
                .put("untold", JSONArray(untold))
                .put("doors", JSONArray(doors))
            writeSealed(KEY_MOVED, moved.toString(), now = true)
            note("Profile taken from another phone: it was ${oldId.take(6)}, it is ${ownId.take(6)} here")
        } catch (e: Exception) {
            // Whatever it is, the app must start: the file is still there to be taken again.
            Log.e(TAG, "The profile taken from a file cannot be read", e)
            note("The profile taken from a file could not be read")
        } finally {
            prefs.edit().remove(KEY_IMPORT).commit()
        }
    }

    private fun restoreMoved(node: P2pNode) {
        val saved = readSealed(KEY_MOVED) ?: return
        try {
            val moved = JSONObject(saved)
            val untold = moved.optJSONArray("untold") ?: JSONArray()
            val doors = moved.optJSONArray("doors") ?: JSONArray()
            node.restoreSuccession(
                moved.optJSONArray("chain"),
                List(untold.length(), untold::getString).toSet(),
                List(doors.length(), doors::getString).toSet(),
            )
        } catch (e: JSONException) {
            Log.w(TAG, "Unreadable record of a move", e)
        }
    }

    private fun saveUntold(untold: Set<String>) {
        val saved = readSealed(KEY_MOVED) ?: return
        try {
            writeSealed(KEY_MOVED, JSONObject(saved).put("untold", JSONArray(untold)).toString(), now = true)
        } catch (e: JSONException) {
            Log.w(TAG, "Unreadable record of a move", e)
        }
    }

    /** The link was made anew: whoever comes by it never knew the key this profile had before. */
    private fun closeMovedDoor(door: String) {
        node.closeMovedDoor(door)
        val saved = readSealed(KEY_MOVED) ?: return
        try {
            val moved = JSONObject(saved)
            val doors = moved.optJSONArray("doors") ?: return
            val left = List(doors.length(), doors::getString) - door
            writeSealed(KEY_MOVED, moved.put("doors", JSONArray(left)).toString(), now = true)
        } catch (e: JSONException) {
            Log.w(TAG, "Unreadable record of a move", e)
        }
    }

    private val _bridges by lazy {
        MutableStateFlow(
            try {
                Bridges.Mode.valueOf(appPrefs.getString(KEY_BRIDGES, null) ?: Bridges.Mode.OFF.name)
            } catch (_: IllegalArgumentException) {
                Bridges.Mode.OFF
            }
        )
    }

    /** How Tor is reached: by itself, or through bridges where it is blocked or should not show. */
    val bridges: StateFlow<Bridges.Mode> get() = _bridges.asStateFlow()

    /**
     * The app stopped twice in a row while the bridges were starting: Tor is left alone until
     * the user chooses again, rather than going on without them or stopping the app each time.
     */
    val bridgesFailed: Boolean by lazy { appPrefs.getInt(KEY_BRIDGES_TRYING, 0) >= 2 }

    /** Said once, not at every return to the app. */
    private var toldBridges = false

    /** The bridges the user wrote, for [Bridges.Mode.CUSTOM]. */
    val customBridges: String get() = appPrefs.getString(KEY_BRIDGE_LINES, null).orEmpty()

    /**
     * Changes how Tor is reached, which restarts the app: Tor reads it when it starts.
     * [custom] is what to use for [Bridges.Mode.CUSTOM]; false if it is not bridges.
     */
    fun setBridges(mode: Bridges.Mode, custom: String? = null): Boolean {
        val lines = if (mode == Bridges.Mode.CUSTOM) Bridges.parse(custom ?: customBridges) ?: return false else null
        if (mode == _bridges.value && lines == null && !bridgesFailed) return true
        appPrefs.edit().putString(KEY_BRIDGES, mode.name).remove(KEY_BRIDGES_TRYING)
            .apply { if (lines != null) putString(KEY_BRIDGE_LINES, lines.joinToString("\n")) }
            .commit()
        restart()
        return true
    }

    private val _cover by lazy { MutableStateFlow(prefs.getBoolean(KEY_COVER, false)) }

    /** Whether nothing is sent to contacts now and then to hide when something is, see [P2pNode.cover]. */
    val cover: StateFlow<Boolean> get() = _cover.asStateFlow()

    fun setCover(on: Boolean) {
        prefs.edit { putBoolean(KEY_COVER, on) }
        _cover.value = on
        node.cover = on
    }

    /** Asks Tor for new routes; [onDone] is told whether it took them. */
    fun newTorIdentity(onDone: (Boolean) -> Unit) {
        scope.launch { onDone(tor.newIdentity()) }
    }

    /** Starts the app again from scratch, on whatever the settings now say. */
    private fun restart() {
        // Still open after starting again, for who was in.
        if (!lock.locked.value) handOver(lock.handOver())
        stopService(Intent(this, NodeService::class.java))
        startActivity(Intent.makeRestartActivityTask(ComponentName(this, MainActivity::class.java)))
        Runtime.getRuntime().exit(0)
    }

    private val _nearby by lazy { MutableStateFlow(appPrefs.getBoolean(KEY_NEARBY, false)) }

    /**
     * Whether to also find and reach contacts directly, over Wi-Fi and Bluetooth. Off unless the
     * user asks: it tells everyone around this profile's identifier, where Tor tells nobody.
     */
    val nearby: StateFlow<Boolean> get() = _nearby.asStateFlow()

    /** Turns [nearby] on or off, which restarts the app. */
    fun setNearby(on: Boolean) {
        if (on == _nearby.value) return
        appPrefs.edit().putBoolean(KEY_NEARBY, on).commit()
        restart()
    }

    private val _screenSecurity by lazy { MutableStateFlow(appPrefs.getBoolean(KEY_SCREEN_SECURITY, true)) }

    /**
     * Whether what the app shows stays out of screenshots, screen recordings and the picture
     * Android keeps for the list of recent apps. For every profile alike.
     */
    val screenSecurity: StateFlow<Boolean> get() = _screenSecurity.asStateFlow()

    fun setScreenSecurity(on: Boolean) {
        appPrefs.edit().putBoolean(KEY_SCREEN_SECURITY, on).apply()
        _screenSecurity.value = on
    }

    /** Whether Android says the app is in a screen recording right now. */
    @Volatile
    private var recorded = false

    /** Whether the app keeps itself out of what captures the screen, as [MainActivity] sets it. */
    private val screenProtected get() = _screenSecurity.value || lock.kind.value != LockKind.NONE

    /** Android says a picture of the screen was taken while the app was on it. */
    fun onScreenshot() = captured(if (screenProtected) Capture.SCREENSHOT_BLOCKED else Capture.SCREENSHOT)

    /** Android says the app started, or stopped, being in a screen recording. */
    fun onScreenRecording(visible: Boolean) {
        recorded = visible
        if (visible) captured(if (screenProtected) Capture.RECORDING_BLOCKED else Capture.RECORDING)
    }

    /** Whoever the conversation on screen is with is told that it was captured. */
    private fun captured(what: Capture) {
        // A live session covers whatever conversation was open.
        val peerId = inSessionWith ?: reading ?: return
        // Behind the lock, no conversation is on screen to be captured.
        if (!isVisible || lock.locked.value) return
        node.postCapture(peerId, what)
    }

    private val _startAtBoot by lazy { MutableStateFlow(appPrefs.getBoolean(KEY_START_AT_BOOT, false)) }

    /** Whether the app starts by itself once the phone has been turned on and unlocked. */
    val startAtBoot: StateFlow<Boolean> get() = _startAtBoot.asStateFlow()

    fun setStartAtBoot(on: Boolean) {
        appPrefs.edit().putBoolean(KEY_START_AT_BOOT, on).apply()
        _startAtBoot.value = on
        applyStartAtBoot()
    }

    /**
     * Makes Android's side agree with the option: off, the app is not even woken when the
     * phone starts. Done again each time the app is opened, in case Android lost it.
     */
    private fun applyStartAtBoot() {
        val wanted =
            if (_startAtBoot.value) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        val receiver = ComponentName(this, BootReceiver::class.java)
        try {
            if (packageManager.getComponentEnabledSetting(receiver) != wanted) {
                packageManager.setComponentEnabledSetting(receiver, wanted, PackageManager.DONT_KILL_APP)
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Cannot set whether to start with the phone", e)
        }
    }

    /** The phone was just turned on: go on the air behind the notification, if asked to. */
    fun onBoot() {
        if (!_startAtBoot.value || !_hasProfile.value) return
        note(if (lock.unsealed.value) "Started with the phone" else "Started with the phone, waiting to be unlocked")
        NodeService.start(this)
        startTransports()
    }

    private val signer: Signer by lazy { loadOrCreateIdentityKey() }

    val node: P2pNode by lazy {
        P2pNode(signer, profileName.value, scope).also { node ->
            node.onEvent = ::note
            takeImport()
            node.acceptsRequests = prefs.getBoolean(KEY_INVITATIONS, true)
            node.cover = prefs.getBoolean(KEY_COVER, false)
            restoreContacts(node)
            restoreMoved(node)
            // After the contacts are back: it is for those who come from now on.
            node.defaultTimer = _defaultTimer.value
            restoreBlocked(node)
            restoreDeletions(node)
            restoreGone(node)
            node.restoreGroups(Groups.decode(readSealed(KEY_GROUPS) ?: "[]"))
            // Before the conversations are back: what is no longer kept never shows.
            node.setRetention(_retention.value)
            val store = MessageStore(this, databaseName(activeProfile), storage)
            val stored = store.load()
            node.restoreMessages(withOldReadMarks(stored))
            node.attachments = media
            keepMedia(node, stored, store.allRead)
            // What arrives in the conversation on screen is seen at once.
            scope.launch { node.messages.collect { markRead() } }
            scope.launch { soundCalls(node) }
            scope.launch { readAfterSessions(node) }
            scope.launch { node.blocked.drop(1).collect(::saveBlocked) }
            scope.launch { node.deletions.drop(1).collect(::saveDeletions) }
            scope.launch { node.gone.drop(1).collect(::saveGone) }
            scope.launch { node.untold.drop(1).collect(::saveUntold) }
            // At once: a group left must stay so even if the app is killed right after.
            scope.launch { node.groups.drop(1).collect { writeSealed(KEY_GROUPS, Groups.encode(it.values), now = true) } }
            // A state flow hands over the latest state: a burst of changes is written once.
            scope.launch(Dispatchers.IO) { node.messages.collect(store::save) }
            scope.launch {
                node.peers
                    .map { peers ->
                        peers.values.filter { it.isContact || it.isRequest }.map(::saved)
                    }
                    .distinctUntilChanged()
                    .collect(::saveContacts)
            }
        }
    }

    /** Where the pictures, films and voices of the conversations are kept, each encrypted on its own. */
    val media: MediaFiles by lazy { MediaFiles(File(filesDir, mediaDirName(activeProfile))) }

    /**
     * An empty file for a film or a voice being recorded. Android's recorders only write to a
     * file: it is there for as long as the recording takes to be kept encrypted, or given up.
     */
    fun captureFile(): File = File(File(cacheDir, CAPTURE_DIR).apply { mkdirs() }, UUID.randomUUID().toString())

    /**
     * Keeps the files of attachments in step with the messages: one whose message is gone,
     * deleted, out of time or no longer kept, goes with it.
     */
    private fun keepMedia(node: P2pNode, stored: Map<String, List<ChatMessage>>, allRead: Boolean) {
        fun files(all: Map<String, List<ChatMessage>>): Set<String> =
            all.values.flatMapTo(HashSet()) { messages -> messages.mapNotNull { it.attachment?.file } }
        // What was being recorded when the app last stopped.
        File(cacheDir, CAPTURE_DIR).deleteRecursively()
        // What was arriving when the app last stopped, and anything else that no message speaks
        // of. Not when a message could not be read: it may be read another day, and want its file.
        if (allRead) media.keepOnly(files(node.messages.value))
        scope.launch(Dispatchers.IO) {
            var known = files(stored)
            node.messages.collect { all ->
                val current = files(all)
                (known - current).forEach(media::delete)
                known = current
            }
        }
    }

    /** What keeps the screens closed to anyone but the user, for every profile alike. */
    val lock: AppLock by lazy {
        AppLock(
            object : LockSettings {
                override fun read(key: String) = appPrefs.getString(key, null)

                override fun write(values: Map<String, String?>) {
                    appPrefs.edit().apply { for ((key, value) in values) putString(key, value) }.commit()
                }
            },
            bind = { data -> StorageKey.bind(LOCK_KEY_ALIAS, data) },
            protect = { data -> StorageKey.wrap(MASTER_KEY_ALIAS, data) },
            reveal = { data -> StorageKey.recover(MASTER_KEY_ALIAS, data) },
            // Goes on while the phone sleeps, and is not the user's to set.
            uptime = SystemClock::elapsedRealtime,
            boot = ::bootCount,
        ).also(::takeOver)
    }

    override fun onCreate() {
        super.onCreate()
        // Before anything is shown or started: left unopened for too long, nothing is left.
        if (eraseIfUnopened()) return
        finishErasing()
        // A profile that stops being hidden, with the lock it stood on, is in the list again.
        scope.launch { lock.doors.drop(1).collect { _otherProfiles.value = readOtherProfiles() } }
        scope.launch {
            while (true) {
                delay(UNOPENED_CHECK_MS)
                // Left open on screen, it is being opened all along.
                if (isVisible && !lock.locked.value) opened()
                eraseIfUnopened()
            }
        }
    }

    private val _eraseUnopenedMs by lazy { MutableStateFlow(appPrefs.getLong(KEY_ERASE_UNOPENED, Unopened.DEFAULT_MS)) }

    /** How long the app may go unopened before all it holds is erased, see [Unopened]; 0 for never. */
    val eraseUnopenedMs: StateFlow<Long> get() = _eraseUnopenedMs.asStateFlow()

    /** Which run of the phone this is: it counts each time it starts. */
    private fun bootCount(): Int = try {
        Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, 0)
    } catch (e: Exception) {
        0
    }

    /**
     * Looks at the clock, and at how much time really went by since it was last looked at.
     * If the clock was set forward or back meanwhile, when the app was last opened moves by
     * as much: a wrong date, or one put right, is not years without anyone opening the app.
     * Only within one run of the phone: what its clock did while it was off cannot be known.
     */
    @Synchronized
    private fun watchClock() {
        val wall = System.currentTimeMillis()
        val elapsed = SystemClock.elapsedRealtime()
        val boot = bootCount()
        val edit = appPrefs.edit()
        if (appPrefs.contains(KEY_CLOCK_WALL) && appPrefs.getInt(KEY_CLOCK_BOOT, -1) == boot) {
            val moved = Unopened.moved(wall, elapsed, appPrefs.getLong(KEY_CLOCK_WALL, 0L), appPrefs.getLong(KEY_CLOCK_ELAPSED, 0L))
            val openedAt = appPrefs.getLong(KEY_OPENED_AT, 0L)
            if (moved != 0L && openedAt > 0) {
                Log.i(TAG, "The clock was moved: when the app was last opened moves with it")
                edit.putLong(KEY_OPENED_AT, openedAt + moved)
            }
        }
        edit.putLong(KEY_CLOCK_WALL, wall).putLong(KEY_CLOCK_ELAPSED, elapsed).putInt(KEY_CLOCK_BOOT, boot).commit()
    }

    fun setEraseUnopened(ms: Long) {
        watchClock()
        appPrefs.edit().putLong(KEY_ERASE_UNOPENED, ms).putLong(KEY_OPENED_AT, System.currentTimeMillis()).commit()
        _eraseUnopenedMs.value = ms
    }

    /** The user is in the app: on screen, and past its lock if it has one. */
    fun opened() {
        if (_eraseUnopenedMs.value > 0) appPrefs.edit().putLong(KEY_OPENED_AT, System.currentTimeMillis()).apply()
    }

    private fun eraseIfUnopened(): Boolean {
        watchClock()
        val due = Unopened.isDue(System.currentTimeMillis(), appPrefs.getLong(KEY_OPENED_AT, 0L), _eraseUnopenedMs.value)
        if (due) eraseEverything()
        return due
    }

    /**
     * Erases all the app holds, for every profile, and stops it: what the duress code and one
     * wrong attempt too many ask for. The keys go first: without them nothing left in the
     * files can be read, wherever the erasing stops.
     */
    fun eraseEverything() {
        try {
            val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
            for (alias in store.aliases().toList()) store.deleteEntry(alias)
        } catch (e: Exception) {
            Log.w(TAG, "Cannot delete the keys", e)
        }
        // Android erases the app's data and stops it, as "Clear storage" does in its settings.
        val asked = try {
            getSystemService(ActivityManager::class.java).clearApplicationUserData()
        } catch (e: Exception) {
            Log.w(TAG, "Cannot have the data erased", e)
            false
        }
        if (!asked) {
            dataDir.listFiles()?.forEach { it.deleteRecursively() }
            Process.killProcess(Process.myPid())
        }
    }

    /** Encrypts what this profile keeps on the device: its conversations and what follows. */
    private val storage: MessageCipher by lazy {
        // Nothing that reads or writes what is stored runs before the lock gave the key.
        val master = checkNotNull(lock.masterKey()) { "Nothing stored can be read before the app is unlocked" }
        val key = StorageKey.forMessages(prefs, KEY_STORAGE_KEY, storageKeyAlias(activeProfile), master)
        master.fill(0)
        MessageCipher(key).also { key.fill(0) }
    }

    /**
     * Reads what [writeSealed] kept under [name]: the contacts, who is blocked, what was read,
     * what is still to be deleted. All of it says who the user talks to, so none of it is kept
     * in the clear. Null if there is nothing, or nothing that can be read any more.
     */
    private fun readSealed(name: String, from: SharedPreferences = prefs): String? {
        val saved = from.getString(name, null) ?: return null
        if (!saved.startsWith(SEALED)) {
            // Written in the clear by an earlier version: encrypted from now on.
            writeSealed(name, saved, now = true, to = from)
            Log.i(TAG, "Encrypted what was kept in the clear under $name")
            return saved
        }
        return try {
            storage.openPadded(Base64.decode(saved.substring(SEALED.length), Base64.NO_WRAP), name.toByteArray())
        } catch (e: GeneralSecurityException) {
            Log.e(TAG, "What is kept under $name cannot be decrypted", e)
            null
        } catch (e: IllegalArgumentException) {
            Log.e(TAG, "What is kept under $name cannot be read", e)
            null
        }
    }

    /** Keeps [value] under [name], encrypted. [now] waits until it is on the disk. */
    private fun writeSealed(name: String, value: String, now: Boolean = false, to: SharedPreferences = prefs) {
        val sealed = storage.sealPadded(value, name.toByteArray(), SEALED_BLOCK_BYTES)
        val edit = to.edit().putString(name, SEALED + Base64.encodeToString(sealed, Base64.NO_WRAP))
        if (now) edit.commit() else edit.apply()
    }

    /**
     * The screens were just opened: what is on them now counts as seen. With a PIN or password
     * this is also when what the app stores can be read at last, and so when it can go on the
     * air if it was started before.
     */
    fun onUnlocked() {
        if (!_hasProfile.value) return
        node.expire()
        markRead()
        if (isVisible) {
            NodeService.clearMessages(this)
            NodeService.start(this)
        }
        startTransports()
    }

    /** The peers who wrote something the user has not seen yet. */
    val unread: StateFlow<Set<String>> by lazy {
        node.messages
            // A line that says how long messages stay now is not something to come and read.
            .map { messages -> messages.filterValues { conversation -> conversation.any { !it.seen && !it.timerNote && !it.deleted && !it.movedNote } }.keys }
            .stateIn(scope, SharingStarted.Eagerly, emptySet())
    }

    private val _retention by lazy {
        MutableStateFlow(
            Retention(
                maxAgeMs = prefs.getLong(KEY_KEEP_AGE, 0).takeIf { it > 0 },
                maxCount = prefs.getInt(KEY_KEEP_COUNT, 0).takeIf { it > 0 },
            )
        )
    }

    /**
     * What this profile keeps of its conversations on this device, see [Retention]: of all
     * those that were not given a rule of their own.
     */
    val retention: StateFlow<Retention> get() = _retention.asStateFlow()

    private val _defaultTimer by lazy {
        val ms = prefs.getLong(KEY_DEFAULT_TIMER, 0)
        MutableStateFlow(
            // Once a single time and what started it: counted from seen when that was set.
            if (prefs.getBoolean(KEY_DEFAULT_TIMER_WAS_SEEN, false)) MessageTimer.of(null, ms)
            else MessageTimer.of(ms, prefs.getLong(KEY_DEFAULT_TIMER_SEEN, 0))
        )
    }

    private val _veil by lazy { MutableStateFlow(prefs.getBoolean(KEY_VEIL, false)) }

    /**
     * Whether what is received stays hidden until it is touched, in the conversations that
     * have no choice of their own, see [PeerInfo.veil]. Seen is then one message at a time.
     */
    val veil: StateFlow<Boolean> get() = _veil.asStateFlow()

    fun setVeil(on: Boolean) {
        prefs.edit().putBoolean(KEY_VEIL, on).apply()
        _veil.value = on
        markRead()
    }

    /** The same for the conversation with [peerId] alone; null for what the others do. */
    fun setVeil(peerId: String, veil: Boolean?) {
        node.setVeil(peerId, veil)
        markRead()
    }

    /** The user touched the message [msgId] of [peerId] to see it. */
    fun unveil(peerId: String, msgId: String) = node.markSeen(peerId) { !it.outgoing && it.id == msgId }

    /** How long messages stay in the conversations that start from now on, see [P2pNode.defaultTimer]. */
    val defaultTimer: StateFlow<MessageTimer?> get() = _defaultTimer.asStateFlow()

    fun setDefaultTimer(timer: MessageTimer?) {
        prefs.edit().putLong(KEY_DEFAULT_TIMER, timer?.sentMs ?: 0).putLong(KEY_DEFAULT_TIMER_SEEN, timer?.seenMs ?: 0)
            .remove(KEY_DEFAULT_TIMER_WAS_SEEN).apply()
        _defaultTimer.value = timer
        node.defaultTimer = timer
    }

    /** Changes [retention]. What it no longer keeps is deleted at once, here only. */
    fun setRetention(retention: Retention) {
        prefs.edit().putLong(KEY_KEEP_AGE, retention.maxAgeMs ?: 0).putInt(KEY_KEEP_COUNT, retention.maxCount ?: 0).apply()
        _retention.value = retention
        node.setRetention(retention)
    }

    /** The peer whose conversation is on screen, if any: what arrives there is seen at once. */
    @Volatile
    private var reading: String? = null

    fun setReading(peerId: String?) {
        reading = peerId
        // A conversation opened while the screen is being recorded is in the recording too.
        if (peerId != null && recorded) captured(if (screenProtected) Capture.RECORDING_BLOCKED else Capture.RECORDING)
        markRead()
    }

    /** Counts as seen what the conversation on screen holds, if the app is on screen at all. */
    private fun markRead() {
        val peerId = reading ?: return
        if (inSessionWith != null) return
        // Behind the lock nothing is on screen, whatever conversation was open before.
        if (!isVisible || lock.locked.value) return
        // Hidden until touched, a message is seen when it is touched and not before.
        // In a group as with one person, each by its own choice if it has one.
        val own = if (Groups.isId(peerId)) node.groups.value[peerId]?.veil else node.peers.value[peerId]?.veil
        val veiled = own ?: _veil.value
        if (veiled) node.markSeen(peerId) { !it.hides } else node.markSeen(peerId)
    }

    /**
     * Earlier versions kept, apart from the messages, how many of each peer's the user had seen.
     * Each message now says so itself: this moves the old count onto [conversations], once.
     */
    private fun withOldReadMarks(conversations: Map<String, List<ChatMessage>>): Map<String, List<ChatMessage>> {
        val saved = readSealed(KEY_READ) ?: return conversations
        prefs.edit().remove(KEY_READ).apply()
        val counts = try {
            JSONObject(saved)
        } catch (e: JSONException) {
            Log.w(TAG, "Unreadable read marks", e)
            return conversations
        }
        return conversations.mapValues { (peerId, conversation) ->
            var left = counts.optInt(peerId, 0)
            conversation.map { message -> if (message.outgoing || left-- > 0) message else message.copy(seen = false) }
        }
    }

    private val _journal = MutableStateFlow<List<String>>(emptyList())

    /** What happened on the network side lately, oldest first, for finding out what fails. */
    val journal: StateFlow<List<String>> = _journal.asStateFlow()

    /** Adds a line to the [journal], stamped with the time. Only the last ones are kept. */
    fun note(event: String) {
        // Events name contacts: on a build meant for use they stay out of the system's log.
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) Log.i(TAG, event)
        val line = "${java.time.LocalTime.now().withNano(0)}  $event"
        _journal.update { (it + line).takeLast(JOURNAL_SIZE) }
    }

    private val lan: LanDiscovery by lazy { LanDiscovery(this, node, scope) }
    private val bluetooth: BluetoothTransport by lazy { BluetoothTransport(this, node, scope) }
    private val torKeys by lazy { TorKeys(getSharedPreferences(torPrefsName(activeProfile), Context.MODE_PRIVATE)) }

    private val tor: TorTransport by lazy {
        TorTransport(
            this, node, scope, torKeys, _invitations.value, Bridges.lines(_bridges.value, customBridges),
            plugging = { starting ->
                val tries = if (starting) appPrefs.getInt(KEY_BRIDGES_TRYING, 0) + 1 else 0
                appPrefs.edit().putInt(KEY_BRIDGES_TRYING, tries).commit()
            },
            onEvent = ::note,
        )
    }

    /**
     * The keys of this profile's Tor addresses. The one for invitations and the one contacts
     * used to share are each kept under their own name, as they always were. The others go
     * together in one sealed list: their names say who the contacts are.
     */
    private inner class TorKeys(private val kept: SharedPreferences) : TorTransport.KeyStore {
        private val others: MutableMap<String, String> by lazy {
            val all = HashMap<String, String>()
            try {
                val saved = JSONObject(readSealed(KEY_TOR_KEYS, kept) ?: "{}")
                for (name in saved.keys()) all[name] = saved.getString(name)
            } catch (e: JSONException) {
                Log.w(TAG, "Cannot read the Tor keys", e)
            }
            all
        }

        private fun alone(name: String) = name == TorTransport.INVITE || name == TorTransport.SHARED

        @Synchronized
        override fun load(name: String): String? = if (alone(name)) readSealed(name, kept) else others[name]

        @Synchronized
        override fun save(name: String, value: String?) {
            if (alone(name)) {
                if (value == null) kept.edit().remove(name).commit() else writeSealed(name, value, now = true, to = kept)
                return
            }
            if (value == null) {
                if (others.remove(name) == null) return
            } else {
                others[name] = value
            }
            val all = JSONObject()
            for ((each, key) in others) all.put(each, key)
            writeSealed(KEY_TOR_KEYS, all.toString(), now = true, to = kept)
        }

        @Synchronized
        override fun names(): Set<String> =
            others.keys + listOf(TorTransport.INVITE, TorTransport.SHARED).filter(kept::contains)
    }

    private val _invitations by lazy { MutableStateFlow(prefs.getBoolean(KEY_INVITATIONS, true)) }

    /**
     * Whether someone who is not a contact can ask to be one. When not, this profile's link and
     * QR code lead nowhere, and nobody can tell from them whether this device is on.
     */
    val invitations: StateFlow<Boolean> get() = _invitations.asStateFlow()

    fun setInvitations(on: Boolean) {
        if (on == _invitations.value) return
        prefs.edit().putBoolean(KEY_INVITATIONS, on).apply()
        _invitations.value = on
        node.acceptsRequests = on
        scope.launch {
            try {
                tor.setInvitations(on)
            } catch (e: IOException) {
                note("Cannot ${if (on) "open" else "close"} invitations: ${e.message}")
            }
        }
    }

    /**
     * Drops the contact [peerId], or with [block] shuts it out for good. The address it was
     * given to reach this device is retired: it leads nowhere and can no longer tell whether
     * this device is on. The other contacts each have their own and notice nothing.
     */
    fun forget(peerId: String, block: Boolean) {
        scope.launch {
            val told = node.peers.value[peerId]?.isContact == true
            if (block) node.block(peerId) else node.removeContact(peerId)
            if (told) tor.drop(peerId)
        }
    }

    /** The links made to be used once that nobody has used yet. */
    val oneTimeLinks: StateFlow<List<TorTransport.OneTimeLink>> get() = tor.oneTimeLinks

    /**
     * Makes a link that works for one person, once, and returns its address; null if it could
     * not be made, as while Tor is still starting.
     */
    suspend fun newOneTimeLink(): String? = try {
        tor.newOneTimeLink()
    } catch (e: IOException) {
        note("Cannot make a one-time link: ${e.message}")
        null
    }

    /** Makes the one-time link at [onion] lead nowhere, or all those waiting when null. */
    fun cancelOneTimeLinks(onion: String? = null) {
        scope.launch { tor.cancelOneTimeLinks(onion) }
    }
    private var retrying: Job? = null

    private val gate = Mutex()

    private val _hasProfile by lazy { MutableStateFlow(prefs.contains(KEY_NAME)) }

    /** False until the user has chosen a name: nothing goes on the air before that. */
    val hasProfile: StateFlow<Boolean> get() = _hasProfile.asStateFlow()

    private val _profileName by lazy { MutableStateFlow(prefs.getString(KEY_NAME, null) ?: suggestedName) }
    val profileName: StateFlow<String> get() = _profileName.asStateFlow()

    /** What to offer as a name to someone who has not chosen one yet. */
    val suggestedName: String get() = RandomName.next()

    private val _port = MutableStateFlow<Int?>(null)

    /** The TCP port this device listens on for the local network, or null while it does not. */
    val port: StateFlow<Int?> = _port.asStateFlow()

    val bluetoothStatus: StateFlow<BluetoothTransport.Status> get() = bluetooth.status
    val torStatus: StateFlow<TorTransport.Status> get() = tor.status

    /**
     * Replaces the address in this profile's link and QR code: those given out so far stop
     * working. Contacts are not affected.
     */
    fun newAddress() {
        scope.launch {
            try {
                tor.newInvite()
                closeMovedDoor(TorTransport.INVITE)
            } catch (e: IOException) {
                note("Cannot make a new link: ${e.message}")
            }
        }
    }

    /** The address that goes in this profile's link and QR code, or null while there is none. */
    val onion: StateFlow<String?> get() = node.invite

    private val _messageNotifications by lazy {
        val saved = appPrefs.getString(KEY_MESSAGE_NOTIFICATIONS, null) ?: prefs.getString(KEY_MESSAGE_NOTIFICATIONS, null)
        MutableStateFlow(MessageNotifications.entries.firstOrNull { it.name == saved } ?: MessageNotifications.HIDDEN)
    }

    /** What to show when a message arrives while the app is off screen. */
    val messageNotifications: StateFlow<MessageNotifications> get() = _messageNotifications.asStateFlow()

    fun setMessageNotifications(choice: MessageNotifications) {
        appPrefs.edit().putString(KEY_MESSAGE_NOTIFICATIONS, choice.name).apply()
        _messageNotifications.value = choice
        if (choice == MessageNotifications.OFF) NodeService.clearMessages(this)
    }

    /** The runtime permissions the transports still lack on this version of Android. */
    fun missingPermissions(): List<String> =
        (listOfNotNull(NOTIFICATIONS_PERMISSION.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU }) +
            // What finding devices around takes is only asked of someone who turned that on.
            if (_nearby.value) {
                BluetoothTransport.PERMISSIONS + listOfNotNull(LOCAL_NETWORK_PERMISSION.takeIf { needsLocalNetworkPermission })
            } else {
                emptyList()
            })
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

    /** Gives the profile its name, which also creates its key, then goes on the air. */
    fun createProfile(name: String) {
        val clean = name.trim().take(MAX_NAME_LENGTH)
        if (clean.isEmpty()) return
        prefs.edit().putString(KEY_NAME, clean).apply()
        _profileName.value = clean
        node.name = clean
        _hasProfile.value = true
        onForeground()
    }

    @Volatile
    private var callAudio: CallAudio? = null
    private val _callMuted = MutableStateFlow(false)
    private val _callLoud = MutableStateFlow(false)

    /** Whether the microphone is shut in the call that is on. */
    val callMuted: StateFlow<Boolean> get() = _callMuted.asStateFlow()

    /** Whether the call that is on comes out of the loudspeaker. */
    val callLoud: StateFlow<Boolean> get() = _callLoud.asStateFlow()

    fun setCallMuted(muted: Boolean) {
        _callMuted.value = muted
        callAudio?.muted = muted
    }

    fun setCallLoud(loud: Boolean) {
        _callLoud.value = loud
        callAudio?.speaker = loud
    }

    /** Whether two are talking right now: the app is in use then, touched or not. */
    val inCall: Boolean get() = callAudio != null

    /** Gives a call its sound for as long as the two hear each other, and takes it back after. */
    private suspend fun soundCalls(node: P2pNode) {
        node.call.map { call -> call?.takeIf { it.state == Call.State.OPEN }?.id }.distinctUntilChanged().collect { open ->
            callAudio?.let {
                node.onCallSound = null
                it.stop()
            }
            callAudio = null
            if (open == null) {
                _callMuted.value = false
                _callLoud.value = false
                return@collect
            }
            // Never a microphone behind the lock, or behind another app, however the call got there.
            if (!isVisible || lock.locked.value) {
                node.endCall()
                return@collect
            }
            val audio = CallAudio(this, node::sayInCall)
            audio.muted = _callMuted.value
            if (audio.start()) {
                callAudio = audio
                // Touched while it was starting: what the screen says is what is.
                audio.muted = _callMuted.value
                audio.speaker = _callLoud.value
                node.onCallSound = audio::hear
            } else {
                // No microphone to talk into: no call.
                node.endCall()
            }
        }
    }

    /** With whom a live session covers the screen, if one does. */
    private val inSessionWith: String?
        get() = node.session.value?.takeIf { it.state == LiveSession.State.OPEN || (it.outgoing && !it.isOver) }?.peerId

    /** What came in the conversation behind a live session is seen once the session is gone, not before. */
    private suspend fun readAfterSessions(node: P2pNode) {
        node.session.map { it == null || it.isOver }.distinctUntilChanged().collect { gone -> if (gone) markRead() }
    }

    /**
     * The app leaves the screen, or locks: a call does not go on behind it, where the microphone is no
     * longer the app's to use. One that is only asked for here stays, to be seen as missed.
     */
    fun leaveCall() {
        if (!_hasProfile.value || !lock.unsealed.value) return
        val call = node.call.value ?: return
        if (!call.isOver && (call.outgoing || call.state != Call.State.RINGING)) node.endCall()
    }

    /**
     * The app leaves the screen, or locks: a live session is on the screen alone, and is over.
     * One that is only asked for here is left for whoever asked to give up.
     */
    fun leaveSession() {
        if (!_hasProfile.value || !lock.unsealed.value) return
        val session = node.session.value ?: return
        if (!session.isOver && (session.outgoing || session.state == LiveSession.State.OPEN)) node.closeSession()
    }

    /** Whether the app is on screen, as opposed to only running behind its notification. */
    @Volatile
    var isVisible = false
        private set

    /** The app is on screen: start everything, and arrange to go on once it no longer is. */
    fun onForeground() {
        isVisible = true
        applyStartAtBoot()
        // Locked with a PIN or password and not opened yet: [onUnlocked] takes over from here.
        if (!_hasProfile.value || !lock.unsealed.value) return
        // The phone may have slept through the time a message was due to go.
        node.expire()
        markRead()
        NodeService.clearMessages(this)
        NodeService.start(this)
        startTransports()
    }

    /** Starts every transport that is allowed to run. Safe to call again. */
    fun startTransports() {
        if (!_hasProfile.value || !lock.unsealed.value) return
        scope.launch(Dispatchers.IO) {
            gate.withLock {
                if (!_nearby.value) {
                    // Everything goes through Tor: nothing is said or listened to around.
                } else if (!canUseLocalNetwork()) {
                    note("Wi-Fi off: the local network permission is not granted")
                } else {
                    if (_port.value == null) {
                        try {
                            _port.value = node.start(P2pNode.DEFAULT_PORT)
                            note("Listening on the local network, port ${_port.value}")
                        } catch (e: IOException) {
                            note("Cannot listen on the local network: ${e.message}")
                        }
                    }
                    _port.value?.let { port ->
                        lan.register(port)
                        lan.startDiscovery()
                    }
                }
                if (_nearby.value) bluetooth.start()
                if (bridgesFailed) {
                    if (!toldBridges) note("Tor is not started: the bridges stopped the app twice")
                    toldBridges = true
                } else {
                    tor.start()
                    tor.onForeground()
                }
            }
            node.checkLinks()
            node.dialContacts()
        }
        if (retrying == null) {
            // Messages that could not leave get another try while the app runs.
            retrying = scope.launch {
                while (true) {
                    delay(RETRY_INTERVAL_MS)
                    node.dialContacts(onlyWithUnsent = true)
                }
            }
        }
    }

    /**
     * The app left the screen. Everything goes on behind the notification, searching included:
     * a contact that shows up meanwhile is linked to, and gets what was waiting for it.
     */
    fun onBackground() {
        isVisible = false
    }

    fun rename(name: String) {
        val clean = name.trim().take(MAX_NAME_LENGTH)
        if (clean.isEmpty() || clean == _profileName.value) return
        prefs.edit().putString(KEY_NAME, clean).apply()
        _profileName.value = clean
        node.name = clean
        if (!_nearby.value) return
        scope.launch {
            gate.withLock {
                lan.refreshRegistration()
                bluetooth.refreshAdvertising()
            }
        }
    }

    private val needsLocalNetworkPermission get() = Build.VERSION.SDK_INT >= LOCAL_NETWORK_PERMISSION_SDK

    private fun canUseLocalNetwork() = !needsLocalNetworkPermission ||
        checkSelfPermission(LOCAL_NETWORK_PERMISSION) == PackageManager.PERMISSION_GRANTED

    /**
     * The profile's key pair, created on first launch inside the Android keystore: the private
     * key can sign but cannot be read, by this app or any other.
     */
    private fun loadOrCreateIdentityKey(): Signer {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        if (!keyStore.containsAlias(keyAlias(activeProfile))) {
            val spec = KeyGenParameterSpec.Builder(keyAlias(activeProfile), KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec(Keys.CURVE))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .build()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE).apply { initialize(spec) }
                .generateKeyPair()
        }
        val privateKey = keyStore.getKey(keyAlias(activeProfile), null) as PrivateKey
        return KeyPairSigner(privateKey, keyStore.getCertificate(keyAlias(activeProfile)).publicKey.encoded)
    }

    private fun restoreContacts(node: P2pNode) {
        try {
            val contacts = JSONArray(readSealed(KEY_CONTACTS) ?: "[]")
            for (i in 0 until contacts.length()) {
                val contact = contacts.getJSONObject(i)
                val id = contact.getString("id")
                if (!Keys.isValidId(id)) continue
                if (contact.optBoolean("request")) {
                    // Someone who asked and has not been answered yet: still not a contact.
                    node.restoreRequest(id, contact.optString("name").ifBlank { null }, contact.optString("onion").ifBlank { null })
                    restoreTimer(node, id, contact)
                } else {
                    node.addContact(
                        id,
                        contact.optString("name").ifBlank { null },
                        contact.optBoolean("verified"),
                        contact.optString("onion").ifBlank { null },
                        contact.optString("invite").ifBlank { null },
                    )
                    node.setNickname(id, contact.optString("nickname").ifBlank { null })
                    restoreTimer(node, id, contact)
                    if (contact.optBoolean("keep")) {
                        val age = contact.optLong("keep_age").takeIf { it > 0 }
                        node.setRetention(id, Retention(age, contact.optInt("keep_count").takeIf { it > 0 }))
                    }
                    if (contact.has("veil")) node.setVeil(id, contact.optBoolean("veil"))
                }
            }
        } catch (e: JSONException) {
            Log.w(TAG, "Unreadable contacts", e)
        }
    }

    private fun restoreTimer(node: P2pNode, id: String, contact: JSONObject) {
        // "ttl_seen" is from when a timer was one time and what started it.
        val timer = if (contact.optBoolean("ttl_seen")) MessageTimer.of(null, contact.optLong("ttl"))
        else MessageTimer.of(contact.optLong("ttl"), contact.optLong("ttl_seen_ms"))
        node.restoreTimer(id, timer, contact.optLong("ttl_at"))
    }

    private fun saved(peer: PeerInfo) = SavedContact(
        peer.id, peer.name, peer.isVerified, peer.onion, peer.isRequest, peer.nickname, peer.invite,
        peer.timer, peer.timerSetAt, peer.retention, peer.veil,
    )

    private fun saveContacts(contacts: List<SavedContact>) = writeSealed(KEY_CONTACTS, contactsJson(contacts))

    private fun contactsJson(contacts: List<SavedContact>): String {
        val json = JSONArray()
        for (contact in contacts) {
            json.put(
                JSONObject().apply { contact.veil?.let { put("veil", it) } }.put("id", contact.id).put("name", contact.name).put("verified", contact.verified)
                    .put("onion", contact.onion.orEmpty()).put("request", contact.request)
                    .put("nickname", contact.nickname.orEmpty()).put("invite", contact.invite.orEmpty())
                    .put("ttl", contact.timer?.sentMs ?: 0).put("ttl_seen_ms", contact.timer?.seenMs ?: 0)
                    .put("ttl_at", contact.timerSetAt).put("keep", contact.retention != null)
                    .put("keep_age", contact.retention?.maxAgeMs ?: 0).put("keep_count", contact.retention?.maxCount ?: 0)
            )
        }
        return json.toString()
    }

    private fun restoreBlocked(node: P2pNode) {
        try {
            val saved = JSONArray(readSealed(KEY_BLOCKED) ?: "[]")
            val blocked = LinkedHashMap<String, String>()
            for (i in 0 until saved.length()) {
                val entry = saved.getJSONObject(i)
                val id = entry.getString("id")
                if (Keys.isValidId(id)) blocked[id] = entry.optString("name").ifBlank { id.take(8) }
            }
            node.restoreBlocked(blocked)
        } catch (e: JSONException) {
            Log.w(TAG, "Unreadable list of blocked ids", e)
        }
    }

    private fun saveBlocked(blocked: Map<String, String>) {
        // At once: someone blocked must stay so even if the app is killed right after.
        writeSealed(KEY_BLOCKED, blockedJson(blocked), now = true)
    }

    private fun blockedJson(blocked: Map<String, String>): String {
        val json = JSONArray()
        for ((id, name) in blocked) json.put(JSONObject().put("id", id).put("name", name))
        return json.toString()
    }

    private fun restoreGone(node: P2pNode) {
        try {
            val saved = JSONObject(readSealed(KEY_GONE) ?: "{}")
            node.restoreGone(saved.keys().asSequence().associateWith { from ->
                saved.getJSONArray(from).let { ids -> List(ids.length(), ids::getString) }
            })
        } catch (e: JSONException) {
            Log.w(TAG, "Unreadable list of what is gone", e)
        }
    }

    private fun saveGone(gone: Map<String, List<String>>) {
        val json = JSONObject()
        for ((from, ids) in gone) json.put(from, JSONArray(ids))
        writeSealed(KEY_GONE, json.toString())
    }

    private fun restoreDeletions(node: P2pNode) {
        try {
            val saved = JSONObject(readSealed(KEY_DELETIONS) ?: "{}")
            val deletions = HashMap<String, List<Deletion>>()
            for (peerId in saved.keys()) {
                val entries = saved.getJSONArray(peerId)
                deletions[peerId] = List(entries.length()) { i ->
                    entries.getJSONObject(i).let {
                        Deletion(
                            it.getString("id"), it.getBoolean("out"), it.optBoolean("op"), it.optBoolean("q"),
                            it.optString("g").takeIf(Groups::isId),
                        )
                    }
                }
            }
            node.restoreDeletions(deletions)
        } catch (e: JSONException) {
            Log.w(TAG, "Unreadable list of deletions", e)
        }
    }

    private fun saveDeletions(deletions: Map<String, List<Deletion>>) {
        val json = JSONObject()
        for ((peerId, pending) in deletions) {
            json.put(peerId, JSONArray().also { entries ->
                for (deletion in pending) {
                    entries.put(
                        JSONObject().put("id", deletion.msgId).put("out", deletion.outgoing).put("op", deletion.opened)
                            .put("q", deletion.quiet).put("g", deletion.group.orEmpty())
                    )
                }
            })
        }
        // At once: a deletion the peer was promised must survive the app being killed.
        writeSealed(KEY_DELETIONS, json.toString(), now = true)
    }

    private data class SavedContact(
        val id: String,
        val name: String,
        val verified: Boolean,
        val onion: String?,
        val request: Boolean,
        val nickname: String?,
        val invite: String?,
        val timer: MessageTimer?,
        val timerSetAt: Long,
        val retention: Retention?,
        val veil: Boolean?,
    )

    private companion object {
        const val TAG = "MessagesApplication"
        const val KEYSTORE = "AndroidKeyStore"
        const val KEY_ACTIVE = "active"
        const val KEY_PROFILES = "profiles"
        const val KEY_NEARBY = "nearby"
        const val KEY_START_AT_BOOT = "start_at_boot"
        const val KEY_SCREEN_SECURITY = "screen_security"
        const val KEY_VEIL = "veil"
        const val KEY_COVER = "cover_traffic"
        const val KEY_BRIDGES = "bridges"
        const val KEY_BRIDGE_LINES = "bridge_lines"
        const val KEY_BRIDGES_TRYING = "bridges_trying"
        const val KEY_SHOWN = "shown_profile"
        const val KEY_HANDOVER = "handover"
        const val KEY_HANDOVER_UNTIL = "handover_until"
        const val HANDOVER_MS = 15_000L
        const val KEY_ERASE_UNOPENED = "erase_unopened_ms"
        const val KEY_OPENED_AT = "opened_at"
        const val KEY_CLOCK_WALL = "clock_wall"
        const val KEY_CLOCK_ELAPSED = "clock_elapsed"
        const val KEY_CLOCK_BOOT = "clock_boot"
        const val UNOPENED_CHECK_MS = 3_600_000L

        /** The profile of an install that never had another: its storage keeps the old names. */
        const val FIRST_PROFILE = "default"

        fun prefsName(profile: String) = if (profile == FIRST_PROFILE) "profile" else "profile_$profile"
        fun torPrefsName(profile: String) = if (profile == FIRST_PROFILE) "tor" else "tor_$profile"
        fun databaseName(profile: String) = if (profile == FIRST_PROFILE) "messages.db" else "messages_$profile.db"
        fun mediaDirName(profile: String) = if (profile == FIRST_PROFILE) "media" else "media_$profile"
        private const val CAPTURE_DIR = "capture"
        fun keyAlias(profile: String) = if (profile == FIRST_PROFILE) "identity" else "identity_$profile"
        fun storageKeyAlias(profile: String) = if (profile == FIRST_PROFILE) "storage" else "storage_$profile"

        const val KEY_NAME = "name"
        const val KEY_CONTACTS = "contacts"
        const val KEY_BLOCKED = "blocked"
        const val KEY_READ = "read"
        const val KEY_KEEP_AGE = "keep_age_ms"
        const val KEY_KEEP_COUNT = "keep_count"
        const val KEY_DEFAULT_TIMER = "default_timer_ms"
        const val KEY_DEFAULT_TIMER_SEEN = "default_timer_seen_ms"
        const val KEY_DEFAULT_TIMER_WAS_SEEN = "default_timer_seen"
        const val KEY_DELETIONS = "deletions"
        const val KEY_GONE = "gone"
        const val KEY_GROUPS = "groups"

        /** A profile taken from a file, until the app starts again on it; and what proves where it came from. */
        const val KEY_IMPORT = "import"
        const val KEY_MOVED = "moved"
        const val IMPORT_KEY_ALIAS = "import"

        /** In the app's own settings: the profile that left in a file and is still to be erased. */
        const val KEY_ERASING = "erasing"

        /** What a profile takes along of its settings when it moves. */
        val MOVED_SETTINGS = setOf(
            "keep_age_ms", "keep_count", "default_timer_ms", "default_timer_seen_ms", "invitations", "cover_traffic", "veil",
        )
        const val KEY_STORAGE_KEY = "storage_key"
        const val KEY_TOR_KEYS = "keys"
        const val KEY_INVITATIONS = "invitations"

        /** In front of a value that is kept encrypted. */
        const val SEALED = "enc1:"

        /** Such values are filled up to a multiple of this: how many contacts there are only shows roughly. */
        const val SEALED_BLOCK_BYTES = 1024
        const val LOCK_KEY_ALIAS = "app_lock"
        const val MASTER_KEY_ALIAS = "master"
        const val KEY_MESSAGE_NOTIFICATIONS = "message_notifications"
        const val MAX_NAME_LENGTH = 40
        const val JOURNAL_SIZE = 300
        const val RETRY_INTERVAL_MS = 15_000L

        /** Android 17 put reaching devices on the local network behind a runtime permission. */
        const val LOCAL_NETWORK_PERMISSION_SDK = 37
        const val LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
        const val NOTIFICATIONS_PERMISSION = "android.permission.POST_NOTIFICATIONS"
    }
}
