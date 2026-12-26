package desktop.plugins

import java.io.File

/** Which of the files a repo publishes for a plugin runs on this machine, and what it takes to make it. */
interface PluginPackage {
    /** What to download for [entry], or null when the repo publishes nothing that can run here. */
    fun pick(entry: RepoSource.Entry): Download?

    /** Raised when [convert] changes: what an older version converted is then converted again. */
    val converterVersion: Int

    /** Makes a loadable file, beside it, of a [downloaded] one that has [Download.convert] set. The download is deleted after. */
    fun convert(downloaded: File): File

    data class Download(val url: String, val hash: String?, val size: Long?, val extension: String, val convert: Boolean)
}
