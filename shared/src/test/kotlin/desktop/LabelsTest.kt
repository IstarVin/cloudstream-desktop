package desktop

import desktop.api.Labels
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class LabelsTest {
    @Serializable data class Case(val label: String?, val number: String?, val name: String?)

    @Test
    fun splitsLikeTheSharedCases() {
        // The web UI's tests read the same file (web/src/lib/api.test.ts).
        for (c in Json.decodeFromString<List<Case>>(File("../testdata/episode-label-cases.json").readText()))
            assertEquals(c.number to c.name, Labels.split(c.label), "${c.label}")
    }
}
