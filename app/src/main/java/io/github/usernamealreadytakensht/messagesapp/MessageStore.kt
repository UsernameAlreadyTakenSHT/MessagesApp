package io.github.usernamealreadytakensht.messagesapp

import android.content.ContentValues
import android.content.Context
import android.database.SQLException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import io.github.usernamealreadytakensht.messagesapp.p2p.ChatMessage
import java.security.GeneralSecurityException

/**
 * Keeps conversations on the device, so that they survive the app being closed.
 *
 * The node holds the conversations in memory and is the one that changes them; this only mirrors
 * what it holds.
 *
 * The text of every message is encrypted with [cipher] before it is written, on top of what
 * Android does for an app's private files. Who a message is with, when it was written and
 * whether it arrived are not: that much shows to whoever can read the file.
 */
class MessageStore(context: Context, name: String, private val cipher: MessageCipher) :
    SQLiteOpenHelper(context, name, null, 3) {
    /** What was last written, to save only what changed since. */
    private var saved: Map<String, List<ChatMessage>> = emptyMap()

    override fun onCreate(db: SQLiteDatabase) {
        // A message id is chosen by its sender: two peers may use the same one, and so may the
        // two directions of one conversation.
        db.execSQL(
            """
            CREATE TABLE messages (
                seq INTEGER PRIMARY KEY AUTOINCREMENT,
                peer_id TEXT NOT NULL,
                id TEXT NOT NULL,
                outgoing INTEGER NOT NULL,
                text TEXT NOT NULL,
                timestamp INTEGER NOT NULL,
                status TEXT NOT NULL,
                encrypted INTEGER,
                sealed BLOB,
                UNIQUE (peer_id, id, outgoing)
            )
            """.trimIndent()
        )
    }

    override fun onConfigure(db: SQLiteDatabase) {
        // What is deleted is overwritten in the file, not just marked as free space.
        db.rawQuery("PRAGMA secure_delete = ON", null).use { it.moveToFirst() }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Version 2 records whether a message travelled encrypted. What was there before did
        // not, or cannot be told: it keeps no value, which reads as "from before encryption".
        if (oldVersion < 2) db.execSQL("ALTER TABLE messages ADD COLUMN encrypted INTEGER")
        // Version 3 keeps the text encrypted, in a column of its own; the old one stays empty.
        // What was written in the clear before is encrypted the next time it is read.
        if (oldVersion < 3) db.execSQL("ALTER TABLE messages ADD COLUMN sealed BLOB")
    }

    /** What ties an encrypted text to its message: it cannot be passed off as another's. */
    private fun context(peerId: String, id: String, outgoing: Boolean) =
        "$peerId\n${if (outgoing) 1 else 0}\n$id".toByteArray(Charsets.UTF_8)

    private fun key(peerId: String, id: String, outgoing: Boolean) = arrayOf(peerId, id, if (outgoing) "1" else "0")

    /** Every conversation by peer id, oldest message first. */
    @Synchronized
    fun load(): Map<String, List<ChatMessage>> {
        val conversations = LinkedHashMap<String, MutableList<ChatMessage>>()
        val inTheClear = ArrayList<ChatMessage>()
        readableDatabase.rawQuery(
            "SELECT peer_id, id, outgoing, text, timestamp, status, encrypted, sealed FROM messages ORDER BY seq", null,
        ).use { rows ->
            while (rows.moveToNext()) {
                val status = try {
                    ChatMessage.Status.valueOf(rows.getString(5))
                } catch (_: IllegalArgumentException) {
                    continue
                }
                val peerId = rows.getString(0)
                val id = rows.getString(1)
                val outgoing = rows.getInt(2) != 0
                val text = if (rows.isNull(7)) {
                    rows.getString(3)
                } else {
                    try {
                        cipher.open(rows.getBlob(7), context(peerId, id, outgoing))
                    } catch (e: GeneralSecurityException) {
                        // Written with a key that is gone, or tampered with: lost either way.
                        Log.e(TAG, "A stored message cannot be decrypted", e)
                        continue
                    }
                }
                val message = ChatMessage(
                    id = id,
                    peerId = peerId,
                    text = text,
                    timestamp = rows.getLong(4),
                    outgoing = outgoing,
                    status = status,
                    encrypted = if (rows.isNull(6)) null else rows.getInt(6) != 0,
                )
                if (rows.isNull(7)) inTheClear.add(message)
                conversations.getOrPut(message.peerId) { ArrayList() }.add(message)
            }
        }
        // Once the reading is over: the file cannot be rewritten while it is being read.
        if (inTheClear.isNotEmpty()) encryptOld(inTheClear)
        saved = conversations
        return conversations
    }

    /**
     * Encrypts messages stored by a version that did not, then rewrites the file so that no
     * trace of their text is left in the space it used to take.
     */
    private fun encryptOld(messages: List<ChatMessage>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (message in messages) {
                db.update("messages", ContentValues().apply {
                    put("text", "")
                    put("sealed", cipher.seal(message.text, context(message.peerId, message.id, message.outgoing)))
                }, "peer_id = ? AND id = ? AND outgoing = ?", key(message.peerId, message.id, message.outgoing))
            }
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
        Log.i(TAG, "Encrypted ${messages.size} messages stored in the clear")
    }

    /** Brings what is stored in line with [conversations]. */
    @Synchronized
    fun save(conversations: Map<String, List<ChatMessage>>) {
        val before = saved
        if (conversations === before) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (peerId in before.keys - conversations.keys) {
                db.delete("messages", "peer_id = ?", arrayOf(peerId))
            }
            for ((peerId, messages) in conversations) {
                val known = before[peerId]
                if (messages === known) continue
                val knownByKey = known.orEmpty().associateBy { it.id to it.outgoing }
                val keys = messages.mapTo(HashSet()) { it.id to it.outgoing }
                for ((id, outgoing) in knownByKey.keys - keys) {
                    db.delete("messages", "peer_id = ? AND id = ? AND outgoing = ?", key(peerId, id, outgoing))
                }
                for (message in messages) {
                    val old = knownByKey[message.id to message.outgoing]
                    if (old == message) continue
                    if (old == null) {
                        db.insertWithOnConflict("messages", null, ContentValues().apply {
                            put("peer_id", peerId)
                            put("id", message.id)
                            put("outgoing", if (message.outgoing) 1 else 0)
                            put("text", "")
                            put("sealed", cipher.seal(message.text, context(peerId, message.id, message.outgoing)))
                            put("timestamp", message.timestamp)
                            put("status", message.status.name)
                            put("encrypted", message.encrypted?.let { if (it) 1 else 0 })
                        }, SQLiteDatabase.CONFLICT_IGNORE)
                    } else {
                        // Only the status of a message ever changes, and whether it went encrypted.
                        db.update("messages", ContentValues().apply {
                            put("status", message.status.name)
                            put("encrypted", message.encrypted?.let { if (it) 1 else 0 })
                        }, "peer_id = ? AND id = ? AND outgoing = ?", key(peerId, message.id, message.outgoing))
                    }
                }
            }
            db.setTransactionSuccessful()
            saved = conversations
        } finally {
            db.endTransaction()
        }
    }

    private companion object {
        const val TAG = "MessageStore"
    }
}
