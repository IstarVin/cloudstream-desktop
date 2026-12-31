package com.istarvin.cloudstream.ui

/** How good a release is, which decides how its badge looks. */
enum class QualityTier { Top, Standard, Poor }

data class QualityBadge(val label: String, val tier: QualityTier)

/** Cloudstream's `SearchQuality` names, as in web/src/lib/quality-label.ts. */
private val Qualities = mapOf(
    "fourk" to QualityBadge("4K", QualityTier.Top),
    "uhd" to QualityBadge("4K", QualityTier.Top),
    "hdr" to QualityBadge("HDR", QualityTier.Top),
    "blueray" to QualityBadge("Blu-ray", QualityTier.Standard),
    "hd" to QualityBadge("HD", QualityTier.Standard),
    "hq" to QualityBadge("HQ", QualityTier.Standard),
    "webrip" to QualityBadge("WebRip", QualityTier.Standard),
    "dvd" to QualityBadge("DVD", QualityTier.Standard),
    "sd" to QualityBadge("SD", QualityTier.Standard),
    "sdr" to QualityBadge("SDR", QualityTier.Standard),
    "hdcam" to QualityBadge("HD Cam", QualityTier.Poor),
    "cam" to QualityBadge("Cam", QualityTier.Poor),
    "camrip" to QualityBadge("Cam", QualityTier.Poor),
    "telesync" to QualityBadge("TS", QualityTier.Poor),
    "telecine" to QualityBadge("TC", QualityTier.Poor),
    "workprint" to QualityBadge("Workprint", QualityTier.Poor),
)

/** A title's quality as its poster says it. Anything unknown is shown as it came. */
fun qualityBadge(quality: String): QualityBadge = Qualities[quality.lowercase()] ?: QualityBadge(quality, QualityTier.Standard)
