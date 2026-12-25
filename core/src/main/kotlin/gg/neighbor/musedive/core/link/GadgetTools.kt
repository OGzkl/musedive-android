// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.link

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Tools registered with Muse (`commands_v2`). Keeps full runtime compatibility for all legacy iPhone/Android
 * parameters while exposing a focused, lower-token parameter surface so the model picks the right selector faster.
 */
object GadgetTools {
    val mutations = setOf("phone.tap", "phone.type", "phone.key", "phone.swipe", "phone.open",
        "phone.home", "phone.back", "phone.run", "phone.read_list")
    val expectCapable = setOf("phone.tap", "phone.type", "phone.key", "phone.swipe", "phone.open", "phone.back")
    const val SCREEN_UPLOAD_PATH = "gadget-data/android-screen.jpg"

    private const val RESULT =
        " Reuse texts; check exec_status, settled and screen_changed. On loop_warning change strategy. Verify with expect_*."

    val commands: JsonObject = buildJsonObject {
        tool("camera.capture", "Capture a JPEG of the screen (Android 11+) for icons or images.", 30000,
            optional = {
                param("quality", "number", "JPEG quality 0.3-0.85 (default 0.78).")
                param("region", "string", "Optional normalized crop left,top,right,bottom.")
            })
        tool("phone.screen",
            "Read screen dp size and accessibility texts (centre x,y and size w,h). Prefer format=dsl for short refs; request images only when visual layout is needed.", 30000,
            optional = {
                param("format", "string", "dsl for screen_dsl with @refs, json (default) for texts, detailed or delta.")
                param("compact", "boolean", "Collapse list rows and shorten IDs (recommended for lower tokens).")
                param("detailed", "boolean", "Add roles, list positions and single-use handles.")
                param("since_observation_id", "string", "Return compact text_delta relative to the previous observation.")
                param("prefer", "string", "Prioritize texts containing this keyword on long screens.")
                param("ocr", "boolean", "Run local Chinese OCR on non-sensitive sparse screens (no image transfer).")
                param("include_image", "boolean", "Attach inline JPEG (visual tasks only).")
                param("upload", "boolean", "Upload JPEG to $SCREEN_UPLOAD_PATH.")
            })
        tool("phone.tap", "Tap a label, handle, resource_id, dp point or JPEG pixel.$RESULT", 45000,
            optional = {
                param("label", "string", "Exact visible text label.")
                param("handle", "string", "Single-use handle from detailed phone.screen (requires observation_id).")
                param("resource_id", "string", "Unique resource_id in the active app.")
                param("index", "integer", "Zero-based exact match index (requires observation_id).")
                param("x", "number", "Horizontal dp coordinate (requires observation_id).")
                param("y", "number", "Vertical dp coordinate (requires observation_id).")
                param("observation_id", "string", "Latest observation_id (required for handle, dp or index).")
                param("frame_id", "string", "Latest JPEG frame_id for visual taps with image_x/image_y.")
                param("image_x", "number", "Horizontal pixel in the original JPEG.")
                param("image_y", "number", "Vertical pixel in the original JPEG.")
                param("double", "boolean", "Double-tap (default false).")
                param("long_press_ms", "integer", "Long-press duration in ms (100..2000).")
                param("wait_s", "number", "Fixed delay in seconds (0.1-5); omit to auto-settle.")
            })
        tool("phone.type",
            "Type UTF-8 text (Chinese/Japanese/English/emoji) into the focused field, or tap label/x,y first. Use enter=true to submit in one call.$RESULT", 60000,
            required = { param("text", "string", "Exact UTF-8 text to enter.") },
            optional = {
                param("label", "string", "Tap this label before typing.")
                param("x", "number", "Field x in dp, paired with y.")
                param("y", "number", "Field y in dp, paired with x.")
                param("index", "number", "Zero-based exact label match (requires observation_id).")
                param("observation_id", "string", "Latest observation_id (required for dp or index).")
                param("enter", "boolean", "Press Enter/Return after typing (default false).")
                param("clear", "boolean", "Replace existing text instead of appending (default false).")
                param("method", "string", "auto (default), set_text, paste or ime (Android 13+).")
            })
        tool("phone.key", "Press a key or shortcut (enter, backspace, back, home, recents, notifications, ctrl+a, ctrl+v).$RESULT", 15000,
            required = { param("key", "string", "Key name or modifier combo.") })
        tool("phone.swipe", "Swipe by direction (down/up/left/right) or dp coordinates.$RESULT", 30000,
            optional = {
                param("direction", "string", "down, up, left or right.")
                param("from_x", "number", "Start x in dp.")
                param("from_y", "number", "Start y in dp.")
                param("to_x", "number", "End x in dp.")
                param("to_y", "number", "End y in dp.")
                param("fling", "boolean", "Keep inertial fling (default false).")
                param("speed", "integer", "Gesture speed 1..40 (default 12).")
            })
        tool("phone.open", "Open an installed app by label/package, or jump directly to a Settings sub-page via page.$RESULT", 45000,
            optional = {
                param("name", "string", "Launcher name or package. Use name, page OR uri+package.")
                param("package", "string", "Exact installed target package for uri.")
                param("uri", "string", "Allowlist: https://www.zhihu.com/hot, https://www.bilibili.com/v/popular/all, https://www.youtube.com/feed/subscriptions, https://play.google.com/store/apps, geo:lat,lon (Baidu/Google Maps), mailto: (empty Gmail draft). Check via and verify destination.")
                param("page", "string", "Direct Settings sub-page: wifi, bluetooth, display, storage, sound, location, date, apps, accessibility, battery, notifications.")
            })
        tool("phone.home", "Go to the Home screen.$RESULT", 30000)
        tool("phone.back", "Press the system Back button.$RESULT", 20000)
        tool("phone.run",
            "Run a verified multi-step ADVPILOT 1 plan (HOME, OPEN, OPEN_PAGE, TAP, FILL label -> \"text\", SCROLL, SCROLL_UNTIL, WAIT_UNTIL, SEE, ENSURE, TYPE, ENTER, BACK). Preferred for deterministic sequences.$RESULT", 120000,
            required = { param("plan", "string", "ADVPILOT 1 ... END plan text (max 16 steps).") })
        tool("phone.operation", "Query the outcome of a recent operation_id.", 15000,
            required = { param("operation_id", "string", "Operation ID from a previous call.") })
        tool("phone.wait", "Wait for a package, label, text_gone or visual_stable state without acting.", 30000,
            optional = {
                param("package", "string", "Wait until active package matches.")
                param("label", "string", "Wait until exact label appears.")
                param("text_gone", "string", "Wait until exact label disappears.")
                param("resource_id", "string", "Wait until resource_id appears.")
                param("visual_stable", "boolean", "Wait until screen pixels stabilize.")
                param("timeout_ms", "integer", "Timeout in ms (500..15000).")
            })
        tool("phone.read_list", "Scroll and read a Settings list.", 30000,
            optional = {
                param("max_scrolls", "integer", "Maximum scroll steps (0..20).")
                param("stop_text", "string", "Stop early when this text appears.")
            })
        tool("device.health", "Check readiness, permissions, screen size and latency metrics.", 15000)
        tool("device.guide", "Read concise instructions for operating this Android phone.", 15000)
    }

