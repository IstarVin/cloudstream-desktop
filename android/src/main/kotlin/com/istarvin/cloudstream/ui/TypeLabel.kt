package com.istarvin.cloudstream.ui

/** Cloudstream's `TvType` names in plain words, as in web/src/lib/type-label.ts; providers also use them as tags, in any case. */
private val TypeLabels = mapOf(
    "movie" to "Movie",
    "animemovie" to "Anime movie",
    "tvseries" to "Series",
    "cartoon" to "Cartoon",
    "anime" to "Anime",
    "ova" to "OVA",
    "asiandrama" to "Asian drama",
    "documentary" to "Documentary",
    "live" to "Live",
    "torrent" to "Torrent",
    "music" to "Music",
    "audiobook" to "Audiobook",
    "audio" to "Audio",
    "podcast" to "Podcast",
    "custommedia" to "Other",
    "others" to "Other",
    "nsfw" to "NSFW",
)

/** How a title's type reads on screen: "TvSeries" is "Series". Anything unknown is shown as it came. */
fun typeLabel(type: String): String = TypeLabels[type.lowercase()] ?: type
