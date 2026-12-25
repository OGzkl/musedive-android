# API reference: the tools MuseDive Android offers Muse

Created: 2026-12-16

MuseDive has no server of its own. It connects out to the owner's Muse VM as the gadget "MuseDive Android" and
registers the tools below (`link.register`, `commands_v2`, defined in
`core/src/main/kotlin/gg/neighbor/musedive/core/link/GadgetTools.kt`). Muse calls them with `link.invoke`; the phone
answers with `link.result`.

- **Authentication**: the gadget link itself (Noise XX handshake with the pairing record's node key and access
  token). There is no other way in: no exported activity, service or broadcast accepts commands.
- **Compatibility**: names, parameter names, defaults and timeouts are those of MuseDive for iPhone, so Muse
  instructions written for the iPhone keep working. Android-only additions are optional result keys. No breaking
  change so far.
- **Coordinates** are dp with (0, 0) at the top-left of the whole display (status bar included).
- **Result shape**: `{"ok": true, "payload": {…}}` or `{"ok": false, "error": "…", "payload": {…}}`. Results stay
  inside Muse's 256 KiB control budget (`LinkResult`).

## Errors common to every phone tool

| Error | When |
|---|---|
| `Android not ready: turn on MuseDive in Settings > Accessibility` | The accessibility service is off |
| `paused by the owner` | Pause is on (home screen or notification), or the owner has not agreed to the disclosure |
| `blocked by the owner's settings` | An app on screen (any window, e.g. either half of a split screen) is on the owner's blocked list. Release builds also treat MuseDive's own screens as blocked. `phone.home`, `phone.back` and `phone.open` still work to leave |
| `another phone action is still running (queue timeout)` | An earlier action did not finish in time |
| `stopped by the owner` | The owner pressed Stop while the command ran or waited |

## Action result (shared)

`phone.tap`, `phone.type`, `phone.key`, `phone.swipe`, `phone.back`, `phone.home`, `phone.open` and `phone.run`
wait until the screen settles, then add:

| Key | Meaning |
|---|---|
| `texts` | Screen texts, see `phone.screen` |
| `settled` | `true` when the screen went still, `false` when the 2.5 s cap ended the wait |
| `screen_changed` | Whether the visible texts or their bounds changed (when known) |
| `keyboard_visible` | `true` while an on-screen keyboard shows |

## Tools

### `phone.screen` (30 s)

Set both `include_image` and `upload` to false for a tree-only read without automatic visual processing.
Stable mode normally requests both. Balanced mode can run local OCR on sparse surfaces and inspect unlabeled icons.
Use `ocr=true` with optional `ocr_region` for local text recognition or `vision=true` for icon candidates.
The OCR region limits recognition only. These modes default to no image transfer.

- Use `detailed=true` for control metadata and `handle`, or `compact=true` for collapsed rows.
- `layout="cards"` groups collection cells with row metadata. `layout="chat"` gives geometric alignment in reading order. Alignment alone cannot identify the sender.
- `visual_evidence` links OCR and icon hints to a handle when spatial matching is unambiguous. A `vis_only` box is not an executable control. Coordinates in `box_dp` are display dp.
- A remote request on a recognized protected screen can pause control and return `human_required`. Stop the plan and let the owner take over. Do not retry automatically.

Payload: `width`, `height` (dp); `texts`: a list of `{text, x, y, w, h}` (x, y = centre to tap, w, h = size), top
to bottom then left to right, at most 300 entries of at most 200 characters. Optional keys appear only when true:
`editable`, `focused`, `checked`, `selected`, `hint`, `password`. A password field is always
`{"text": "[password field]", "password": true, …}`. With an image (Android 11+): `format: "jpeg-base64"`,
`data_base64` (up to 540 px short side and 1200 px long side) unless `include_image` is false, and `vm_image_path:
"gadget-data/android-screen.jpg"` when uploaded (as on the iPhone, `upload` works without `include_image`, which keeps
the result small); when no image could be made, `image_unavailable` gives the reason and the texts still come back.
The uploaded screenshot stays in the VM until the next one replaces it.

```json
{"ok": true, "payload": {"width": 411, "height": 914, "texts": [
  {"text": "Search", "x": 205, "y": 120, "w": 300, "h": 48, "editable": true, "hint": true}]}}
```

### `camera.capture` (30 s)

The optional `region` string uses normalized left, top, right, bottom coordinates, e.g. `"0.1,0.2,0.9,0.6"`.
Each edge must span at least 32 source pixels. Only the crop is encoded, up to 1080 px on its long side.
`crop_dp` gives its centre and dimensions on the display. Send crop-relative pixels with the returned `frame_id`.
JPEG `quality` ranges from 0.3 to 0.85 and defaults to 0.78. The response includes `format`, `data_base64`, `width` and `height` in pixels. When the JPEG would not fit the 256 KiB budget, quality and then size go down
until it does (at most about 190 KB). Android 11 or later.

### `phone.tap` (45 s)

