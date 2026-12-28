@file:OptIn(UnstableApi::class)

package com.istarvin.cloudstream.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi

// What is being played, as the player words it under the title: the picture's dynamic range, then the language, speakers
// and codec of the sound. The web player says the same (web/src/lib/player/media.ts).

private val DOLBY_VISION = Regex("""\b(dvh1|dvhe|dva1|dvav|dav1)\b""", RegexOption.IGNORE_CASE)

private fun range(video: Format?): String? {
    if (video == null) return null
    if (video.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION || DOLBY_VISION.containsMatchIn(video.codecs.orEmpty())) return "Dolby Vision"
    return when (video.colorInfo?.colorTransfer) {
        C.COLOR_TRANSFER_ST2084 -> "HDR10"
        C.COLOR_TRANSFER_HLG -> "HLG"
        else -> null
    }
}

private fun codecName(mime: String?): String? = when {
    mime == null -> null
    mime == MimeTypes.AUDIO_E_AC3 || mime == MimeTypes.AUDIO_E_AC3_JOC -> "E-AC3"
    mime == MimeTypes.AUDIO_AC3 -> "AC3"
    mime == MimeTypes.AUDIO_AC4 -> "AC-4"
    mime == MimeTypes.AUDIO_TRUEHD -> "TrueHD"
    mime.startsWith(MimeTypes.AUDIO_DTS) -> "DTS"
    mime == MimeTypes.AUDIO_AAC -> "AAC"
    mime == MimeTypes.AUDIO_MPEG -> "MP3"
    mime == MimeTypes.AUDIO_OPUS -> "Opus"
    mime == MimeTypes.AUDIO_VORBIS -> "Vorbis"
    mime == MimeTypes.AUDIO_FLAC -> "FLAC"
    mime == MimeTypes.AUDIO_RAW -> "PCM"
    else -> null
}

/** The parts to show of the [video] and [audio] being played, those that are known; empty if none is. */
fun mediaParts(video: Format?, audio: Format?): List<String> = listOfNotNull(
    range(video),
    audio?.language?.takeIf { it.isNotBlank() && !it.equals(C.LANGUAGE_UNDETERMINED, ignoreCase = true) }?.let(::languageName),
    // Atmos counts objects, not speakers.
    if (audio?.sampleMimeType == MimeTypes.AUDIO_E_AC3_JOC) "Atmos" else audio?.let { speakerLayout(it.channelCount) },
    codecName(audio?.sampleMimeType),
)
