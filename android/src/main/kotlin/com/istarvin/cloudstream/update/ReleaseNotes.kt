package com.istarvin.cloudstream.update

/** What changed in a version, in the Markdown of `release-notes/`. */
internal data class ReleaseNotes(val version: String, val text: String)

/** Newest first. [bundled] ones win over [published] ones of the same version. Like updates, stable versions only. */
internal fun changelog(bundled: List<ReleaseNotes>, published: List<ReleaseNotes>): List<ReleaseNotes> =
    (bundled + published).filter { versionParts(it.version) != null && it.text.isNotBlank() }
        .distinctBy { it.version }
        .sortedWith { a, b -> compareVersions(b.version, a.version) }

/** The notes of every release that updating from [installed] brings, not only the newest one's. */
internal fun notesSince(installed: String, releases: List<AndroidRelease>): List<ReleaseNotes> = changelog(
    emptyList(),
    releases.filter { it.isStableAndroid() && it.apk() != null && compareVersions(it.version, installed) > 0 }
        .map { ReleaseNotes(it.version, it.body.orEmpty()) },
)

internal sealed interface NoteBlock {
    val text: String

    data class Heading(override val text: String) : NoteBlock
    data class Item(override val text: String) : NoteBlock
    data class Paragraph(override val text: String) : NoteBlock
}

private val HeadingLine = Regex("^(#{1,6})\\s+(.*)$")
private val ItemLine = Regex("^(?:[-*+]|\\d+[.)])\\s+(.*)$")

/** The Markdown that release notes use: headings, lists and paragraphs. The title is left out, since the version is shown anyway. */
internal fun parseNotes(markdown: String): List<NoteBlock> {
    val blocks = mutableListOf<NoteBlock>()
    // Whether the next line of plain text still belongs to the last block.
    var continues = false
    for (line in markdown.lines().map(String::trim)) {
        val heading = HeadingLine.matchEntire(line)
        val item = ItemLine.matchEntire(line)
        val last = blocks.lastOrNull()
        when {
            line.isEmpty() -> continues = false
            heading != null -> {
                if (heading.groupValues[1].length > 1) blocks += NoteBlock.Heading(heading.groupValues[2])
                continues = false
            }
            item != null -> { blocks += NoteBlock.Item(item.groupValues[1]); continues = true }
            continues && last is NoteBlock.Item -> blocks[blocks.lastIndex] = NoteBlock.Item("${last.text} $line")
            continues && last is NoteBlock.Paragraph -> blocks[blocks.lastIndex] = NoteBlock.Paragraph("${last.text} $line")
            else -> { blocks += NoteBlock.Paragraph(line); continues = true }
        }
    }
    return blocks
}
