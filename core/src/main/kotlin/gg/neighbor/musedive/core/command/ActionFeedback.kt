package gg.neighbor.musedive.core.command

import kotlinx.serialization.json.*

/** Owned by the dispatcher's serial command gate. Never retain typed strings or screen text. */
internal class ActionFeedback {
    private data class Step(val command: String, val target: Int, val before: Int, val after: Int, val idle: Boolean)
    private val recent = ArrayDeque<Step>()
    private var command = ""
    private var target = 0

    fun reset() = recent.clear()
    fun retrying() = recent.lastOrNull()?.idle == true

    fun begin(name: String, params: JsonObject) {
        command = name
        target = params.filterKeys { it !in setOf("operation_id", "observation_id", "wait_s", "format") &&
            !it.startsWith("expect_") }.hashCode()
    }

    fun record(before: VisualFrame.State?, after: VisualFrame.State?, out: MutableMap<String, JsonElement>, failed: Boolean) {
        val status = when {
            failed -> "error"
            before == null || after == null -> "unknown"
            out["committed"] == JsonPrimitive(true) -> "ok"
            !before.sameStructure(after) -> "ok"
            command == "phone.swipe" -> "scroll_boundary"
            else -> "no_op"
        }
        out["exec_status"] = JsonPrimitive(status)
        if (before == null || after == null) {
            recent.clear()
            return
        }
        fun key(s: VisualFrame.State) = s.copy(tree = 0, event = 0).hashCode()
        val step = Step(command, target, key(before), key(after), status == "no_op" || status == "scroll_boundary")
        if (step.idle && recent.lastOrNull() == step)
            out["loop_warning"] = JsonPrimitive("repeated_no_op_switch_strategy")
        if (recent.size == 5) recent.removeFirst()
        recent.addLast(step)
    }
}
