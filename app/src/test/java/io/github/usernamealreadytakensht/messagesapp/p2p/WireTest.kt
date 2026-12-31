package io.github.usernamealreadytakensht.messagesapp.p2p

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class WireTest {
    private fun text(extra: String) = Wire.decode("""{"t":"text","id":"a","text":"b","ts":1$extra}""".toByteArray()) as Frame.Text

    @Test
    fun `a timer from a peer is brought within what makes sense`() {
        assertEquals(null, text("").timer)
        assertEquals(null, text(""","ttl":0""").timer)
        assertEquals(null, text(""","ttl":-5,"ttl_seen":0""").timer)
        assertEquals(MessageTimer(MessageTimer.MIN_MS), text(""","ttl":1""").timer)
        assertEquals(MessageTimer(seenMs = MessageTimer.MAX_MS), text(""","ttl_seen":9223372036854775807""").timer)
        assertEquals(MessageTimer(300_000), text(""","ttl":300000,"ttl_seen":0""").timer)
        // The two clocks are apart: each has its own time, and a wrong one leaves the other be.
        assertEquals(MessageTimer(604_800_000, 300_000), text(""","ttl":604800000,"ttl_seen":300000""").timer)
        assertEquals(MessageTimer(seenMs = MessageTimer.MIN_MS), text(""","ttl":-1,"ttl_seen":5""").timer)
    }

    @Test
    fun `a message to look at once, and one that answers another, say so`() {
        val frames = listOf(
            Frame.Text("a", "hello", 7, null, Once(), null),
            Frame.Text("b", "hello", 7, MessageTimer(60_000), Once(10_000), Reply("a", true)),
            Frame.Text("c", "hello", 7, null, null, Reply("a", false)),
            Frame.Media("d", 7, null, Attachment.Kind.IMAGE, 10, "h", 0, 4, 3, Once(30_000), Reply("c", true)),
            Frame.Media("e", 7, null, Attachment.Kind.AUDIO, 10, "h", 900, 0, 0, null, Reply("c", false)),
            Frame.Opened("a"),
            Frame.Media("f", 7, null, Attachment.Kind.FILE, 10, "h", name = "notes.pdf", imported = true),
            Frame.Media("g", 7, null, Attachment.Kind.IMAGE, 10, "h", 0, 4, 3, imported = true),
            Frame.React("a", true, "\uD83D\uDC4D"),
            Frame.React("a", false, null),
            Frame.Reacted("a", true, "\u2764\uFE0F"),
            Frame.Reacted("a", false, null),
            Frame.Live("typing th"),
            Frame.Live(""),
            Frame.LiveShown,
            Frame.MovedSeen,
            Frame.Delete("a", true, quiet = true),
            Frame.Delete("a", false),
            Frame.Group("g:3f0c2a1e-0000-4000-8000-000000000001", "Trio", 3, listOf(GroupMember("a".repeat(32), "Alice", "b".repeat(56), true), GroupMember("c".repeat(32), "Carol"))),
            Frame.Group("g:3f0c2a1e-0000-4000-8000-000000000001", "", 0, emptyList(), closed = true),
            Frame.Group("g:3f0c2a1e-0000-4000-8000-000000000001", "Trio", 4, listOf(GroupMember("a".repeat(32), "Alice")), timer = MessageTimer(60_000, 5_000)),
            Frame.GroupSeen("g:3f0c2a1e-0000-4000-8000-000000000001", 3),
            Frame.GroupJoin("g:3f0c2a1e-0000-4000-8000-000000000001", true, "b".repeat(56)),
            Frame.GroupJoin("g:3f0c2a1e-0000-4000-8000-000000000001", false, null),
            Frame.GroupText("g:3f0c2a1e-0000-4000-8000-000000000001", "a", "hello all", 1_766_500_000_123),
            Frame.GroupText("g:3f0c2a1e-0000-4000-8000-000000000001", "b", "hello you", 1_766_500_000_456, reply = "a", replyBy = "c".repeat(32)),
            Frame.GroupText("g:3f0c2a1e-0000-4000-8000-000000000001", "c", "soon gone", 1_766_500_000_789, timer = MessageTimer(60_000, null)),
            Frame.GroupText("g:3f0c2a1e-0000-4000-8000-000000000001", "d", "look once", 1_766_500_000_790, once = true),
            Frame.GroupCaptured("g:3f0c2a1e-0000-4000-8000-000000000001", "f", 1_766_500_000_792, MessageTimer(60_000, 5_000), Capture.RECORDING_BLOCKED),
            Frame.GroupCaptured("g:3f0c2a1e-0000-4000-8000-000000000001", "g", 1_766_500_000_793, null, Capture.SCREENSHOT),
            Frame.GroupMedia(
                "g:3f0c2a1e-0000-4000-8000-000000000001",
                Frame.Media("h", 1_766_500_000_794, MessageTimer(60_000, null), Attachment.Kind.VIDEO, 123_456, "ab".repeat(32), 9_000, 640, 480, name = "film.mp4", imported = true),
            ),
            Frame.GroupMedia(
                "g:3f0c2a1e-0000-4000-8000-000000000001",
                Frame.Media("i", 1_766_500_000_795, null, Attachment.Kind.IMAGE, 77, "cd".repeat(32), width = 4, height = 3, once = Once(), reply = Reply("a", outgoing = false)),
                replyBy = "c".repeat(32),
            ),
            Frame.GroupText("g:3f0c2a1e-0000-4000-8000-000000000001", "e", "look once, soon", 1_766_500_000_791, timer = MessageTimer(null, 5_000), once = true),
            Frame.GroupAck("g:3f0c2a1e-0000-4000-8000-000000000001", "a"),
            Frame.GroupDelete("g:3f0c2a1e-0000-4000-8000-000000000001", "a", quiet = true),
            Frame.GroupDeleted("g:3f0c2a1e-0000-4000-8000-000000000001", "a"),
            Frame.GroupReact("g:3f0c2a1e-0000-4000-8000-000000000001", "a", "c".repeat(32), "\uD83D\uDC4D"),
            Frame.GroupReact("g:3f0c2a1e-0000-4000-8000-000000000001", "a", "c".repeat(32), null),
            Frame.GroupEdit("g:3f0c2a1e-0000-4000-8000-000000000001", "a", "hello again"),
            Frame.GroupEdited("g:3f0c2a1e-0000-4000-8000-000000000001", "a", "hello again"),
            Frame.GroupReacted("g:3f0c2a1e-0000-4000-8000-000000000001", "a", "c".repeat(32), "\uD83D\uDC4D"),
            Frame.Edit("a", "hello again"),
            Frame.Edited("a", "hello again", true),
            Frame.Edited("a", "hello again", false),
            Frame.Pad(answer = true, fill = 700),
            Frame.Pad(answer = false),
            Frame.CallRing("call-1", "Y29tbWl0"),
            Frame.CallRing("call-1", "Y29tbWl0", line = true),
            Frame.CallLine("call-1"),
            Frame.CallAccept("call-1", "bm9uY2U"),
            Frame.CallOpen("call-1", "bm9uY2U"),
            Frame.CallEnd("call-1", Call.End.BUSY),
            Frame.CallEnd("call-1", Call.End.HUNG_UP),
            Frame.CallSound(listOf(byteArrayOf(1, 2, 3), ByteArray(0), ByteArray(Wire.MAX_SOUND_BYTES) { it.toByte() })),
            Frame.CallSound(emptyList()),
        )
        for (frame in frames) assertEquals(frame, Wire.decode(Wire.encode(frame)))
        // Sound that says it is longer than it is, or than sound gets, is no frame.
        for (bad in listOf(byteArrayOf(2, 0), byteArrayOf(2, 0, 5, 1), byteArrayOf(2, 0x7f, 0x7f) + ByteArray(40))) {
            try {
                Wire.decode(bad)
                fail("Decoded ${bad.size} bytes of bad sound")
            } catch (_: IOException) {
            }
        }
        // An end said in words this version does not know is an end all the same.
        assertEquals(Frame.CallEnd("c", Call.End.HUNG_UP), Wire.decode("""{"t":"call_end","id":"c","why":"bored"}""".toByteArray()))
        // A name is only a name: no path in it, and nothing that makes its ending read as another.
        val named = Wire.decode("""{"t":"media","id":"a","ts":1,"kind":"file","size":3,"hash":"h","name":"../../x\u202Efdp.exe"}""".toByteArray())
        assertEquals("_.._xfdp.exe", (named as Frame.Media).name)
        assertFalse(named.imported)
        // What goes in time is not read by a version that would keep it: it has another name.
        val timed = Wire.encode(Frame.GroupText("g:3f0c2a1e-0000-4000-8000-000000000001", "c", "soon gone", 1, timer = MessageTimer(null, 5_000)))
        assertTrue(String(timed).contains("\"t\":\"gtimed\""))
        assertTrue(String(Wire.encode(Frame.GroupText("g:3f0c2a1e-0000-4000-8000-000000000001", "d", "x", 1, once = true))).contains("\"t\":\"gonce\""))
        assertEquals(Frame.Unknown("gtimed"), Wire.decode("""{"t":"gtimed","g":"g:3f0c2a1e-0000-4000-8000-000000000001","id":"a","text":"x","ts":1}""".toByteArray()))
        // A group that is not one, or with more people than a group holds, is left alone.
        assertEquals(Frame.Unknown("gtext"), Wire.decode("""{"t":"gtext","g":"nope","id":"a","text":"x","ts":1}""".toByteArray()))
        val crowd = (1..9).joinToString(",") { """{"id":"${"%032x".format(it)}","name":"n"}""" }
        assertEquals(
            Frame.Unknown("group"),
            Wire.decode("""{"t":"group","g":"g:3f0c2a1e-0000-4000-8000-000000000001","name":"x","rev":1,"m":[$crowd]}""".toByteArray()),
        )
        // Nothing is only so much of it, whatever is asked.
        assertEquals(Frame.Pad(true, Wire.MAX_FILL), Wire.decode(Wire.encode(Frame.Pad(true, 1_000_000))))
        // Words do not pass for an emoji: they count as none.
        assertEquals(Frame.React("a", true, null), Wire.decode("""{"t":"react","id":"a","mine":true,"emoji":"hello"}""".toByteArray()))
        // Under a name of its own, so that a version from before leaves it alone.
        assertTrue(String(Wire.encode(frames[0])).contains("\"text_once\""))
        assertTrue(String(Wire.encode(frames[3])).contains("\"media_once\""))
        // How long it stays open is brought within what is accepted.
        val long = Wire.decode("""{"t":"text_once","id":"a","text":"x","ts":1,"show":999999999}""".toByteArray()) as Frame.Text
        assertEquals(Once(Once.MAX_MS), long.once)
        val plain = Wire.decode("""{"t":"text","id":"a","text":"x","ts":1,"show":5000}""".toByteArray()) as Frame.Text
        assertEquals(null, plain.once)
    }

    @Test
    fun `a member still on the version before reads of a group what it read, and is left out of the rest`() {
        val group = "g:3f0c2a1e-0000-4000-8000-000000000001"
        val alice = "a".repeat(32)
        // The names that version reads. Anything else it leaves alone, and never answers.
        val known = setOf("group", "gseen", "gjoin", "gtext", "gack", "gdel", "gdeleted")
        fun said(frame: Frame) = JSONObject(String(Wire.encode(frame)))

        // Words, an answer to other words included, are said as it reads them: it shows them
        // without what they answer.
        for (frame in listOf(Frame.GroupText(group, "a", "hello", 5), Frame.GroupText(group, "b", "yes", 6, reply = "a", replyBy = alice))) {
            val json = said(frame)
            assertEquals("gtext", json.getString("t"))
            assertEquals(group, json.getString("g"))
            assertEquals(frame.msgId, json.getString("id"))
            assertEquals(frame.text, json.getString("text"))
            assertEquals(frame.timestamp, json.getLong("ts"))
        }
        // The list of who is in it says a timer on top of what it said, where that version looks for it.
        val list = said(Frame.Group(group, "Trio", 4, listOf(GroupMember(alice, "Alice", "b".repeat(56), true)), timer = MessageTimer(60_000, null)))
        assertEquals("group", list.getString("t"))
        assertEquals("Trio", list.getString("name"))
        assertEquals(4L, list.getLong("rev"))
        assertFalse(list.getBoolean("closed"))
        val member = list.getJSONArray("m").getJSONObject(0)
        assertEquals(alice, member.getString("id"))
        assertEquals("Alice", member.getString("name"))
        assertTrue(member.getBoolean("in"))
        // The answers it waits for keep their names.
        assertEquals("gack", said(Frame.GroupAck(group, "a")).getString("t"))
        assertEquals("gdel", said(Frame.GroupDelete(group, "a")).getString("t"))
        assertEquals("gdeleted", said(Frame.GroupDeleted(group, "a")).getString("t"))
        assertEquals("gseen", said(Frame.GroupSeen(group, 4)).getString("t"))
        assertEquals("gjoin", said(Frame.GroupJoin(group, true, null)).getString("t"))

        // What it says, word for word, is read here as it meant it.
        assertEquals(
            Frame.GroupText(group, "a", "hello", 5),
            Wire.decode("""{"t":"gtext","g":"$group","id":"a","text":"hello","ts":5}""".toByteArray()),
        )
        assertEquals(
            Frame.Group(group, "Trio", 4, listOf(GroupMember(alice, "Alice", null, true))),
            Wire.decode("""{"t":"group","g":"$group","name":"Trio","rev":4,"closed":false,"m":[{"id":"$alice","name":"Alice","onion":"","in":true}]}""".toByteArray()),
        )

        // All it would get wrong goes under a name it does not know: what goes in time or is
        // looked at once, which it would keep; a picture, which it has no way to ask for.
        val news = listOf(
            Frame.GroupText(group, "c", "soon gone", 7, timer = MessageTimer(60_000, null)),
            Frame.GroupText(group, "d", "once", 8, once = true),
            Frame.GroupCaptured(group, "e", 9, null, Capture.SCREENSHOT),
            Frame.GroupMedia(group, Frame.Media("f", 10, null, Attachment.Kind.IMAGE, 77, "cd".repeat(32))),
            Frame.GroupReact(group, "a", alice, "\uD83D\uDC4D"),
            Frame.GroupReacted(group, "a", alice, null),
            Frame.GroupEdit(group, "a", "hello again"),
            Frame.GroupEdited(group, "a", "hello again"),
        )
        for (frame in news) assertFalse(said(frame).getString("t"), said(frame).getString("t") in known)
    }

    @Test
    fun `a captured screen is said with what captured it`() {
        for (what in Capture.entries) {
            val frame = Frame.Captured("c1", 7, MessageTimer(60_000, 5_000), what)
            assertEquals(frame, Wire.decode(Wire.encode(frame)))
        }
        assertEquals(Frame.Captured("c2", 8, null, Capture.SCREENSHOT), Wire.decode(Wire.encode(Frame.Captured("c2", 8, null, Capture.SCREENSHOT))))
        // A way of capturing that this version does not know is a frame it does not know.
        assertEquals(Frame.Unknown("captured"), Wire.decode("""{"t":"captured","id":"a","ts":1,"what":"hologram"}""".toByteArray()))
    }

    @Test
    fun `an attachment is announced, asked for and sent in pieces`() {
        val media = Frame.Media("m1", 5, MessageTimer(60_000, 5_000), Attachment.Kind.VIDEO, 123_456, "hash", 9_000, 640, 480)
        assertEquals(media, Wire.decode(Wire.encode(media)))
        val plain = Frame.Media("m2", 6, null, Attachment.Kind.AUDIO, 1, "h")
        assertEquals(plain, Wire.decode(Wire.encode(plain)))
        assertEquals(Frame.Want("m1", 96_000), Wire.decode(Wire.encode(Frame.Want("m1", 96_000))))

        // Every value a byte can take, and bytes that look like the start of something else.
        val bytes = ByteArray(1_000) { it.toByte() }
        for (data in listOf(bytes, ByteArray(0), "{\"t\":\"ping\"}".toByteArray())) {
            val chunk = Frame.Chunk("3f0c2a1e-0000-4000-8000-000000000001", 48_000L * 1_000_000, data)
            assertEquals(chunk, Wire.decode(Wire.encode(chunk)))
        }
    }

    @Test
    fun `what a peer says of an attachment is brought within what makes sense`() {
        fun media(extra: String) =
            Wire.decode("""{"t":"media","id":"a","ts":1,"kind":"image","size":10,"hash":"h"$extra}""".toByteArray())
        val bare = media("") as Frame.Media
        assertEquals(Frame.Media("a", 1, null, Attachment.Kind.IMAGE, 10, "h"), bare)
        val wild = media(""","dur":-5,"w":999999999,"h":-1""") as Frame.Media
        assertEquals(0L, wild.durationMs)
        assertEquals(Attachment.MAX_SIDE, wild.width)
        assertEquals(0, wild.height)
        // A kind this version does not know is a frame it does not know.
        val unknown = Wire.decode("""{"t":"media","id":"a","ts":1,"kind":"hologram","size":10,"hash":"h"}""".toByteArray())
        assertEquals(Frame.Unknown("media"), unknown)
    }

    @Test
    fun `a piece cut short is not a frame`() {
        val whole = Wire.encode(Frame.Chunk("abc", 7, ByteArray(4)))
        for (length in 1 until whole.size - 4) {
            try {
                Wire.decode(whole.copyOf(length))
                fail("Read a piece of $length bytes")
            } catch (_: IOException) {
            }
        }
    }

    @Test
    fun `no timer is said as a time of zero`() {
        val off = Wire.decode(Wire.encode(Frame.Timer(null, 42))) as Frame.Timer
        assertEquals(Frame.Timer(null, 42), off)
    }

    @Test
    fun `a timer says each of its two clocks`() {
        for (timer in listOf(MessageTimer(60_000), MessageTimer(seenMs = 30_000), MessageTimer(604_800_000, 300_000))) {
            assertEquals(Frame.Timer(timer, 7), Wire.decode(Wire.encode(Frame.Timer(timer, 7))))
            assertEquals(Frame.Text("m", "x", 1, timer), Wire.decode(Wire.encode(Frame.Text("m", "x", 1, timer))))
        }
    }
}
