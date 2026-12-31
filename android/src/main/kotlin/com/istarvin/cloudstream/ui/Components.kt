package com.istarvin.cloudstream.ui

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import com.istarvin.cloudstream.app
import com.istarvin.cloudstream.data.ApiException
import com.istarvin.cloudstream.data.ThisDeviceException
import java.io.IOException
import java.net.SocketTimeoutException

fun formatTime(seconds: Double): String {
    if (seconds.isNaN() || seconds < 0) return "0:00"
    val s = seconds.toLong()
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

/** "18 min left" for something part-watched; null when there's nothing meaningful to say. */
fun remainingLabel(position: Double, duration: Double): String? {
    if (duration <= 0 || position < 0 || position >= duration) return null
    val minutes = Math.ceil((duration - position) / 60).toInt()
    return if (minutes >= 60) "${minutes / 60} h ${minutes % 60} min left" else "$minutes min left"
}

/** A poster URL: server-relative ones (proxied images) resolve against the paired server. */
@Composable
fun imageRequest(url: String?, headers: Map<String, String>? = null): ImageRequest? {
    val context = LocalContext.current
    return if (url.isNullOrBlank()) null else pictureRequest(context, url, headers)
}

/** The same for a picture loaded outside of what is drawn. */
internal fun pictureRequest(context: Context, url: String, headers: Map<String, String>?): ImageRequest? {
    val resolved = runCatching { context.app.api.resolve(url) }.getOrNull() ?: return null
    return ImageRequest.Builder(context).data(resolved).apply {
        if (!headers.isNullOrEmpty()) httpHeaders(NetworkHeaders.Builder().apply { headers.forEach { (k, v) -> set(k, v) } }.build())
    }.build()
}

@Composable
fun Poster(
    title: String,
    poster: String?,
    modifier: Modifier = Modifier,
    headers: Map<String, String>? = null,
    subtitle: String? = null,
    progress: Float? = null,
    /** The release's quality as the source names it, marked on the picture. */
    quality: String? = null,
    width: Dp? = LocalCatalogLayout.current.posterWidth,
    /** Width over height: landscape rows are 16:9. */
    aspect: Float = LocalCatalogLayout.current.posterAspect,
    /** Room for the text lines, so a shelf keeps its height while it scrolls. */
    reserveTextSpace: Boolean = false,
    /** The bookmark list the title is in, for the mark on its picture. */
    savedIn: String? = null,
    /** What to try in turn, where there is more to show than the [poster]. */
    pictures: List<String> = listOfNotNull(poster),
    /** How far the [subtitle] may wrap. A shelf keeps to one line, and its height with it. */
    subtitleLines: Int = 1,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val sizing = if (width != null) Modifier.width(width) else Modifier.fillMaxWidth()
    Column(
        modifier.then(sizing).clip(MaterialTheme.shapes.medium)
            .tvFocusIndicator(shape = MaterialTheme.shapes.medium).onFocusChanged { focused = it.isFocused }
            .clickable(role = Role.Button, onClickLabel = "Open $title", onClick = onClick)
            .semantics(mergeDescendants = true) {
                progress?.takeIf { it.isFinite() }?.let { stateDescription = "${(it.coerceIn(0f, 1f) * 100).toInt()}% watched" }
            }
            .padding(CardInset),
    ) {
        Artwork(
            title, pictures, Modifier.fillMaxWidth().aspectRatio(aspect), headers, progress, quality,
            bordered = false, missing = { MissingTitle(title) },
        ) {
            if (savedIn != null) SavedBadge(completed = savedIn == "completed", Modifier.align(Alignment.TopEnd).padding(6.dp))
        }
        val titleStyle = MaterialTheme.typography.titleSmall
        val subtitleStyle = MaterialTheme.typography.bodySmall
        // A line each.
        val reserved = if (reserveTextSpace) with(LocalDensity.current) {
            titleStyle.lineHeight.toDp() + subtitleStyle.lineHeight.toDp()
        } else 0.dp
        Column(Modifier.padding(top = 6.dp).heightIn(min = reserved)) {
            Text(title, if (focused) Modifier.runsWhileFocused() else Modifier, style = titleStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = subtitleStyle, color = Palette.muted, maxLines = subtitleLines, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** On a TV a name too long for its line runs through while the remote is on it. Not with the system's animations off. */
@Composable
private fun Modifier.runsWhileFocused(): Modifier =
    if (LocalTv.current && !rememberReducedMotion()) basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 1000) else this

/** The best of [pictures] that loads, filling its box: the next one takes over from one that doesn't. [missing] stands in for them all. */
@Composable
internal fun FirstPicture(pictures: List<String>, headers: Map<String, String>? = null, missing: @Composable () -> Unit) {
    var at by remember(pictures) { mutableIntStateOf(0) }
    val request = imageRequest(pictures.getOrNull(at), headers)
    if (request == null) return missing()
    AsyncImage(
        request, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
        onError = { at++ },
    )
}

/** A title's picture with its progress and quality over it; [missing] stands in when there is none or it doesn't load. */
@Composable
internal fun Artwork(
    title: String,
    pictures: List<String>,
    modifier: Modifier,
    headers: Map<String, String>? = null,
    progress: Float? = null,
    quality: String? = null,
    bordered: Boolean = true,
    missing: @Composable () -> Unit = { Initials(title) },
    overlay: @Composable BoxScope.() -> Unit = {},
) {
    Box(
        modifier.clip(MaterialTheme.shapes.medium).background(Palette.surface2)
            .then(if (bordered) Modifier.border(BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), MaterialTheme.shapes.medium) else Modifier),
    ) {
        FirstPicture(pictures, headers, missing)
        if (quality != null) QualityMark(qualityBadge(quality), Modifier.align(Alignment.TopStart).padding(6.dp))
        overlay()
        if (progress != null && progress > 0f) {
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color.Black.copy(alpha = 0.5f))) {
                Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).height(4.dp).background(Palette.accent))
            }
        }
    }
}

