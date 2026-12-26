package com.istarvin.cloudstream.ui

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

class QrReaderTest {
    private val link = "https://desktop.example:6969/activate?code=ABCD-1234"

    /** A frame of [W]×[H] with the code in the middle, turned by [degrees], in rows padded as a camera does. */
    private fun frame(degrees: Double, inverted: Boolean = false): ByteArray {
        val code = QRCodeWriter().encode(link, BarcodeFormat.QR_CODE, SIZE, SIZE)
        val noise = Random(1)
        val a = Math.toRadians(degrees)
        return ByteArray(STRIDE * H) { i ->
            val x = i % STRIDE - W / 2.0
            val y = i / STRIDE - H / 2.0
            val u = (x * cos(a) + y * sin(a) + SIZE / 2).roundToInt()
            val v = (-x * sin(a) + y * cos(a) + SIZE / 2).roundToInt()
            val dark = u in 0 until SIZE && v in 0 until SIZE && code[u, v]
            ((if (dark != inverted) 60 else 190) + noise.nextInt(-20, 20)).toByte()
        }
    }

    @Test fun readsACodeHoweverItIsTurned() {
        val reader = QrReader()
        for (degrees in listOf(0.0, 12.0, 90.0, 180.0, 270.0)) assertEquals("$degrees°", link, reader.read(frame(degrees), STRIDE, W, H))
        assertEquals(link, reader.read(frame(0.0, inverted = true), STRIDE, W, H))
    }

    @Test fun aFrameWithoutOneGivesNothing() {
        val noise = Random(2)
        assertEquals(null, QrReader().read(ByteArray(STRIDE * H) { noise.nextInt().toByte() }, STRIDE, W, H))
        assertEquals(null, QrReader().read(ByteArray(STRIDE * H), STRIDE, W, H))
    }

    private companion object {
        const val W = 640
        const val H = 480
        const val STRIDE = 704
        const val SIZE = 260
    }
}
