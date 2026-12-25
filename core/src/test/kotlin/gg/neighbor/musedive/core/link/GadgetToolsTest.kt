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

/**
 * The tool surface must stay identical to MuseDive for iPhone's `MuseBridge.registeredCommands()` so the same Muse
 * instructions work on both phones. The table below is copied from the iPhone app (names, parameter names, types,
 * required or optional, timeouts).
 */
class GadgetToolsTest {
    companion object {
        val IPHONE_TOOLS = setOf(
            "phone.operation", "phone.wait", "phone.read_list",
            "camera.capture", "phone.screen", "phone.tap", "phone.type", "phone.key", "phone.swipe", "phone.open",
            "phone.home", "phone.back", "phone.run", "device.health", "device.guide",
        )

        private val IPHONE_PARAMS: Map<String, Triple<Map<String, String>, Map<String, String>, Int>> = mapOf(
            "phone.operation" to Triple(mapOf("operation_id" to "string"), emptyMap(), 15000),
            "phone.wait" to Triple(emptyMap(), mapOf("package" to "string", "label" to "string", "text_gone" to "string",
                "visual_stable" to "boolean",
                "resource_id" to "string", "timeout_ms" to "integer"), 30000),
            "phone.read_list" to Triple(emptyMap(), mapOf("max_scrolls" to "integer", "stop_text" to "string"), 30000),
            "camera.capture" to Triple(emptyMap(), mapOf("quality" to "number", "region" to "string"), 30000),
            "phone.screen" to Triple(emptyMap(), mapOf("include_image" to "boolean", "upload" to "boolean",
                "vision" to "boolean", "compare_frame_id" to "string", "since_observation_id" to "string",
                "ocr" to "boolean", "ocr_region" to "string", "layout" to "string", "detailed" to "boolean", "compact" to "boolean", "prefer" to "string"), 30000),
            "phone.tap" to Triple(emptyMap(), mapOf("handle" to "string", "x" to "number", "y" to "number", "label" to "string", "index" to "integer",
                "observation_id" to "string",
                "resource_id" to "string", "frame_id" to "string", "image_x" to "number", "image_y" to "number",
                "double" to "boolean", "long_press_ms" to "integer", "wait_s" to "number"), 45000),
            "phone.type" to Triple(mapOf("text" to "string"), mapOf("x" to "number", "y" to "number", "label" to "string",
                "observation_id" to "string",
                "index" to "number", "enter" to "boolean", "clear" to "boolean", "refocus" to "boolean", "method" to "string"), 60000),
            "phone.key" to Triple(mapOf("key" to "string"), emptyMap(), 15000),
            "phone.swipe" to Triple(emptyMap(), mapOf("direction" to "string", "from_x" to "number", "from_y" to "number",
                "to_x" to "number", "to_y" to "number", "speed" to "integer", "fling" to "boolean"), 30000),
            "phone.open" to Triple(mapOf("name" to "string"), mapOf("page" to "string"), 45000),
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
        for ((name, spec) in IPHONE_PARAMS) {
            val tool = GadgetTools.commands[name]!!.jsonObject
            assertEquals(spec.first, types(tool["required"]?.jsonObject), "$name required")
            val expected = spec.second.toMutableMap()
            if (name in setOf("phone.tap","phone.type","phone.run","phone.read_list","phone.swipe","phone.open",
                    "phone.key","phone.home","phone.back")) expected["operation_id"] = "string"
            if (name in setOf("phone.tap","phone.wait")) expected.putAll(mapOf("role" to "string", "within" to "string",
                "description" to "string", "placeholder" to "string", "row" to "integer", "region" to "string",
                "editable" to "boolean", "focused" to "boolean", "clickable" to "boolean"))
            assertEquals(expected, types(tool["optional"]?.jsonObject), "$name optional")
            assertEquals(spec.third / 1000.0, GadgetTools.timeoutSeconds(name), "$name timeout")
            assertTrue(tool["description"]!!.jsonPrimitive.content.isNotBlank())
        }
        assertEquals(null, GadgetTools.timeoutSeconds("phone.unknown"))
    }

    @Test
    fun descriptionsSpeakOfAndroidNotIphoneMechanics() {
        val text = GadgetTools.commands.toString()
        for (ios in listOf("ESP32", "HID board", "Spotlight", "ScreenCaptureKit", "iPhone MuseDive", "OCR texts", "logical points")) {
            assertFalse(ios in text, "no '$ios' in the Android tool descriptions")
        }
        assertTrue("dp" in text)
        assertTrue("gadget-data/android-screen.jpg" in text)
    }

    @Test
    fun guideIsTheAndroidController() {
        val guide = DeviceGuide.text
        assertTrue(guide.startsWith("# MuseDive Android Controller\n"))
        for (ios in listOf("ESP32", "ScreenCaptureKit", "AssistiveTouch", "iPhone", "390 x 844")) assertFalse(ios in guide, ios)
        assertTrue("Observe -> Act -> Verify" in guide)
        assertTrue("lock screen" in guide)
    }
}