@Composable
private fun QualityMark(badge: QualityBadge, modifier: Modifier) {
    val (ground, ink) = when (badge.tier) {
        QualityTier.Top -> Palette.onImage to Palette.accentInk
        QualityTier.Poor -> Palette.warning to Palette.accentInk
        QualityTier.Standard -> Color.Black.copy(alpha = 0.72f) to Palette.onImage
    }
    Text(
        badge.label,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Bold,
        color = ink,
        modifier = modifier.background(ground, MaterialTheme.shapes.extraSmall).padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
private fun Initials(title: String) {
    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        val initials = title.split(' ').filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1).uppercase() }
        Text(initials, style = MaterialTheme.typography.headlineSmall, color = Palette.muted, fontWeight = FontWeight.Bold)
    }
}

/** A poster without a picture says what it is. A screen reader has the name under it, so it isn't read twice. */
@Composable
private fun MissingTitle(title: String) {
    Box(Modifier.fillMaxSize().padding(14.dp).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        // At a phone's width a long word may not fit.
        Text(title, style = MaterialTheme.typography.titleSmall.copy(hyphens = Hyphens.Auto), color = Palette.muted, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun SavedBadge(completed: Boolean, modifier: Modifier) {
    Box(modifier.size(20.dp).background(Palette.onImage, CircleShape), contentAlignment = Alignment.Center) {
        Icon(
            if (completed) Lucide.CheckBold else Lucide.BookmarkFilled,
            if (completed) "Completed" else "In your library",
            Modifier.size(12.dp), tint = Color.Black,
        )
    }
}

@Composable
fun Loading(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

@Composable
fun ErrorBox(message: String, modifier: Modifier = Modifier, onRetry: (() -> Unit)? = null) {
    Column(
        modifier.fillMaxWidth().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val offline = message == UNREACHABLE
        Icon(if (offline) Lucide.CloudOff else Lucide.CircleAlert, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(28.dp))
        Text(
            if (offline) "Can't reach the server" else "Something went wrong",
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 440.dp))
        if (onRetry != null) Button(shape = MaterialTheme.shapes.control, onClick = onRetry, modifier = Modifier.tvFocusIndicator()) { Text("Try again") }
        if (offline) UseThisDevice()
    }
}

/** The way on while a desktop can't be reached: the server in the app itself. */
@Composable
internal fun UseThisDevice() {
    val use = LocalUseThisDevice.current ?: return
    OutlinedButton(shape = MaterialTheme.shapes.control, onClick = use, modifier = Modifier.tvFocusIndicator()) { Text("Use this ${deviceNoun()} instead") }
}

/**
 * Something from a source or the server didn't load, as the web UI says it: plain words and a way on, with its own message
 * behind "Details". [block] stands in for a whole page or list rather than one row of it. While [busy] the button stays
 * where it is, so a remote keeps its focus, and ignores presses.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LoadError(
    title: String,
    message: String?,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    block: Boolean = true,
    busy: Boolean = false,
    /** Offers another source. */
    onChange: (() -> Unit)? = null,
) {
    val offline = message == UNREACHABLE
    var details by rememberSaveable { mutableStateOf(false) }
    val align = if (block) Alignment.CenterHorizontally else Alignment.Start
    val textAlign = if (block) TextAlign.Center else TextAlign.Start
    Column(
        modifier.fillMaxWidth().then(if (block) Modifier.padding(horizontal = 24.dp, vertical = 24.dp) else Modifier),
        horizontalAlignment = align,
        verticalArrangement = Arrangement.spacedBy(if (block) 12.dp else 4.dp),
    ) {
        if (block) Icon(if (offline) Lucide.CloudOff else Lucide.CircleAlert, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(32.dp))
        Text(
            if (offline) "Can't reach the server" else title,
            style = if (block) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
            color = if (block) Palette.text else Palette.muted,
            textAlign = textAlign,
            modifier = Modifier.semantics { if (block) heading(); liveRegion = LiveRegionMode.Polite },
        )
        if (offline) Text(UNREACHABLE, style = MaterialTheme.typography.bodyMedium, color = Palette.muted, textAlign = textAlign, modifier = Modifier.widthIn(max = 440.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, align), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val label = if (busy) "Trying again…" else "Try again"
            if (block) Button(shape = MaterialTheme.shapes.control, onClick = { if (!busy) onRetry() }, modifier = Modifier.tvFocusIndicator(onAccent = true)) { Text(label) }
            else OutlinedButton(shape = MaterialTheme.shapes.control, onClick = { if (!busy) onRetry() }, modifier = Modifier.tvFocusIndicator()) { Text(label) }
            if (onChange != null) OutlinedButton(shape = MaterialTheme.shapes.control, onClick = onChange, modifier = Modifier.tvFocusIndicator()) { Text("Change source") }
            if (offline && block) UseThisDevice()
            if (!offline && !message.isNullOrBlank()) TextButton(
                shape = MaterialTheme.shapes.control,
                onClick = { details = !details },
                colors = ButtonDefaults.textButtonColors(contentColor = Palette.muted),
                modifier = Modifier.tvFocusIndicator().semantics { stateDescription = if (details) "Shown" else "Hidden" },
            ) { Text("Details") }
        }
        if (details && !offline && !message.isNullOrBlank()) Text(
            message, style = MaterialTheme.typography.bodySmall, color = Palette.muted, textAlign = textAlign,
            maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 440.dp),
        )
    }
}

/**
 * The name under an icon where several share the width equally: the tabs, and the actions for ticked downloads. It grows
 * with the font size only as far as there is room, because past that a larger font just cuts the name off.
 */
@Composable
internal fun BarLabel(text: String, color: Color, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.15f))) {
        Text(text, modifier, color, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.titleLarge, modifier = modifier.semantics { heading() })
}

