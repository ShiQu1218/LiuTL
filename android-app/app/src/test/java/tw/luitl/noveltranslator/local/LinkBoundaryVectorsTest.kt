package tw.luitl.noveltranslator.local

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Runs the shared link-marker vectors that server/tests/test_link_boundaries.py also runs, so the
 * Kotlin and Python implementations of the same rule cannot drift apart.
 */
class LinkBoundaryVectorsTest {
    private val vectors: JsonObject = Json.parseToJsonElement(
        // Gradle runs unit tests from the module directory (android-app/app).
        File("../../docs/fixtures/link-boundaries.json").readText(),
    ).jsonObject

    @Test
    fun linkBoundariesPreservedMatchesSharedVectors() {
        val mismatches = vectors.getValue("boundaries_preserved").jsonArray.map { it.jsonObject }
            .filter { vector ->
                linkBoundariesPreserved(vector.string("source"), vector.string("translated")) !=
                    vector.getValue("expected").jsonPrimitive.boolean
            }
            .map { it.string("name") }
        assertEquals(emptyList<String>(), mismatches)
    }

    @Test
    fun buildLinkRepairPlanMatchesSharedVectors() {
        val mismatches = vectors.getValue("repair_plans").jsonArray.map { it.jsonObject }
            .filter { vector ->
                val plan = buildLinkRepairPlan(vector.string("segment_id"), vector.string("source"))
                plan?.toVectorShape() != vector.getValue("expected").takeUnless { it is JsonNull }?.toPlainShape()
            }
            .map { it.string("name") }
        assertEquals(emptyList<String>(), mismatches)
    }

    private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content

    private fun LinkRepairPlan.toVectorShape(): Map<String, List<Map<String, String>>> = mapOf(
        "parts" to parts.map { part ->
            part.segmentId?.let { mapOf("segment_id" to it) } ?: mapOf("literal" to part.literal)
        },
        "segments" to segments.map { mapOf("id" to it.id, "text" to it.text) },
    )

    private fun JsonElement.toPlainShape(): Map<String, List<Map<String, String>>> =
        jsonObject.mapValues { (_, list) ->
            list.jsonArray.map { item -> item.jsonObject.mapValues { it.value.jsonPrimitive.content } }
        }
}
