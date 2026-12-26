package desktop.plugins

import java.io.File

/** The jar where the repo publishes one, else the `.cs3` (Android code) converted to a jar with [Cs3Converter]. */
object DesktopPackage : PluginPackage {
    override fun pick(entry: RepoSource.Entry): PluginPackage.Download? =
        entry.jarUrl?.let { PluginPackage.Download(it, entry.jarHash, entry.jarFileSize, "jar", convert = false) }
            ?: entry.url?.let { PluginPackage.Download(it, entry.fileHash, entry.fileSize, "cs3", convert = true) }

    override val converterVersion get() = Cs3Converter.VERSION

    override fun convert(downloaded: File): File =
        File(downloaded.path.removeSuffix(".cs3") + "-converted.jar").also { Cs3Converter.convert(downloaded, it) }
}
