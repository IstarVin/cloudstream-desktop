package desktop

import desktop.plugins.PluginHost
import desktop.plugins.PluginPackage
import desktop.plugins.RepoSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Takes a published jar as it is and anything else to be "converted", which is a copy here. */
private object JarPackage : PluginPackage {
    override fun pick(entry: RepoSource.Entry) =
        entry.jarUrl?.let { PluginPackage.Download(it, entry.jarHash, entry.jarFileSize, "jar", convert = false) }
            ?: entry.url?.let { PluginPackage.Download(it, entry.fileHash, entry.fileSize, "cs3", convert = true) }

    override val converterVersion = 1

    override fun convert(downloaded: File) = downloaded.copyTo(File(downloaded.path.removeSuffix(".cs3") + "-converted.jar"))
}

class RepoSourceTest {
    /** Jar bytes by version; the repo serves whatever [published] says, so tests can bump versions. */
    private val jars = (1..4).associateWith { "jar v$it".toByteArray() }
    @Volatile private var published = 1
    @Volatile private var badHash = false
    @Volatile private var repoName = "Test Repo"
    @Volatile private var repoIcon = "images/icon.png"
    @Volatile private var pluginList = "builds/plugins.json"
    private val jarRequests = AtomicInteger()
    /** Holds back jar downloads until it opens. */
    @Volatile private var gate = CountDownLatch(0)

    /** Published as a .cs3 only, like the repo's non-cross-platform plugins. */
    private val kissKh = "KissKH cs3".toByteArray()

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private val server = LocalServer { ex ->
        val path = ex.requestURI.path
        when {
            path == "/short" -> ex.respond(302, "", headers = mapOf("Location" to "/nested/repo.json"))
            path == "/nested/repo.json" -> ex.respond(200, """{"name":"Redirected","iconUrl":"icon.png","pluginLists":["plugins.json"]}""", "application/json")
            path == "/nested/plugins.json" -> ex.respond(302, "", headers = mapOf("Location" to "/builds/plugins.json"))
            path == "/repo.json" -> ex.respond(200, """{"name":"$repoName","iconUrl":"$repoIcon","pluginLists":["$pluginList"]}""", "application/json")
            path == "/new/plugins.json" -> ex.respond(200, """[{"internalName":"NewPlugin","version":1}]""", "application/json")
            path == "/builds/plugins.json" -> {
                val jar = jars.getValue(published)
                val hash = if (badHash) sha("other".toByteArray()) else sha(jar)
                ex.respond(
                    200,
                    """[
                      {"internalName":"Dulo","version":$published,"tvTypes":["Movie"],"status":1,"unknownField":true,
                       "jarUrl":"Dulo-$published.jar","jarHash":"sha256-$hash","jarFileSize":${jar.size}},
                      {"internalName":"Kayoanime","version":2,"tvTypes":["Anime"]},
                      {"internalName":"KissKH","version":2,"url":"KissKH.cs3","fileHash":"sha256-${sha(kissKh)}","fileSize":${kissKh.size}}
                    ]""",
                    "application/json",
                )
            }
            path == "/builds/KissKH.cs3" -> ex.respond(200, kissKh, "application/octet-stream")
            path.startsWith("/builds/Dulo-") -> {
                jarRequests.incrementAndGet()
                gate.await(20, TimeUnit.SECONDS)
                ex.respond(200, jars.getValue(path.substringAfter("Dulo-").removeSuffix(".jar").toInt()), "application/java-archive")
            }
            else -> ex.respond(404, "")
        }
    }
    private val dir: File = createTempDirectory().toFile()
    private fun source() = RepoSource("${server.url}/repo.json", dir, JarPackage)
    private fun jarFiles() = File(dir, "jars").walk().filter { it.isFile }.map { it.name }.sorted().toList()
    private fun id(name: String, repo: String = "${server.url}/repo.json") = RepoSource.idOf(name, repo)

    @AfterTest
    fun close() = server.close()