/** Shared page hierarchy, with native action targets and text that follows the system font scale. */
@Composable
fun ScreenHeading(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    /** Zero inside a list that already pads its sides. */
    gutter: Dp = Gutter,
    bottom: Dp? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val layout = LocalCatalogLayout.current
    Row(
        modifier.fillMaxWidth().padding(
            start = gutter, end = gutter,
            top = if (layout.short) 12.dp else if (layout.expanded) 40.dp else 24.dp, bottom = bottom ?: if (layout.short) 12.dp else 24.dp,
        ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.run { if (layout.short) headlineSmall else headlineLarge },
                modifier = Modifier.semantics { heading() },
            )
            if (subtitle != null && !layout.short) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Palette.muted)
        }
        actions()
    }
}

@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(32.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() })
        Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 360.dp))
        if (actionLabel != null && onAction != null) TextButton(onClick = onAction, modifier = Modifier.tvFocusIndicator()) { Text(actionLabel) }
    }
}

/**
 * A card's own padding, which a press and the remote's focus ring go around. Rows and grids of cards start that much
 * before the gutter, so the artwork lines up with the headings.
 */
internal val CardInset: Dp
    @Composable @ReadOnlyComposable get() = LocalCatalogLayout.current.cardInset

/** A row of [Poster] cards. On a TV it leaves the screen at both edges, passing under the rail. */
@Composable
internal fun Shelf(modifier: Modifier = Modifier, state: LazyListState = rememberLazyListState(), content: LazyListScope.() -> Unit) {
    LazyRow(
        modifier.underRail(), state,
        contentPadding = PaddingValues(start = LocalRailSpace.current + Gutter - CardInset, end = Gutter - CardInset),
        horizontalArrangement = Arrangement.spacedBy(LocalCatalogLayout.current.cardSpacing),
        content = content,
    )
}

