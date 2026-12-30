@file:Suppress("ObjectPropertyName", "unused")

package com.lagradost.cloudstream3.syncproviders.providers

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.syncproviders.SyncAPI

/**
 * The app's AniList client, for the shapes of AniList's answers: plugins that query AniList themselves parse into
 * them. `$stable` is what Compose's compiler adds to the app's classes, and what plugins built with it read.
 */
class AniListApi : SyncAPI() {
    data class Title(
        @JsonProperty("romaji") val romaji: String? = null,
        @JsonProperty("english") val english: String? = null,
    ) {
        companion object { @JvmField val `$stable`: Int = 0 }
    }

    data class CoverImage(
        @JsonProperty("medium") val medium: String? = null,
        @JsonProperty("large") val large: String? = null,
        @JsonProperty("extraLarge") val extraLarge: String? = null,
    ) {
        companion object { @JvmField val `$stable`: Int = 0 }
    }

    data class SeasonNextAiringEpisode(
        @JsonProperty("episode") val episode: Int? = null,
        @JsonProperty("timeUntilAiring") val timeUntilAiring: Int? = null,
    ) {
        companion object { @JvmField val `$stable`: Int = 0 }
    }

    data class LikePageInfo(
        @JsonProperty("total") val total: Int? = null,
        @JsonProperty("currentPage") val currentPage: Int? = null,
        @JsonProperty("lastPage") val lastPage: Int? = null,
        @JsonProperty("perPage") val perPage: Int? = null,
        @JsonProperty("hasNextPage") val hasNextPage: Boolean? = null,
    ) {
        companion object { @JvmField val `$stable`: Int = 0 }
    }

    data class RecommendationConnection(
        @JsonProperty("edges") val edges: List<RecommendationEdge> = emptyList(),
    ) {
        companion object { @JvmField val `$stable`: Int = 0 }
    }

    data class RecommendationEdge(@JsonProperty("node") val node: Recommendation)

    data class Recommendation(@JsonProperty("mediaRecommendation") val mediaRecommendation: RecommendedMedia? = null)

    data class RecommendedMedia(
        @JsonProperty("id") val id: Int? = null,
        @JsonProperty("title") val title: MediaTitle? = null,
        @JsonProperty("coverImage") val coverImage: MediaCoverImage? = null,
    )

    data class MediaTitle(
        @JsonProperty("romaji") val romaji: String? = null,
        @JsonProperty("english") val english: String? = null,
    )

    data class MediaCoverImage(@JsonProperty("large") val large: String? = null)
}
