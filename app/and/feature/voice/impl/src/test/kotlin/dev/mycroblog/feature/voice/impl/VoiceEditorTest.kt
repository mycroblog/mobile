package dev.mycroblog.feature.voice.impl

import dev.mycroblog.core.model.ComposerSource
import dev.mycroblog.core.model.PostingDefaults
import dev.mycroblog.core.model.ReaderContext
import dev.mycroblog.core.model.VoiceMediaFactory
import java.io.IOException
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceEditorTest {
    @Test
    fun namesTheIconAsThePickerWritesIt() {
        assertEquals(":cat_2:", iconCode("cat_2"))
        listOf("", "🎧", "❤️", "👍🏽").forEach { assertEquals(it, iconCode(it)) }
    }

    @Test
    fun thePostOfANewRoomStartsWithTheLanguageOfNewPosts() {
        assertEquals("ja", postLanguage { PostingDefaults(language = "ja") })
        assertEquals("en", postLanguage { throw IOException() })
    }

    /** The language that the form offers when the defaults observed last say English. */
    private fun postLanguage(latest: () -> PostingDefaults): String {
        val composer = object : ComposerSource by unused() {
            override suspend fun cached(reader: ReaderContext) = PostingDefaults(language = "en")
            override suspend fun defaults(reader: ReaderContext) = latest()
        }
        var language = ""
        runTest {
            Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
            try {
                val active = ActiveVoice(unused(), unused<VoiceMediaFactory>(), unused(), unused(), unused())
                val reader = ReaderContext("https://my.example", "me")
                language = VoiceEditorViewModel(reader, null, unused(), active, composer).postLanguage
            } finally {
                Dispatchers.resetMain()
            }
        }
        return language
    }

    /** A dependency that the test does not expect to be asked. */
    private inline fun <reified T> unused(): T = Proxy.newProxyInstance(
        T::class.java.classLoader,
        arrayOf(T::class.java),
        InvocationHandler { _, method, _ -> error("Unexpected ${method.name}") },
    ) as T
}
