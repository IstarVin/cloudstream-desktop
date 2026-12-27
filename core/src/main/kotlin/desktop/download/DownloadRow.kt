package desktop.download

/** One row of the `downloads` table. */
data class DownloadRow(
    val id: Long = 0,
    val provider: String,
    val url: String,
    val data: String,
    val title: String,
    val poster: String? = null,
    val type: String? = null,
    val nsfw: Boolean = false,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeName: String? = null,
    val mode: String = MODE_AUTO,
    val pinnedSource: String? = null,
    val pinnedName: String? = null,
    val pinnedQuality: Int? = null,
    val status: String = PENDING,
    val linkIndex: Int? = null,
    val linkSource: String? = null,
    val linkQuality: Int? = null,
    val linkSignature: String? = null,
    /** The finished file: its path, or its location in the [FinishedFolder]. */
    val filePath: String? = null,
    val bytesDone: Long = 0,
    val bytesTotal: Long = 0,
    val error: String? = null,
    /** The folder (relative to the downloads root), fixed when the download first started: its unfinished files are there. */
    val folder: String? = null,
    /** The finished file's name (no extension). On an unfinished row, what an earlier server called its files; see [DownloadNames.partialFiles]. */
    val fileBase: String? = null,
    /** "Dubbed"/"Subbed" for anime, as the episode's list showed it; kept so the offline list can still filter by it. */
    val dub: String? = null,
    /** The path of a finished file that is to be moved to the [FinishedFolder]; once [filePath] is another, all that's left is to delete it. */
    val leaving: String? = null,
    val position: Int = 0,
    val created: Long = 0,
    val updated: Long = 0,
) {
    companion object {
        const val MODE_AUTO = "auto"
        const val MODE_MIRROR = "mirror"
        const val PENDING = "pending"
        const val RESOLVING = "resolving"
        const val DOWNLOADING = "downloading"
        const val PAUSED = "paused"
        const val DONE = "done"
        const val FAILED = "failed"
        const val STOPPED = "stopped"
        val ACTIVE = setOf(RESOLVING, DOWNLOADING)
    }
}
