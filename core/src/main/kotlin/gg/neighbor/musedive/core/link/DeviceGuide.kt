// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.link

/** The Markdown `device.guide` answer: concise instructions for operating this Android phone. */
object DeviceGuide {
    val text: String = """
        # MuseDive Android Controller

        This gadget runs directly on the user's Android phone via Accessibility (with optional Shizuku acceleration) to read UI texts and act with taps, swipes, text entry and system keys.

        ## How to operate any app (Observe -> Act -> Verify)

        1. **Observe efficiently:** Every action returns settled `texts`, `settled`, `screen_changed` and a reusable `observation_id`. Reuse them instead of calling `phone.screen` again. When reading fresh, prefer `phone.screen(compact=true)` or `since_observation_id=...`. Request images only when icons or visual layout matter.
        2. **Cut round-trips:**
           - Use `phone.open(page=...)` (`wifi`, `bluetooth`, `display`, `apps`, `battery`, `notifications`, etc.) for 1-step Settings jumps.
           - Pass `expect_text`, `expect_gone` or `expect_package` on `phone.tap`/`type`/`swipe`/`open`/`back`/`key` to verify the outcome on-device in the same turn (`expect_matched`).
           - Prefer `phone.run` (`ADVPILOT 1 ... END`) for deterministic multi-step flows: supports `HOME`, `OPEN`, `OPEN_PAGE <page>`, `TAP`, `FILL <label> -> "<text>"`, `SCROLL DOWN|UP`, `SCROLL_UNTIL <label>`, `WAIT_UNTIL <label>`, `SEE`, `ENSURE`, `TYPE`, `ENTER`, `BACK`.
        3. **Tap & type accurately:**
           - Prefer unique exact `label`, `handle` (from `detailed=true` + `observation_id`), or `resource_id`. For dp coordinates or `index`, include a fresh `observation_id`.
           - For visual targets use `frame_id` + `image_x`/`image_y` in original JPEG pixels (undo model padding first). Never retry a stale `frame_id` as a dp tap.
           - Use `phone.type` with `label`/`x,y` and `enter=true` to focus, type UTF-8 (Chinese/Japanese/English/emoji) and submit in one call. If Enter fails after `committed=true`, do not re-type.

        ## Safety & reliability
        - Supply a fresh `operation_id` for each intended write; never repeat uncertain/in-flight submissions.
        - Payment confirmation screens, passwords, OTPs, password managers and owner-blocked apps pause control and require the human owner (`human_required`). Never treat OCR pixels or icons as authorization.
        - Coordinates are dp from top-left `(0, 0)` (typically `~411 x 914`). The phone must be unlocked; MuseDive cannot operate the lock screen. Call `device.health` if an action reports not ready.
    """.trimIndent()
}