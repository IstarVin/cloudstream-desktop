package com.istarvin.cloudstream.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive

/** Makes the profile [id] the active one, on every device. */
internal suspend fun SettingsSaver.selectProfile(id: Int) = save("source_profile", JsonPrimitive(id)) { it.copy(sourceProfile = id) }

/** The active source profile, above a list of links it ranks; opens a menu of the others. Nothing until the settings are read. */
@Composable
internal fun ProfilePicker(saver: SettingsSaver, modifier: Modifier = Modifier) {
    val settings = saver.shown ?: return
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    fun pick(id: Int) {
        open = false
        if (id == settings.sourceProfile) return
        scope.launch {
            // The list can be closed right after; the choice is saved all the same.
            withContext(NonCancellable) {
                try {
                    saver.selectProfile(id)
                } catch (e: Exception) {
                    Toast.makeText(context, "Couldn't switch profile. ${e.userMessage()}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
    Box(modifier) {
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
                AppMenuItem(p.name, onClick = { pick(p.id) }, selected = p.id == settings.sourceProfile, selectedName = "Active profile")
            }
        }
    }
}
