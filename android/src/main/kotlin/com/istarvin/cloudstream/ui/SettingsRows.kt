package com.istarvin.cloudstream.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.SubcomposeAsyncImage

/** What a row says about itself: a plain setting, something waiting for an answer, or a problem or removal. */
internal enum class Tone { Plain, Accent, Warning, Danger }

// A TV has rows with a small gap between them; a touch screen has one card with a hairline between its rows.
private val OuterCorner = 12.dp
private val InnerCorner = 4.dp
private val CardCorner = 24.dp

/** The gap between joined rows on TV, and between the pages listed beside an open one. */
internal val RowGap = 2.dp

/** The gap between the rows of a group: none within a card. */
@Composable
internal fun rowGap() = if (LocalTv.current) RowGap else 0.dp

internal val LocalRowShape = compositionLocalOf<Shape> { RoundedCornerShape(OuterCorner) }

/** Set for a row of a card that has another below it. */
private val LocalRowDivided = compositionLocalOf { false }

/** Draws [content] as row [index] of [count] joined ones: rounded on the block's outside only, or nearly so on TV. */
@Composable
internal fun JoinedRow(index: Int, count: Int, content: @Composable () -> Unit) {
    val tv = LocalTv.current
    val outer = if (tv) OuterCorner else CardCorner
    val inner = if (tv) InnerCorner else 0.dp
    val top = if (index == 0) outer else inner
    val bottom = if (index == count - 1) outer else inner
    CompositionLocalProvider(
        LocalRowShape provides RoundedCornerShape(top, top, bottom, bottom),
        LocalRowDivided provides (!tv && index < count - 1),
        content = content,
    )
}

/** [content] as the upper part of a row that goes on below it, so without the row's hairline. */
@Composable
internal fun JoinedRowHead(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalRowDivided provides false, content = content)
}

/** Where the words of a row begin: after its padding, and after the icon's tile where there is one. */
internal fun textStart(lead: Boolean) = if (lead) 16.dp + TileSize + 14.dp else 16.dp

private val TileSize = 36.dp
private val TileShape = RoundedCornerShape(12.dp)

/** The hairline under a row of a card, from where its words begin to the card's edge. */
@Composable
internal fun Modifier.rowDivider(lead: Boolean = false): Modifier {
    if (!LocalRowDivided.current) return this
    val start = textStart(lead)
    return drawWithContent {
        drawContent()
        val line = 1.dp.toPx()
        val from = start.toPx()
        drawRect(
            Color.White.copy(alpha = 0.08f), Offset(if (layoutDirection == LayoutDirection.Rtl) 0f else from, size.height - line),
            Size(size.width - from, line),
        )
    }
}

/** What a card of rows is filled with: in a sheet, which is surface itself, a step lighter. */
@Composable
internal fun cardColor() = if (LocalInSheet.current) Palette.surface2 else Palette.surface

/**
 * The focus outline of a row: the remote's on TV. On a touch screen a finer one inside the card's corners, for a
 * keyboard, where the row itself can be pressed ([own]) and not only a control in it.
 */
internal fun Modifier.rowFocus(shape: Shape, own: Boolean = true): Modifier = composed {
    if (LocalTv.current) return@composed tvFocusIndicator(shape)
    if (!own) return@composed this
    var focused by remember { mutableStateOf(false) }
    onFocusChanged { focused = it.isFocused }.then(if (focused) Modifier.border(2.dp, Palette.accent, shape) else Modifier)
}

@Composable
internal fun rowTitleStyle(): TextStyle = MaterialTheme.typography.bodyLarge.let {
    if (LocalTv.current) it else it.copy(lineHeight = 20.sp, fontWeight = FontWeight.Medium)
}

@Composable
internal fun rowHelpStyle(): TextStyle = MaterialTheme.typography.run { if (LocalTv.current) bodySmall else bodyMedium }

/** A row's icon on a tile of its own colour. */
@Composable
internal fun IconBadge(icon: ImageVector, tint: Color = Palette.accent) {
    Box(Modifier.size(TileSize).clip(TileShape).background(tint.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(20.dp), tint = tint)
    }
}

internal class SettingsRows {
    internal val rows = mutableListOf<@Composable () -> Unit>()
    fun row(content: @Composable () -> Unit) { rows += content }
}

