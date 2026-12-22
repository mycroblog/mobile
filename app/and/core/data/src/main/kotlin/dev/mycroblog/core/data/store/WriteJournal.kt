package dev.mycroblog.core.data.store

/**
 * What was written to the store while requests were on their way. Nothing waits for a request: each answer is held
 * against the journal when it is written, so that it never takes the place of something newer. The journal lives as
 * long as the requests it is for: without one on its way it is empty.
 */
internal class WriteJournal {
    /** What of a reader is written on its own. */
    sealed interface Part {
        data class Post(val id: String) : Part

        data class Account(val id: String) : Part

        data class Notification(val id: String) : Part

        /** What the person [id] says of themselves. */
        data class Profile(val id: String) : Part

        data object Marker : Part

        /** The order of the list [name]. */
        data class Order(val name: String) : Part

        /** Whether, and with what, the entry [id] is in the list [name]. */
        data class Entry(val name: String, val id: String) : Part
    }

    /** What a stream brought for a list that has not caught up with it. */
    private data class Held(val id: String, val arrived: Long)

    private class Hold(val since: Long) {
        val entries = mutableListOf<Held>()
    }

    private var clock = 0L
    private val open = mutableSetOf<Long>()

    /** What events and the reader's own actions wrote, and when. */
    private val written = mutableMapOf<Pair<String, Part>, Long>()
    private val removed = mutableMapOf<Pair<String, Part>, Long>()

    /** What an answer wrote, and when it was asked for. */
    private val answered = mutableMapOf<Pair<String, Part>, Long>()

    /** What the reader is to accounts, as learned while a request is open, and when that was so. */
    private val relations = mutableMapOf<Pair<String, String>, Pair<Long, String>>()
    private val holds = mutableMapOf<Pair<String, String>, Hold>()
    private val loose = mutableMapOf<Pair<String, String>, MutableMap<String, Long>>()

    /** Runs [block], which makes a request and writes its answer, with the time at which it asked. */
    suspend inline fun <T> asking(block: suspend (Long) -> T): T {
        val asked = start()
        try {
            return block(asked)
        } finally {
            end(asked)
        }
    }

    @Synchronized
    fun start(): Long = (++clock).also(open::add)

    @Synchronized
    fun end(asked: Long) {
        open -= asked
        if (open.isNotEmpty()) return
        written.clear()
        removed.clear()
        answered.clear()
        relations.clear()
    }

    /** Notes the [relation] to the account [id], from an answer asked for at [asked] or else from a change. */
    @Synchronized
    fun related(context: String, id: String, relation: String, asked: Long? = null) {
        if (open.isEmpty()) return
        val time = asked ?: ++clock
        if ((relations[context to id]?.first ?: 0) <= time) relations[context to id] = time to relation
    }

    /** The relation to the account [id] that is newer than an answer asked for at [asked], or null. */
    @Synchronized
    fun newerRelation(context: String, id: String, asked: Long): String? =
        relations[context to id]?.takeIf { it.first > asked }?.second

    @Synchronized
    fun wrote(context: String, part: Part) {
        if (open.isEmpty()) return
        written[context to part] = ++clock
        removed -= context to part
    }

    @Synchronized
    fun removed(context: String, part: Part) {
        if (open.isEmpty()) return
        removed[context to part] = ++clock
        written -= context to part
    }

    @Synchronized
    fun answered(context: String, part: Part, asked: Long) {
        if (open.isNotEmpty()) answered[context to part] = asked
    }

    /** Whether an event or an action wrote or removed [part] after [asked]. */
    @Synchronized
    fun isChanged(context: String, part: Part, asked: Long): Boolean =
        maxOf(written[context to part] ?: 0, removed[context to part] ?: 0) > asked

    @Synchronized
    fun isRemoved(context: String, part: Part, asked: Long): Boolean = (removed[context to part] ?: 0) > asked

    /** Whether the store holds something newer of [part] than an answer asked for at [asked]. */
    @Synchronized
    fun isNewer(context: String, part: Part, asked: Long): Boolean =
        isChanged(context, part, asked) || (answered[context to part] ?: 0) > asked

    /**
     * Whether a page asked for at [asked] is to be written into the list [name], whose stored cursor is [stored]: one
     * that follows the cursor [after] only while the list still ends there, and the newest one unless a newer answer
     * or a change of the whole list is there.
     */
    fun takesPage(context: String, name: String, after: String?, stored: String?, asked: Long): Boolean {
        if (after != null) return after == stored
        val order = Part.Order(name)
        if (isNewer(context, order, asked)) return false
        answered(context, order, asked)
        return true
    }

    @Synchronized
    fun removedPosts(context: String, asked: Long): List<String> = removed.mapNotNull { (key, time) ->
        (key.second as? Part.Post)?.id?.takeIf { key.first == context && time > asked }
    }

    /** The entries that joined the list [name] after [asked], in the order they came. */
    @Synchronized
    fun arrivals(context: String, name: String, asked: Long): List<String> = written.entries.mapNotNull { (key, time) ->
        val entry = key.second as? Part.Entry
        if (key.first == context && entry?.name == name && time > asked) entry.id to time else null
    }.sortedBy { it.second }.map { it.first }

    /**
     * Keeps what comes for the list [name] apart from it until it is read again: between the two lies what was missed
     * while no stream was open, and the list has no gaps. It returns the name of this hold.
     */
    @Synchronized
    fun hold(context: String, name: String): Long = (++clock).also { holds[context to name] = Hold(it) }

    /** Whether the list [name] is on hold, which then keeps the entry [id]. */
    @Synchronized
    fun holds(context: String, name: String, id: String): Boolean {
        val hold = holds[context to name] ?: return false
        hold.entries.removeAll { it.id == id }
        hold.entries += Held(id, ++clock)
        return true
    }

    /** Whether entries wait here for a list. */
    @Synchronized
    fun isHolding(): Boolean = holds.values.any { it.entries.isNotEmpty() }

    /**
     * Ends the hold of the list [name] that began before [asked], and returns what came after it, newest first: the
     * answer to that request has the rest. What was [loose] before it is in its place now.
     */
    @Synchronized
    fun release(context: String, name: String, asked: Long): List<String> {
        val key = context to name
        loose[key]?.let { entries ->
            entries.values.removeAll { it <= asked }
            if (entries.isEmpty()) loose -= key
        }
        val hold = holds[key]?.takeIf { it.since < asked } ?: return emptyList()
        holds -= key
        return hold.entries.filter { it.arrived > asked }.map { it.id }.asReversed()
    }

    /** Ends [hold] when nobody will read its list again. */
    @Synchronized
    fun drop(context: String, name: String, hold: Long) {
        if (holds[context to name]?.since == hold) holds -= context to name
    }

    /** Notes that the entry [id] went into the list [name], whatever was missed below it. */
    @Synchronized
    fun addLoose(context: String, name: String, id: String) {
        loose.getOrPut(context to name) { mutableMapOf() }[id] = ++clock
    }

    /** The entries of the list [name] that say nothing about what is below them. */
    @Synchronized
    fun loose(context: String, name: String): Set<String> = loose[context to name]?.keys?.toSet().orEmpty()
}
