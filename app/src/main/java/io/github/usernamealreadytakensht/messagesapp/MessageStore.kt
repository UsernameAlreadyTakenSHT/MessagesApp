package io.github.usernamealreadytakensht.messagesapp

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import io.github.usernamealreadytakensht.messagesapp.p2p.ChatMessage

/**
 * Keeps conversations on the device, so that they survive the app being closed.
 *
 * The node holds the conversations in memory and is the one that changes them; this only mirrors
 * what it holds. Nothing here is encrypted beyond what Android does for an app's private files.
 */
class MessageStore(context: Context, name: String) : SQLiteOpenHelper(context, name, null, 2) {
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
    }

    /** Every conversation by peer id, oldest message first. */
    @Synchronized
    fun load(): Map<String, List<ChatMessage>> {
        val conversations = LinkedHashMap<String, MutableList<ChatMessage>>()
        readableDatabase.rawQuery(
            "SELECT peer_id, id, outgoing, text, timestamp, status, encrypted FROM messages ORDER BY seq", null,
        ).use { rows ->
            while (rows.moveToNext()) {
                val status = try {
                    ChatMessage.Status.valueOf(rows.getString(5))
                } catch (_: IllegalArgumentException) {
                    continue
                }
                val message = ChatMessage(
                    id = rows.getString(1),
                    peerId = rows.getString(0),
                    text = rows.getString(3),
                    timestamp = rows.getLong(4),
                    outgoing = rows.getInt(2) != 0,
                    status = status,
                    encrypted = if (rows.isNull(6)) null else rows.getInt(6) != 0,
                )
                conversations.getOrPut(message.peerId) { ArrayList() }.add(message)
            }
        }
        saved = conversations
        return conversations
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
                    db.delete("messages", "peer_id = ? AND id = ? AND outgoing = ?", arrayOf(peerId, id, if (outgoing) "1" else "0"))
                }
                for (message in messages) {
                    val old = knownByKey[message.id to message.outgoing]
                    if (old == message) continue
                    val key = arrayOf(peerId, message.id, if (message.outgoing) "1" else "0")
                    if (old == null) {
                        db.insertWithOnConflict("messages", null, ContentValues().apply {
                            put("peer_id", peerId)
                            put("id", message.id)
                            put("outgoing", if (message.outgoing) 1 else 0)
                            put("text", message.text)
                            put("timestamp", message.timestamp)
                            put("status", message.status.name)
                            put("encrypted", message.encrypted?.let { if (it) 1 else 0 })
                        }, SQLiteDatabase.CONFLICT_IGNORE)
                    } else {
                        // Only the status of a message ever changes, and whether it went encrypted.
                        db.update("messages", ContentValues().apply {
                            put("status", message.status.name)
                            put("encrypted", message.encrypted?.let { if (it) 1 else 0 })
                        }, "peer_id = ? AND id = ? AND outgoing = ?", key)
                    }
                }
            }
            db.setTransactionSuccessful()
            saved = conversations
        } finally {
            db.endTransaction()
        }
    }
}
