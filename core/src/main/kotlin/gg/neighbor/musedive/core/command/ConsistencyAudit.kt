package gg.neighbor.musedive.core.command

import kotlinx.serialization.json.JsonPrimitive

/** Never use OCR output as a target. Only a clear contradiction can veto the original tap. */
internal class AuditBlocked(val tree: String, val pixels: String) : Exception() {
    fun result() = ActionResults.fail("visual conflict; observe a fresh frame before replanning", mapOf(
        "consistency_audit" to JsonPrimitive("ocr_tree_mismatch"),
        "tree_text" to JsonPrimitive(tree.take(80)), "ocr_text" to JsonPrimitive(pixels.take(80))))
}

internal object ConsistencyAudit {
    private val price = Regex("""[¥￥$€£]|\d[元块円]|\d+\.\d{2}\b""")
    private val state = Regex("""(?i)^(已)?(开|关|开启|关闭|启用|停用|禁用|on|off|enabled|disabled)$""")
    private val spaces = Regex("""\s+""")
    private val amount = Regex("""(?:[¥￥$€£])?(\d+(?:\.\d+)?)(?:元|块|円)?""")
    private fun clean(s: String) = s.lowercase().replace(spaces, "").replace('￥', '¥')

    fun contradicts(a: String, b: String): Boolean {
        val x = clean(a)
        val y = clean(b)
        if (x.isBlank() || y.isBlank() || x == y) return false
        val ax = amount.matchEntire(x)?.groupValues?.get(1)?.toBigDecimalOrNull()
        val ay = amount.matchEntire(y)?.groupValues?.get(1)?.toBigDecimalOrNull()
        if (ax != null && ay != null) return ax.compareTo(ay) != 0
        if (state.matches(x) && state.matches(y)) {
            fun enabled(s: String) = s.removePrefix("已") in setOf("开", "开启", "启用", "on", "enabled")
            return enabled(x) != enabled(y)
        }
        if (x.contains(y) || y.contains(x)) return false
        val letters = x.filter(Char::isLetterOrDigit).toSet()
        val other = y.filter(Char::isLetterOrDigit).toSet()
        val shortest = minOf(letters.size, other.size)
        return shortest >= 2 && letters.intersect(other).size * 4 <= shortest
    }

    suspend fun check(phone: PhoneActions, frames: VisualFrame, snap: ScreenSnapshot, target: ScreenItem,
                      retry: Boolean, image: Boolean) {
        if (target.editable || target.password || target.text.isBlank() || snap.protectedContent ||
            snap.incomplete || ScreenSafety.risky(snap.items) || ScreenSafety.privateWindow(snap.visiblePackages, snap.packageName)) return
        if (!retry && !image && !price.containsMatchIn(target.text) && !state.matches(target.text) &&
            target.role !in setOf("Switch", "ToggleButton", "CheckBox")) return
        val before = frames.state(snap) ?: throw InputStopped()
        val w = snap.width
        val h = snap.height
        val region = listOf((target.left - 5) / w, (target.top - 6) / h,
            (target.right + 5) / w, (target.bottom + 6) / h).joinToString(",") { it.coerceIn(0.0, 1.0).toString() }
        val v = VisionRequest(true, region, false, false, emptyList(), Point(w, h), "audit/" + frames.key(before))
        val shot = phone.screenshot(ShotRequest(0.75, 0, v) { frames.valid(before, strict = true) })
        if (shot is Screenshot.Unavailable && shot.reason == "protected_content") throw HumanRequired()
        if (!frames.valid(before, strict = true) || shot is Screenshot.Unavailable && shot.reason == "screen_changed")
            throw InputStopped()
        if (shot !is Screenshot.Local || v.width <= 0 || v.height <= 0) return
        val lines = v.lines ?: return
        if (ScreenSafety.risky(lines)) throw HumanRequired()
        val evidence = lines.filter {
            it.text.isNotBlank() && it.centerX * w / v.width in target.left..target.right &&
                it.centerY * h / v.height in target.top..target.bottom
        }.singleOrNull() ?: return
        if (contradicts(target.text, evidence.text)) throw AuditBlocked(target.text, evidence.text)
    }
}
