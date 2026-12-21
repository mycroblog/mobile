package dev.mycroblog.core.model

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** The accounts a reader can switch between, and the one shown in the app. */
interface Accounts {
    val accounts: Flow<List<SignedInAccount>>
    val shown: Flow<ShownContext>

    suspend fun show(account: SignedInAccount)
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
    fun posts(context: ReaderContext, timeline: PublicTimeline): Flow<List<TimelinePost>>
    fun state(context: ReaderContext, timeline: PublicTimeline): Flow<StoredTimeline>
    suspend fun position(context: ReaderContext, timeline: PublicTimeline): TimelinePosition?
    suspend fun savePosition(context: ReaderContext, timeline: PublicTimeline, position: TimelinePosition?)
    fun postStates(context: ReaderContext): Flow<Map<String, PostState>>
    suspend fun setPostState(context: ReaderContext, postId: String, state: PostState)
}

interface TimelineLoader {
    suspend fun refresh(context: ReaderContext, timeline: PublicTimeline): TimelineLoad
    suspend fun loadOlder(context: ReaderContext, timeline: PublicTimeline): TimelineLoad
}

interface ThreadStore {
    fun post(context: ReaderContext, postId: String): Flow<TimelinePost?>
    fun thread(context: ReaderContext, postId: String): Flow<StoredThread>
}

fun interface ThreadLoader {
    suspend fun refresh(context: ReaderContext, postId: String): ThreadLoad
}
