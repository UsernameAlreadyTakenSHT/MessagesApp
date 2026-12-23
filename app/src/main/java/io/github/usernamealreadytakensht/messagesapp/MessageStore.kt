package io.github.usernamealreadytakensht.messagesapp

import android.content.ContentValues
import android.content.Context
import android.database.SQLException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import io.github.usernamealreadytakensht.messagesapp.p2p.ChatMessage
import org.json.JSONException
import java.security.GeneralSecurityException

/**
 * Keeps conversations on the device, so that they survive the app being closed.
 *
 * The node holds the conversations in memory and is the one that changes them; this only mirrors
 * what it holds.
 *
 * A message is encrypted whole with [cipher] before it is written, on top of what Android does
 * for an app's private files: its text, who it is with, when it was written, whether it
 * arrived. What still shows to whoever can read the file is how many messages there are, in
 * which order they were stored, and roughly how long each is.
 */
class MessageStore(context: Context, name: String, private val cipher: MessageCipher) :
    SQLiteOpenHelper(context, name, null, 4) {
    /** What tells a message from every other one. */
    private data class Key(val peerId: String, val id: String, val outgoing: Boolean) {
        constructor(message: ChatMessage) : this(message.peerId, message.id, message.outgoing)
    }

    /** What was last written, to save only what changed since. */
    private var saved: Map<String, List<ChatMessage>> = emptyMap()

    /** The row each stored message is in: nothing in the file itself says which is which. */
    private var rows: Map<Key, Long> = emptyMap()

    override fun onCreate(db: SQLiteDatabase) = createTable(db)

    private fun createTable(db: SQLiteDatabase) {
        // Rows are numbered as they come and a number is never used twice: their order is the
        // order of the conversation.
        db.execSQL("CREATE TABLE IF NOT EXISTS $TABLE (seq INTEGER PRIMARY KEY AUTOINCREMENT, sealed BLOB NOT NULL)")
    }

    override fun onConfigure(db: SQLiteDatabase) {
        // What is deleted is overwritten in the file, not just marked as free space.
        db.rawQuery("PRAGMA secure_delete = ON", null).use { it.moveToFirst() }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Up to version 3 a message had a row of its own in a table that said in the clear who
        // it was with and when; its text was in the clear too before version 3. These bring
        // that table to its last shape, and the next reading moves what it holds to the new one.
        if (oldVersion < 2) db.execSQL("ALTER TABLE $OLD_TABLE ADD COLUMN encrypted INTEGER")
        if (oldVersion < 3) db.execSQL("ALTER TABLE $OLD_TABLE ADD COLUMN sealed BLOB")
        if (oldVersion < 4) createTable(db)
    }

    private fun seal(message: ChatMessage) = cipher.sealPadded(MessageRecord.encode(message), CONTEXT, BLOCK_BYTES)

    /** Whether [load] could read every message that is stored. */
    var allRead = true
        private set

    /** Every conversation by peer id, oldest message first. */
    @Synchronized
    fun load(): Map<String, List<ChatMessage>> {
        val db = writableDatabase
        val hasOld = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = '$OLD_TABLE'", null)
            .use { it.moveToFirst() }
        if (hasOld) moveOld(db)

        val conversations = LinkedHashMap<String, MutableList<ChatMessage>>()
        val found = HashMap<Key, Long>()
        db.rawQuery("SELECT seq, sealed FROM $TABLE ORDER BY seq", null).use { cursor ->
            while (cursor.moveToNext()) {
                val message = try {
                    MessageRecord.decode(cipher.openPadded(cursor.getBlob(1), CONTEXT))
                } catch (e: GeneralSecurityException) {
                    // Written with a key that is gone, or tampered with: lost either way.
                    Log.e(TAG, "A stored message cannot be decrypted", e)
                    allRead = false
                    continue
                } catch (e: JSONException) {
                    Log.e(TAG, "A stored message cannot be read", e)
                    allRead = false
                    continue
                } catch (e: IllegalArgumentException) {
                    Log.e(TAG, "A stored message cannot be read", e)
                    allRead = false
                    continue
                }
                if (found.putIfAbsent(Key(message), cursor.getLong(0)) != null) continue
                conversations.getOrPut(message.peerId) { ArrayList() }.add(message)
            }
        }
        rows = found
        saved = conversations
        return conversations
    }

    /**
     * Moves the messages stored by an earlier version to where they are encrypted whole, then
     * rewrites the file so that no trace is left in the space the old ones took.
     */
    private fun moveOld(db: SQLiteDatabase) {
        val old = ArrayList<ChatMessage>()
        db.rawQuery(
            "SELECT peer_id, id, outgoing, text, timestamp, status, encrypted, sealed FROM $OLD_TABLE ORDER BY seq", null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val status = try {
                    ChatMessage.Status.valueOf(cursor.getString(5))
                } catch (_: IllegalArgumentException) {
                    continue
                }
                val peerId = cursor.getString(0)
                val id = cursor.getString(1)
                val outgoing = cursor.getInt(2) != 0
                val text = if (cursor.isNull(7)) {
                    cursor.getString(3)
                } else {
                    try {
                        // Version 3 tied an encrypted text to its message this way.
                        val context = "$peerId\n${if (outgoing) 1 else 0}\n$id".toByteArray(Charsets.UTF_8)
                        cipher.open(cursor.getBlob(7), context)
                    } catch (e: GeneralSecurityException) {
                        Log.e(TAG, "A stored message cannot be decrypted", e)
                        continue
                    }
                }
                old += ChatMessage(
                    id = id,
                    peerId = peerId,
                    text = text,
                    timestamp = cursor.getLong(4),
                    outgoing = outgoing,
                    status = status,
                    encrypted = if (cursor.isNull(6)) null else cursor.getInt(6) != 0,
                )
            }
        }
        db.beginTransaction()
        try {
            for (message in old) db.insertOrThrow(TABLE, null, ContentValues().apply { put("sealed", seal(message)) })
            db.execSQL("DROP TABLE $OLD_TABLE")
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        try {
            db.execSQL("VACUUM")
            db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        } catch (e: SQLException) {
            Log.w(TAG, "Cannot rewrite the file after encrypting it", e)
        }
        Log.i(TAG, "Encrypted ${old.size} stored messages whole")
    }

    /** Brings what is stored in line with [conversations]. */
    @Synchronized
    fun save(conversations: Map<String, List<ChatMessage>>) {
        val before = saved
        if (conversations === before) return
        val db = writableDatabase
        // Changed on a copy: if the writing fails, what is known of the file must stay true.
        val rows = HashMap(rows)
        fun delete(key: Key) {
            val row = rows.remove(key) ?: return
            db.delete(TABLE, "seq = ?", arrayOf(row.toString()))
        }
        db.beginTransaction()
        try {
            for (peerId in before.keys - conversations.keys) {
                for (message in before.getValue(peerId)) delete(Key(message))
            }
            for ((peerId, messages) in conversations) {
                val known = before[peerId]
                if (messages === known) continue
                val knownByKey = known.orEmpty().associateBy(::Key)
                val keys = messages.mapTo(HashSet(), ::Key)
                for (key in knownByKey.keys - keys) delete(key)
                for (message in messages) {
                    val key = Key(message)
                    if (knownByKey[key] == message) continue
                    val values = ContentValues().apply { put("sealed", seal(message)) }
                    val row = rows[key]
                    if (row == null) {
                        rows[key] = db.insertOrThrow(TABLE, null, values)
                    } else {
                        db.update(TABLE, values, "seq = ?", arrayOf(row.toString()))
                    }
                }
            }
            db.setTransactionSuccessful()
            this.rows = rows
            saved = conversations
        } finally {
            db.endTransaction()
        }
    }

    private companion object {
        const val TAG = "MessageStore"
        const val TABLE = "sealed_messages"
        const val OLD_TABLE = "messages"

        /** Records are filled up to a multiple of this: only a rough length shows. */
        const val BLOCK_BYTES = 256
        val CONTEXT = "message".toByteArray(Charsets.UTF_8)
    }
}
