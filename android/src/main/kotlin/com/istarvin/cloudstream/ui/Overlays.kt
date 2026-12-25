package com.istarvin.cloudstream.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.launch

// What floats over a page on phones and tablets: sheets, dialogs and menus. A TV keeps its own dialogs and menus.

/**
 * The line just inside the edge of what floats, brighter at the top. Two colours only: the emulator's renderer crashes
 * on more.
 */
internal fun Modifier.edgeLine(shape: Shape): Modifier =
    border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.16f), Color.White.copy(alpha = 0.04f))), shape)

/** The one in use among the choices of a sheet or menu. */
internal val ChosenFill = Palette.accent.copy(alpha = 0.08f)

/** A choice in a sheet. */
internal val SheetRowShape = RoundedCornerShape(12.dp)

/** Set inside a floating sheet, where cards have to be a step lighter than on a page to be seen. */
internal val LocalInSheet = compositionLocalOf { false }

private val SheetShape = RoundedCornerShape(28.dp)
private val SheetMargin = 10.dp
/** What stays free above a tall sheet, below the status bar, so that some of the page is still seen. */
private val SheetHeadroom = 32.dp
private val SheetWidth = 560.dp

/**
 * A bottom sheet that floats clear of the screen's edges. Material's own sheet is kept, unseen, for the swipe, the scrim
 * and predictive Back; the card drawn inside it is what is seen.
 */
@Composable
internal fun FloatingSheet(onDismissRequest: () -> Unit, gestures: Boolean, content: @Composable ColumnScope.() -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val dismissed by rememberUpdatedState(onDismissRequest)
    val close: () -> Unit = { scope.launch { state.hide() }.invokeOnCompletion { if (!state.isVisible) dismissed() } }
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        sheetState = state,
        sheetMaxWidth = SheetWidth + SheetMargin * 2,
        sheetGesturesEnabled = gestures,
        shape = RectangleShape,
        containerColor = Color.Transparent,
        contentColor = Palette.text,
        scrimColor = Color.Black.copy(alpha = 0.56f),
        dragHandle = null,
    ) {
        Box(
            // The room around the card looks like the scrim, so a tap there closes as one on the scrim does.
            Modifier.fillMaxWidth().pointerInput(Unit) { detectTapGestures { close() } }
                .padding(start = SheetMargin, end = SheetMargin, top = SheetHeadroom, bottom = SheetMargin),
        ) {
            Column(
                Modifier.fillMaxWidth().clip(SheetShape).background(Palette.surface).edgeLine(SheetShape)
                    .pointerInput(Unit) { detectTapGestures { } },
            ) {
                // No handle where a swipe doesn't close.
                if (gestures) Box(
                    Modifier.align(Alignment.CenterHorizontally).clickable(onClick = close)
                        .semantics(mergeDescendants = true) {
                            contentDescription = "Drag handle"
                            dismiss("Dismiss sheet") { close(); true }
                        }
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .size(36.dp, 4.dp).background(Color.White.copy(alpha = 0.25f), CircleShape),
                )
                CompositionLocalProvider(LocalInSheet provides true) { content() }
            }
        }
    }
}

/** A button of an [AppDialog]. [modifier] carries what a remote needs, such as where its focus starts. */
internal class DialogButton(
    val label: String,
    val onClick: () -> Unit,
    val enabled: Boolean = true,
    val modifier: Modifier = Modifier,
)

/** How the answer, the last button, is filled. */
internal enum class AnswerLook { Primary, Danger, Plain }

private val DialogShape = RoundedCornerShape(28.dp)
private val ButtonGap = 10.dp

