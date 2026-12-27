package com.istarvin.cloudstream.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.istarvin.cloudstream.app
import com.istarvin.cloudstream.data.PlayerPrefs
import kotlin.math.roundToInt

@Composable
internal fun GeneralPage(vm: SettingsViewModel) {
    val app = LocalContext.current.app
    val device = deviceNoun()
    val name by app.cast.name.collectAsState()
    val receiver by app.cast.receiver.collectAsState()
    val connected by app.cast.connected.collectAsState()
    val choice by app.api.showNsfwChoice.collectAsState()
    val onDevice = LocalOnDevice.current
    SettingsPageFrame(SettingsPage.General.title) {
        // The server in the app has nothing to cast with.
        if (!onDevice) block {
            SettingsGroup(
                label = "Casting",
                note = if (connected) null else "Not connected to the server right now, so your other devices can't see this $device.",
            ) {
                row { TextRow("Name of this $device", name, help = "Your other devices show it when they pick where to play.") { app.cast.rename(it) } }
                row {
                    SwitchRow(
                        "Allow casting to this $device", receiver,
                        help = "Your other devices can play videos here, and control them, while the app is open.",
                    ) { app.cast.setReceiver(it) }
                }
            }
        }
        block {
            SettingsGroup(label = "Content") {
                row {
                    SwitchRow(
                        // Until this device chooses, it follows the server's default.
                        "Show NSFW providers", choice ?: (vm.settings as? Load.Ok)?.value?.showNsfw ?: false,
                        help = "When off, they are left out of Home, search and the plugin list here. NSFW titles are never added to history.",
                    ) { vm.setShowNsfw(it) }
                }
            }
        }
    }
}

private fun swipeSpanLabel(seconds: Int) = when {
    seconds == 0 -> "The whole video"
    seconds < 60 -> "$seconds seconds"
    seconds == 60 -> "1 minute"
    else -> "${seconds / 60} minutes"
}

@Composable
internal fun PlayerPage(vm: SettingsViewModel) {
    val tv = LocalTv.current
    val onDevice = LocalOnDevice.current
    val stored by vm.player.collectAsState()
    val p = stored ?: return
    fun update(change: (PlayerPrefs) -> PlayerPrefs) = vm.updatePlayer(change)
    SettingsPageFrame(SettingsPage.Player.title) {
        block {
            SettingsGroup(label = "Seeking") {
                row {
                    ChoiceRow(
                        if (tv) "Left and right on the remote" else "Double-tap seek", listOf(5, 10, 15, 30), p.seekStep, { "$it seconds" },
                        help = if (tv) "How far each press moves through the video." else null,
                    ) { v -> update { it.copy(seekStep = v) } }
                }
                if (!tv) row { SwitchRow("Swipe sideways to seek", p.swipeSeek, help = "Drag across the video to move through it.") { v -> update { it.copy(swipeSeek = v) } } }
                if (!tv) row {
                    ChoiceRow(
                        "Full-width swipe seeks", listOf(30, 60, 120, 180, 300, 600, 900, 1200, 0), p.swipeSeekSpan, ::swipeSpanLabel,
                        help = "Shorter swipes move less.", enabled = p.swipeSeek,
                    ) { v -> update { it.copy(swipeSeekSpan = v) } }
                }
            }
        }
        if (!tv) block {
            SettingsGroup(label = "While watching") {
                row { ChoiceRow("Speed while holding the video", listOf(1.5f, 2f, 3f), p.holdSpeed, ::speedLabel) { v -> update { it.copy(holdSpeed = v) } } }
                row { SwitchRow("Swipe for volume", p.volumeGesture, help = "Up and down on the right half of the video.") { v -> update { it.copy(volumeGesture = v) } } }
                row { SwitchRow("Swipe for brightness", p.brightnessGesture, help = "Up and down on the left half of the video.") { v -> update { it.copy(brightnessGesture = v) } } }
            }
        }
        block {
            SettingsGroup(label = "When you leave the app") {
                row { SwitchRow("Picture-in-picture", p.pictureInPicture, help = "Keeps the video playing in a small window.") { v -> update { it.copy(pictureInPicture = v) } } }
                if (!tv) row {
                    SwitchRow(
                        "Background playback", p.backgroundPlay,
                        help = "Keeps the sound going, also with the screen off. The notification controls it.",
                    ) { v -> update { it.copy(backgroundPlay = v) } }
                }
            }
        }
        block {
            SettingsGroup(label = "Streams") {
                row {
                    SwitchRow(
                        "Direct video links", p.directLinks,
                        help = "Streams straight from the video host when it can. " +
                            if (onDevice) "Other links still go through the app." else "Links that need the server still go through it.",
                    ) { v -> update { it.copy(directLinks = v) } }
                }
            }
        }
    }
}

