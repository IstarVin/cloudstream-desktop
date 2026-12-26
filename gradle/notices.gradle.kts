// The licenses that go into a build: the texts in `licenses/`, and `third-party.txt`, which lists the libraries of the
// project's runtime classpath with their licenses, from their POMs, and the notices found in their files.
// Applied by `:server` and `:android`; the task `licenseTexts` leaves it all in `build/licenses`.

import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import org.gradle.maven.MavenModule
import org.gradle.maven.MavenPomArtifact
import org.w3c.dom.Element
import java.io.File
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

// AGP makes its configurations later than this script runs.
val libraries = provider {
    (configurations.findByName("releaseRuntimeClasspath") ?: configurations.getByName("runtimeClasspath"))
        .incoming.artifactView { componentFilter { it is ModuleComponentIdentifier } }.artifacts
}

/** One name per license; the POMs have many for the same. */
fun licenseName(name: String) = when {
    "Apache" in name -> "Apache License 2.0"
    name.startsWith("The MIT") || name == "MIT" -> "MIT License"
    name == "GPL 2" -> "GNU General Public License v2.0"
    "Bouncy Castle" in name -> "MIT License"
    name == "The JSON License" -> error("The JSON License doesn't go with the GPL")
    else -> name
}

/** What a POM leaves out or offers a choice in. */
val chosen = mapOf(
    "com.github.TeamNewPipe:nanojson" to "Apache License 2.0",
    // Offered under the EPL too, which doesn't go with the GPL.
    "ch.qos.logback:logback-classic" to "GNU Lesser General Public License v2.1",
    "ch.qos.logback:logback-core" to "GNU Lesser General Public License v2.1",
)

fun Element.child(name: String): Element? =
    (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<Element>().firstOrNull { it.tagName == name }

/** The licenses in the POMs of [ids] (`group:module:version`), or in the POMs they inherit from. */
fun licenses(ids: Collection<String>): Map<String, String> {
    val poms = HashMap<String, Element?>()
    fun parent(id: String) = poms[id]?.child("parent")?.let { p -> listOf("groupId", "artifactId", "version").joinToString(":") { p.child(it)!!.textContent.trim() } }
    fun named(id: String) = poms[id]?.child("licenses")
    var next = ids
    while (next.isNotEmpty()) {
        val query = dependencies.createArtifactResolutionQuery()
        next.filter { it !in poms }.forEach { id ->
            poms[id] = null
            val (group, module, version) = id.split(':')
            query.forModule(group, module, version)
        }
        query.withArtifacts(MavenModule::class.java, MavenPomArtifact::class.java).execute().resolvedComponents.forEach { c ->
            val file = c.getArtifacts(MavenPomArtifact::class.java).filterIsInstance<ResolvedArtifactResult>().firstOrNull()?.file ?: return@forEach
            val id = c.id as ModuleComponentIdentifier
            poms["${id.group}:${id.module}:${id.version}"] = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement
        }
        next = next.filter { named(it) == null }.mapNotNull(::parent).filter { it !in poms }.distinct()
    }
    return ids.associateWith { id ->
        chosen[id.substringBeforeLast(':')] ?: run {
            val names = generateSequence(id, ::parent).firstNotNullOfOrNull(::named)?.getElementsByTagName("name")
                ?: error("$id doesn't say which license it is under. Look it up and add it to `chosen` in gradle/notices.gradle.kts")
            (0 until names.length).map { licenseName(names.item(it).textContent.trim()) }.distinct().joinToString(" and ")
        }
    }
}

val noticeFile = Regex("""(^|.*/)(LICEN[SC]E|NOTICE|COPYING)[^/]*""", RegexOption.IGNORE_CASE)

/** The notices in a jar, or in an AAR and its `classes.jar`. */
fun notices(stream: java.io.InputStream): List<String> = buildList {
    val zip = ZipInputStream(stream)
    while (true) {
        val entry = zip.nextEntry ?: break
        if (entry.name == "classes.jar") addAll(notices(zip))
        else if (!entry.isDirectory && !entry.name.endsWith(".class") && noticeFile.matches(entry.name)) add(zip.readBytes().decodeToString().replace("\r\n", "\n").trim('\n'))
    }
}

val thirdParty = tasks.register("thirdPartyNotices") {
    val output = layout.buildDirectory.file("third-party/third-party.txt")
    inputs.files(libraries.map { it.artifactFiles }).withPropertyName("libraries")
    inputs.file(rootProject.file("gradle/notices.gradle.kts"))
    inputs.file(rootProject.file("licenses/libraries.txt"))
    outputs.file(output)
    doLast {
        val artifacts = libraries.get().artifacts
            .associate { (it.id.componentIdentifier as ModuleComponentIdentifier).run { "$group:$module:$version" } to it.file }
        val byLicense = licenses(artifacts.keys).entries.groupBy({ it.value }, { it.key })
        // The Apache License is in a file of its own.
        val found = artifacts.toSortedMap().flatMap { (id, file) -> notices(file.inputStream()).filterNot { "Apache License" in it && it.length > 9000 }.map { it to id } }
            .groupBy({ it.first }, { it.second })
        val line = "-".repeat(78)
        output.get().asFile.writeText(buildString {
            appendLine("The libraries in this build, by license.").appendLine()
            byLicense.toSortedMap().forEach { (license, ids) ->
                appendLine(license)
                ids.sorted().forEach { appendLine(it) }
                appendLine()
            }
            appendLine(line).appendLine("The notices that come with them.")
            found.forEach { (text, ids) -> appendLine().appendLine(line).appendLine(ids.joinToString("\n")).appendLine().appendLine(text) }
            appendLine().appendLine(line).append(rootProject.file("licenses/libraries.txt").readText())
        })
    }
}

tasks.register<Sync>("licenseTexts") {
    from(rootProject.file("licenses")) { exclude("libraries.txt") }
    from(thirdParty)
    into(layout.buildDirectory.dir("licenses"))
}
