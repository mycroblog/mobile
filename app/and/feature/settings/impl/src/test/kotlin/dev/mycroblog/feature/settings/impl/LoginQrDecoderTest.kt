package dev.mycroblog.feature.settings.impl

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import dev.mycroblog.core.model.LoginLink
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LoginQrDecoderTest {
    private val decoder = LoginQrDecoder()

    @Test
    fun decodesPaddedCameraRowsWithoutConsumingTheBuffer() {
        val url = "mycroblog://alice@server.example:8443/login"
        val frame = image(url)
        val decoded = decoder.decode(frame, WIDTH, WIDTH, STRIDE)
        assertEquals(url, decoded)
        assertEquals("alice", LoginLink.parse(requireNotNull(decoded))?.username)
        assertEquals(0, frame.position())
    }

    @Test
    fun blankFrameHasNoResultAndNonLoginQrIsRejected() {
        assertNull(decoder.decode(ByteBuffer.allocate(WIDTH * WIDTH), WIDTH, WIDTH, WIDTH))
        val other = "https://server.example/login"
        val raw = decoder.decode(image(other), WIDTH, WIDTH, STRIDE)
        assertEquals(other, raw)
        assertNull(LoginLink.parse(requireNotNull(raw)))
    }

    private fun image(text: String): ByteBuffer {
        val code = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, WIDTH, WIDTH)
        val buffer = ByteBuffer.allocateDirect((WIDTH - 1) * STRIDE + WIDTH)
        for (y in 0 until WIDTH) {
            for (x in 0 until WIDTH) {
                buffer.put(y * STRIDE + x, if (code[x, y]) 0 else -1)
            }
        }
        return buffer
    }

    private companion object {
        const val WIDTH = 300
        const val STRIDE = 320
    }
}
