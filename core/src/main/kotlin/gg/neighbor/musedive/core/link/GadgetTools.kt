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
 * The tools this phone registers with Muse (`commands_v2`). Names, parameter names, types and timeouts are those
 * of MuseDive for iPhone, so instructions written for the iPhone keep working; descriptions say how Android does it.
 */
object GadgetTools {
    val mutations = setOf("phone.tap", "phone.type", "phone.key", "phone.swipe", "phone.open",
        "phone.home", "phone.back", "phone.run", "phone.read_list")
    const val SCREEN_UPLOAD_PATH = "gadget-data/android-screen.jpg"

    private const val RESULT =
        " Reuse returned texts, settled and screen_changed before reading again. Prefer phone.run for predictable, low-risk sequences."

    val commands: JsonObject = buildJsonObject {
        tool("camera.capture", "Get a JPEG of the screen for icons or images, without reading texts. Needs Android 11 or later.", 30000,
            optional = {
                param("quality", "number", "JPEG quality 0.3-0.85 (default 0.78).")
                param("region", "string", "Optional detail crop, normalized left,top,right,bottom. Use image coordinates relative to this crop with frame_id.")
            })
        tool("phone.screen",
            "Read the screen size in dp and its texts from the accessibility tree: x, y is each text's centre to tap, w, h its size; " +
                "entries may add editable, focused, checked, selected, hint or password. Use include_image=false, upload=false for text. " +
                "Only request a JPEG for icons or images.", 30000,
            optional = {
                param("layout", "string", "cards for collection rows/columns, chat for top-to-bottom alignment hints (not sender identity).")
                param("detailed", "boolean", "Add roles and list positions. No image transfer by default.")
                param("compact", "boolean", "Collapse multi-text list rows and shorten package resource IDs for lower token cost. No image transfer by default.")
                param("vision", "boolean", "Local icon candidates for unlabelled clickable nodes and a comparison baseline. No image transfer by default.")
                param("compare_frame_id", "string", "Compare with the preceding vision frame within 10s. changed_tiles is a 16x24 row-major grid. Changes do not prove completion.")
                param("since_observation_id", "string", "Opt in to compact text_delta for the last screen. Resize the previous texts to size then replace indicated zero-based rows. Otherwise returns full texts.")
                param("prefer", "string", "Prioritize texts containing this task keyword when trimming a long screen.")
                param("ocr_region", "string", "Optional with ocr=true. Normalized left,top,right,bottom e.g. 0,0,1,0.5. Minimum 32 pixels per side. Only crops OCR, not image transfers.")
                param("ocr", "boolean", "Opt in to local Chinese OCR from native pixels on non-sensitive screens. Returns ocr_pixels in frame pixels, no image transfer by default.")
                param("include_image", "boolean", "Set true for visual tasks only. Default depends on phone speed setting. Android 11+.")
                param("upload", "boolean", "Set false unless a separate JPEG file at $SCREEN_UPLOAD_PATH is needed. Default depends on speed setting.")
            })
        tool("phone.tap", "Tap an observed dp point or exact screen text label.$RESULT", 45000,
            optional = {
                param("x", "number", "Horizontal coordinate in dp (0..width, e.g. 0..411).")
                param("y", "number", "Vertical coordinate in dp (0..height, e.g. 0..914).")
                param("label", "string", "Visible text label to locate and tap instead of x,y.")
                param("resource_id", "string", "Exact resource_id from the current screen. Must be unique in the active app, optionally narrowed by exact label.")
                param("handle", "string", "Single-use detailed screen control handle. Requires its observation_id, no other selector.")
                param("index", "integer", "Zero-based exact match index. Requires observation_id.")
                param("observation_id", "string", "Latest phone.screen ID, required for dp or index. Single use, 10 seconds.")
                param("frame_id", "string", "For visual taps use the latest JPEG frame_id once within 10 seconds with image_x and image_y only, instead of dp or labels.")
                param("image_x", "number", "Horizontal pixel in the original JPEG before model resizing or padding.")
                param("image_y", "number", "Vertical pixel in the original JPEG before model resizing or padding.")
                param("double", "boolean", "Double-tap instead of single tap (default false).")
                param("long_press_ms", "integer", "Long-press duration in ms (100..2000).")
                param("wait_s", "number", "Fixed delay in seconds (0.1-5); omit to wait until the screen settles (recommended).")
            })
        tool("phone.type",
            "Type in the focused field, or give x,y or label with optional index to tap the field first. Use enter=true to type and " +
                "press Enter in one call. Japanese, emoji and newlines go in one step. Returns method, committed (true when the field " +
                "reads back the text), tapped_x and tapped_y when tapped, and enter_sent when Enter was asked. Failures include " +
                "payload.stage (focus, insert, verify or enter). If committed is false, check the field before retrying; if Enter " +
                "failed after committed=true, do not type the text again.$RESULT", 60000,
            required = { param("text", "string", "Exact UTF-8 text to enter (supports Japanese, Kanji, English, spaces, emoji, newlines).") },
            optional = {
                param("x", "number", "Field x in dp, paired with y.")
                param("y", "number", "Field y in dp, paired with x.")
                param("label", "string", "Tap this screen text label before typing.")
                param("index", "number", "Zero-based exact label match. Requires observation_id.")
                param("observation_id", "string", "Latest phone.screen ID, required for dp or index.")
                param("enter", "boolean", "Press Enter/Return after entering text (default false).")
                param("clear", "boolean", "Replace the field's existing text instead of adding to it (default false).")
                param("refocus", "boolean", "Accepted for iPhone compatibility; ignored on Android.")
                param("method", "string",
                    "auto (default) tries set_text, then paste, then ime until the text is verified. Explicit options are set_text, " +
                        "paste and ime (Android 13 or later). iPhone names map: keyboard_ext to set_text, clipboard_hop to paste, hid and romaji to ime.")
            })
        tool("phone.key", "Press a key or shortcut (e.g. enter, backspace, back, home, recents, notifications, ctrl+a, ctrl+v).$RESULT", 15000,
            required = { param("key", "string", "Key name or modifier combo joined by +.") })
        tool("phone.swipe", "Swipe by direction or from (from_x, from_y) to (to_x, to_y) in dp.$RESULT", 30000,
            optional = {
                param("direction", "string", "Scroll/swipe direction: down, up, left, right.")
                param("from_x", "number", "Start x in dp.")
                param("from_y", "number", "Start y in dp.")
                param("to_x", "number", "End x in dp.")
                param("to_y", "number", "End y in dp.")
                param("fling", "boolean", "Release immediately for inertial scrolling (default false).")
                param("speed", "integer", "Gesture speed 1..40 (default 12).")
            })
        tool("phone.open", "Open an installed app by its launcher name or package name.$RESULT", 45000,
            required = {
                param("name", "string",
                    "App name as shown under its icon on this phone, or its package name (e.g. com.android.settings). " +
                        "System apps follow the phone's language (設定 for Settings).")
            },
            optional = {
                param("page", "string", "Optional allow-listed Android Settings sub-page for direct jump (wifi, bluetooth, display, storage, sound, location, date, apps, accessibility, battery, notifications).")
            })
        tool("phone.home", "Go to the Home screen.$RESULT", 30000)
        tool("phone.back", "Press Android Back.$RESULT", 20000)
        tool("phone.run",
            "Prefer one verified plan over repeated calls for predictable navigation. Stop before sensitive actions. " +
                "Start with ADVPILOT 1, then up to 16 steps, then END. Separate by newlines or semicolons. HOME, OPEN name, TAP exact " +
                "text label only, SEE label, BACK, SCROLL UP or DOWN, WAIT 0.2-5, TYPE text, ENTER. Use | for alternate names or " +
                "labels. ENSURE control -> goal is for same-app navigation only: skip if goal already visible, otherwise tap control once and verify goal. " +
                "Never use ENSURE for submissions. Verify the last action with SEE. Returns final screen texts and settled.", 120000,
            required = { param("plan", "string", "ADVPILOT 1 plan text.") })
        tool("phone.operation", "Query a recent operation without re-executing it. Memory only, last 256 operations.", 15000,
            required = { param("operation_id", "string", "Original operation ID.") })
        tool("phone.wait", "Wait for all given conditions on two consecutive reads. Does not send input.", 30000,
            optional = {
                param("package", "string", "Expected foreground package.")
                param("label", "string", "Exact text to appear.")
                param("text_gone", "string", "Exact text to disappear from the same page.")
                param("visual_stable", "boolean", "Also require a stable tree and under 2% sampled color changes or a small recurring animation. Use only when a transition is uncertain. No image upload.")
                param("resource_id", "string", "Exact resource ID to appear.")
                param("timeout_ms", "integer", "100 to 10000 milliseconds, default 5000.")
            })
        tool("phone.read_list", "Read one visible Android Settings list, scrolling down at most three times. Leaves it scrolled. Never use for private content.", 30000,
            optional = {
                param("max_scrolls", "integer", "0 to 3, default 2.")
                param("stop_text", "string", "Stop after observing this exact row label.")
            })
        tool("device.health",
            "Report Android MuseDive status: the accessibility service, screenshots, input method access, the Muse link and the screen size in dp.", 15000)
        tool("device.guide", "Return the Markdown guide explaining how to see and operate any app on this Android phone.", 15000)
    }

    val names: Set<String> get() = commands.keys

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
                if (name == "phone.run") param("resume_from", "string", "Previous operation ID. New ID and identical plan required. Only trailing WAIT/SEE checks ending in SEE can resume, in the same window.")
                if (name in mutations) param("operation_id", "string", "New random ID per intended action. Reuse only for an identical retry within the current journal.")
                if (name == "phone.tap" || name == "phone.wait") {
                    param("role", "string", "Exact class short name.")
                    param("within", "string", "Nearest ancestor resource ID.")
                    param("description", "string", "Exact content description.")
                    param("placeholder", "string", "Exact hint text.")
                    param("row", "integer", "Zero-based collection row.")
                    param("region", "string", "Vertical third: top, middle, bottom.")
                    param("editable", "boolean", "Match editability.")
                    param("focused", "boolean", "Match input focus.")
                    param("clickable", "boolean", "Match node clickability.")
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
