// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.link

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class GadgetToolsTest {
    companion object {
        val IPHONE_TOOLS = setOf(
            "phone.operation", "phone.wait", "phone.read_list",
            "camera.capture", "phone.screen", "phone.tap", "phone.type", "phone.key", "phone.swipe", "phone.open",
            "phone.home", "phone.back", "phone.run", "device.health", "device.guide",
        )

        private val PARAMS: Map<String, Triple<Map<String, String>, Map<String, String>, Int>> = mapOf(
            "phone.operation" to Triple(mapOf("operation_id" to "string"), emptyMap(), 15000),
            "phone.wait" to Triple(emptyMap(), mapOf("package" to "string", "label" to "string", "text_gone" to "string",
                "visual_stable" to "boolean", "resource_id" to "string", "timeout_ms" to "integer"), 30000),
            "phone.read_list" to Triple(emptyMap(), mapOf("max_scrolls" to "integer", "stop_text" to "string"), 30000),
            "camera.capture" to Triple(emptyMap(), mapOf("quality" to "number", "region" to "string"), 30000),
            "phone.screen" to Triple(emptyMap(), mapOf("include_image" to "boolean", "upload" to "boolean",
                "since_observation_id" to "string", "ocr" to "boolean", "detailed" to "boolean",
                "format" to "string", "compact" to "boolean", "prefer" to "string"), 30000),
            "phone.tap" to Triple(emptyMap(), mapOf("ref" to "string", "handle" to "string", "x" to "number", "y" to "number", "label" to "string",
                "index" to "integer", "observation_id" to "string", "resource_id" to "string", "frame_id" to "string",
                "image_x" to "number", "image_y" to "number", "double" to "boolean", "long_press_ms" to "integer",
                "wait_s" to "number"), 45000),
            "phone.type" to Triple(mapOf("text" to "string"), mapOf("ref" to "string", "x" to "number", "y" to "number", "label" to "string",
                "observation_id" to "string", "index" to "number", "enter" to "boolean", "clear" to "boolean",
                "method" to "string"), 60000),
            "phone.key" to Triple(mapOf("key" to "string"), emptyMap(), 15000),
            "phone.swipe" to Triple(emptyMap(), mapOf("direction" to "string", "from_x" to "number", "from_y" to "number",
                "to_x" to "number", "to_y" to "number", "speed" to "integer", "fling" to "boolean"), 30000),
            "phone.open" to Triple(emptyMap(), mapOf("name" to "string", "page" to "string", "uri" to "string", "package" to "string"), 45000),
            "phone.home" to Triple(emptyMap(), emptyMap(), 30000),
            "phone.back" to Triple(emptyMap(), emptyMap(), 20000),
            "phone.run" to Triple(mapOf("plan" to "string"), mapOf("resume_from" to "string"), 120000),
            "device.health" to Triple(emptyMap(), emptyMap(), 15000),
            "device.guide" to Triple(emptyMap(), emptyMap(), 15000),
        )
    }

    private fun types(section: JsonObject?) =
        section.orEmpty().mapValues { it.value.jsonObject["type"]!!.jsonPrimitive.content }

    @Test
    fun namesParametersAndTimeoutsMatchAndroidContract() {
        assertEquals(IPHONE_TOOLS, GadgetTools.names)
        for ((name, spec) in PARAMS) {
            val tool = GadgetTools.commands[name]!!.jsonObject
            assertEquals(spec.first, types(tool["required"]?.jsonObject), "$name required")
            val expected = spec.second.toMutableMap()
            if (name in GadgetTools.mutations) expected["operation_id"] = "string"
            if (name in GadgetTools.expectCapable) {
                expected["expect_text"] = "string"
                expected["expect_gone"] = "string"
                expected["expect_package"] = "string"
                expected["expect_timeout_s"] = "number"
            }
            if (name in setOf("phone.tap", "phone.wait")) {
                expected.putAll(mapOf("role" to "string", "within" to "string", "row" to "integer", "region" to "string"))
            }
            assertEquals(expected, types(tool["optional"]?.jsonObject), "$name optional")
            assertEquals(spec.third / 1000.0, GadgetTools.timeoutSeconds(name), "$name timeout")
        }
    }

    @Test
    fun guideIsConciseAndAndroidSpecific() {
        val guide = DeviceGuide.text
        for (ios in listOf("ESP32", "ScreenCaptureKit", "AssistiveTouch", "iPhone", "390 x 844")) assertFalse(ios in guide, ios)
        assertTrue("Observe -> Act -> Verify" in guide)
        assertTrue("lock screen" in guide)
        assertTrue("expect_text" in guide)
        assertTrue("SCROLL_UNTIL" in guide)
        assertTrue(guide.length < 3_000, "guide should stay concise to save prompt tokens, got ${guide.length}")
    }
}
