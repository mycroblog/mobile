package dev.mycroblog.feature.timeline.impl

import android.content.ClipData
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PastedImagesTest {
    private val photo = Uri.parse("content://photos/1")

    @Test
    fun onlyAnImageOfAProviderIsTaken() {
        assertEquals(photo, ClipData.Item(photo).image { "image/png" })
        assertNull(ClipData.Item(photo).image { "video/mp4" })
        assertNull(ClipData.Item(photo).image { null })
        assertNull(ClipData.Item(photo).image { throw SecurityException() })
        assertNull(ClipData.Item(Uri.parse("file:///data/secret.png")).image { "image/png" })
        assertNull(ClipData.Item("Words").image { "image/png" })
    }

    @Test
    fun textAnywhereInTheClipMakesItAPasteOfText() {
        val clip = ClipData("Clip", arrayOf("image/png", "text/plain"), ClipData.Item(photo))
        assertFalse(clip.holdsText())
        clip.addItem(ClipData.Item("Words"))
        assertTrue(clip.holdsText())
    }
}