    @Test
    fun followsRedirectsAndResolvesRelativeUrlsFromTheirDestinations() = runBlocking {
        val repo = RepoSource("${server.url}/short", dir, JarPackage)
        val prepared = repo.resolveRepository("${server.url}/short")
        assertEquals("${server.url}/nested/repo.json", prepared.url)
        val resolvedRepo = RepoSource(prepared.url, createTempDirectory().toFile(), JarPackage)
        resolvedRepo.addPrepared(prepared)
        assertEquals("${server.url}/nested/repo.json", resolvedRepo.available("Dulo")!!.repo)
        repo.refresh()
        assertEquals("Redirected", repo.repoName)
        assertEquals("${server.url}/nested/icon.png", repo.repos().single().iconUrl)
        assertEquals("${server.url}/builds/Dulo-1.jar", repo.available("Dulo")!!.jarUrl)
    }

    @Test
    fun readsARepoJsonAndResolvesRelativeUrls() = runBlocking {
        val repo = source()
        repo.refresh()
        assertEquals("Test Repo", repo.repoName)
        assertEquals("${server.url}/images/icon.png", repo.repos().single().iconUrl)
        assertEquals("${server.url}/images/icon.png", source().repos().single().iconUrl, "icon survives restart")
        assertEquals("${server.url}/builds/Dulo-1.jar", repo.available("Dulo")!!.jarUrl)
        assertEquals(listOf("Dulo", "Kayoanime", "KissKH"), repo.discover().map { it.name })
        assertTrue("neither a jar nor a .cs3" in repo.missingReason("Kayoanime"))
        assertFailsWith<Exception> { repo.install("Kayoanime") }
        Unit
    }

    @Test
    fun refreshRefetchesRepositoryMetadataAndPluginLists() = runBlocking {
        val repo = source()
        repo.refresh()
        repoName = "Updated Repo"
        repoIcon = "images/new.png"
        pluginList = "new/plugins.json"

        repo.refresh()

        assertEquals("Updated Repo", repo.repos().single().name)
        assertEquals("${server.url}/images/new.png", repo.repos().single().iconUrl)
        assertEquals(listOf("NewPlugin"), repo.discover().map { it.name })
        val restored = source()
        assertEquals("Updated Repo", restored.repos().single().name)
        assertEquals("${server.url}/images/new.png", restored.repos().single().iconUrl)
        assertEquals(listOf("NewPlugin"), restored.discover().map { it.name })
    }

    @Test
    fun keepsSameNamedPluginsFromEachRepoAndSurvivesOneFailing() = runBlocking {
        val a = "${server.url}/repo.json"
        val b = "${server.url}/repo.json?again"
        val repo = RepoSource(listOf("${server.url}/missing.json", a, b), dir, JarPackage)
        repo.refresh()
        val found = repo.discover()
        assertEquals(listOf("Dulo", "Dulo", "Kayoanime", "Kayoanime", "KissKH", "KissKH"), found.map { it.name }.sorted())
        assertEquals(6, found.map { it.id }.toSet().size, "every repo's copy has its own id")
        assertEquals(a, repo.available("Dulo")!!.repo, "a bare name means the earliest repo's copy")
        assertTrue("missing.json" in repo.error!!)
        assertTrue(repo.repos().first().error != null)
        assertEquals("Test Repo", repo.repos()[1].name)

        // Both copies install, each into its repo's folder.
        repo.install(listOf(id("Dulo", a), id("Dulo", b)))
        val jarA = repo.jar(id("Dulo", a))!!
        val jarB = repo.jar(id("Dulo", b))!!
        assertTrue(jarA != jarB && jarA.exists() && jarB.exists())
        assertEquals(RepoSource.repoKey(a), jarA.parentFile.name)
        Unit
    }

    @Test
    fun sameNamedProvidersAreToldApartByRepo() {
        assertEquals(
            listOf("Dulo", "KissKH", "Dulo (Other Repo)", "Dulo (Other Repo) 2"),
            PluginHost.providerIds(listOf("Dulo" to "Main", "KissKH" to "Main", "Dulo" to "Other Repo", "Dulo" to "Other Repo")),
        )
    }