/** A shelf's name and what sits at its end, 10 above the artwork and 24 under the shelf before. */
@Composable
internal fun ShelfHeading(content: @Composable RowScope.() -> Unit) {
    // The cards' own inset and the line's height make up the rest of both distances.
    val modifier = Modifier.fillMaxWidth()
        .padding(start = Gutter, end = Gutter, top = 20.dp - CardInset, bottom = (6.dp - CardInset).coerceAtLeast(0.dp)).heightIn(min = 32.dp)
    Row(modifier, verticalAlignment = Alignment.CenterVertically, content = content)
}

/** The gutter every top-level screen shares. */
val Gutter: Dp
    @Composable @ReadOnlyComposable get() = LocalCatalogLayout.current.gutter

/** Based on the content pane's available width, including split-window and rail layouts. */
data class CatalogLayout(
    val expanded: Boolean = false,
    val television: Boolean = false,
    /** A phone on its side: headings give their height to the content. */
    val short: Boolean = false,
    /** The pane's width, which sets the side padding of touch screens. */
    val width: Dp = 0.dp,
) {
    val gutter: Dp get() = when {
        // Some TVs still cut off the picture's edges.
        television -> 40.dp
        width >= 1440.dp -> 32.dp
        width >= 1024.dp -> 28.dp
        width >= 768.dp -> 24.dp
        else -> 16.dp
    }
    /** See [CardInset]. On touch screens two of them are the 10 between artworks. */
    val cardInset: Dp get() = if (television) 8.dp else 5.dp
    // A card's width includes its inset on both sides.
    // A TV is wide but low: between the two, so that a shelf fits under what stands above it.
    val posterWidth: Dp get() = (if (television) 140.dp else if (expanded) 160.dp else 126.dp) + cardInset * 2
    val landscapeWidth: Dp get() = (if (television) 272.dp else if (expanded) 304.dp else 248.dp) + cardInset * 2
    val posterAspect: Float get() = 0.675f
    /** The narrowest a grid's column may be; a phone 360 wide still gets three. */
    val gridMinWidth: Dp get() = when {
        television || expanded -> 156.dp
        width >= 600.dp -> 136.dp
        else -> 112.dp
    }
    /** The same for a grid of landscape cards: two across on a phone, three on a TV. */
    val landscapeGridMinWidth: Dp get() = (if (television) 240.dp else if (expanded) 272.dp else if (width >= 600.dp) 240.dp else 136.dp) + cardInset * 2
    /** Between cards, which already keep their artwork apart by their inset. */
    val cardSpacing: Dp get() = 0.dp
}

