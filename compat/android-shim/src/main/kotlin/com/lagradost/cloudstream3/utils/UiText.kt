package com.lagradost.cloudstream3.utils

import android.content.Context

/** A label of the app's. There are no string resources here, so it is always plain text. */
class UiText(private val text: String) {
    fun asString(@Suppress("UNUSED_PARAMETER") context: Context): String = text
}
