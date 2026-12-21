package dev.mycroblog.feature.settings.impl

import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.nio.ByteBuffer

/** Reused on one analysis thread. Only the luminance plane of YUV_420_888 is needed. */
internal class LoginQrDecoder {
    private val reader = QRCodeReader()
    private var pixels = ByteArray(0)

    fun decode(buffer: ByteBuffer, width: Int, height: Int, rowStride: Int): String? {
        // Row padding can be absent after the last row.
        val length = (height - 1) * rowStride + width
        if (width <= 0 || height <= 0 || rowStride < width || length > buffer.remaining()) return null
        if (pixels.size < length) pixels = ByteArray(length)
        buffer.duplicate().get(pixels, 0, length)
        val source = PlanarYUVLuminanceSource(pixels, rowStride, height, 0, 0, width, height, false)
        return try {
            reader.decode(BinaryBitmap(HybridBinarizer(source))).text
        } catch (_: ReaderException) {
            null
        } finally {
            reader.reset()
        }
    }
}
