package desktop.auth

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** Renders a QR code for the terminal with Unicode half blocks, two modules per character row. */
object TerminalQr {
    private const val DARK_ON_LIGHT = "\u001b[30;47m"
    private const val RESET = "\u001b[0m"

    /**
     * Whether output reaches a terminal that renders the colour codes: a console, or a `TERM` other than `dumb` (Gradle's
     * `run` has no console but passes the shell's `TERM`). Log files, journald and `docker logs` without `-t` get no QR code.
     */
    val interactive: Boolean by lazy { System.console() != null || System.getenv("TERM").let { it != null && it != "dumb" } }

    /**
     * Each line is drawn black-on-white explicitly (`▀` top dark, `▄` bottom dark, `█` both, space neither), so the code is
     * dark modules on a light background whatever the terminal theme is, with a four-module quiet zone. Null if [text] can't be encoded.
     */
    fun render(text: String, quiet: Int = 4): String? = runCatching {
        val hints = mapOf(EncodeHintType.MARGIN to 0, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L)
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
        fun dark(x: Int, y: Int) = x - quiet in 0 until matrix.width && y - quiet in 0 until matrix.height && matrix.get(x - quiet, y - quiet)
        val width = matrix.width + quiet * 2
        val height = matrix.height + quiet * 2
        (0 until height step 2).joinToString("\n") { y ->
            (0 until width).joinToString("", prefix = "    $DARK_ON_LIGHT", postfix = RESET) { x ->
                when {
                    dark(x, y) && dark(x, y + 1) -> "█"
                    dark(x, y) -> "▀"
                    dark(x, y + 1) -> "▄"
                    else -> " "
                }
            }
        }
    }.getOrNull()
}
