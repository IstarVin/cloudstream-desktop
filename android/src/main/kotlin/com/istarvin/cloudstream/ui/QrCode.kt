package com.istarvin.cloudstream.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.Dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** Black modules on white with a four-module quiet zone, so it scans on any theme. Null if [content] can't be encoded. */
private fun qrBitmap(content: String): Bitmap? = runCatching {
    val hints = mapOf(EncodeHintType.MARGIN to 4, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.CHARACTER_SET to "UTF-8")
    val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, hints)
    val pixels = IntArray(matrix.width * matrix.height) { if (matrix[it % matrix.width, it / matrix.width]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
    Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
}.getOrNull()

/** A QR code of [content], drawn crisp (no smoothing) at [size]. */
@Composable
fun QrCode(content: String, size: Dp, modifier: Modifier = Modifier, contentDescription: String? = "QR code") {
    val bitmap = remember(content) { qrBitmap(content)?.asImageBitmap() } ?: return
    Image(bitmap, contentDescription, modifier.size(size), filterQuality = FilterQuality.None)
}
