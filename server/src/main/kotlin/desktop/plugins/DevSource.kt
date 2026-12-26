package desktop.plugins

import java.io.File

/** The local extensions repo: `<Module>/build/<Module>.jar`, built by [GradleBuilder] and watched for changes. */
class DevSource(private val repo: File, override val buildOnStart: Boolean) : DevPlugins {
    private val builder = GradleBuilder(repo)

    override val path: String get() = repo.path

    override fun discover(): List<ModuleInfo> =
        repo.listFiles()?.filter { File(it, "build.gradle.kts").exists() }.orEmpty().map(::read)

    /** Where gradle writes the jar, whether or not it exists yet. */
    private fun jarPath(name: String) = File(repo, "$name/build/$name.jar")

    override fun jar(id: String) = jarPath(id).takeIf { it.exists() }

    override fun builtAt(id: String) = jarPath(id).lastModified()

    override suspend fun build(ids: Collection<String>) = builder.build(ids)

    override fun missingReason(id: String) = "No jar yet: rebuild plugins"

    override val error get() = if (File(repo, "settings.gradle.kts").exists()) null else "No extensions repo at $repo"

    /** A module's metadata from its `build.gradle.kts` (`version` and the `cloudstream { }` block). */
    private fun read(dir: File): ModuleInfo {
        val text = File(dir, "build.gradle.kts").readText()
        fun str(key: String) = Regex("""\b$key\s*=\s*(?:\n\s*)?"((?:[^"\\]|\\.)*)"""").find(text)?.groupValues?.get(1)
        val tvTypes = Regex("""tvTypes\s*=\s*listOf\(([^)]*)\)""").find(text)?.groupValues?.get(1)
            ?.let { Regex("\"([^\"]+)\"").findAll(it).map { m -> m.groupValues[1] }.toList() }.orEmpty()
        return ModuleInfo(
            name = dir.name,
            version = Regex("""(?m)^version\s*=\s*(\d+)""").find(text)?.groupValues?.get(1)?.toInt(),
            description = str("description"),
            language = str("language"),
            tvTypes = tvTypes,
            iconUrl = str("iconUrl")?.replace("%size%", "64"),
            status = Regex("""(?m)^\s*status\s*=\s*(\d)""").find(text)?.groupValues?.get(1)?.toInt() ?: 3,
        )
    }
}