/** Related rows, joined into one block. [note] explains the group; a row's own help explains one setting. */
@Composable
internal fun SettingsGroup(
    modifier: Modifier = Modifier,
    label: String? = null,
    detail: String? = null,
    note: String? = null,
    content: SettingsRows.() -> Unit,
) {
    val rows = SettingsRows().apply(content).rows
    Column(modifier.fillMaxWidth()) {
        if (label != null) SettingsGroupLabel(label, detail)
        Column(verticalArrangement = Arrangement.spacedBy(rowGap())) {
            rows.forEachIndexed { i, row -> JoinedRow(i, rows.size, row) }
        }
        if (note != null) SettingsNote(note)
    }
}

/** A group's name, and next to it a count or who the group applies to. */
@Composable
internal fun SettingsGroupLabel(label: String, detail: String? = null) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp).semantics(mergeDescendants = true) { heading() },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            label, color = Palette.muted, modifier = Modifier.alignByBaseline(),
            style = MaterialTheme.typography.run { if (LocalTv.current) titleSmall else bodySmall.copy(fontWeight = FontWeight.SemiBold) },
        )
        if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = Palette.muted, modifier = Modifier.alignByBaseline())
    }
}

@Composable
internal fun SettingsNote(text: String) {
    Text(
        text, style = MaterialTheme.typography.bodySmall, color = Palette.muted,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
    )
}

@Composable
private fun RowSurface(
    modifier: Modifier, tone: Tone, interaction: Modifier,
    /** Whether an icon or picture stands before the words. */
    lead: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val tv = LocalTv.current
    val shape = LocalRowShape.current
    val card = cardColor()
    Row(
        modifier.fillMaxWidth().clip(shape)
            .background(if (tone == Tone.Accent) Palette.accentSoft.compositeOver(card) else card)
            .rowDivider(lead)
            .rowFocus(shape, own = interaction != Modifier).then(interaction)
            .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = if (tv) 12.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (tv) 16.dp else 14.dp),
        content = content,
    )
}

/** One setting: what it is on the left, its value or control on the right. With [onClick] the whole row reacts. */
@Composable
internal fun SettingRow(
    label: String,
    modifier: Modifier = Modifier,
    help: String? = null,
    helpTone: Tone = Tone.Plain,
    icon: ImageVector? = null,
    /** In place of [icon], for a picture. */
    lead: (@Composable () -> Unit)? = null,
    tone: Tone = Tone.Plain,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    RowSurface(
        modifier, tone,
        when {
            onClick != null -> Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            // A remote only scrolls to what takes focus, so a row that just tells something takes it too.
            LocalTv.current && trailing == null -> Modifier.focusable().semantics(mergeDescendants = true) {}
            else -> Modifier
        },
        lead = icon != null || lead != null,
    ) {
        if (icon != null) {
            if (LocalTv.current) Icon(icon, null, Modifier.size(24.dp), tint = toneColor(tone, Palette.muted))
            else IconBadge(icon, if (enabled) toneColor(tone, Palette.accent) else Palette.muted)
        }
        lead?.invoke()
        RowText(label, help, tone, enabled, Modifier.weight(1f), helpTone)
        trailing?.invoke(this)
    }
}

internal fun toneColor(tone: Tone, plain: Color = Palette.muted) = when (tone) {
    Tone.Plain -> plain
    Tone.Accent -> Palette.accent
    Tone.Warning -> Palette.warning
    Tone.Danger -> Palette.danger
}

@Composable
private fun RowText(
    label: String, help: String?, tone: Tone, enabled: Boolean, modifier: Modifier,
    helpTone: Tone = Tone.Plain, helpLines: Int = Int.MAX_VALUE,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = rowTitleStyle(), color = if (enabled) toneColor(tone, Palette.text) else Palette.muted)
        if (!help.isNullOrBlank()) Text(
            help, style = rowHelpStyle(), color = toneColor(helpTone), maxLines = helpLines, overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * A row whose main part opens or picks something ([interaction]) and whose [control] works on its own. They sit side by
 * side rather than one inside the other, so a remote reaches both.
 */
@Composable
internal fun SplitRow(
    label: String,
    modifier: Modifier = Modifier,
    interaction: Modifier,
    help: String? = null,
    helpTone: Tone = Tone.Plain,
    helpLines: Int = Int.MAX_VALUE,
    selected: Boolean = false,
    mainModifier: Modifier = Modifier,
    lead: (@Composable () -> Unit)? = null,
    control: (@Composable RowScope.() -> Unit)? = null,
) {
    val tv = LocalTv.current
    val shape = LocalRowShape.current
    val card = cardColor()
    val chosen = if (LocalInSheet.current) ChosenFill else Palette.accentSoft
    val vertical = if (tv) 12.dp else 14.dp
    Row(
        modifier.fillMaxWidth().clip(shape).background(if (selected) chosen.compositeOver(card) else card).rowDivider(lead != null),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).then(mainModifier).clip(shape).rowFocus(shape).then(interaction)
                .heightIn(min = if (tv) 64.dp else 56.dp).padding(start = 16.dp, end = if (control == null) 16.dp else 8.dp, top = vertical, bottom = vertical),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (tv) 16.dp else 14.dp),
        ) {
            lead?.invoke()
            RowText(label, help, if (selected) Tone.Accent else Tone.Plain, enabled = true, Modifier.weight(1f), helpTone, helpLines)
        }
        control?.invoke(this)
    }
}

