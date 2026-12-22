package dev.mycroblog.core.social

import androidx.lifecycle.ViewModelStore
import dev.mycroblog.core.model.ActionKind
import dev.mycroblog.core.model.CommunityAction
import dev.mycroblog.core.model.FollowedResult
import dev.mycroblog.core.model.PostDetailRequest
import dev.mycroblog.core.model.PostState
import dev.mycroblog.core.model.ProfileDraft
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.SearchOptions
import dev.mycroblog.core.model.SearchOptionsResult
import dev.mycroblog.core.model.SocialAction
import dev.mycroblog.core.model.SocialActions
import dev.mycroblog.core.model.SocialFeed
import dev.mycroblog.core.model.SocialKind
import dev.mycroblog.core.model.SocialPage
import dev.mycroblog.core.model.Socials
import dev.mycroblog.core.model.StoredTimeline
import dev.mycroblog.core.model.Timeline
import dev.mycroblog.core.model.TimelineFailure
import dev.mycroblog.core.model.TimelineLoad
import dev.mycroblog.core.model.TimelinePosition
import dev.mycroblog.core.model.TimelinePost
import dev.mycroblog.core.model.TimelineStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** What a form and a list learn about the changes and the pages they ask for. */
@OptIn(ExperimentalCoroutinesApi::class)
class SocialViewModelTest {
    private val context = ReaderContext("https://example.social", "me")
    private val lists = SocialFeed(SocialKind.LISTS)
    private val keys = mutableListOf<String>()
    private val pages = mutableListOf<Boolean>()
    private var answer: TimelineLoad = TimelineLoad.Loaded
    private val offline = TimelineLoad.Failed(TimelineFailure.NoAnswer)

    private val socials = object : Socials {
        override suspend fun manage(context: ReaderContext, feed: SocialFeed, action: CommunityAction, key: String) =
            answer.also { keys += key }

        override fun observe(context: ReaderContext, feed: SocialFeed) = flowOf(SocialPage())
        override suspend fun load(context: ReaderContext, feed: SocialFeed, older: Boolean) =
            answer.also { pages += older }

        override suspend fun updateProfile(
            context: ReaderContext,
            original: ProfileDraft,
            changes: ProfileDraft,
            avatar: ByteArray?,
            header: ByteArray?,
        ) = answer

        override suspend fun conversation(context: ReaderContext, id: String, hide: Boolean) = answer
        override suspend fun searchOptions(context: ReaderContext) = SearchOptionsResult(SearchOptions())
        override fun unreadConversations(context: ReaderContext) = flowOf(0)
        override suspend fun followConversations(context: ReaderContext) = Unit
        override suspend fun followed(context: ReaderContext, ids: List<String>) = FollowedResult(emptyMap())
    }

    private val actions = object : SocialActions {
        override suspend fun details(context: ReaderContext, request: PostDetailRequest) = error("Not asked for")
        override suspend fun act(context: ReaderContext, action: SocialAction): TimelineLoad {
            sent += action
            return held[action]?.await() ?: answer
        }
        override fun pending(context: ReaderContext) = flowOf(emptyList<Nothing>())
        override suspend fun retry(context: ReaderContext, id: String) = Unit
        override suspend fun discard(context: ReaderContext, id: String) = Unit
    }

    private val sent = mutableListOf<SocialAction>()

    /** The answers that wait until a test gives them. */
    private val held = mutableMapOf<SocialAction, CompletableDeferred<TimelineLoad>>()
    private val accounts = SignedIn(context)
    private val opened = MutableStateFlow(emptyMap<String, PostState>())
    private val timelines = object : TimelineStore {
        override fun posts(context: ReaderContext, timeline: Timeline) = emptyFlow<List<TimelinePost>>()
        override fun state(context: ReaderContext, timeline: Timeline) = emptyFlow<StoredTimeline>()
        override suspend fun position(context: ReaderContext, timeline: Timeline): TimelinePosition? = null
        override suspend fun savePosition(context: ReaderContext, timeline: Timeline, position: TimelinePosition?) =
            Unit

        override fun postStates(context: ReaderContext) = opened
        override suspend fun setPostState(context: ReaderContext, postId: String, state: PostState) {
            opened.value += postId to state
        }
    }
    private val screens = ViewModelStore()
    private lateinit var writes: Writes
    private lateinit var model: SocialViewModel