    val names: Set<String> = commands.keys

    fun timeoutSeconds(command: String): Double? =
        commands[command]?.jsonObject?.get("timeout_ms")?.jsonPrimitive?.int?.let { it / 1000.0 }

    private fun JsonObjectBuilder.tool(
        name: String,
        description: String,
        timeoutMs: Int,
        required: JsonObjectBuilder.() -> Unit = {},
        optional: JsonObjectBuilder.() -> Unit = {},
    ) {
        put(name, buildJsonObject {
            put("description", JsonPrimitive(description))
            put("required", buildJsonObject(required))
            put("optional", buildJsonObject {
                optional()
                if (name == "phone.run") param("resume_from", "string", "Previous operation ID to resume trailing WAIT/SEE checks.")
                if (name in mutations) param("operation_id", "string", "Unique ID per intended write (reuse only on identical retry).")
                if (name in expectCapable) {
                    param("expect_text", "string", "Wait until this exact label appears after the action; returns expect_matched.")
                    param("expect_gone", "string", "Wait until this exact label disappears; returns expect_matched.")
                    param("expect_package", "string", "Wait until active package matches; returns expect_matched.")
                    param("expect_timeout_s", "number", "Assertion wait limit in seconds (0.5..10, default 3).")
                }
                if (name == "phone.tap" || name == "phone.type")
                    param("ref", "string", "Single-use @N from screen_dsl or focused_ref. Include observation_id, no other selector. Type requires inp.")
                if (name == "phone.tap" || name == "phone.wait") {
                    param("role", "string", "Exact class short name.")
                    param("within", "string", "Nearest ancestor resource ID.")
                    param("row", "integer", "Zero-based collection row.")
                    param("region", "string", "Vertical third: top, middle, bottom.")
                }
            })
            put("timeout_ms", JsonPrimitive(timeoutMs))
        })
    }

    private fun JsonObjectBuilder.param(name: String, type: String, description: String) {
        put(name, buildJsonObject {
            put("type", JsonPrimitive(type))
            put("description", JsonPrimitive(description))
        })
    }
}
