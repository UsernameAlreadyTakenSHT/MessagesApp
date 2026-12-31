package io.github.usernamealreadytakensht.messagesapp.p2p

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID

/**
 * Someone in a group, as whoever made the group says: who, under what name, where the others
 * of the group reach them through Tor, and whether they said yes to being in it.
 */
data class GroupMember(val id: String, val name: String, val onion: String? = null, val joined: Boolean = false)

/**
 * A conversation between several people. There is no server and no key of the group: what is
 * written in it goes to each of the others over the link this device has with them, encrypted
 * as anything else between two devices is.
 *
 * Whoever made it, [admin], is the one who says who is in it; the others take that from them
 * alone. [rev] counts the times that changed.
 *
 * @property joined this device said yes: before that the group is only an invitation.
 * @property left this device left, and whoever made the group has yet to hear it. Shown nowhere.
 * @property closed made here and deleted, with members yet to be told. Shown nowhere.
 * @property told made here: who has heard of the list as it stands.
 * @property gone made here: who is no longer in it and has yet to be told.
 * @property timer how long what is written in it stays, see [MessageTimer]: chosen by whoever
 *   made the group, like the rest; null for as long as anyone likes.
 * @property retention what this device keeps of it, see [Retention], or null for what it keeps
 *   of the other conversations. Its own business: nobody is told.
 * @property veil whether what is received in it stays hidden here until touched, or null to do
 *   as for the others. Nobody is told either.
 */
data class Group(
    val id: String,
    val name: String,
    val admin: String,
    val members: List<GroupMember>,
    val rev: Long = 1,
    val joined: Boolean = false,
    val left: Boolean = false,
    val closed: Boolean = false,
    val told: Set<String> = emptySet(),
    val gone: Set<String> = emptySet(),
    val timer: MessageTimer? = null,
    val retention: Retention? = null,
    val veil: Boolean? = null,
) {
    /** Whether it is listed: an invitation or a group this device is in. */
    val isShown: Boolean get() = !left && !closed

    /** Whether this device writes and reads in it. */
    val isLive: Boolean get() = joined && isShown

    fun member(id: String): GroupMember? = members.firstOrNull { it.id == id }

    /** The same group with [new] wherever [old] stood: a profile that moved has another id. */
    fun replacing(old: String, new: String): Group = copy(
        admin = if (admin == old) new else admin,
        members = members.map { if (it.id == old) it.copy(id = new) else it }.distinctBy { it.id },
        told = if (old in told) told - old + new else told,
        gone = if (old in gone) gone - old + new else gone,
    )

    /** The list, the name or the timer changed: one more time, of which nobody has heard yet. */
    fun changed(members: List<GroupMember> = this.members, name: String = this.name, timer: MessageTimer? = this.timer): Group =
        copy(members = members, name = name, timer = timer, rev = rev + 1, told = emptySet())
}

object Groups {
    /** How many people a group holds, whoever made it included. */
    const val MAX_MEMBERS = 8

    /** How many groups and invitations a device keeps: past that, an invitation is not taken. */
    const val MAX_GROUPS = 50
    const val MAX_NAME_LENGTH = 40

    /** For this long a message waits for someone of the group who stays out of reach. */
    const val WAIT_MS = 7L * 24 * 3_600_000

    /**
     * What stands for how many times the list changed when a group is said to be over: the
     * answer to that cannot be taken for the answer to a list sent before.
     */
    const val OVER = -1L

    private const val PREFIX = "g:"

    /** The id of a new group. It cannot be taken for the id of a peer, which is all hex. */
    fun newId(): String = PREFIX + UUID.randomUUID()

    fun isId(id: String): Boolean =
        id.length == PREFIX.length + 36 && id.startsWith(PREFIX) && id.drop(PREFIX.length).all { it in "0123456789abcdef-" }

    /** A name as it is kept: one line, not endless; null when nothing is left of it. */
    fun cleanName(name: String): String? =
        name.filterNot { it.isISOControl() }.trim().take(MAX_NAME_LENGTH).trim().ifEmpty { null }

    /** How the groups are written down to be kept, all of them in one. */
    fun encode(groups: Collection<Group>): String {
        val all = JSONArray()
        for (group in groups) {
            all.put(
                JSONObject().put("id", group.id).put("name", group.name).put("admin", group.admin).put("rev", group.rev)
                    .put("joined", group.joined).put("left", group.left).put("closed", group.closed)
                    .put("told", JSONArray(group.told)).put("gone", JSONArray(group.gone))
                    .put("ttl", group.timer?.sentMs ?: 0).put("ttl_seen", group.timer?.seenMs ?: 0)
                    .also { json ->
                        group.retention?.let { json.put("keep", JSONObject().put("age", it.maxAgeMs ?: 0).put("count", it.maxCount ?: 0)) }
                        group.veil?.let { json.put("veil", it) }
                    }
                    .put("members", JSONArray().also { members -> group.members.forEach { members.put(member(it)) } })
            )
        }
        return all.toString()
    }

    /** What [encode] made; a group that cannot be read is left out. */
    fun decode(saved: String): List<Group> {
        val groups = ArrayList<Group>()
        val all = try {
            JSONArray(saved)
        } catch (_: JSONException) {
            return groups
        }
        for (i in 0 until all.length()) {
            try {
                val json = all.getJSONObject(i)
                val id = json.getString("id")
                val admin = json.getString("admin")
                val members = members(json.getJSONArray("members")) ?: continue
                if (!isId(id) || !Keys.isValidId(admin)) continue
                groups += Group(
                    id, cleanName(json.getString("name")) ?: continue, admin, members, json.optLong("rev", 1),
                    json.optBoolean("joined"), json.optBoolean("left"), json.optBoolean("closed"),
                    ids(json.optJSONArray("told")), ids(json.optJSONArray("gone")),
                    MessageTimer.of(json.optLong("ttl"), json.optLong("ttl_seen")),
                    json.optJSONObject("keep")?.let { keep ->
                        Retention(keep.optLong("age").takeIf { it > 0 }, keep.optInt("count").takeIf { it > 0 })
                    },
                    if (json.has("veil")) json.optBoolean("veil") else null,
                )
            } catch (_: JSONException) {
                continue
            }
        }
        return groups
    }

    internal fun member(member: GroupMember): JSONObject =
        JSONObject().put("id", member.id).put("name", member.name).put("onion", member.onion.orEmpty()).put("in", member.joined)

    /** The members a list names; null if it names too many, the same twice, or what is no id. */
    @Throws(JSONException::class)
    internal fun members(list: JSONArray): List<GroupMember>? {
        if (list.length() > MAX_MEMBERS) return null
        val members = ArrayList<GroupMember>()
        for (i in 0 until list.length()) {
            val json = list.getJSONObject(i)
            val id = json.getString("id")
            if (!Keys.isValidId(id) || members.any { it.id == id }) return null
            members += GroupMember(
                id, cleanName(json.optString("name")) ?: id.take(8),
                json.optString("onion").takeIf(Onion::isValid), json.optBoolean("in"),
            )
        }
        return members
    }

    private fun ids(list: JSONArray?): Set<String> {
        val ids = LinkedHashSet<String>()
        if (list != null) for (i in 0 until list.length()) list.optString(i).takeIf(Keys::isValidId)?.let { ids += it }
        return ids
    }
}