    @Before
    fun open() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        writes = Writes(accounts)
        model = SocialViewModel(socials, actions, writes, timelines)
        screens.put("screen", model)
    }

    @After
    fun close() = Dispatchers.resetMain()

    @Test
    fun aFormHearsThatItsChangeFailedAndClosesOnlyOnceTheServerHasTakenIt() {
        val name = CommunityAction.NameList(null, "Friends")
        answer = offline
        model.manage(context, lists, name, "list")
        assertEquals(FormWrite.Failed(TimelineFailure.NoAnswer), model.form("list"))
        assertTrue(writes.failures.isEmpty())
        answer = TimelineLoad.Loaded
        model.manage(context, lists, name, "list")
        assertEquals(FormWrite.Saved, model.form("list"))
        model.closed("list")
        assertNull(model.form("list"))
    }

    @Test
    fun theSameChangeSentAgainAfterALostAnswerHasTheSameKey() {
        val name = CommunityAction.NameList(null, "Friends")
        answer = offline
        model.manage(context, lists, name)
        answer = TimelineLoad.Loaded
        checkNotNull(writes.failures.single().again).invoke()
        assertTrue(writes.failures.isEmpty())
        assertEquals(1, keys.distinct().size)
        model.manage(context, lists, name)
        assertEquals(3, keys.size)
        assertNotEquals(keys.first(), keys.last())
    }

    private val boost = SocialAction(ActionKind.BOOST, "post")
    private val delete = SocialAction(ActionKind.DELETE, "post")
    private val block = SocialAction(ActionKind.BLOCK, "person")

    private fun hold(action: SocialAction) = CompletableDeferred<TimelineLoad>().also { held[action] = it }

    @Test
    fun onlyTheTargetOfAnActionWaitsForIt() {
        val boosting = hold(boost)
        model.act(context, boost)
        assertTrue(model.sending(context, "post"))
        assertFalse(model.sending(context, "person"))
        model.act(context, block)
        assertEquals(listOf(boost, block), sent)
        // Another change of the post is neither lost nor sent before the first one has its answer.
        model.act(context, delete)
        assertEquals(listOf(boost, block), sent)
        boosting.complete(TimelineLoad.Loaded)
        assertEquals(listOf(boost, block, delete), sent)
        assertFalse(model.sending(context, "post"))
    }

    @Test
    fun aSecondTapOnTheSameButtonSendsNothingMore() {
        val boosting = hold(boost)
        model.act(context, boost)
        model.act(context, boost)
        boosting.complete(TimelineLoad.Loaded)
        assertEquals(listOf(boost), sent)
    }

    @Test
    fun anActionEndsOnItsOwnAfterItsScreenClosedAndItsFailureIsTold() {
        val blocking = hold(block)
        model.act(context, block)
        screens.clear()
        // The next screen of the person sees that it is on its way.
        assertTrue(SocialViewModel(socials, actions, writes, timelines).sending(context, "person"))
        blocking.complete(offline)
        val failed = writes.failures.single()
        assertEquals(TimelineFailure.NoAnswer, failed.failure)
        held -= block
        checkNotNull(failed.again).invoke()
        assertEquals(listOf(block, block), sent)
        assertTrue(writes.failures.isEmpty())
    }

    @Test
    fun aFormThatClosedLeavesItsFailureToTheApp() {
        answer = offline
        val deleting = hold(delete)
        model.act(context, delete, "form")
        assertEquals(FormWrite.Sending, model.form("form"))
        model.closed("form")
        deleting.complete(offline)
        assertNull(model.form("form"))
        assertEquals("post", writes.failures.single().target)
    }

    @Test
    fun signingOutEndsWhatIsOnItsWayAndForgetsWhatFailed() {
        answer = offline
        model.act(context, block)
        assertEquals(1, writes.failures.size)
        val boosting = hold(boost)
        model.act(context, boost)
        model.act(context, delete)
        accounts.accounts.value = emptyList()
        boosting.complete(TimelineLoad.Loaded)
        assertEquals(listOf(block, boost), sent)
        assertTrue(writes.failures.isEmpty())
        assertFalse(model.sending(context, "post"))
    }

    @Test
    fun whatIsOpenedOfAPostIsOpenOnEveryScreen() = runTest {
        val other = SocialViewModel(socials, actions, writes, timelines)
        model.setPostState(context, "post", PostState(contentOpen = true))
        assertEquals(PostState(contentOpen = true), other.postStates(context).first { it.isNotEmpty() }["post"])
    }

    @Test
    fun aFailedOlderPageIsAskedForAgainWithoutReloadingTheNewest() {
        model.open(context, lists)
        answer = offline
        model.loadOlder(context, lists)
        val load = model.load(context, lists)
        assertEquals(TimelineFailure.NoAnswer, load.olderFailure)
        assertNull(load.failure)
        answer = TimelineLoad.Loaded
        model.loadOlder(context, lists)
        assertNull(load.olderFailure)
        assertEquals(listOf(false, true, true), pages)
    }
}
