package com.songguomusic.app.data.remote

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class KugouDirectoryValidationTest {
    private fun rows(json: String) = extractKugouPlaylistRows(Json.parseToJsonElement(json).jsonObject)

    @Test fun knownEmptyDirectoriesAreValid() {
        assertEquals(emptyList<KugouPlaylistRow>(), rows("""{"data":{"info":[]}}"""))
        assertEquals(emptyList<KugouPlaylistRow>(), rows("""{"data":{"info":{"collect":[],"self":[]}}}"""))
        assertEquals(emptyList<KugouPlaylistRow>(), rows("""{"plist":{"list":{"info":[]}}}"""))
    }

    @Test fun directoryOrderAndOwnershipSurviveShapeChecks() {
        val categorized = rows("""{"data":{"info":{"collect":[{"name":"A"}],"self":[{"name":"B"}]},"list":[{"name":"C"}]}}""")
        assertEquals(listOf(KugouPlaylistCategory.COLLECTED, KugouPlaylistCategory.CREATED, KugouPlaylistCategory.UNKNOWN),
            categorized.map { it.category })
    }

    @Test fun malformedOrMissingRowsFailTheWholeRefresh() {
        for (json in listOf("""{"data":{}}""", """{"data":{"info":null}}""",
            """{"data":{"info":{"self":[{"name":"A"}],"collect":{}}}}""",
            """{"data":{"info":[{"name":"A"},null]}}""", """{"plist":{"list":{"info":false}}}""")) {
            assertThrows(IllegalStateException::class.java) { rows(json) }
        }
    }
}
