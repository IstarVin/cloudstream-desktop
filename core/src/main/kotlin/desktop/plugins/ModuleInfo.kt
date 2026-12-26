package desktop.plugins

/** What a plugin says about itself, as its repo or its source code has it. */
data class ModuleInfo(
    val name: String,
    val version: Int?,
    val description: String?,
    val language: String?,
    val tvTypes: List<String>,
    val iconUrl: String?,
    /** 0 down, 1 ok, 2 slow, 3 beta. */
    val status: Int,
    /** Unique among the source's plugins: the name, qualified by the repo in repo mode (see [RepoSource.idOf]). */
    val id: String = name,
    /** The repo URL it comes from (repo mode). */
    val repo: String? = null,
) {
    val nsfw get() = "NSFW" in tvTypes
}
