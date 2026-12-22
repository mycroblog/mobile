package dev.mycroblog.core.model

/**
 * The stored lists that screens hold, also while another screen covers them. The store cuts its lists while the app
 * runs, but never drops one of these, nor cuts the part that a reader is in.
 */
class OpenLists {
    private val open = mutableMapOf<Pair<String, String>, List<OpenList>>()

    /** Holds the [list] of [context] until the result is closed. */
    fun open(context: ReaderContext, list: String): OpenList {
        val key = context.key to list
        val opened = OpenList { closed -> change(key) { it - closed } }
        change(key) { it + opened }
        return opened
    }

    @Synchronized
    private fun change(key: Pair<String, String>, change: (List<OpenList>) -> List<OpenList>) {
        val lists = change(open[key].orEmpty())
        if (lists.isEmpty()) open -= key else open[key] = lists
    }

    @Synchronized
    fun isOpen(context: String, list: String): Boolean = (context to list) in open

    /** The entries that each reader of the [list] sees. */
    @Synchronized
    fun places(context: String, list: String): List<List<String>> = open[context to list].orEmpty().map { it.place }

    companion object {
        const val NOTIFICATIONS = "notifications"

        fun thread(postId: String) = "thread:$postId"
    }
}

/** A hold on a list of the store, and where in it its reader is. */
class OpenList internal constructor(private val onClose: (OpenList) -> Unit) : AutoCloseable {
    /** The IDs of what is on the screen. While none is an entry of the list, its reader may be anywhere in it. */
    @Volatile var place: List<String> = emptyList()

    override fun close() = onClose(this)
}
