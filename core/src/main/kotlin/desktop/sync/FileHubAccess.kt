package desktop.sync

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.io.File

/** Keeps the access to the hub in [file], which only its owner may read, through [seal] and [open] where a host can encrypt it. */
class FileHubAccess(private val file: File, private val seal: (String) -> String = { it }, private val open: (String) -> String = { it }) : HubAccessStore {
    private val log = LoggerFactory.getLogger(FileHubAccess::class.java)

    override val fixed = false

    override fun load(): HubAccess? {
        if (!file.exists()) return null
        return runCatching { Json.decodeFromString<HubAccess>(open(file.readText())) }
            .onFailure { log.warn("Can't read {}, so this server isn't connected to its hub: {}", file, it.message) }.getOrNull()
    }

    override fun save(access: HubAccess?) {
        if (access == null) {
            check(file.delete() || !file.exists()) { "Couldn't delete $file" }
            return
        }
        file.parentFile?.mkdirs()
        val whole = File(file.path + ".tmp")
        whole.delete()
        check(whole.createNewFile()) { "Couldn't write $whole" }
        // Before there is anything in it.
        whole.setReadable(false, false)
        whole.setReadable(true, true)
        whole.writeText(seal(Json.encodeToString(access)))
        check(whole.renameTo(file)) { "Couldn't save $file" }
    }
}
