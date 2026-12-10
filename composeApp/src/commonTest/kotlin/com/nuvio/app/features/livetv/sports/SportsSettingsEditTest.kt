package com.nuvio.app.features.livetv.sports

import com.nuvio.app.features.livetv.data.liveTvJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class SportsSettingsEditTest {
    private fun json(raw: String) = liveTvJson.parseToJsonElement(raw) as JsonObject

    @Test
    fun phoneEditsPreserveTvSettingsAndOpaqueFutureFieldsAcrossRoundTrips() {
        val saved = """{"pinnedScores":false,"hideScores":false,"scoreDelaySeconds":45,
            "future":{"nested":[true,null,{"id":9007199254740993,"ratio":0.1234567890123456789}]},
            "futureNull":null,"futureList":["keep",2]}"""
        val first = editSportsSettingsJson(saved) { it.copy(hideScores = true) }
        val second = editSportsSettingsJson(first) { it.copy(preferredGroups = setOf("us sports", "espn+")) }
        val original = json(saved)
        val result = json(second)
        for (key in listOf("pinnedScores", "future", "futureNull", "futureList")) {
            assertEquals(original[key], result[key], key)
        }
        val typed = SportsSettings.fromJson(second)
        assertEquals(true, typed.hideScores)
        assertEquals(45, typed.scoreDelaySeconds)
        assertEquals(setOf("us sports", "espn+"), typed.preferredGroups)
    }

    @Test
    fun typedValuesRemainCanonicalWhileUnrecognizedKeysSurvive() {
        val updated = json(editSportsSettingsJson("""{"hideScores":"true","scoreDelaySeconds":-5,"onlyMyChannels":true,"newOption":false}""") {
            it.copy(hideScores = false)
        })
        assertEquals(JsonPrimitive(false), updated["hideScores"])
        assertEquals(JsonPrimitive(0), updated["scoreDelaySeconds"])
        assertEquals(JsonPrimitive(true), updated["onlyMyChannels"])
        assertEquals(JsonPrimitive(false), updated["newOption"])
    }

    @Test
    fun invalidOrMissingSavedSettingsStillAllowAnEdit() {
        for (raw in listOf(null, "", "broken", "[]", "null")) {
            val edited = SportsSettings.fromJson(editSportsSettingsJson(raw) { it.copy(preferredGroups = setOf("sport")) })
            assertEquals(SportsSettings(preferredGroups = setOf("sport")), edited)
        }
    }

    @Test
    fun editingOneSnapshotDoesNotCarryOpaqueFieldsToAnotherSnapshot() {
        val first = json(editSportsSettingsJson("""{"pinnedScores":false,"future":"first"}""") { it.copy(hideScores = true) })
        val second = json(editSportsSettingsJson("""{"future":"second"}""") { it.copy(hideScores = true) })
        assertEquals(JsonPrimitive(false), first["pinnedScores"])
        assertEquals(JsonPrimitive("second"), second["future"])
        assertFalse("pinnedScores" in second)
    }
}
