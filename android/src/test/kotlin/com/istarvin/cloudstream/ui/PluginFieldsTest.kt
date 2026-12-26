package com.istarvin.cloudstream.ui

import desktop.api.PluginSettingsDto
import desktop.api.PrefEntry
import org.junit.Assert.assertEquals
import org.junit.Test

class PluginFieldsTest {
    private val saved = PluginSettingsDto(
        mapOf(
            "Main" to listOf(PrefEntry("domain", "string", "https://a.example", ""), PrefEntry("dubbed", "boolean", null, "false"), PrefEntry("", "string", "x")),
            "Other" to listOf(PrefEntry("limit", "int", "5", "10")),
        ),
    )

    @Test fun aPluginThatDeclaresNothingShowsWhatItKeeps() {
        val fields = ownFields(saved)
        assertEquals(listOf("Main domain string null", "Main dubbed boolean false", "Other limit int 10"), fields.map { "${it.file} ${it.key} ${it.type} ${it.default}" })
    }

    @Test fun loginsAreNotWrittenOut() {
        val entries = listOf("userPassword" to "string", "API_KEY" to "string", "username" to "string", "useToken" to "boolean").map { (key, type) -> PrefEntry(key, type, "true") }
        assertEquals(listOf("secret", "secret", "string", "boolean"), ownFields(PluginSettingsDto(mapOf("Main" to entries))).map { it.type })
    }

    @Test fun aChangeKeepsTheOtherRowsInPlace() {
        val next = saved.with("Main", PrefEntry("domain", "string", null, ""))
        assertEquals(listOf("domain", "dubbed", ""), next.files.getValue("Main").map { it.key })
        assertEquals(null, next.files.getValue("Main").first().value)
        assertEquals(saved.files["Other"], next.files["Other"])
        assertEquals(listOf("new"), saved.with("Third", PrefEntry("new", "string", "1")).files.getValue("Third").map { it.key })
    }
}
