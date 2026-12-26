package com.istarvin.cloudstream.ui

import android.content.res.AssetManager
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The texts in `assets/licenses`, in the order they are shown. The build puts most of them there, see `gradle/notices.gradle.kts`. */
private val texts = listOf(
    "NOTICE" to "License", "third-party" to "Libraries in this app",
    "inter-OFL" to "Inter typeface", "lucide-ISC" to "Lucide icons",
    "GPL-3.0" to "GNU General Public License 3.0", "LGPL-2.1" to "GNU Lesser General Public License 2.1",
    "Apache-2.0" to "Apache License 2.0", "MPL-2.0" to "Mozilla Public License 2.0", "MIT" to "MIT License",
)

internal class Passage(val text: String, val heading: Boolean = false)

/** All of them, one below the other. */
private fun read(assets: AssetManager): List<Passage> = texts.flatMap { (file, title) ->
    listOf(Passage(title, heading = true)) + passages(assets.open("licenses/$file.txt").bufferedReader().use { it.readText() })
}

/** [text] cut at its empty lines, so that the list only lays out what is on screen, and a remote can go through it bit by bit. */
internal fun passages(text: String): List<Passage> = text.split(Regex("\n\\s*\n")).filter { it.isNotBlank() }.flatMap { block ->
    val lines = mutableListOf<String>()
    var wrapped = false
    for (line in block.trimEnd().trimIndent().lines()) {
        // Lines were broken for a screen 80 characters wide.
        if (wrapped && !line.startsWith(' ')) lines[lines.lastIndex] += " $line" else lines += line
        wrapped = line.length > 55 && ' ' in line.trim()
    }
    lines.chunked(12).map { Passage(it.joinToString("\n")) }
}

@Composable
internal fun LicensesGroup() {
    var shown by rememberSaveable { mutableStateOf<String?>(null) }
    SettingsGroup(label = "Licenses") {
        for (title in texts.take(2).map { it.second }) row { LinkRow(title) { shown = title } }
    }
    shown?.let { LicensesSheet(it) { shown = null } }
}

/** Every license, one below the other, starting at the one with the title [from]. */
@Composable
private fun LicensesSheet(from: String, onDismiss: () -> Unit) {
    val assets = LocalContext.current.assets
    val tv = LocalTv.current
    val passages by produceState<List<Passage>?>(null) { value = withContext(Dispatchers.IO) { read(assets) } }
    AdaptiveSheet(onDismiss) {
        val all = passages ?: return@AdaptiveSheet Loading()
        LazyColumn(
            state = rememberLazyListState(all.indexOfFirst { it.heading && it.text == from }.coerceAtLeast(0)),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = if (tv) 24.dp else 0.dp, bottom = 24.dp),
        ) {
            items(all) { p ->
                // The remote scrolls by moving the focus.
                val base = (if (tv) Modifier.tvFocusIndicator().focusable() else Modifier).fillMaxWidth()
                if (p.heading) Text(p.text, style = MaterialTheme.typography.titleLarge, modifier = base.padding(vertical = 12.dp).semantics { heading() })
                else Text(p.text, style = MaterialTheme.typography.bodySmall, color = Palette.muted, modifier = base.padding(vertical = 6.dp))
            }
        }
    }
}
