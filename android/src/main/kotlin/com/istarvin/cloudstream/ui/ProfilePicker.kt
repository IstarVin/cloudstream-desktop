package com.istarvin.cloudstream.ui

import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import desktop.player.SourceProfile

/**
 * The active source profile, above a list of links it ranks: opens a menu of the others, and a page to edit it with the
 * [sources] of those links. Nothing until the settings are read.
 */
@Composable
internal fun ProfilePicker(profiles: ProfileEditor, sources: List<String>, modifier: Modifier = Modifier) {
    val settings = profiles.settings ?: return
    var open by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f, fill = false)) {
            Surface(onClick = { open = true }, color = Color.Transparent, shape = SheetRowShape, modifier = Modifier.tvFocusIndicator(SheetRowShape)) {
                Row(
                    Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Profile", style = MaterialTheme.typography.bodyMedium, color = Palette.muted, maxLines = 1)
                    Text(
                        settings.activeProfile.name, Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.bodyMedium, color = Palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Icon(Lucide.ChevronDown, null, Modifier.size(18.dp), tint = Palette.muted)
                }
            }
            AppMenu(open, onDismissRequest = { open = false }) {
                settings.sourceProfiles.forEach { p ->
                    AppMenuItem(p.name, onClick = { open = false; profiles.select(p.id) }, selected = p.id == settings.sourceProfile, selectedName = "Active profile")
                }
            }
        }
        IconButton(onClick = { editing = true }, modifier = Modifier.tvFocusIndicator()) {
            Icon(Lucide.Pencil, "Edit ${settings.activeProfile.name}", Modifier.size(18.dp), tint = Palette.muted)
        }
    }
    if (editing) ProfileEditorDialog(profiles, sources, onDismiss = { editing = false })
}

/** The settings' page about the source profiles, over what is on screen. It closes once the edits are saved. */
@Composable
private fun ProfileEditorDialog(profiles: ProfileEditor, sources: List<String>, onDismiss: () -> Unit) {
    val tv = LocalTv.current
    var leaving by remember { mutableStateOf(false) }
    val known = remember(sources) { sources.distinct() - SourceProfile.DOWNLOADED_SOURCE }
    fun close() {
        // Edits on their way are saved without the page, and it says so if they aren't.
        if (profiles.draft != null && !profiles.saving) leaving = true
        else {
            profiles.discard()
            onDismiss()
        }
    }
    // What was edited during the save isn't in it, and keeps the page open.
    fun saved() { if (profiles.draft == null) onDismiss() }

    Dialog(::close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        // Beside a camera cutout too, or the video would show there.
        SideEffect {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) window?.run {
                attributes = attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
            }
        }
        val page = remember { FocusRequester() }
        InitialTvFocus(page)
        val insets = WindowInsets.safeDrawing
        val bottom = with(LocalDensity.current) { insets.getBottom(this).toDp() }
        Surface(Modifier.fillMaxSize().ignoresHeldKey(), color = Palette.bg, contentColor = Palette.text) {
            Box(
                Modifier.windowInsetsPadding(insets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)).padding(horizontal = if (tv) 48.dp else 0.dp),
                contentAlignment = Alignment.TopCenter,
            ) {
                CompositionLocalProvider(
                    LocalInSheet provides false,
                    LocalBarSpace provides if (tv) BarSpace(top = 12.dp, bottom = 12.dp) else BarSpace(bottom = bottom),
                    LocalPageChrome provides PageChrome(alone = !tv, nested = false, onBack = ::close, snackbar = remember { SnackbarHostState() }),
                ) {
                    Box((if (tv) Modifier.widthIn(max = 720.dp) else Modifier).fillMaxSize().focusRequester(page).focusGroup()) {
                        PriorityPage(profiles, known, onSaved = ::saved) { content -> profiles.settings?.let { content(it) } }
                    }
                }
            }
            if (leaving) ConfirmDialog(
                "Discard your changes?", "What you changed in “${profiles.draft?.name.orEmpty()}” isn't saved yet.", "Discard",
                onDismiss = { leaving = false }, dismiss = "Keep editing",
                other = "Save", onOther = { leaving = false; profiles.save(::saved) },
            ) {
                leaving = false
                profiles.discard()
                onDismiss()
            }
        }
    }
}
