package dev.mycroblog.feature.timeline.impl

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size

/** How a picture is magnified around the middle of its page, and how far it is moved. */
internal data class Zoom(val scale: Float = 1f, val offset: Offset = Offset.Zero) {
    /**
     * Magnifies by [factor] and moves by [pan], and keeps the point under the fingers ([at], in the page of size [page])
     * where it is. The [image], drawn as large as fits the page, never leaves an edge of it behind that it can cover.
     */
    fun by(factor: Float, at: Offset, pan: Offset, page: Size, image: Size): Zoom {
        val next = (scale * factor).coerceIn(1f, MAX_SCALE)
        if (next == 1f) return Zoom()
        val from = at - Offset(page.width / 2f, page.height / 2f)
        val moved = from - (from - offset) * (next / scale) + pan
        val drawn = drawn(image, page)
        val x = ((drawn.width * next - page.width) / 2f).coerceAtLeast(0f)
        val y = ((drawn.height * next - page.height) / 2f).coerceAtLeast(0f)
        return Zoom(next, Offset(moved.x.coerceIn(-x, x), moved.y.coerceIn(-y, y)))
    }

    companion object {
        const val MAX_SCALE = 5f

        private fun drawn(image: Size, page: Size): Size {
            // Until the picture is read, its page stands for it.
            if (image == Size.Unspecified || image.width <= 0f || image.height <= 0f) return page
            return image * minOf(page.width / image.width, page.height / image.height)
        }
    }
}
