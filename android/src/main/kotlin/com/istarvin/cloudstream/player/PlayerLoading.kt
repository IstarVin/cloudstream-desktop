package com.istarvin.cloudstream.player

import android.os.Build
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import coil3.compose.AsyncImage
import com.istarvin.cloudstream.ui.Palette
import com.istarvin.cloudstream.ui.aspect
import com.istarvin.cloudstream.ui.imageRequest
import com.istarvin.cloudstream.ui.isLandscape
import com.istarvin.cloudstream.ui.rememberReducedMotion
import desktop.api.Details

/**
 * Whether this [episode] has had a picture on screen. Another of its links, a lost connection or buffering later on
 * don't take that back: the last picture is still there. [playing] counts too, for what never draws one.
 */
@Composable
internal fun rememberPictureShown(player: Player, episode: Any?, playing: Boolean): Boolean {
    var shown by remember(episode) { mutableStateOf(false) }
    DisposableEffect(player, episode) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() { shown = true }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    LaunchedEffect(episode, playing) { if (playing) shown = true }
    return shown || playing
}

/** What the player is waiting for, in words. */
@Composable
internal fun StatusMessage(text: String, modifier: Modifier = Modifier) {
    Text(
        text, color = Color.White,
        modifier = modifier.background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

/** What stands under the logo while loading: which [episode] this is and what is being waited for. */
internal data class LoadingWords(val episode: String?, val message: String?)

/** [value] while [live]; after that what it last was, for what is still fading out. */
@Composable
internal fun <T> keptWhile(live: Boolean, value: T): T {
    val last = remember { mutableStateOf(value) }
    if (!live) return last.value
    SideEffect { last.value = value }
    return value
}

/**
 * Stands over the player until an episode's first picture: the title's backdrop with its logo slowly growing and
 * shrinking, and the [words] under it. Without words it is the backdrop alone, for the controls to stand on. With the
 * system's animations off the logo keeps still, and a spinner stands under it.
 */
@Composable
internal fun LoadingScreen(details: Details, words: LoadingWords?) {
    val reduced = rememberReducedMotion()
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val logoWidth = min(maxWidth * 0.6f, 320.dp)
        Backdrop(details)
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)))
        if (words == null) return@BoxWithConstraints
        val scale = if (reduced) null else rememberInfiniteTransition(label = "loading")
            .animateFloat(1f, 1.04f, infiniteRepeatable(tween(2000, easing = EaseInOut), RepeatMode.Reverse), label = "logo")
        // The logo and what stands under it, centred together.
        Column(
            Modifier.align(Alignment.Center).padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                Modifier.padding(bottom = 6.dp).width(logoWidth)
                    // Room for the logo before it has loaded, so that nothing moves when it does.
                    .then(if (details.logo.isNullOrBlank()) Modifier else Modifier.height(100.dp))
                    .graphicsLayer {
                        val by = scale?.value ?: 1f
                        scaleX = by
                        scaleY = by
                    }
                    // The row that names the title for a screen reader makes way for this.
                    .clearAndSetSemantics { contentDescription = details.name },
                contentAlignment = Alignment.Center,
            ) { Logo(details) }
            words.episode?.let { Line(it) }
            if (reduced) CircularProgressIndicator(Modifier.padding(vertical = 6.dp), color = Palette.accent)
            words.message?.let { Line(it) }
        }
    }
}

/** A line under the logo. */
@Composable
private fun Line(text: String) {
    Text(text, color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
}

/** The backdrop, else the poster, out of focus unless it is a landscape one, else nothing: the next takes over from one that doesn't load. */
@Composable
private fun Backdrop(details: Details) {
    var failed by remember(details.url) { mutableIntStateOf(0) }
    var landscape by remember(details.url) { mutableStateOf(false) }
    val pictures = listOfNotNull(details.background?.takeIf { it.isNotBlank() }, details.poster?.takeIf { it.isNotBlank() })
    val picture = pictures.getOrNull(failed) ?: return
    val request = imageRequest(picture, details.posterHeaders) ?: return
    val soft = when {
        picture == details.background || landscape -> Modifier
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> Modifier.blur(40.dp)
        // Nothing to blur with: fainter, so that its edges don't compete with the logo.
        else -> Modifier.alpha(0.5f)
    }
    AsyncImage(
        request, null, Modifier.fillMaxSize().then(soft), contentScale = ContentScale.Crop,
        onSuccess = { landscape = isLandscape(it.result.image.aspect) }, onError = { failed++ },
    )
}

/** The logo, or the title while there is none, it loads, or it failed. */
@Composable
private fun Logo(details: Details) {
    var loaded by remember(details.logo) { mutableStateOf(false) }
    var failed by remember(details.logo) { mutableStateOf(false) }
    val request = imageRequest(details.logo)
    if (request != null && !failed) AsyncImage(
        request, null, Modifier.fillMaxSize().alpha(if (loaded) 1f else 0f), contentScale = ContentScale.Fit,
        onSuccess = { loaded = true }, onError = { failed = true },
    )
    if (request == null || failed || !loaded) Text(
        details.name, color = Palette.onImage, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
        // Not tightened: Android then misplaces a centred last line that is cut short, and its "…" is lost.
        style = MaterialTheme.typography.headlineLarge.copy(fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.sp),
    )
}
