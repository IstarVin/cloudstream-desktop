package desktop.sync

import desktop.auth.Secrets
import java.io.File

/** The hub from `CLOUDSTREAM_SYNC_URL` and `CLOUDSTREAM_SYNC_KEY`, for a server set up by its environment, such as in Docker. */
class EnvironmentHubAccess private constructor(private val access: HubAccess) : HubAccessStore {
    override val fixed = true
    override fun load() = access
    override fun save(access: HubAccess?) = error("The hub is set by the environment")

    companion object {
        /** Falls back on [file], which Settings writes. Throws when the variables can't be right, rather than leave sync off unnoticed. */
        fun find(file: File, env: (String) -> String? = System::getenv): HubAccessStore {
            val url = env("CLOUDSTREAM_SYNC_URL").orEmpty()
            val key = env("CLOUDSTREAM_SYNC_KEY").orEmpty()
            if (url.isBlank() && key.isBlank()) return FileHubAccess(file)
            // Only names this server in its requests, and the same key always means the same one.
            return try {
                EnvironmentHubAccess(HubAccess.of(url, key, Secrets.sha256(key).take(32)))
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("CLOUDSTREAM_SYNC_URL or CLOUDSTREAM_SYNC_KEY is wrong: ${e.message}", e)
            }
        }
    }
}
