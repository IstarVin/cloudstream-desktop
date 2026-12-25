package com.istarvin.cloudstream.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import desktop.api.Actor

/** A touch screen's cast: round pictures with the name and the part under them. */
@Composable
internal fun TitleCast(actors: List<Actor>) {
    // With the heading's own, 24 above it.
    Column(Modifier.padding(top = 9.dp)) {
        ShelfHeading { SectionTitle("Cast") }
        // An item is 8 wider than its picture on each side, so the first picture is at the gutter.
        LazyRow(Modifier.padding(top = CardInset), contentPadding = PaddingValues(horizontal = Gutter - 8.dp)) {
            items(actors) { a ->
                Column(Modifier.width(96.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(80.dp).clip(CircleShape).background(Palette.surface2), contentAlignment = Alignment.Center) {
                        FirstPicture(listOfNotNull(a.image)) { Icon(Icons.Rounded.Person, null, Modifier.size(36.dp), tint = Palette.muted) }
                    }
                    Text(
                        a.name, style = MaterialTheme.typography.titleSmall.copy(lineHeight = 18.sp), textAlign = TextAlign.Center,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 2.dp, end = 2.dp, top = 8.dp),
                    )
                    a.role?.takeIf { it.isNotBlank() }?.let {
                        Text(
                            it, style = MaterialTheme.typography.labelSmall, color = Palette.muted, textAlign = TextAlign.Center,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 2.dp),
                        )
                    }
                }
            }
        }
    }
}