/** Every question the app asks. [dismiss] is the way out, [other] a milder choice and [answer] comes last. */
@Composable
internal fun AppDialog(
    onDismissRequest: () -> Unit,
    title: String,
    answer: DialogButton,
    dismiss: DialogButton? = null,
    other: DialogButton? = null,
    look: AnswerLook = AnswerLook.Primary,
    /** Where a remote's focus starts. */
    tvFocus: FocusRequester? = null,
    content: @Composable () -> Unit,
) {
    if (LocalTv.current) {
        val way: @Composable (DialogButton) -> Unit = { b ->
            TextButton(onClick = b.onClick, enabled = b.enabled, modifier = b.modifier.tvFocusIndicator()) { Text(b.label) }
        }
        AlertDialog(
            onDismissRequest = onDismissRequest,
            title = { Text(title) },
            text = content,
            confirmButton = {
                tvFocus?.let { InitialTvFocus(it) }
                TextButton(
                    onClick = answer.onClick, enabled = answer.enabled, modifier = answer.modifier.tvFocusIndicator(),
                    colors = if (look == AnswerLook.Danger) ButtonDefaults.textButtonColors(contentColor = Palette.danger)
                    else ButtonDefaults.textButtonColors(),
                ) { Text(answer.label) }
            },
            dismissButton = if (dismiss == null) null else ({
                Row {
                    way(dismiss)
                    if (other != null) way(other)
                }
            }),
        )
        return
    }
    // Too short to keep the buttons in view beside a readable part of the text: all of it scrolls.
    val short = windowHeight() < 480.dp
    Dialog(onDismissRequest, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        // The window's own entrance would play over this one.
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { window?.setWindowAnimations(0) }
        val entered = remember { Animatable(0f) }
        LaunchedEffect(Unit) {
            // Not with the system's animations off.
            if (coroutineContext[MotionDurationScale]?.scaleFactor == 0f) entered.snapTo(1f) else entered.animateTo(1f, tween(200))
        }
        Column(
            Modifier.dialogSize()
                .graphicsLayer {
                    alpha = entered.value
                    scaleX = 0.96f + 0.04f * entered.value
                    scaleY = scaleX
                }
                .clip(DialogShape).background(Palette.surface).edgeLine(DialogShape)
                .semantics { paneTitle = "Dialog" }
                .then(if (short) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(20.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 8.dp))
            Column((if (short) Modifier else Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())).fillMaxWidth()) {
                CompositionLocalProvider(LocalContentColor provides Palette.muted) {
                    ProvideTextStyle(MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp), content)
                }
            }
            DialogButtons(Modifier.padding(top = 20.dp)) {
                if (dismiss != null) FilledAnswer(dismiss, AnswerLook.Plain)
                if (other != null) FilledAnswer(other, AnswerLook.Plain)
                FilledAnswer(answer, look)
            }
        }
    }
}

/** As wide as 460 allows, at least 16 from the window's sides, and never against its top or bottom. */
private fun Modifier.dialogSize() = layout { measurable, constraints ->
    val margin = 32.dp.roundToPx()
    val width = minOf(460.dp.roundToPx(), constraints.maxWidth - margin).coerceAtLeast(0)
    val height = if (constraints.hasBoundedHeight) (constraints.maxHeight - margin).coerceAtLeast(0) else Constraints.Infinity
    val placeable = measurable.measure(Constraints(minWidth = width, maxWidth = width, maxHeight = height))
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

@Composable
private fun FilledAnswer(button: DialogButton, look: AnswerLook) {
    Button(
        onClick = button.onClick, enabled = button.enabled, modifier = button.modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = when (look) {
                AnswerLook.Primary -> Palette.accent
                AnswerLook.Danger -> Palette.danger
                AnswerLook.Plain -> Palette.surface3
            },
            contentColor = if (look == AnswerLook.Plain) Palette.text else Palette.accentInk,
        ),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
    ) {
        Text(button.label, style = MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp, lineHeight = 20.sp), textAlign = TextAlign.Center)
    }
}

/**
 * Whether a dialog's buttons, [widths] wide with their words on one line, go side by side in [available]: at most two,
 * each no wider than an equal share.
 */
