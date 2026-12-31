package com.istarvin.cloudstream.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.istarvin.cloudstream.ui.ChosenFill
import com.istarvin.cloudstream.ui.FirstPicture
import com.istarvin.cloudstream.ui.LocalTv
import com.istarvin.cloudstream.ui.Lucide
import com.istarvin.cloudstream.ui.Palette
import com.istarvin.cloudstream.ui.SeasonPicker
import com.istarvin.cloudstream.ui.episodeFacts
import com.istarvin.cloudstream.ui.episodeLeft
import com.istarvin.cloudstream.ui.episodeName
import com.istarvin.cloudstream.ui.episodeNumber
import com.istarvin.cloudstream.ui.seasonName
import com.istarvin.cloudstream.ui.tvFocusIndicator
import com.istarvin.cloudstream.ui.watchState
import desktop.api.Details
import desktop.api.Episode

private val RowShape = RoundedCornerShape(14.dp)

/** The title's episodes, a season at a time, opened at the one that is playing. */
@Composable
fun EpisodesPanel(vm: PlayerViewModel, s: Session, onDismiss: () -> Unit) {
    val item = s.item ?: return
    val episodes = item.episodes
    val seasons = remember(episodes) { episodes.map { it.season }.distinct() }
    // The one picked here; until then the playing episode's, which moves on with it.
    var picked by rememberSaveable { mutableStateOf<Int?>(null) }
    val season = if (picked in seasons) picked else item.episode?.season
    val shown = remember(episodes, season) { episodes.withIndex().filter { it.value.season == season } }
    // A season without a single picture has its numbers where the pictures would be.
    val pictured = shown.any { !it.value.poster.isNullOrBlank() }
    val watched = shown.count { it.value.progress?.watched == true }
    val count = if (watched > 0) "$watched of ${shown.size} watched" else "${shown.size} ${if (shown.size == 1) "episode" else "episodes"}"
    val current = remember { FocusRequester() }
    SidePanel(onDismiss, widthFraction = 0.5f, maxPanelWidth = 440.dp, initialFocus = current) {
        PanelTitle("Episodes", Modifier.padding(bottom = 6.dp), onDismiss = onDismiss) {
            if (seasons.size > 1) Box(Modifier.widthIn(max = 200.dp)) {
                SeasonPicker(seasons.map { it to seasonName(item.details, it) }, season) { picked = it }
            } else Text(count, Modifier.padding(end = 8.dp), style = MaterialTheme.typography.bodySmall, color = Palette.muted, maxLines = 1)
        }
        // A list of its own for each season, so that another one starts at its top.
        key(season) {
            val playing = shown.indexOfFirst { it.index == item.index }
            LazyColumn(state = rememberListAt(playing)) {
                items(shown.size) { row ->
                    val (i, e) = shown[row]
                    EpisodeChoice(
                        e, i, item.details, pictured, playing = i == item.index,
                        modifier = if (i == item.index) Modifier.focusRequester(current) else Modifier,
                    ) {
                        vm.episode(i)
                        onDismiss()
                    }
                }
            }
        }
    }
}

/** An episode: its picture, what it is called, how long it is and what it is about. */
@Composable
private fun EpisodeChoice(e: Episode, index: Int, d: Details, pictured: Boolean, playing: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val p = e.progress
    val watched = p?.watched == true
    val number = episodeNumber(e, index)
    val played = p?.takeIf { !it.watched && it.duration > 0 && it.position > 0 }?.let { (it.position / it.duration).toFloat().coerceIn(0f, 1f) }
    val date = episodeFacts(e.copy(runtime = null)).firstOrNull()
    val meta = (listOfNotNull("Watched".takeIf { watched }, episodeLeft(e).takeIf { !playing }) + episodeFacts(e.copy(date = null)) +
        listOfNotNull(date?.let { if ((e.date ?: 0) > System.currentTimeMillis()) "Airs $it" else it })).joinToString(" · ")
    val window = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.let { it.width.toDp() to it.height.toDp() } }
    // Narrower where the panel is the width of a phone held upright.
    val narrow = window.first < 440.dp
    // The one being watched has room to say what it is about, except on a TV and in a low window.
    val lines = if (playing && !LocalTv.current && window.second >= 480.dp) 4 else 2
    val small = MaterialTheme.typography.bodySmall
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).then(modifier).clip(RowShape).tvFocusIndicator(RowShape)
            .background(if (playing) ChosenFill else Color.Transparent)
            .clickable(onClickLabel = "Play episode $number", onClick = onClick)
            .semantics {
                selected = playing
                stateDescription = watchState(p)
            }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (pictured) Box(
            Modifier.width(if (narrow) 104.dp else 136.dp).aspectRatio(16f / 9f).clip(MaterialTheme.shapes.small)
                .background(if (playing) Palette.surface3 else Palette.surface2),
        ) {
            val numberAlone: @Composable () -> Unit = {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("$number", style = MaterialTheme.typography.titleLarge, color = Palette.muted)
                }
            }
            val cover = e.poster?.takeIf { it.isNotBlank() }
            if (cover == null) numberAlone() else {
                Box(Modifier.matchParentSize().alpha(if (watched) 0.55f else 1f)) { FirstPicture(listOf(cover), d.posterHeaders, numberAlone) }
                Text(
                    "$number", Modifier.align(Alignment.BottomStart).padding(start = 6.dp, bottom = 8.dp)
                        .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 1.dp).clearAndSetSemantics { },
                    style = MaterialTheme.typography.labelSmall, color = Palette.onImage,
                )
            }
            if (watched) Icon(
                Lucide.Watched, null, Modifier.align(Alignment.TopEnd).padding(4.dp).background(Color.Black.copy(alpha = 0.6f), CircleShape).padding(2.dp).size(16.dp),
                tint = Palette.onImage,
            )
            // Over the picture, which would hide it underneath.
            if (playing) Box(Modifier.matchParentSize().border(2.dp, Palette.accent, MaterialTheme.shapes.small))
            if (played != null) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp).background(Color.White.copy(alpha = 0.3f))) {
                Box(Modifier.fillMaxWidth(played).height(3.dp).background(Palette.accent))
            }
        } else Text(
            "$number", Modifier.widthIn(min = 32.dp).clearAndSetSemantics { }, style = MaterialTheme.typography.titleLarge,
            color = if (playing) Palette.accent else Palette.muted, textAlign = TextAlign.Center, maxLines = 1,
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                episodeName(e, index), style = MaterialTheme.typography.titleSmall, color = if (watched) Palette.muted else Palette.text,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (playing || meta.isNotEmpty()) Text(
                buildAnnotatedString {
                    if (playing) withStyle(SpanStyle(color = Palette.accent, fontWeight = FontWeight.SemiBold)) { append("Playing") }
                    if (playing && meta.isNotEmpty()) append(" · ")
                    append(meta)
                },
                style = small, color = Palette.muted, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            e.description?.takeIf { it.isNotBlank() }?.let {
                Text(it.trim(), style = small, color = Palette.muted, maxLines = lines, overflow = TextOverflow.Ellipsis)
            }
            if (!pictured && played != null) Box(Modifier.width(120.dp).height(3.dp).clip(CircleShape).background(Palette.accentSoft)) {
                Box(Modifier.fillMaxWidth(played).height(3.dp).background(Palette.accent))
            }
        }
    }
}
