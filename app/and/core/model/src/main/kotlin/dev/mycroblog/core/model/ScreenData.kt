package dev.mycroblog.core.model

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** The accounts a reader can switch between, and the one shown in the app. */
interface Accounts {
    val accounts: Flow<List<SignedInAccount>>
    val shown: Flow<ShownContext>

    suspend fun show(account: SignedInAccount)
    suspend fun showGuest(context: ReaderContext)

    /** Signs [account] out. Throws an IOException when this device cannot record it; the account then stays. */
    suspend fun signOut(account: SignedInAccount)
}

interface ReaderSource {
    val reader: Flow<Reader?>
}

interface SignInSource {
    val status: StateFlow<SignInStatus>
}

fun interface InstanceSource {
    suspend fun lookUp(address: ServerAddress): InstanceLookup
}

/** The screen reads stored posts and saves only the reader's position and disclosure choices (ADR-0008 §1). */
interface TimelineStore {
    fun posts(context: ReaderContext, timeline: Timeline): Flow<List<TimelinePost>>
    fun state(context: ReaderContext, timeline: Timeline): Flow<StoredTimeline>
    suspend fun position(context: ReaderContext, timeline: Timeline): TimelinePosition?
    suspend fun savePosition(context: ReaderContext, timeline: Timeline, position: TimelinePosition?)
    fun postStates(context: ReaderContext): Flow<Map<String, PostState>>
    suspend fun setPostState(context: ReaderContext, postId: String, state: PostState)
}

interface TimelineLoader {
    /** Keeps the store current while collected. [onRefresh] reports a catch-up after opening the stream. */
    suspend fun stream(context: ReaderContext, timeline: Timeline, onRefresh: (TimelineLoad) -> Unit = {})

    suspend fun refresh(context: ReaderContext, timeline: Timeline): TimelineLoad
    suspend fun loadOlder(context: ReaderContext, timeline: Timeline): TimelineLoad

    /** Starts the timeline again from its newest page. */
    suspend fun reload(context: ReaderContext, timeline: Timeline): TimelineLoad
}

interface ThreadStore {
    fun post(context: ReaderContext, postId: String): Flow<TimelinePost?>
    fun thread(context: ReaderContext, postId: String): Flow<StoredThread>
}

fun interface ThreadLoader {
    suspend fun refresh(context: ReaderContext, postId: String): ThreadLoad
}