/** Goes to another page. */
@Composable
internal fun LinkRow(
    label: String, modifier: Modifier = Modifier, help: String? = null, helpTone: Tone = Tone.Plain, lead: (@Composable () -> Unit)? = null, onClick: () -> Unit,
) {
    SettingRow(label, modifier, help = help, helpTone = helpTone, lead = lead, onClick = onClick) {
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(20.dp), tint = Palette.muted)
    }
}

/** Does something when pressed; while [busy], says so and ignores further presses. */
@Composable
internal fun ActionRow(
    label: String,
    modifier: Modifier = Modifier,
    help: String? = null,
    icon: ImageVector? = null,
    /** In place of [icon], for one as wide as the pictures of the rows around it. */
    lead: (@Composable () -> Unit)? = null,
    tone: Tone = Tone.Plain,
    enabled: Boolean = true,
    busy: Boolean = false,
    onClick: () -> Unit,
) {
    SettingRow(
        label, modifier, help = help, icon = icon, lead = lead, tone = tone, enabled = enabled || busy, onClick = { if (enabled && !busy) onClick() },
        trailing = if (busy) ({ CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) }) else null,
    )
}

/** A value that is only shown, such as a version. */
@Composable
internal fun ValueRow(label: String, value: String, help: String? = null, tone: Tone = Tone.Plain) {
    RowSurface(Modifier, Tone.Plain, (if (LocalTv.current) Modifier.focusable() else Modifier).semantics(mergeDescendants = true) {}) {
        RowText(label, help, Tone.Plain, enabled = true, Modifier.weight(1f))
        RowValue(value, toneColor(tone, Palette.muted))
    }
}

@Composable
private fun RowValue(value: String, color: Color = Palette.muted) {
    Text(
        value, style = MaterialTheme.typography.bodyMedium, color = color, textAlign = TextAlign.End,
        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp),
    )
}

@Composable
internal fun SwitchRow(
    label: String,
    checked: Boolean,
    help: String? = null,
    enabled: Boolean = true,
    lead: (@Composable () -> Unit)? = null,
    onChange: (Boolean) -> Unit,
) {
    RowSurface(
        Modifier, Tone.Plain,
        Modifier.toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        lead = lead != null,
    ) {
        lead?.invoke()
        RowText(label, help, Tone.Plain, enabled, Modifier.weight(1f))
        AppSwitch(checked, onCheckedChange = null, enabled = enabled)
    }
}

/** The switch both clients draw: a dark thumb on white when on, a grey one with a clear outline when off. */
@Composable
internal fun AppSwitch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Switch(
        checked, onCheckedChange, modifier, enabled = enabled,
        colors = SwitchDefaults.colors(
            uncheckedThumbColor = Palette.muted, uncheckedBorderColor = Palette.muted, uncheckedTrackColor = Palette.surface2,
        ),
    )
}

/** One of a few values: the row shows the current one and opens the list. */
@Composable
internal fun <T> ChoiceRow(
    label: String,
    options: List<T>,
    value: T,
    text: (T) -> String,
    help: String? = null,
    enabled: Boolean = true,
    /** What a value means, for the list. */
    describe: (T) -> String? = { null },
    onChange: (T) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    SettingRow(label, help = help, enabled = enabled, onClick = { open = true }) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            RowValue(text(value))
            Icon(Icons.Rounded.UnfoldMore, null, Modifier.size(18.dp), tint = Palette.muted)
        }
    }
    if (open) ChoiceSheet(label, options, value, text, describe, onDismiss = { open = false }) { open = false; if (it != value) onChange(it) }
}