    @Test
    fun movesPluginsSavedByNameToTheirRepo() = runBlocking {
        source().apply { refresh(); install("Dulo") }
        // As saved before plugins were kept per repo: keyed by name, entries without a repo.
        val state = File(dir, "state.json")
        state.writeText(state.readText().replace("\"${id("Dulo")}\"", "\"Dulo\"").replace(Regex(",?\"repo\":\"[^\"]*\""), ""))
        val again = source()
        assertEquals("jar v1", again.jar(id("Dulo"))!!.readText())
        assertEquals(setOf(id("Dulo"), id("Kayoanime"), id("KissKH")), again.discover().map { it.id }.toSet())
        Unit
    }

    @Test
    fun removingARepoClearsItsPlugins() = runBlocking {
        val a = "${server.url}/repo.json"
        val b = "${server.url}/repo.json?second"
        val both = RepoSource(listOf(a, b), dir, JarPackage)
        both.refresh()
        both.install(listOf("Dulo", "KissKH"))
        val jar = both.jar("Dulo")!!
        assertTrue(jar.exists())

        // Deleting the repo that provided them drops its index and jars; reopening the folder sees the same.
        val none = RepoSource(emptyList(), dir, JarPackage)
        assertNull(none.installed("Dulo"))
        assertNull(none.jar("Dulo"))
        assertTrue(!jar.exists())
        assertTrue(none.discover().isEmpty())
        none.refresh()

        // Other repos' plugins stay.
        val again = RepoSource(listOf(a), dir, JarPackage)
        again.refresh()
        again.install("Dulo")
        val kept = RepoSource(listOf(a, b), dir, JarPackage)
        assertNotNull(kept.jar("Dulo"))
        val other = RepoSource(listOf(b), dir, JarPackage)
        assertNull(other.jar("Dulo"))
        Unit
    }

    @Test
    fun installsVerifiedJarsAndRollsBack() = runBlocking {
        val repo = source()
        repo.refresh()
        assertNull(repo.jar("Dulo"))
        repo.install("Dulo")
        assertEquals("jar v1", repo.jar("Dulo")!!.readText())
        assertEquals(emptyList(), repo.updates())
        val since = repo.installed("Dulo")!!.since
        assertEquals(repo.installed("Dulo")!!.current.installedAt, since)

        published = 2
        repo.refresh()
        assertEquals(listOf(id("Dulo")), repo.updates())
        assertEquals(1, repo.discover().first { it.name == "Dulo" }.version, "metadata follows what's installed")
        repo.install("Dulo")
        assertEquals("jar v2", repo.jar("Dulo")!!.readText())
        assertEquals(listOf(1), repo.installed("Dulo")!!.previous.map { it.entry.version })
        assertEquals(since, repo.installed("Dulo")!!.since, "an update keeps the first install time")

        repo.rollback("Dulo")
        assertEquals("jar v1", repo.jar("Dulo")!!.readText())
        assertEquals(since, repo.installed("Dulo")!!.since, "so does a rollback")
        assertEquals(listOf(id("Dulo")), repo.updates(), "the rolled-back version is on offer again")
        assertFailsWith<IllegalArgumentException> { repo.rollback("Dulo") }
        Unit
    }

