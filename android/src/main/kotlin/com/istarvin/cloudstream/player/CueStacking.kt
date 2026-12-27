@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.istarvin.cloudstream.player

import android.text.Layout
import android.text.SpannableStringBuilder
import androidx.annotation.OptIn
import androidx.media3.common.text.Cue

/**
 * Joins the text [cues] that share a place into one, a line under the other, in the order given (earliest first).
 *
 * Media3 draws every cue by itself: cues on screen at the same time without a position lie on top of one another, and
 * WebVTT's automatic lines are only one line apart, so a cue of two lines still covers its neighbour. Cues placed
 * elsewhere (at the top, say) stay there, and picture cues are left as they are.
 */
internal fun stackCues(cues: List<Cue>): List<Cue> =
    cues.withIndex()
        .groupBy { (index, cue) -> if (cue.text == null) index else place(cue, cues.size) }
        .values
        .map { group -> if (group.size == 1) group.first().value else join(group.map { it.value }, cues.size) }

private data class Place(
    val line: Float,
    val lineType: Int,
    val lineAnchor: Int,
    val position: Float,
    val positionAnchor: Int,
    val size: Float,
    val alignment: Layout.Alignment?,
    val verticalType: Int,
)

/** Without a line, or on one that WebVTT counted up from the bottom by itself (-1, -2, ... one per cue). */
private fun atBottom(cue: Cue, count: Int) =
    cue.line == Cue.DIMEN_UNSET || (cue.lineType == Cue.LINE_TYPE_NUMBER && cue.line < 0 && cue.line >= -count)

private fun place(cue: Cue, count: Int): Place {
    val bottom = atBottom(cue, count)
    return Place(
        if (bottom) Cue.DIMEN_UNSET else cue.line,
        if (bottom) Cue.TYPE_UNSET else cue.lineType,
        if (bottom) Cue.TYPE_UNSET else cue.lineAnchor,
        cue.position, cue.positionAnchor, cue.size, cue.textAlignment, cue.verticalType,
    )
}

private fun join(cues: List<Cue>, count: Int): Cue {
    val text = SpannableStringBuilder()
    cues.forEach {
        if (text.isNotEmpty()) text.append('\n')
        text.append(it.text)
    }
    val joined = cues.first().buildUpon().setText(text)
    // Unset rather than -1: only then does the caption keep the bottom margin however many lines it has.
    if (atBottom(cues.first(), count)) joined.setLine(Cue.DIMEN_UNSET, Cue.TYPE_UNSET).setLineAnchor(Cue.TYPE_UNSET)
    return joined.build()
}