@Composable
internal fun <T> ChoiceSheet(
    title: String,
    options: List<T>,
    value: T,
    text: (T) -> String,
    describe: (T) -> String? = { null },
    onDismiss: () -> Unit,
    onPick: (T) -> Unit,
) {
    val current = remember { FocusRequester() }
    AdaptiveSheet(onDismiss, initialFocus = current.takeIf { value in options }) {
        val tv = LocalTv.current
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = if (tv) 12.dp else 8.dp).padding(top = if (tv) 12.dp else 0.dp, bottom = 12.dp).navigationBarsPadding()) {
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(12.dp).semantics { heading() })
            Column(Modifier.selectableGroup()) {
                options.forEach { option ->
                    val selected = option == value
                    Row(
                        Modifier.fillMaxWidth().then(if (selected) Modifier.focusRequester(current) else Modifier)
                            .clip(if (tv) MaterialTheme.shapes.control else SheetRowShape)
                            .background(if (selected && !tv) ChosenFill else Color.Transparent).tvFocusIndicator()
                            .selectable(selected, role = Role.RadioButton) { onPick(option) }
                            .heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        if (tv) RadioButton(selected, onClick = null)
                        RowText(text(option), describe(option), Tone.Plain, enabled = true, Modifier.weight(1f))
                        // The room is kept, so that the words wrap the same whichever is chosen.
                        if (!tv) Box(Modifier.size(20.dp)) { if (selected) Icon(Icons.Rounded.Check, null, Modifier.size(20.dp), tint = Palette.accent) }
                    }
                }
            }
        }
    }
}

/** A line of text: the row shows it and opens a dialog to change it. */
@Composable
internal fun TextRow(
    label: String,
    value: String,
    /** Explains the setting, in the dialog. */
    help: String? = null,
    /** What the row says in place of the value. */
    shown: String = value.ifBlank { "Not set" },
    placeholder: String? = null,
    maxLength: Int = 60,
    secret: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    accept: (String) -> Boolean = { it.isNotBlank() },
    onChange: (String) -> Unit,
) {
    var editing by rememberSaveable { mutableStateOf(false) }
    SettingRow(label, help = shown, onClick = { editing = true }) { Icon(Icons.Rounded.Edit, null, Modifier.size(18.dp), tint = Palette.muted) }
    if (editing) TextDialog(
        label, value, help = help, placeholder = placeholder, maxLength = maxLength, secret = secret, keyboardOptions = keyboardOptions,
        accept = accept, onDismiss = { editing = false },
    ) { editing = false; if (it != value) onChange(it) }
}

/** Asks for one line of text. While [busy] it stays open and can't be sent again; [error] says why the last try failed. */
@Composable
internal fun TextDialog(
    title: String,
    value: String = "",
    help: String? = null,
    placeholder: String? = null,
    confirm: String = "Save",
    maxLength: Int = 200,
    /** Hides what is typed until asked to show it. */
    secret: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    busy: Boolean = false,
    error: String? = null,
    accept: (String) -> Boolean = { it.isNotBlank() },
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by rememberSaveable { mutableStateOf(value) }
    var revealed by rememberSaveable { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val ready = accept(text.trim()) && !busy
    fun send() { if (ready) onConfirm(text.trim()) }
    AppDialog(
        onDismiss, title,
        answer = DialogButton(if (busy) "Working…" else confirm, { send() }, enabled = ready),
        dismiss = DialogButton("Cancel", onDismiss),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (help != null) Text(help, style = MaterialTheme.typography.bodyMedium, color = Palette.muted)
            RemoteTextField(
                text, { text = it.replace("\n", "").take(maxLength) },
                Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = title },
                enabled = !busy, singleLine = true,
                placeholder = placeholder?.let { { Text(it) } },
                trailingIcon = if (secret) ({
                    IconButton(onClick = { revealed = !revealed }, modifier = Modifier.tvFocusIndicator()) {
                        Icon(if (revealed) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, if (revealed) "Hide $title" else "Show $title")
                    }
                }) else null,
                visualTransformation = if (secret && !revealed) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = keyboardOptions.copy(imeAction = ImeAction.Done, autoCorrectEnabled = if (secret) false else keyboardOptions.autoCorrectEnabled),
                keyboardActions = KeyboardActions(onDone = { send() }),
            )
            if (error != null) Text(error, color = Palette.danger, style = MaterialTheme.typography.bodySmall, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive })
        }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
}

/** Asks before something that can't be undone here. A remote starts on the way out. */
@Composable
internal fun ConfirmDialog(
    title: String,
    text: String,
    confirm: String,
    onDismiss: () -> Unit,
    dismiss: String = "Cancel",
    /** A milder choice beside the way out. */
    other: String? = null,
    onOther: () -> Unit = {},
    /** What was chosen is under way and can't be chosen again. */
    busy: Boolean = false,
    onConfirm: () -> Unit,
) {
    val out = remember { FocusRequester() }
    AppDialog(
        onDismiss, title,
        answer = DialogButton(confirm, onConfirm, enabled = !busy),
        dismiss = DialogButton(dismiss, onDismiss, modifier = Modifier.focusRequester(out)),
        other = other?.let { DialogButton(it, onOther, enabled = !busy) },
        look = AnswerLook.Danger,
        tvFocus = out,
    ) { Text(text) }
}