    @Test
    fun automaticUpdatesLeaveARolledBackVersionAlone() = runBlocking {
        val repo = source()
        suspend fun publish(v: Int) { published = v; repo.refresh() }
        for (v in 1..3) { publish(v); repo.install("Dulo") }
        repo.rollback("Dulo")
        repo.rollback("Dulo")
        assertEquals(1, repo.installed("Dulo")!!.current.entry.version)
        assertEquals(3, repo.installed("Dulo")!!.heldVersion, "the higher version stays held")
        assertEquals(listOf(id("Dulo")), repo.updates(), "still offered to the user")
        assertEquals(emptyList(), repo.autoUpdates())
        assertEquals(emptyList(), source().autoUpdates(), "the hold survives a restart")
        assertEquals(emptyMap(), repo.install(listOf(id("Dulo")), automatic = true))
        assertEquals("jar v1", repo.jar("Dulo")!!.readText())

        publish(4)
        assertEquals(listOf(id("Dulo")), repo.autoUpdates(), "a newer version ends the wait")
        publish(3)
        repo.install("Dulo")
        assertEquals("jar v3", repo.jar("Dulo")!!.readText())
        assertNull(repo.installed("Dulo")!!.heldVersion, "installing it by hand clears the hold")

        // State saved before versions were held.
        val state = File(dir, "state.json")
        state.writeText(state.readText().also { assertTrue("heldVersion" in it) }.replace(Regex(",\"heldVersion\":(null|\\d+)"), ""))
        assertEquals("jar v3", source().jar("Dulo")!!.readText())
    }

    /** Starts an automatic update that is held at its download, asks for a rollback, then lets both finish. */
    private suspend fun rollBackDuringAnUpdate(repo: RepoSource): Result<Unit> = coroutineScope {
        val requests = jarRequests.get()
        gate = CountDownLatch(1)
        val update = async(Dispatchers.IO) { repo.install(repo.autoUpdates(), automatic = true) }
        while (jarRequests.get() == requests) delay(10)
        val rollback = async(Dispatchers.IO) { runCatching { repo.rollback("Dulo") } }
        delay(300)
        gate.countDown()
        assertEquals(emptyMap(), update.await())
        rollback.await()
    }

    @Test
    fun aRollbackDuringAnUpdateLandsOnTheVersionThatWasPrevious() = runBlocking {
        val repo = source()
        for (v in 1..2) { published = v; repo.refresh(); repo.install("Dulo") }
        published = 3
        repo.refresh()
        rollBackDuringAnUpdate(repo).getOrThrow()
        assertEquals("jar v1", repo.jar("Dulo")!!.readText())
        assertEquals(3, repo.installed("Dulo")!!.heldVersion)
        assertEquals(emptyList(), repo.autoUpdates(), "neither undone version comes back by itself")
        assertEquals(1, jarFiles().size, "the undone jars are gone: ${jarFiles()}")
    }

    @Test
    fun aRollbackToAVersionDroppedMeanwhileFails() = runBlocking {
        val repo = source()
        for (v in 1..3) { published = v; repo.refresh(); repo.install("Dulo") }
        // Only v1 is left to go back to, and the update pushes it out of the kept versions.
        File(repo.installed("Dulo")!!.previous.first().file).delete()
        published = 4
        repo.refresh()
        val e = assertNotNull(rollBackDuringAnUpdate(repo).exceptionOrNull())
        assertTrue("v1 is no longer kept" in e.message!!, e.message)
        assertEquals("jar v4", repo.jar("Dulo")!!.readText())
        assertNull(repo.installed("Dulo")!!.heldVersion)
    }

    @Test
    fun aFailedSaveChangesNothing() = runBlocking {
        val repo = source()
        for (v in 1..2) { published = v; repo.refresh(); repo.install("Dulo") }
        val blocker = File(dir, "state.json.tmp").apply { mkdirs() }
        assertFailsWith<Exception> { repo.rollback("Dulo") }
        assertFailsWith<Exception> { RepoSource(emptyList(), dir, JarPackage) }
        assertEquals("jar v2", repo.jar("Dulo")!!.readText())
        blocker.delete()
        repo.rollback("Dulo")
        assertEquals("jar v1", repo.jar("Dulo")!!.readText())
    }

