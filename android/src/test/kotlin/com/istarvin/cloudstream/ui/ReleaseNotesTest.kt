package com.istarvin.cloudstream.ui

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.istarvin.cloudstream.update.AndroidRelease
import com.istarvin.cloudstream.update.NoteBlock.Heading
import com.istarvin.cloudstream.update.NoteBlock.Item
import com.istarvin.cloudstream.update.NoteBlock.Paragraph
import com.istarvin.cloudstream.update.ReleaseAsset
import com.istarvin.cloudstream.update.ReleaseNotes
import com.istarvin.cloudstream.update.changelog
import com.istarvin.cloudstream.update.notesSince
import com.istarvin.cloudstream.update.parseNotes
import org.junit.Assert.assertEquals
import org.junit.Test

class ReleaseNotesTest {
    private fun release(version: String, body: String? = "Notes $version") = AndroidRelease(
        "android-v$version", body, assets = listOf(ReleaseAsset("cloudstream-android-$version.apk", "https://example.com", 1)),
    )

    @Test fun readsHeadingsListsAndWrappedLinesAndDropsTheTitle() {
        assertEquals(
            listOf(Paragraph("Requires server 0.0.8 or newer."), Heading("Added"), Item("First, on two lines."), Item("Second"), Paragraph("After")),
            parseNotes("# Android 0.0.10\r\n\r\nRequires server 0.0.8\r\nor newer.\r\n\r\n## Added\r\n\r\n- First, on\r\n  two lines.\r\n* Second\r\n\r\nAfter\r\n"),
        )
    }

    @Test fun listsVersionsNewestFirstWithoutRepeats() {
        val bundled = listOf("0.0.10", "0.0.9", "0.0.11-beta.1").map { ReleaseNotes(it, "bundled") }
        val published = listOf(ReleaseNotes("0.0.12", "published"), ReleaseNotes("0.0.10", "published"), ReleaseNotes("0.0.11", " "))
        assertEquals(
            listOf(ReleaseNotes("0.0.12", "published"), ReleaseNotes("0.0.10", "bundled"), ReleaseNotes("0.0.9", "bundled")),
            changelog(bundled, published),
        )
    }

    @Test fun anUpdateBringsTheNotesOfEveryVersionItSkips() {
        val releases = listOf(
            release("0.0.9"), release("0.0.10"), release("0.0.12"), release("0.0.11"), release("0.0.13", body = null),
            release("0.0.14").copy(draft = true), release("9.0.0").copy(tag = "server-v9.0.0"),
        )
        assertEquals(listOf("0.0.12", "0.0.11"), notesSince("0.0.10", releases).map { it.version })
    }

    @Test fun formatsBoldCodeAndLinks() {
        val text = noteText("**Update `x265` now** with `Range`, see [the docs](https://example.com)")
        assertEquals("Update x265 now with Range, see the docs", text.text)
        fun spans(match: (androidx.compose.ui.text.SpanStyle) -> Boolean) =
            text.spanStyles.filter { match(it.item) }.map { text.text.substring(it.start, it.end) }
        assertEquals(listOf("Update x265 now"), spans { it.fontWeight == FontWeight.SemiBold })
        assertEquals(listOf("x265", "Range"), spans { it.fontFamily == FontFamily.Monospace }.sortedByDescending { it == "x265" })
    }
}