Use `handle` with the `observation_id` from the same detailed screen and no other selector.
Observations expire after 10 seconds and are single-use. Read again after any scroll or content change.
Alternatively supply `x`, `y` (dp) with `observation_id`, a unique `label` or a label with `index` and `observation_id`.
Optional parameters include `double`; `long_press_ms` (100–2000); `wait_s` (0.1–5,
fixed wait instead of settling). Payload: `tapped_x`, `tapped_y`, `confirmed_pointer: true`, `width`, `height`,
`via` (`click_action` or `gesture`) + action result. Errors: `phone.tap requires x and y, or label`,
`label not found on screen: <label>`.

### `phone.type` (60 s)

Params: `text` (required, any Unicode); `x`, `y` or `label` (+ `index`) to tap the field first; `enter`; `clear`;
`refocus` (accepted, ignored); `method`: `auto` (normally `set_text`, then `ime`, then `paste`, with IME preferred for appends or known rich controls and successful routes cached by app, class and edit mode),
`set_text`, `paste`, `ime` (Android 13+). iPhone names map: `keyboard_ext` → `set_text`, `clipboard_hop` →
`paste`, `hid` and `romaji` → `ime`.

Payload: `requested_method`, `method`, `length`, `committed` (the field reads back the text), `enter_sent` (when
asked), `tapped_x`/`tapped_y` (when tapped) + action result. Failures add `stage`: `focus`, `insert`, `verify` or
`enter`. Password fields are typed into but never read back (`committed` then comes from the field's length).
A password field that already holds text is never set as a whole (it reads as dots): the text goes in at the caret
with `paste` or `ime`, and if neither works the error asks to retype the whole password with `clear: true`.

### `phone.key` (15 s)

Param: `key`. Names: `enter`/`return`, `backspace`/`delete`, `tab`, `space`, `up`/`down`/`left`/`right`,
`ctrl+a`/`ctrl+c`/`ctrl+x`/`ctrl+v` (`cmd+` too), `esc`/`back`, `home`, `recents`, `notifications`,
`quick_settings`, `power`, `lock`, `screenshot`. Payload: `key`, `via` + action result. Others fail with
`unsupported key on Android: <key>` and the list of names.

### `phone.swipe` (30 s)

Params: `direction` (`down`, `up`, `left`, `right`) or `from_x`, `from_y`, `to_x`, `to_y`; `speed` (1–40, default
12). Payload: action result. Error: `unknown direction: <direction> (use down, up, left, right)`.

### `phone.back` (20 s), `phone.home` (30 s)

No params. `phone.home` adds `outcome` (`verified` or `not_verified`) and `reason` (`ok` or `homeNotReached`).

### `phone.open` (45 s)

Param: `name` (launcher label as shown on this phone, or package name). Payload: `opened`, `package`, `outcome`,
`reason` + action result. Errors: `could not open <name>: appNotFound` with up to 5 similar app names;
`could not open <name>: appNotOpened` when the app did not come to the front within 8 s.

### `phone.run` (120 s)

Param: `plan`, the `ADVPILOT 1` … `END` plan language of the iPhone (up to 16 steps: `HOME`, `OPEN`, `TAP`, `SEE`,
`BACK`, `SCROLL UP|DOWN`, `WAIT`, `TYPE`, `ENTER`, alternatives with `|`). Payload: `outcome`, `reason`,
`failed_step` + action result; failures use the iPhone's `RunReport` texts. Before every step and every look at
the screen the plan checks the owner's settings: a pause, or a blocked app on screen (also one that `OPEN` would
launch), stops it with reason `policy`.

### `device.health` (15 s)

Payload: `ready`, `platform: "android"`, `sdk_int`, `accessibility_enabled`, `screen_sharing` (same as
`accessibility_enabled`, for iPhone-trained prompts), `screenshot_supported`, `ime_access`, `muse_connected`,
`paused`, `screen_width`, `screen_height`.

### `device.guide` (15 s)

Payload: `format: "markdown"`, `guide`: how to see and operate apps on this phone (`core/link/DeviceGuide.kt`).

## Inline assertions (`expect_*`) & extended plans

- `phone.tap`, `phone.type`, `phone.key`, `phone.swipe`, `phone.open` and `phone.back` accept optional `expect_text`, `expect_gone`, `expect_package` and `expect_timeout_s` (0.5..10 s, default 3 s). When supplied, the phone waits on-device for the assertion and returns `expect_matched` in the same round-trip.
- `phone.run` (`ADVPILOT 1 ... END`) supports `OPEN_PAGE <page>`, `FILL <label> -> "<text>"`, `SCROLL_UNTIL <label>` (up to 8 scrolls with end-of-list detection) and `WAIT_UNTIL <label>` (event-driven wait).
- `device.health` includes a compact `metrics` object (`samples`, `ok`, `p50_ms`, `p95_ms`, `read_p50_ms`, `settle_p50_ms`, `events_total`, `events_ignored`, `events_systemui`).