val LocalCatalogLayout = staticCompositionLocalOf { CatalogLayout() }

/** Loading, loaded or failed, for screens that fetch one thing. */
sealed interface Load<out T> {
    data object Loading : Load<Nothing>
    data class Ok<T>(val value: T) : Load<T>
    data class Failed(val message: String) : Load<Nothing>
}

const val UNREACHABLE = "Check that the server is running and that this device can connect to it."

/** What to tell the person: network failures name the likely cause instead of an OkHttp socket message. */
fun Throwable.userMessage(): String = when (this) {
    is ApiException -> message.orEmpty()
    is ThisDeviceException -> message.orEmpty()
    is SocketTimeoutException -> "The server took too long to answer. Try again in a moment."
    // Refused, unknown host, no route, a dropped connection: the server isn't there or went away mid-answer.
    is IOException -> UNREACHABLE
    else -> message?.takeIf { it.isNotBlank() } ?: javaClass.simpleName
}

/** One choice of a [SegmentedControl]. */
internal class Segment<T>(val value: T, val label: String, val icon: ImageVector)

/**
 * Choices of which one is on, side by side in one pill of clear glass, as the web UI's segmented control. The pill is
 * slimmer than a finger, whose target reaches past it, so it must not be clipped; on TV it is as large, so that the
 * focus ring is around a choice. Coming into it lands on the one that is on, which holds [selectedFocus].
 */
@Composable
internal fun <T> SegmentedControl(
    segments: List<Segment<T>>, selected: T, onSelect: (T) -> Unit, selectedFocus: FocusRequester, role: Role = Role.RadioButton,
) {
    val height = if (LocalTv.current) 48.dp else 34.dp
    Row(
        Modifier.background(Color.White.copy(alpha = 0.08f), CircleShape).litEdge().padding(3.dp)
            .focusProperties { onEnter = { selectedFocus.requestFocus() } }.focusGroup().selectableGroup(),
    ) {
        segments.forEach { segment ->
            val on = segment.value == selected
            Row(
                Modifier.then(if (on) Modifier.focusRequester(selectedFocus) else Modifier)
                    .clip(CircleShape).background(if (on) Color.White.copy(alpha = 0.14f) else Color.Transparent)
                    .tvFocusIndicator(CircleShape)
                    .selectable(on, role = role) { onSelect(segment.value) }
                    .heightIn(min = height).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val color = if (on) Palette.text else Palette.muted
                Icon(segment.icon, null, Modifier.size(16.dp), tint = color)
                Text(segment.label, style = MaterialTheme.typography.labelLarge, color = color)
            }
        }
    }
}

/**
 * One of a row of filters: a compact borderless pill, the chosen one in accent soft. Material keeps a 48dp touch
 * target around it; on TV the chip is as large as that, so that the focus ring is around the pill.
 */
@Composable
internal fun PillChip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, fill: Color = Palette.surface) {
    val tv = LocalTv.current
    FilterChip(
        selected, onClick,
        { Text(label, Modifier.padding(horizontal = if (tv) 8.dp else 0.dp), style = MaterialTheme.typography.labelMedium) },
        modifier.then(if (tv) Modifier.heightIn(min = 48.dp) else Modifier).tvFocusIndicator(CircleShape),
        shape = CircleShape,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = fill,
            labelColor = Palette.muted,
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = Palette.text,
        ),
        border = null,
    )
}