/** Something the page has to tell before its settings: why they have no effect, or what went wrong. */
@Composable
internal fun Notice(title: String, text: String? = null, danger: Boolean = false, actions: (@Composable RowScope.() -> Unit)? = null) {
    val shape = RoundedCornerShape(if (LocalTv.current) OuterCorner else CardCorner)
    Column(
        Modifier.fillMaxWidth().clip(shape)
            .background(if (danger) Palette.danger.copy(alpha = 0.12f).compositeOver(Palette.surface) else Palette.surface2)
            .then(if (LocalTv.current && actions == null) Modifier.tvFocusIndicator(shape).focusable() else Modifier)
            .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = if (actions == null) 14.dp else 6.dp),
    ) {
        Row(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(if (danger) Icons.Rounded.ErrorOutline else Icons.Rounded.Info, null, Modifier.size(24.dp), tint = if (danger) Palette.danger else Palette.muted)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                if (text != null) Text(text, style = MaterialTheme.typography.bodySmall, color = Palette.muted)
            }
        }
        if (actions != null) Row(Modifier.padding(start = 28.dp, top = 4.dp), content = actions)
    }
}

/** Something that couldn't be loaded. It stays until a try works, so a remote keeps its focus on the button meanwhile. */
@Composable
internal fun RetryNotice(title: String, message: String?, busy: Boolean, onRetry: () -> Unit) {
    Notice(title, message, danger = true) {
        TextButton(onClick = { if (!busy) onRetry() }, modifier = Modifier.tvFocusIndicator()) { Text(if (busy) "Trying again…" else "Try again") }
    }
}

/** A repository's or plugin's own icon, on a tile that keeps the rows aligned while it loads or if it can't. */
@Composable
internal fun IconTile(url: String?, fallback: ImageVector) {
    val tv = LocalTv.current
    var loaded by remember(url) { mutableStateOf(false) }
    Box(
        // An icon gets the accent's tile, as a row's own does; a picture the plain one.
        Modifier.size(if (tv) 40.dp else TileSize).clip(if (tv) MaterialTheme.shapes.small else TileShape)
            .background(if (tv || loaded) Palette.surface2 else Palette.accent.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center,
    ) {
        val blank: @Composable () -> Unit = {
            Icon(fallback, null, Modifier.size(if (tv) 22.dp else 20.dp), tint = if (tv) Palette.muted else Palette.accent)
        }
        val request = imageRequest(url)
        if (request == null) blank() else SubcomposeAsyncImage(
            model = request, contentDescription = null, modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Fit, loading = { blank() }, error = { blank() }, onSuccess = { loaded = true },
        )
    }
}

/** The shape of a page's rows while the server's settings load. */
@Composable
internal fun SettingsPlaceholder() {
    Column(
        Modifier.semantics(mergeDescendants = true) { contentDescription = "Loading settings"; liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(rowGap()),
    ) {
        repeat(4) { i ->
            JoinedRow(i, 4) { Box(Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(LocalRowShape.current).background(Palette.surface).rowDivider()) }
        }
    }
}

/** The space between a settings page's groups. */
internal val GroupGap = 24.dp

/** A group, notice or other part of a settings page. */
internal fun LazyListScope.block(key: Any? = null, content: @Composable () -> Unit) {
    item(key) { Box(Modifier.padding(bottom = GroupGap)) { content() } }
}

/** A group with a list item per row, for lists that can get long. [after] continues the block below the rows. */
internal fun <T> LazyListScope.longGroup(
    items: List<T>,
    key: (T) -> Any,
    label: String? = null,
    detail: String? = null,
    note: String? = null,
    after: List<@Composable () -> Unit> = emptyList(),
    row: @Composable (T) -> Unit,
) {
    val count = items.size + after.size
    if (label != null) item { SettingsGroupLabel(label, detail) }
    itemsIndexed(items, key = { _, item -> key(item) }) { i, item ->
        Box(Modifier.animateItem().padding(bottom = rowGap())) { JoinedRow(i, count) { row(item) } }
    }
    itemsIndexed(after) { i, content -> Box(Modifier.padding(bottom = rowGap())) { JoinedRow(items.size + i, count, content) } }
    item { Column(Modifier.padding(bottom = GroupGap)) { if (note != null) SettingsNote(note) } }
}