    @Test
    fun overlappingInstallsOfAPluginDownloadItOnce() = runBlocking {
        val repo = source()
        repo.refresh()
        gate = CountDownLatch(1)
        val installs = List(3) { async(Dispatchers.IO) { repo.install(listOf("Dulo")) } }
        while (jarRequests.get() == 0) delay(10)
        delay(300)
        gate.countDown()
        assertEquals(List(3) { emptyMap() }, installs.awaitAll())
        assertEquals(1, jarRequests.get())
        assertEquals("jar v1", repo.jar("Dulo")!!.readText())
    }

    @Test
    fun aRetiredSourceNeitherSavesNorDeletes() = runBlocking {
        val old = source()
        old.refresh()
        old.install("Dulo")
        published = 2
        old.refresh()
        gate = CountDownLatch(1)
        val late = async(Dispatchers.IO) { old.install(listOf("Dulo")) }
        while (jarRequests.get() < 2) delay(10)

        old.retire()
        val next = RepoSource(listOf("${server.url}/repo.json", "${server.url}/repo.json?second"), dir, JarPackage)
        next.refresh()
        val saved = File(dir, "state.json").readText()
        gate.countDown()
        assertEquals(setOf(id("Dulo")), late.await().keys, "the late install fails")
        assertFailsWith<Exception> { old.refresh() }
        assertFailsWith<Exception> { old.rollback("Dulo") }
        assertEquals(saved, File(dir, "state.json").readText())
        assertEquals("jar v1", next.jar("Dulo")!!.readText())

        next.install("Dulo")
        assertEquals("jar v2", next.jar("Dulo")!!.readText())
    }

    @Test
    fun keepsOnlyTwoPreviousVersions() = runBlocking {
        val repo = source()
        var first = 0L
        for (v in 1..4) {
            published = v
            repo.refresh()
            repo.install("Dulo")
            if (v == 1) first = repo.installed("Dulo")!!.current.installedAt
        }
        assertEquals(listOf(3, 2), repo.installed("Dulo")!!.previous.map { it.entry.version })
        assertEquals(first, repo.installed("Dulo")!!.since, "the first install time outlives the v1 jar")
        val files = jarFiles()
        assertEquals(3, files.size, "older jars are deleted: $files")
    }

    @Test
    fun rejectsAJarThatDoesNotMatchItsHash() = runBlocking {
        badHash = true
        val repo = source()
        repo.refresh()
        val e = assertFailsWith<Exception> { repo.install("Dulo") }
        assertTrue("hash" in e.message!!, e.message)
        assertNull(repo.jar("Dulo"))
        assertTrue("Install failed" in repo.missingReason("Dulo"))
        assertEquals(emptyList(), jarFiles(), "no partial file is left behind")
    }

    @Test
    fun stateSurvivesARestartAndAnUnreachableRepo() = runBlocking {
        source().apply { refresh(); install("Dulo") }
        server.close()
        val again = source()
        assertEquals("jar v1", again.jar("Dulo")!!.readText())
        assertEquals(listOf("Dulo", "Kayoanime", "KissKH"), again.discover().map { it.name })
        assertFailsWith<Exception> { again.refresh() }
        assertNotNull(again.error)
        assertTrue(again.error!!.startsWith("Couldn't check for updates"), again.error)
        assertEquals("jar v1", again.jar("Dulo")!!.readText(), "a failed refresh keeps what's installed")
    }

    @Test
    fun aCheckIsDueAfterAWhileAndForARepoThatGaveNothing() = runBlocking {
        val hour = 3600_000L
        assertTrue(source().checkDue(hour), "never read")
        source().refresh()
        assertFalse(source().checkDue(hour), "read just now, also after a restart")
        assertTrue(source().checkDue(0))
        assertTrue(RepoSource(listOf("${server.url}/repo.json", "${server.url}/gone.json"), dir, JarPackage).checkDue(hour), "one was never read")
        val state = File(dir, "state.json")
        val ahead = System.currentTimeMillis() + 10 * hour
        state.writeText(state.readText().replace(Regex(""""checkedAt":\s*\d+"""), """"checkedAt":$ahead"""))
        assertTrue(source().checkDue(hour), "the clock was set back")
    }
}
