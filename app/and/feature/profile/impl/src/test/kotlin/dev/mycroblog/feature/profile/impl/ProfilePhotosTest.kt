package dev.mycroblog.feature.profile.impl

import android.app.Application
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The photos picked for a profile outlive the process, and leave nothing behind once they are not needed. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ProfilePhotosTest {
    @get:Rule val folder = TemporaryFolder()
    private val dispatcher = UnconfinedTestDispatcher()
    private val resolver = RuntimeEnvironment.getApplication().contentResolver
    private val picked = "GIF89a, and the rest".toByteArray()
    private val directory get() = File(folder.root, "photos")

    @Before
    fun open() = Dispatchers.setMain(dispatcher)

    @After
    fun close() = Dispatchers.resetMain()

    private fun photos(saved: SavedStateHandle) = ProfilePhotos(saved, directory, dispatcher)

    private fun ProfilePhotos.pick(header: Boolean) {
        val uri = Uri.parse("content://photos/$header")
        shadowOf(resolver).registerInputStream(uri, picked.inputStream())
        select(resolver, uri, header)
        assertFalse(failed)
    }

    @Test
    fun aPickedPhotoIsThereAfterTheProcessEnded() {
        val saved = SavedStateHandle()
        photos(saved).run {
            pick(header = true)
            remove(isHeader = false)
        }
        // Only what a saved state can hold comes back.
        val restored = photos(SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) }))
        assertArrayEquals(picked, restored.header)
        assertArrayEquals(byteArrayOf(), restored.avatar)
        restored.undo(isHeader = false)
        assertNull(restored.avatar)
    }

    @Test
    fun aPhotoThatIsLostIsToldOf() {
        val restored = photos(SavedStateHandle(mapOf("avatar" to "gone")))
        assertTrue(restored.failed)
        assertNull(restored.avatar)
        assertFalse(restored.decoding)
    }

    @Test
    fun closingTheEditorLeavesNoFile() {
        val store = ViewModelStore()
        val photos = photos(SavedStateHandle())
        store.put("photos", photos)
        photos.pick(header = true)
        photos.pick(header = true)
        assertTrue(directory.list()?.size == 1)
        store.clear()
        assertTrue(directory.list().isNullOrEmpty())
    }
}
