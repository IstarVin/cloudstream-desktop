package com.istarvin.cloudstream.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.istarvin.cloudstream.update.NoteBlock
import com.istarvin.cloudstream.update.ReleaseNotes
import com.istarvin.cloudstream.update.parseNotes

/** A version in the changelog, which opens to show what changed in it. */
@Composable
internal fun ReleaseNotesRow(notes: ReleaseNotes, detail: String?, detailTone: Tone, open: Boolean, onToggle: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(LocalRowShape.current).background(cardColor()).rowDivider()) {
        // The hairline goes under the notes, not between them and their heading.
        JoinedRowHead {
            SettingRow(
                "Version ${notes.version}", Modifier.semantics { stateDescription = if (open) "Expanded" else "Collapsed" },
                help = detail, helpTone = detailTone, onClick = onToggle,
            ) { Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, Modifier.size(20.dp), tint = Palette.muted) }
        }
        if (open) ReleaseNotesText(notes.text, Modifier.padding(start = 16.dp - notesInset(), end = 16.dp - notesInset(), bottom = 12.dp))
    }
}

/** Room for the focus outline around each line of the notes, which only a remote needs. */
@Composable
internal fun notesInset() = if (LocalTv.current) 4.dp else 0.dp

/** Release notes, formatted. */
@Composable
internal fun ReleaseNotesText(markdown: String, modifier: Modifier = Modifier) {
    val blocks = remember(markdown) { parseNotes(markdown) }
    val inset = notesInset()
    Column(modifier.fillMaxWidth()) {
        blocks.forEachIndexed { i, block ->
            val style = MaterialTheme.typography.bodyMedium
            // A remote only scrolls to what takes focus.
            val line = (if (LocalTv.current) Modifier.tvFocusIndicator().focusable() else Modifier)
                .fillMaxWidth().padding(horizontal = inset, vertical = 4.dp)
            when (block) {
                is NoteBlock.Heading -> Text(
                    noteText(block.text), style = MaterialTheme.typography.titleSmall, color = Palette.muted,
                    modifier = Modifier.padding(start = inset, end = inset, top = if (i == 0) 0.dp else 12.dp, bottom = 4.dp).semantics { heading() },
                )
                is NoteBlock.Item -> Row(line.semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("•", style = style, color = Palette.muted)
                    Text(noteText(block.text), style = style, modifier = Modifier.weight(1f))
                }
                is NoteBlock.Paragraph -> Text(noteText(block.text), style = style, modifier = line)
            }
        }
    }
}

private val Inline = Regex("\\*\\*(.+?)\\*\\*|`(.+?)`|\\[(.+?)]\\(.+?\\)")

/** Bold and code spans. Of a link only its words are kept: a TV has nowhere to open it. */
internal fun noteText(markdown: String): AnnotatedString = buildAnnotatedString {
    var from = 0
    for (match in Inline.findAll(markdown)) {
        append(markdown.substring(from, match.range.first))
        val (bold, code, link) = match.destructured
        when {
            bold.isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(noteText(bold)) }
            code.isNotEmpty() -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(code) }
            else -> append(noteText(link))
        }
        from = match.range.last + 1
    }
    append(markdown.substring(from))
}