internal fun fitsSideBySide(widths: List<Int>, available: Int, gap: Int): Boolean =
    widths.size in 1..2 && widths.all { it <= (available - gap * (widths.size - 1)) / widths.size }

/** Equally wide buttons side by side, or else each at full width below the one before it. */
@Composable
internal fun DialogButtons(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier.fillMaxWidth()) { measurables, constraints ->
        val gap = ButtonGap.roundToPx()
        val width = constraints.maxWidth
        val row = fitsSideBySide(measurables.map { it.maxIntrinsicWidth(Constraints.Infinity) }, width, gap)
        val each = if (row) (width - gap * (measurables.size - 1)) / measurables.size else width
        val placeables = measurables.map { it.measure(Constraints(minWidth = each, maxWidth = each)) }
        val height = if (row) placeables.maxOf { it.height } else placeables.sumOf { it.height } + gap * (placeables.size - 1)
        layout(width, height) {
            var at = 0
            placeables.forEach {
                if (row) it.placeRelative(at, 0) else it.placeRelative(0, at)
                at += (if (row) it.width else it.height) + gap
            }
        }
    }
}

private val MenuShape = RoundedCornerShape(20.dp)

/** A menu at the control that opens it. */
@Composable
internal fun AppMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    scrollState: ScrollState = rememberScrollState(),
    content: @Composable ColumnScope.() -> Unit,
) {
    if (LocalTv.current) DropdownMenu(expanded, onDismissRequest, modifier, scrollState = scrollState, content = content)
    else DropdownMenu(
        expanded, onDismissRequest,
        // Material pads a menu 8 above and below; 2 of each are taken off again.
        Modifier.widthIn(min = 180.dp).edgeLine(MenuShape).trimVertical(2.dp).then(modifier),
        scrollState = scrollState, shape = MenuShape, containerColor = Palette.surface2, content = content,
    )
}

private fun Modifier.trimVertical(by: Dp) = layout { measurable, constraints ->
    val trim = by.roundToPx()
    val max = if (constraints.hasBoundedHeight) constraints.maxHeight + trim * 2 else Constraints.Infinity
    val placeable = measurable.measure(constraints.copy(maxHeight = max))
    layout(placeable.width, (placeable.height - trim * 2).coerceAtLeast(0)) { placeable.place(0, -trim) }
}

/** One item of an [AppMenu]. */
@Composable
internal fun AppMenuItem(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    /** For the words and the icon; the menu's own when unspecified. */
    color: Color = Color.Unspecified,
    /** Null where the item isn't one of a set of choices. */
    selected: Boolean? = null,
    /** What the mark of the chosen one says. */
    selectedName: String? = null,
    tvMark: ImageVector = Icons.Rounded.CheckCircle,
) {
    val tv = LocalTv.current
    val size = if (tv) Modifier else Modifier.size(20.dp)
    DropdownMenuItem(
        text = {
            Text(
                text, color = color,
                style = if (tv) LocalTextStyle.current
                else MaterialTheme.typography.bodyLarge.copy(lineHeight = 20.sp, fontWeight = FontWeight.Medium),
            )
        },
        onClick = onClick,
        modifier = if (tv) modifier.tvFocusIndicator()
        else Modifier.padding(horizontal = 6.dp).clip(RoundedCornerShape(14.dp))
            .background(if (selected == true) ChosenFill else Color.Transparent).then(modifier),
        leadingIcon = if (icon == null) null else ({ Icon(icon, null, size, tint = color.takeOrElse { LocalContentColor.current }) }),
        trailingIcon = if (selected == null) null else ({
            if (selected) Icon(if (tv) tvMark else Icons.Rounded.Check, selectedName, size, tint = Palette.accent)
        }),
        contentPadding = if (tv) MenuDefaults.DropdownMenuItemContentPadding else PaddingValues(horizontal = 12.dp),
    )
}
