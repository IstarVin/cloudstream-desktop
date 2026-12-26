package com.istarvin.cloudstream.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LicensesTest {
    private fun texts(text: String) = passages(text).map { it.text }

    @Test fun brokenLinesAreJoined() {
        val text = """
            The builds include libraries under the GNU General Public License: the
            Cloudstream library and others.

              1. Redistributions of source code must retain the above copyright
                 notice.
            Short line
            another
        """.trimIndent()
        assertEquals(
            listOf(
                "The builds include libraries under the GNU General Public License: the Cloudstream library and others.",
                "  1. Redistributions of source code must retain the above copyright\n     notice.\nShort line\nanother",
            ),
            texts(text),
        )
    }

    @Test fun aLongListIsCut() {
        val names = (1..30).map { "org.example.a.rather.long.group.name:and.a.long.module.name:$it" }
        assertEquals(listOf(12, 12, 6), texts(names.joinToString("\n")).map { it.lines().size })
    }
}
