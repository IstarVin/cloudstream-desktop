package com.istarvin.cloudstream.ui

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer

/** Finds the QR code in a camera frame, whichever way it is turned. For one thread at a time. */
internal class QrReader {
    private val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true,
                // Light on dark, as a page with a dark theme may show it.
                DecodeHintType.ALSO_INVERTED to true,
            ),
        )
    }

    /** What the code says, or null without a readable one. [luminance] holds a byte per pixel in rows of [stride] bytes. */
    fun read(luminance: ByteArray, stride: Int, width: Int, height: Int): String? = try {
        reader.decodeWithState(BinaryBitmap(HybridBinarizer(PlanarYUVLuminanceSource(luminance, stride, height, 0, 0, width, height, false)))).text
    } catch (_: NotFoundException) {
        null
    } finally {
        reader.reset()
    }
}
