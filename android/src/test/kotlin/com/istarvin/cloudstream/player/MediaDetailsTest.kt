package com.istarvin.cloudstream.player

import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Test

/** The wording is that of web/src/lib/player/media.test.ts. */
class MediaDetailsTest {
    private fun audio(mime: String?, channels: Int = 6, language: String? = "en") =
        Format.Builder().setSampleMimeType(mime).setChannelCount(channels).setLanguage(language).build()

    private fun video(mime: String, codecs: String? = null, transfer: Int? = null) = Format.Builder().setSampleMimeType(mime).setCodecs(codecs)
        .apply { transfer?.let { setColorInfo(ColorInfo.Builder().setColorTransfer(it).build()) } }.build()

    @Test fun wordsAPictureAndItsSound() {
        assertEquals(
            listOf("Dolby Vision", "English", "5.1", "E-AC3"),
            mediaParts(video(MimeTypes.VIDEO_DOLBY_VISION), audio(MimeTypes.AUDIO_E_AC3)),
        )
    }

    @Test fun leavesOutWhatIsNotKnown() {
        assertEquals(emptyList<String>(), mediaParts(null, null))
        assertEquals(emptyList<String>(), mediaParts(video(MimeTypes.VIDEO_H264), audio(null, -1, "und")))
        assertEquals(listOf("Stereo", "AAC"), mediaParts(null, audio(MimeTypes.AUDIO_AAC, 2, null)))
    }

    @Test fun countsAtmosByItsName() {
        assertEquals(listOf("English", "Atmos", "E-AC3"), mediaParts(null, audio(MimeTypes.AUDIO_E_AC3_JOC)))
    }

    @Test fun tellsTheRangeFromTheCodecThenTheTransfer() {
        fun range(format: Format) = mediaParts(format, null)
        assertEquals(listOf("Dolby Vision"), range(video(MimeTypes.VIDEO_H265, "dvh1.05.06", C.COLOR_TRANSFER_ST2084)))
        assertEquals(listOf("HDR10"), range(video(MimeTypes.VIDEO_H265, "hvc1.2.4.L150", C.COLOR_TRANSFER_ST2084)))
        assertEquals(listOf("HLG"), range(video(MimeTypes.VIDEO_H265, transfer = C.COLOR_TRANSFER_HLG)))
        assertEquals(emptyList<String>(), range(video(MimeTypes.VIDEO_H264, transfer = C.COLOR_TRANSFER_SDR)))
    }
}
