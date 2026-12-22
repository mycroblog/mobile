package dev.mycroblog.feature.timeline.impl

import dev.mycroblog.core.model.ComposerSource
import dev.mycroblog.core.model.DraftAction
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.ServerDrafts
import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DraftListModelTest {
    private val reader = ReaderContext("https://my.example", "me")

    private inline fun <reified T> unused(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            error("Unexpected ${method.name}")
        } as T

    @Before
    fun setMain() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun resetMain() = Dispatchers.resetMain()

    @Test
    fun aChangeDoesNotWaitForTheRefreshAfterAnother() = runTest {
        val answer = CompletableDeferred<Unit>()
        val changed = mutableListOf<String>()
        val server = object : ServerDrafts by unused<ServerDrafts>() {
            override suspend fun refresh(reader: ReaderContext, older: Boolean) = answer.await()
            override suspend fun act(reader: ReaderContext, id: String, action: DraftAction, key: String) {
                changed += id
            }
        }
        val model = DraftListModel(server, unused<ComposerSource>())
        model.apply(reader, "one", DraftAction.Delete)
        assertFalse(model.acting)
        model.apply(reader, "two", DraftAction.Delete)
        assertEquals(listOf("one", "two"), changed)
        answer.complete(Unit)
    }
}
