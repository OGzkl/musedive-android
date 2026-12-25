package gg.neighbor.musedive.core.command

import gg.neighbor.musedive.core.link.LinkResult
import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.json.*

/** In-memory only. No screen, plan, credential or input text is retained. */
internal class Operations {
    private val salt = UUID.randomUUID().toString()
    private val entries = linkedMapOf<Pair<String, String>, Entry>()
    private val valid = Regex("[A-Za-z0-9._:-]{1,96}")
    class Entry(val scope: String, val id: String, val command: String, val digest: List<Byte>) {
        var planKey: List<Byte>? = null
        var pkg: String? = null
        var window = -1
        var baseline: Int? = null
        @Volatile var progress = emptyList<String>()
        @Volatile var attempted = false
        @Volatile var completed = 0
        @Volatile var state = "in_flight"
        @Volatile var successful = false
        fun summary() = buildJsonObject {
            put("operation_id", id)
            put("command", command)
            put("delivery", state)
            put("completed_steps", completed)
            if (progress.isNotEmpty()) put("steps", JsonArray(progress.map(::JsonPrimitive)))
        }
        fun finish(result: JsonObject?): JsonObject? {
            val payload = result?.get("payload") as? JsonObject ?: JsonObject(emptyMap())
            successful = result?.get("ok") == JsonPrimitive(true)
            state = when {
                successful && (payload["outcome"] == JsonPrimitive("verified") ||
                    (payload["committed"] == JsonPrimitive(true) && "enter_sent" !in payload)) -> "verified"
                !attempted -> "not_sent"
                successful -> "delivered"
                else -> "unknown"
            }
            return result?.let {
                val error = (it["error"] as? JsonPrimitive)?.content.orEmpty()
                val status = when {
                    error.startsWith("ambiguous") -> "ambiguous"
                    error.startsWith("stale") || error.startsWith("screen changed") -> "stale"
                    error.contains("blocked") || error.contains("stopped by") || error.contains("paused") -> "blocked"
                    else -> state
                }
                JsonObject(it + ("payload" to JsonObject(payload + summary() + ("status" to JsonPrimitive(status)))))
            }
        }
    }

    @Synchronized fun begin(scope: String, command: String, params: JsonObject, reject: (JsonObject) -> Unit): Entry? {
        val id = if ("operation_id" in params) Params(params).string("operation_id")
            else if (command != "phone.operation") UUID.randomUUID().toString() else null
        if (id == null || !valid.matches(id)) {
            reject(LinkResult.error("invalid operation_id"))
            return null
        }
        val key = scope to id
        val old = entries[key]
        if (command == "phone.operation") {
            reject(old?.let { LinkResult.ok(it.summary()) } ?: LinkResult.error("unknown operation; inspect before retry",
                buildJsonObject { put("delivery", "unknown") }))
            return null
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(
            (salt + command + JsonObject(params.toSortedMap())).toByteArray()).toList()
        if (old != null) {
            val summary = old.summary()
            val replay = JsonObject(summary + ("replayed" to JsonPrimitive(true)))
            reject(when {
                digest != old.digest -> LinkResult.error("operation_id conflict", buildJsonObject { put("delivery", "conflict") })
                summary["delivery"] == JsonPrimitive("in_flight") -> LinkResult.error("operation in progress", replay)
                old.successful -> LinkResult.ok(replay)
                else -> LinkResult.error("previous attempt failed; inspect before retry", replay)
            })
            return null
        }
        if (entries.size >= 256) {
            val victim = entries.entries.firstOrNull { it.value.state != "in_flight" }
            if (victim == null) {
                reject(LinkResult.error("operation journal busy"))
                return null
            }
            entries.remove(victim.key)
        }
        return Entry(scope, id, command, digest).also { entries[key] = it }
    }

    @Synchronized fun prepare(entry: Entry, plan: String, from: String?): Entry? {
        entry.planKey = MessageDigest.getInstance("SHA-256").digest((salt + plan).toByteArray()).toList()
        if (from == null) return null
        return entries[entry.scope to from]?.takeIf {
            it.state != "in_flight" && !it.successful && it.command == "phone.run" &&
                it.planKey == entry.planKey && it.completed > 0
        }
    }
}