@Composable
internal fun SubtitlesPage(vm: SettingsViewModel) {
    val stored by vm.player.collectAsState()
    val p = stored ?: return
    // Follows the slider while it moves; the setting is saved when it stops.
    var scale by remember(p.subtitleScale) { mutableFloatStateOf(p.subtitleScale) }
    SettingsPageFrame(SettingsPage.Subtitles.title) {
        block { SubtitlePreview(scale, p.subtitleBackground) }
        block {
            SettingsGroup(note = "Subtitles that bring their own styling (ASS) keep it.") {
                row { SubtitleSize(p, onPreview = { scale = it }) { v -> vm.updatePlayer { it.copy(subtitleScale = v) } } }
                row {
                    SwitchRow("Dark box behind the text", p.subtitleBackground, help = "Instead of an outline around the letters.") { v ->
                        vm.updatePlayer { it.copy(subtitleBackground = v) }
                    }
                }
            }
        }
    }
}

/** From light to dark behind the text, so that an outline and a box both show. The web's Subtitles page has the same picture. */
private val PreviewPicture = Brush.linearGradient(listOf(Color(0xFFC3CCDA), Color(0xFF2C313D)))

/** A stand-in for the video, with a line where subtitles sit, drawn like the caption style in `PlayerScreen`. */
@Composable
private fun SubtitlePreview(scale: Float, box: Boolean) {
    val style = TextStyle(
        color = Color.White, fontFamily = FontFamily.Default, fontSize = (16 * scale).sp, lineHeight = (24 * scale).sp,
        textAlign = TextAlign.Center, background = if (box) Color(0, 0, 0, 170) else Color.Unspecified,
    )
    val outline = with(LocalDensity.current) { Stroke(2.dp.toPx(), join = StrokeJoin.Round) }
    Box(
        Modifier.widthIn(max = if (LocalTv.current) 420.dp else 560.dp).fillMaxWidth().aspectRatio(16f / 7f).clip(MaterialTheme.shapes.medium)
            .background(PreviewPicture).padding(16.dp).clearAndSetSemantics { },
        contentAlignment = Alignment.BottomCenter,
    ) {
        val line = "This is how subtitles will look."
        if (!box) Text(line, style = style.copy(color = Color.Black, drawStyle = outline))
        Text(line, style = style)
    }
}

/** The subtitle size, saved when the slider is let go; [onPreview] follows it on the way. */
@Composable
internal fun SubtitleSize(player: PlayerPrefs, onPreview: (Float) -> Unit = {}, onChange: (Float) -> Unit) {
    var scale by remember(player.subtitleScale) { mutableFloatStateOf(player.subtitleScale) }
    val percent = (scale * 100).roundToInt()
    fun move(to: Float) { scale = to; onPreview(to) }
    Column(Modifier.fillMaxWidth().clip(LocalRowShape.current).background(cardColor()).rowDivider().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp)) {
        Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Text size", Modifier.weight(1f), style = rowTitleStyle())
            if (scale != 1f) TextButton(onClick = { move(1f); onChange(1f) }, modifier = Modifier.tvFocusIndicator()) { Text("Reset") }
            Text("$percent%", style = MaterialTheme.typography.bodyMedium.merge(TabularNumbers), color = Palette.muted, modifier = Modifier.padding(start = 8.dp))
        }
        Slider(
            value = scale,
            onValueChange = { move((it * 20).roundToInt() / 20f) },
            onValueChangeFinished = { onChange(scale) },
            valueRange = 0.6f..2f,
            steps = 27,
            // 27 dots would only clutter the track.
            colors = SliderDefaults.colors(activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent),
            modifier = Modifier.semantics { contentDescription = "Subtitle size"; stateDescription = "$percent percent" }.tvSliderNavigation().tvFocusIndicator(),
        )
    }
}
