package io.github.usernamealreadytakensht.messagesapp.p2p

import org.junit.Rule
import org.junit.rules.TemporaryFolder
import io.github.usernamealreadytakensht.messagesapp.MediaFiles
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class GroupTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun P2pNode.withFiles() = MediaFiles(folder.newFolder()).also { attachments = it }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val nodes = CopyOnWriteArrayList<P2pNode>()
    private val servers = CopyOnWriteArrayList<ServerSocket>()

    /** Where each address made for a group leads: what Tor knows, on a phone. */
    private val doors = ConcurrentHashMap<String, Int>()

    private fun node(name: String) = P2pNode(Keys.generate(), name, scope).also { node ->
        nodes += node
        node.routeByOnion = { onion -> doors[onion]?.let { TcpRoute(Endpoint("127.0.0.1", it), Transport.TOR) } }
    }

    private val alice = node("Alice")
    private val bob = node("Bob")
    private val carol = node("Carol")

    @After
    fun tearDown(): Unit = runBlocking {
        servers.forEach { it.close() }
        nodes.forEach { it.stop() }
        scope.cancel()
    }

    private fun routeTo(node: P2pNode) = TcpRoute(Endpoint("127.0.0.1", node.start()), Transport.LAN)

    private suspend fun befriend(one: P2pNode, other: P2pNode) {
        one.addContact(other.id)
        other.addContact(one.id)
        one.onPeerDiscovered(other.id, "other", routeTo(other))
        other.onPeerDiscovered(one.id, "one", routeTo(one))
        one.connectTo(other.id)
        withTimeout(5_000) { one.peers.first { it[other.id]?.state == LinkState.CONNECTED } }
        withTimeout(5_000) { other.peers.first { it[one.id]?.state == LinkState.CONNECTED } }
    }

    /**
     * Gives [node] an address for the group, as Tor does on a phone: whoever comes through it
     * is let in if it is of the group, and for the group alone.
     */
    private fun door(node: P2pNode, groupId: String): String {
        val onion = List(56) { "abcdefghijklmnopqrstuvwxyz234567".random() }.joinToString("")
        val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        servers += server
        thread(isDaemon = true) {
            while (true) {
                val socket = try {
                    server.accept()
                } catch (_: IOException) {
                    return@thread
                }
                scope.launch { node.accept(SocketDuplex(socket), Transport.TOR, member = true) }
            }
        }
        doors[onion] = server.localPort
        node.setGroupAddress(groupId, onion)
        return onion
    }

    private suspend fun P2pNode.awaitGroup(groupId: String, predicate: (Group?) -> Boolean): Group? =
        withTimeout(5_000) { groups.first { predicate(it[groupId]) }[groupId] }

    private suspend fun P2pNode.awaitTexts(groupId: String, texts: List<String>) = withTimeout(5_000) {
        messages.first { all -> all[groupId].orEmpty().filterNot { it.deleted }.map { it.text } == texts }[groupId].orEmpty()
    }

    private suspend fun P2pNode.awaitDelivered(groupId: String, text: String) = withTimeout(5_000) {
        messages.first { all -> all[groupId].orEmpty().any { it.text == text && it.status == ChatMessage.Status.DELIVERED } }
    }

    /** Alice makes a group with Bob and Carol, who know her and not each other; both say yes. */
    private suspend fun trio(): String {
        befriend(alice, bob)
        befriend(alice, carol)
        val groupId = alice.createGroup("  Trio  ", listOf(bob.id, carol.id))!!
        door(alice, groupId)
        for (node in listOf(bob, carol)) {
            node.awaitGroup(groupId) { it != null }
            node.joinGroup(groupId)
            door(node, groupId)
        }
        // Everyone knows that everyone is in, and where.
        for (node in listOf(alice, bob, carol)) {
            node.awaitGroup(groupId) { group -> group != null && group.members.size == 3 && group.members.all { it.joined && it.onion != null } }
        }
        return groupId
    }

    @Test
    fun `a group is an invitation until it is answered`(): Unit = runBlocking {
        befriend(alice, bob)
        befriend(alice, carol)
        val groupId = alice.createGroup("Trio", listOf(bob.id, carol.id))!!
        assertTrue(Groups.isId(groupId))
        assertFalse(Keys.isValidId(groupId))

        val asked = bob.awaitGroup(groupId) { it != null }!!
        assertEquals("Trio", asked.name)
        assertEquals(alice.id, asked.admin)
        assertTrue(asked.isShown && !asked.joined && !asked.isLive)
        assertEquals(setOf(alice.id, bob.id, carol.id), asked.members.map { it.id }.toSet())
        // Not in it yet: nothing is written, and nothing is read.
        assertFalse(bob.postGroup(groupId, "too early"))
        // Whoever made it writes to those who said yes, and so far nobody did.
        assertTrue(alice.postGroup(groupId, "anyone?"))
        assertTrue(alice.messages.value[groupId]!!.single().waiting.isEmpty())
        assertNull(bob.messages.value[groupId])

        bob.joinGroup(groupId)
        alice.awaitGroup(groupId) { it?.member(bob.id)?.joined == true }
        bob.awaitGroup(groupId) { it?.member(bob.id)?.joined == true }
        alice.postGroup(groupId, "welcome")
        val read = bob.awaitTexts(groupId, listOf("welcome")).single()
        assertEquals(alice.id, read.author)
        assertFalse(read.outgoing || read.seen)
        // Carol has not answered: she is not written to, and not waited for.
        alice.awaitDelivered(groupId, "welcome")
        assertNull(carol.messages.value[groupId])

        // She says no: the invitation goes, and she is no longer listed.
        carol.awaitGroup(groupId) { it != null }
        carol.leaveGroup(groupId)
        alice.awaitGroup(groupId) { it?.member(carol.id) == null }
        bob.awaitGroup(groupId) { it?.member(carol.id) == null }
        carol.awaitGroup(groupId) { it == null }
    }

    @Test
    fun `what is written in a group reaches each of the others, contacts or not`(): Unit = runBlocking {
        val groupId = trio()
        assertEquals("Trio", alice.groups.value[groupId]!!.name)

        alice.postGroup(groupId, "from alice")
        bob.awaitTexts(groupId, listOf("from alice"))
        carol.awaitTexts(groupId, listOf("from alice"))
        alice.awaitDelivered(groupId, "from alice")

        // Bob and Carol never met: they reach each other where the group says.
        assertNull(bob.peers.value[carol.id])
        bob.postGroup(groupId, "from bob")
        val read = carol.awaitTexts(groupId, listOf("from alice", "from bob")).last()
        assertEquals(bob.id, read.author)
        alice.awaitTexts(groupId, listOf("from alice", "from bob"))
        bob.awaitDelivered(groupId, "from bob")
        assertTrue(bob.messages.value[groupId]!!.last().waiting.isEmpty())
        carol.postGroup(groupId, "from carol")
        bob.awaitTexts(groupId, listOf("from alice", "from bob", "from carol"))

        // Linked for the group, and that is all: neither a contact nor someone who asks.
        val met = carol.peers.value[bob.id]!!
        assertFalse(met.isContact || met.isRequest)
        // Nothing of all this is a conversation with anyone.
        assertNull(carol.messages.value[bob.id])
        assertNull(bob.messages.value[alice.id])
    }

    @Test
    fun `an answer in a group says what it answers, whoever wrote that`(): Unit = runBlocking {
        val groupId = trio()
        alice.postGroup(groupId, "who is in?")
        val asked = bob.awaitTexts(groupId, listOf("who is in?")).last()
        carol.awaitTexts(groupId, listOf("who is in?"))

        // Bob answers Alice: to Alice it is her own message, to Carol one of Alice's.
        bob.post(groupId, "me", reply = Reply(asked.id, outgoing = false))
        assertEquals(Reply(asked.id, outgoing = false), bob.messages.value[groupId]!!.last().reply)
        assertEquals(Reply(asked.id, outgoing = true), alice.awaitTexts(groupId, listOf("who is in?", "me")).last().reply)
        val read = carol.awaitTexts(groupId, listOf("who is in?", "me")).last()
        assertEquals(Reply(asked.id, outgoing = false), read.reply)

        // Carol answers Bob, whom she never met: Bob reads an answer to his own.
        carol.post(groupId, "me too", reply = Reply(read.id, outgoing = false))
        assertEquals(Reply(read.id, outgoing = true), bob.awaitTexts(groupId, listOf("who is in?", "me", "me too")).last().reply)
        assertEquals(Reply(read.id, outgoing = false), alice.awaitTexts(groupId, listOf("who is in?", "me", "me too")).last().reply)

        // An answer to what is not in the group answers nothing.
        alice.post(groupId, "to nothing", reply = Reply("nope", outgoing = false))
        assertNull(alice.messages.value[groupId]!!.last().reply)
        assertNull(bob.awaitTexts(groupId, listOf("who is in?", "me", "me too", "to nothing")).last().reply)
    }

    private suspend fun P2pNode.awaitMessage(groupId: String, text: String, predicate: (ChatMessage) -> Boolean) = withTimeout(5_000) {
        messages.first { all -> all[groupId].orEmpty().any { it.text == text && predicate(it) } }[groupId]!!.first { it.text == text }
    }

    @Test
    fun `each of a group puts an emoji of their own on a message, and all of them see whose`(): Unit = runBlocking {
        val groupId = trio()
        alice.postGroup(groupId, "lunch?")
        val atBob = bob.awaitTexts(groupId, listOf("lunch?")).last()
        val atCarol = carol.awaitTexts(groupId, listOf("lunch?")).last()

        bob.react(groupId, atBob.id, outgoing = false, emoji = "\uD83D\uDC4D")
        carol.react(groupId, atCarol.id, outgoing = false, emoji = "\u2764")
        val up = "\uD83D\uDC4D"
        assertEquals(mapOf(bob.id to up, carol.id to "\u2764"), alice.awaitMessage(groupId, "lunch?") { it.reactions.size == 2 }.reactions)
        // Bob and Carol, who never met, know of each other's.
        assertEquals(mapOf(carol.id to "\u2764"), bob.awaitMessage(groupId, "lunch?") { it.reactions.isNotEmpty() }.reactions)
        assertEquals(mapOf(bob.id to up), carol.awaitMessage(groupId, "lunch?") { it.reactions.isNotEmpty() }.reactions)
        // Everyone was told: nothing is owed.
        assertEquals(up, bob.awaitMessage(groupId, "lunch?") { it.reactionWaiting.isEmpty() }.reaction)

        // Alice puts one on her own; Bob changes his, Carol takes hers off.
        val own = alice.messages.value[groupId]!!.last()
        alice.react(groupId, own.id, outgoing = true, emoji = up)
        bob.react(groupId, atBob.id, outgoing = false, emoji = "\uD83D\uDE02")
        carol.react(groupId, atCarol.id, outgoing = false, emoji = null)
        val laugh = "\uD83D\uDE02"
        val seen = alice.awaitMessage(groupId, "lunch?") { it.reactions == mapOf(bob.id to laugh) }
        assertEquals(up, seen.reaction)
        assertEquals(mapOf(alice.id to up, bob.id to laugh), carol.awaitMessage(groupId, "lunch?") { it.reactions.size == 2 && it.reactions[bob.id] == laugh }.reactions)
        assertEquals(mapOf(alice.id to up), bob.awaitMessage(groupId, "lunch?") { it.reactions.size == 1 && alice.id in it.reactions }.reactions)

        // Words are not written on a message this way, and nobody outside puts anything.
        bob.react(groupId, atBob.id, outgoing = false, emoji = "hello")
        assertEquals(laugh, bob.messages.value[groupId]!!.last().reaction)
    }

    @Test
    fun `what was just written in a group can be changed, by its writer and for all`(): Unit = runBlocking {
        val groupId = trio()
        bob.postGroup(groupId, "see you at 8")
        alice.awaitTexts(groupId, listOf("see you at 8"))
        val atCarol = carol.awaitTexts(groupId, listOf("see you at 8")).last()
        val own = bob.messages.value[groupId]!!.last()

        assertTrue(bob.edit(groupId, own.id, "see you at 9"))
        assertTrue(alice.awaitMessage(groupId, "see you at 9") { true }.edited)
        assertTrue(carol.awaitMessage(groupId, "see you at 9") { true }.edited)
        val told = bob.awaitMessage(groupId, "see you at 9") { it.editWaiting.isEmpty() }
        assertTrue(told.edited)
        assertEquals(own.id, told.id)

        // Nobody changes what someone else wrote, here or there.
        assertFalse(carol.edit(groupId, atCarol.id, "see you never"))
        assertEquals("see you at 9", carol.messages.value[groupId]!!.last().text)
        // Nor with nothing, and not after a minute.
        assertFalse(bob.edit(groupId, own.id, "  "))
        bob.restoreMessages(mapOf(groupId to bob.messages.value[groupId]!!.map { it.copy(timestamp = it.timestamp - 61_000) }))
        assertFalse(bob.edit(groupId, own.id, "see you at 10"))
        assertEquals("see you at 9", bob.messages.value[groupId]!!.last().text)
    }

    @Test
    fun `how long messages stay in a group is chosen by whoever made it, and said to all`(): Unit = runBlocking {
        val groupId = trio()
        val timer = MessageTimer(sentMs = 3_600_000, seenMs = 30_000)
        // Not Bob's to choose.
        assertFalse(bob.setGroupTimer(groupId, timer))
        assertTrue(alice.setGroupTimer(groupId, timer))
        assertFalse(alice.setGroupTimer(groupId, timer))
        for (node in listOf(bob, carol)) {
            assertEquals(timer, node.awaitGroup(groupId) { it?.timer == timer }!!.timer)
            // Written in the conversation, as Alice's doing.
            val line = withTimeout(5_000) { node.messages.first { all -> all[groupId].orEmpty().any { it.timerNote } } }[groupId]!!.single()
            assertEquals(timer, line.timer)
            assertEquals(alice.id, line.author)
            assertFalse(line.outgoing)
        }
        val own = alice.messages.value[groupId]!!.single()
        assertTrue(own.timerNote && own.outgoing)

        // Off again: another line, and nothing more for a list that only says the same.
        assertTrue(alice.setGroupTimer(groupId, null))
        bob.awaitGroup(groupId) { it?.timer == null }
        withTimeout(5_000) { bob.messages.first { all -> all[groupId].orEmpty().count { it.timerNote } == 2 } }
        assertTrue(alice.renameGroup(groupId, "Three"))
        bob.awaitGroup(groupId) { it?.name == "Three" }
        assertEquals(2, bob.messages.value[groupId]!!.count { it.timerNote })
    }

    @Test
    fun `what is written in a group to be looked at once is, by each of them, and not kept by its writer`(): Unit = runBlocking {
        val groupId = trio()
        alice.post(groupId, "for your eyes", Once())
        val theirs = listOf(bob, carol).map { node -> node to node.awaitWords(groupId, listOf("for your eyes")).single() }
        for ((_, message) in theirs) assertEquals(Once(), message.once)
        // It reached both: nothing of what it said is left where it was written.
        val own = withTimeout(5_000) {
            alice.messages.first { all -> all[groupId].orEmpty().any { it.status == ChatMessage.Status.DELIVERED } }
        }[groupId]!!.single()
        assertEquals("", own.text)
        assertNotNull(own.once)
        // Not something to change, once written.
        assertFalse(alice.edit(groupId, own.id, "for all eyes"))

        // Bob looks: once, and what it said goes when he is done. Carol's waits for her.
        val (_, message) = theirs.first()
        assertEquals("for your eyes", bob.open(groupId, message.id)!!.text)
        assertNull(bob.open(groupId, message.id))
        bob.spend(groupId, message.id)
        val spent = bob.messages.value[groupId]!!.single()
        assertEquals("", spent.text)
        assertTrue(spent.once!!.opened)
        assertEquals("for your eyes", carol.messages.value[groupId]!!.single().text)
        // Nobody is told anything about it.
        assertTrue(bob.deletions.value.isEmpty())
    }

    @Test
    fun `a screen captured while a group was on it is said to all of them, once`(): Unit = runBlocking {
        val groupId = trio()
        bob.postCapture(groupId, Capture.SCREENSHOT)
        // Twice in a row is one thing to know.
        bob.postCapture(groupId, Capture.SCREENSHOT)
        for (node in listOf(alice, carol)) {
            val line = withTimeout(5_000) { node.messages.first { all -> all[groupId].orEmpty().any { it.capture != null } } }[groupId]!!.single()
            assertEquals(Capture.SCREENSHOT, line.capture)
            assertEquals(bob.id, line.author)
            assertFalse(line.outgoing)
        }
        val own = withTimeout(5_000) {
            bob.messages.first { all -> all[groupId].orEmpty().any { it.status == ChatMessage.Status.DELIVERED } }
        }[groupId]!!.single()
        assertEquals(Capture.SCREENSHOT, own.capture)
        // Not his to take back from the others.
        bob.deleteMessage(groupId, own.id, outgoing = true)
        delay(500)
        assertEquals(1, alice.messages.value[groupId]!!.count { it.capture != null })
    }

    @Test
    fun `a picture put in a group reaches each of them whole, contact or not`(): Unit = runBlocking {
        val groupId = trio()
        val files = listOf(alice, bob, carol).associateWith { it.withFiles() }
        val bytes = Random(13).nextBytes(2 * Attachment.CHUNK_BYTES + 99)
        // Bob and Carol only know each other by the group: what leaves from Bob goes to both.
        bob.post(groupId, "look")
        val asked = alice.awaitWords(groupId, listOf("look")).single()
        val sent = files[bob]!!.seal(bytes.inputStream(), Attachment.Kind.IMAGE, width = 4, height = 3)
        bob.postMedia(groupId, sent)
        for (node in listOf(alice, carol)) {
            val got = node.awaitMessage(groupId) { it.attachment != null }
            assertEquals(bob.id, got.author)
            assertEquals(sent.copy(file = got.attachment!!.file, key = got.attachment!!.key), got.attachment)
            assertTrue(bytes.contentEquals(files[node]!!.bytes(got.attachment!!)))
        }
        val own = bob.awaitMessage(groupId) { it.attachment != null && it.status == ChatMessage.Status.DELIVERED }
        assertTrue(own.waiting.isEmpty())
        // Nothing is on its way any more, anywhere.
        for (node in listOf(alice, bob, carol)) withTimeout(5_000) { node.transfers.first { it.isEmpty() } }

        // In answer to something, and to be looked at once: both are said with it.
        val film = files[alice]!!.seal(Random(14).nextBytes(500).inputStream(), Attachment.Kind.VIDEO, durationMs = 3_000, width = 16, height = 9)
        alice.postMedia(groupId, film, once = Once(), reply = Reply(asked.id, outgoing = false))
        val closed = carol.awaitMessage(groupId) { it.attachment?.kind == Attachment.Kind.VIDEO }
        assertEquals(Once(), closed.once)
        assertEquals(Reply(asked.id, outgoing = false), closed.reply)
        assertEquals(Reply(asked.id, outgoing = true), bob.awaitMessage(groupId) { it.attachment?.kind == Attachment.Kind.VIDEO }.reply)
        // Its writer keeps what it was, and no longer where: everyone has it.
        val kept = alice.awaitMessage(groupId) { it.attachment?.kind == Attachment.Kind.VIDEO && it.status == ChatMessage.Status.DELIVERED }
        assertEquals(film.copy(file = "", key = ""), kept.attachment)
    }

    @Test
    fun `a picture to look at once in a group is kept by nobody after, not its writer and not who looked`(): Unit = runBlocking {
        val groupId = trio()
        val files = listOf(alice, bob, carol).associateWith { it.withFiles() }
        val bytes = Random(17).nextBytes(Attachment.CHUNK_BYTES + 5)
        val sent = files[alice]!!.seal(bytes.inputStream(), Attachment.Kind.IMAGE, width = 4, height = 3)
        alice.postMedia(groupId, sent, once = Once())
        val closed = bob.awaitMessage(groupId) { it.attachment != null }
        carol.awaitMessage(groupId) { it.attachment != null }
        // Everyone has it: where it was written, what it was is still known, and no longer where.
        val kept = alice.awaitMessage(groupId) { it.attachment != null && it.status == ChatMessage.Status.DELIVERED }
        assertEquals(sent.copy(file = "", key = ""), kept.attachment)

        // Bob looks: he has it for as long as it is open, and one time only.
        val opened = bob.open(groupId, closed.id)!!
        assertTrue(bytes.contentEquals(files[bob]!!.bytes(opened.attachment!!)))
        assertNull(bob.open(groupId, closed.id))
        bob.spend(groupId, closed.id)
        val left = bob.messages.value[groupId]!!.single { it.attachment != null }.attachment!!
        assertEquals("", left.file)
        assertEquals("", left.key)
        // Carol's still waits for her.
        assertTrue(carol.messages.value[groupId]!!.single { it.attachment != null }.attachment!!.file.isNotEmpty())
    }

    @Test
    fun `each keeps of a group what they choose to, hides what they choose to, and empties it of their own words`(): Unit = runBlocking {
        val groupId = trio()
        alice.post(groupId, "one")
        bob.post(groupId, "two")
        alice.post(groupId, "three")
        for (node in listOf(alice, bob, carol)) {
            withTimeout(5_000) { node.messages.first { all -> all[groupId].orEmpty().map { it.text }.toSet() == setOf("one", "two", "three") } }
        }

        // Bob keeps the last one only: here alone, the others keep what they kept.
        bob.setRetention(groupId, Retention(maxCount = 1))
        withTimeout(5_000) { bob.messages.first { all -> all[groupId].orEmpty().size == 1 } }
        bob.setVeil(groupId, true)
        assertEquals(3, carol.messages.value[groupId]!!.size)
        // A list that only says the same again changes nothing of his choices.
        alice.renameGroup(groupId, "Three")
        val renamed = bob.awaitGroup(groupId) { it?.name == "Three" }!!
        assertEquals(Retention(maxCount = 1), renamed.retention)
        assertEquals(true, renamed.veil)
        assertNull(carol.groups.value[groupId]!!.retention)

        // Alice empties it: all of it goes from her device, and her own words from the others'.
        alice.clearConversation(groupId)
        assertTrue(alice.messages.value[groupId].isNullOrEmpty())
        withTimeout(5_000) { carol.messages.first { all -> all[groupId].orEmpty().map { it.text } == listOf("two") } }
    }

    /** Files whose reads the test counts, and that cannot be read at one place for as long as it says. */
    private class HeldStore(private val inner: AttachmentStore) : AttachmentStore by inner {
        val reads = CopyOnWriteArrayList<Long>()

        @Volatile
        var stopAt: Long? = null

        override fun read(attachment: Attachment, offset: Long, length: Int): ByteArray {
            if (offset == stopAt) throw IOException("made to fail by the test")
            reads += offset
            return inner.read(attachment, offset, length)
        }
    }

    @Test
    fun `a picture cut short on its way to a group goes on from where it stopped, for each of them`(): Unit = runBlocking {
        val groupId = trio()
        val aliceFiles = MediaFiles(folder.newFolder())
        val held = HeldStore(aliceFiles)
        alice.attachments = held
        val files = listOf(bob, carol).associateWith { it.withFiles() }
        val chunk = Attachment.CHUNK_BYTES.toLong()
        val bytes = Random(15).nextBytes(5 * Attachment.CHUNK_BYTES + 77)

        // The fourth piece cannot be read: three reached each of them, and it stops there.
        held.stopAt = 3 * chunk
        alice.postMedia(groupId, aliceFiles.seal(bytes.inputStream(), Attachment.Kind.IMAGE))
        for (node in listOf(bob, carol)) {
            withTimeout(5_000) { node.transfers.first { all -> all.values.any { !it.outgoing && it.peerId == groupId && it.done == 3 * chunk } } }
        }
        withTimeout(5_000) { alice.transfers.first { it.isEmpty() } }
        assertTrue(bob.messages.value[groupId].orEmpty().none { it.attachment != null })

        // The links go, and come back: it is announced again, and asked for from where it stopped.
        held.stopAt = null
        alice.stop()
        for (node in listOf(bob, carol)) withTimeout(5_000) { node.transfers.first { it.isEmpty() } }
        for (node in listOf(bob, carol)) {
            alice.onPeerDiscovered(node.id, "again", routeTo(node))
            alice.connectTo(node.id)
        }
        for (node in listOf(bob, carol)) {
            val got = node.awaitMessage(groupId) { it.attachment != null }
            assertTrue(bytes.contentEquals(files[node]!!.bytes(got.attachment!!)))
        }
        alice.awaitMessage(groupId) { it.attachment != null && it.status == ChatMessage.Status.DELIVERED }
        // Each piece was read once for each of them: the first three did not leave again.
        assertEquals((0..5).flatMap { listOf(it * chunk, it * chunk) }, held.reads.sorted())
    }

    @Test
    fun `what was arriving for a group is let go of when its writer deletes it, or when the group is left`(): Unit = runBlocking {
        val groupId = trio()
        val aliceFiles = MediaFiles(folder.newFolder())
        val held = HeldStore(aliceFiles)
        alice.attachments = held
        for (node in listOf(bob, carol)) node.withFiles()
        val chunk = Attachment.CHUNK_BYTES.toLong()
        held.stopAt = 2 * chunk
        alice.postMedia(groupId, aliceFiles.seal(Random(16).nextBytes(4 * Attachment.CHUNK_BYTES).inputStream(), Attachment.Kind.FILE, name = "notes.txt"))
        for (node in listOf(bob, carol)) {
            withTimeout(5_000) { node.transfers.first { all -> all.values.any { !it.outgoing && it.done == 2 * chunk } } }
        }

        carol.leaveGroup(groupId)
        withTimeout(5_000) { carol.transfers.first { it.isEmpty() } }
        val own = alice.messages.value[groupId]!!.single { it.attachment != null }
        alice.deleteMessage(groupId, own.id, outgoing = true)
        withTimeout(5_000) { bob.transfers.first { it.isEmpty() } }
        held.stopAt = null
        delay(300)
        assertTrue(bob.messages.value[groupId].orEmpty().none { it.attachment != null })
    }

    private suspend fun P2pNode.awaitMessage(groupId: String, predicate: (ChatMessage) -> Boolean) = withTimeout(5_000) {
        messages.first { all -> all[groupId].orEmpty().any(predicate) }[groupId]!!.first(predicate)
    }

    private suspend fun P2pNode.awaitWords(groupId: String, texts: List<String>) = withTimeout(5_000) {
        messages.first { all -> all[groupId].orEmpty().filterNot { it.isLine }.map { it.text } == texts }[groupId].orEmpty().filterNot { it.isLine }
    }

    @Test
    fun `in a group where messages go in time, each device counts for itself`(): Unit = runBlocking {
        val groupId = trio()
        val timer = MessageTimer(sentMs = 1_500)
        alice.setGroupTimer(groupId, timer)
        for (node in listOf(bob, carol)) node.awaitGroup(groupId) { it?.timer == timer }

        bob.post(groupId, "soon gone")
        for (node in listOf(alice, bob, carol)) {
            val message = node.awaitWords(groupId, listOf("soon gone")).single()
            assertEquals(timer, message.timer)
            assertNotNull(message.expiresAt)
        }
        // Gone from all three, by itself, with the line that said how long messages stay.
        for (node in listOf(alice, bob, carol)) withTimeout(5_000) { node.messages.first { it[groupId].isNullOrEmpty() } }

        // From being seen: its writer's copy counts at once, a reader's when it is looked at.
        val seen = MessageTimer(seenMs = 1_000)
        alice.setGroupTimer(groupId, seen)
        for (node in listOf(bob, carol)) node.awaitGroup(groupId) { it?.timer == seen }
        carol.post(groupId, "read me")
        // By what it says: the line about the new time may be written just after it.
        assertNotNull(carol.messages.value[groupId]!!.first { it.text == "read me" }.expiresAt)
        assertNull(alice.awaitWords(groupId, listOf("read me")).single().expiresAt)
        assertNull(bob.awaitWords(groupId, listOf("read me")).single().expiresAt)
        alice.markSeen(groupId)
        withTimeout(5_000) { alice.messages.first { all -> all[groupId].orEmpty().none { it.text == "read me" } } }
        withTimeout(5_000) { carol.messages.first { all -> all[groupId].orEmpty().none { it.text == "read me" } } }
        // Bob has not looked: it waits for him, and nobody took it from him.
        delay(300)
        assertEquals("read me", bob.awaitWords(groupId, listOf("read me")).single().text)
        assertTrue(carol.deletions.value.isEmpty() && alice.deletions.value.isEmpty())
    }

    @Test
    fun `outside of the group, someone met in it is a stranger`(): Unit = runBlocking {
        val groupId = trio()
        bob.postGroup(groupId, "hello")
        carol.awaitTexts(groupId, listOf("hello"))

        // Carol takes no new contacts: what Bob writes to her alone goes nowhere.
        carol.acceptsRequests = false
        bob.sendText(carol.id, "psst")
        delay(300)
        assertNull(carol.messages.value[bob.id])
        assertFalse(carol.peers.value[bob.id]!!.isRequest)

        // She does: it is a request like any other, for her to answer.
        carol.acceptsRequests = true
        bob.sendText(carol.id, "again")
        withTimeout(5_000) { carol.messages.first { all -> all[bob.id].orEmpty().any { it.text == "again" } } }
        assertTrue(carol.peers.value[bob.id]!!.isRequest)
        assertFalse(carol.peers.value[bob.id]!!.isContact)
        // The group goes on meanwhile.
        carol.postGroup(groupId, "still here")
        bob.awaitTexts(groupId, listOf("hello", "still here"))
    }

    @Test
    fun `whoever is not of the group is turned away at its door`(): Unit = runBlocking {
        val groupId = trio()
        val dave = node("Dave")
        val way = carol.groups.value[groupId]!!.member(carol.id)!!.onion!!
        dave.connect(dave.routeByOnion!!(way)!!)
        delay(300)
        assertNull(carol.peers.value[dave.id])

        // Nor does someone who only asked get to invite: that takes a contact.
        dave.connect(routeTo(bob))
        withTimeout(5_000) { bob.peers.first { it[dave.id]?.isRequest == true } }
        assertNotNull(dave.createGroup("Trap", listOf(bob.id)))
        delay(300)
        assertEquals(setOf(groupId), bob.groups.value.keys)
    }

    @Test
    fun `someone taken out of a group is told, and reads no more of it`(): Unit = runBlocking {
        val groupId = trio()
        alice.postGroup(groupId, "to all")
        carol.awaitTexts(groupId, listOf("to all"))

        alice.removeFromGroup(groupId, carol.id)
        carol.awaitGroup(groupId) { it == null }
        assertNull(carol.messages.value[groupId])
        bob.awaitGroup(groupId) { it?.member(carol.id) == null }
        alice.awaitGroup(groupId) { it != null && it.gone.isEmpty() && it.told == setOf(bob.id) }

        alice.postGroup(groupId, "without carol")
        bob.awaitTexts(groupId, listOf("to all", "without carol"))
        bob.postGroup(groupId, "indeed")
        alice.awaitTexts(groupId, listOf("to all", "without carol", "indeed"))
        bob.awaitDelivered(groupId, "indeed")
        assertNull(carol.messages.value[groupId])
        // Only whoever made the group takes people out of it.
        bob.removeFromGroup(groupId, alice.id)
        assertEquals(2, bob.groups.value[groupId]!!.members.size)
    }

    @Test
    fun `leaving a group tells the others, and deleting one made here ends it for all`(): Unit = runBlocking {
        val groupId = trio()
        bob.postGroup(groupId, "bye")
        alice.awaitTexts(groupId, listOf("bye"))

        bob.leaveGroup(groupId)
        assertNull(bob.messages.value[groupId])
        assertFalse(bob.groups.value[groupId]?.isShown == true)
        alice.awaitGroup(groupId) { it?.member(bob.id) == null }
        carol.awaitGroup(groupId) { it?.member(bob.id) == null }
        // Once whoever made it heard, nothing of it is left with who left.
        bob.awaitGroup(groupId) { it == null }

        alice.leaveGroup(groupId)
        carol.awaitGroup(groupId) { it == null }
        assertNull(carol.messages.value[groupId])
        alice.awaitGroup(groupId) { it == null }
        assertNull(alice.messages.value[groupId])
    }

    @Test
    fun `a message of a group deleted by its writer leaves a line with the others`(): Unit = runBlocking {
        val groupId = trio()
        alice.postGroup(groupId, "oops")
        bob.postGroup(groupId, "what?")
        for (node in listOf(alice, bob, carol)) {
            withTimeout(5_000) { node.messages.first { all -> all[groupId].orEmpty().map { it.text }.toSet() == setOf("oops", "what?") } }
        }
        alice.awaitDelivered(groupId, "oops")

        val written = alice.messages.value[groupId]!!.first { it.text == "oops" }
        alice.deleteMessage(groupId, written.id, outgoing = true)
        for (node in listOf(bob, carol)) {
            val line = withTimeout(5_000) {
                node.messages.first { all -> all[groupId].orEmpty().any { it.deleted } }[groupId]!!.first { it.deleted }
            }
            assertEquals(written.id, line.id)
            assertEquals(alice.id, line.author)
            assertEquals("", line.text)
        }
        assertTrue(alice.messages.value[groupId]!!.first { it.id == written.id }.deleted)
        withTimeout(5_000) { alice.deletions.first { it.isEmpty() } }

        // What someone else wrote goes from here alone.
        val theirs = carol.messages.value[groupId]!!.first { it.text == "what?" }
        carol.deleteMessage(groupId, theirs.id, outgoing = false)
        assertTrue(carol.messages.value[groupId]!!.none { it.text == "what?" })
        assertTrue(carol.deletions.value.isEmpty())
        delay(200)
        assertTrue(bob.messages.value[groupId]!!.any { it.text == "what?" })
        assertTrue(alice.messages.value[groupId]!!.any { it.text == "what?" })
    }

    @Test
    fun `a group holds eight people, and is made of contacts`() {
        val ids = List(Groups.MAX_MEMBERS) { "%032x".format(it + 1) }
        ids.forEach { alice.addContact(it) }
        assertNull(alice.createGroup("Too many", ids))
        assertNull(alice.createGroup("   ", ids.take(2)))
        assertNull(alice.createGroup("Nobody", emptyList()))
        // Someone who is not a contact is not asked.
        assertNull(alice.createGroup("Strangers", listOf("f".repeat(32))))
        val groupId = alice.createGroup("Full", ids.dropLast(1))!!
        assertEquals(Groups.MAX_MEMBERS, alice.groups.value[groupId]!!.members.size)
        assertFalse(alice.inviteToGroup(groupId, ids.takeLast(1)))
        alice.removeFromGroup(groupId, ids.first())
        assertTrue(alice.inviteToGroup(groupId, ids.takeLast(1)))
        assertTrue(alice.renameGroup(groupId, "Renamed"))
        assertEquals("Renamed", alice.groups.value[groupId]!!.name)
    }

    @Test
    fun `groups are written down and read back as they were`() {
        val group = Group(
            Groups.newId(), "Trio", "a".repeat(32),
            listOf(GroupMember("a".repeat(32), "Alice", "b".repeat(56), joined = true), GroupMember("c".repeat(32), "Carol")),
            rev = 7, joined = true, told = setOf("c".repeat(32)), gone = setOf("d".repeat(32)),
            timer = MessageTimer(sentMs = 3_600_000, seenMs = 30_000),
            retention = Retention(maxAgeMs = 86_400_000, maxCount = 50), veil = false,
        )
        val others = listOf(group.copy(id = Groups.newId(), left = true), group.copy(id = Groups.newId(), closed = true, joined = false))
        assertEquals(listOf(group) + others, Groups.decode(Groups.encode(listOf(group) + others)))
        assertTrue(Groups.decode("not json").isEmpty())
        assertTrue(Groups.decode("""[{"id":"nope","name":"x","admin":"zz","members":[]}]""").isEmpty())
    }
}
