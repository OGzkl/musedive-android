// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import gg.neighbor.musedive.core.command.ActionResults.Companion.fail
import gg.neighbor.musedive.core.link.GadgetTools
import gg.neighbor.musedive.core.link.LinkResult
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive

/** Told when Muse starts and ends a command, for the working and finished cues. */
interface CommandListener {
    fun started(command: String) {}
    fun progress(command: String, index: Int, total: Int) {}
    fun finished(command: String, ok: Boolean) {}

    object None : CommandListener
}

/**
 * Carries out Muse's `phone.*`, `camera.capture` and `device.health` calls on [phone], one at a time in arrival
 * order, and answers with the iPhone's result shapes. `device.guide` is answered by the session itself.
 */
class PhoneDispatcher(
    phone: PhoneActions,
    private val clock: Clock,
    private val owner: () -> OwnerPolicy = { OwnerPolicy() },
    museConnected: () -> Boolean = { true },
    upload: suspend (ByteArray) -> String? = { null },
    private val listener: CommandListener = CommandListener.None,
    val trace: CommandTrace = CommandTrace(),
    private val gate: CommandGate = CommandGate(),
    private val onHandoff: (() -> Unit)? = null,
) {
    private val device = phone
    // The gate grants only one command access to these counters at a time.
    private var readMs = 0L
    private var screenReads = 0
    private var visionMs = 0L
    private var settleMs = 0L
    private var imageMs = 0L
    private var encodes = 0
    private var captures = 0
    private var imageBytes = 0
    private var uploadMs = 0L
    private var steps = emptyList<Long>()
    private val operations = Operations()
    private var active: Operations.Entry? = null
    private var epoch = 0L
    private var inspected: Triple<String?, Int, Long>? = null
    private fun stamp() = Triple(device.activePackage(), device.windowId(), if (device.strictFreshness) device.lastEventMs() else 0L)

    private val pendingSync = java.util.concurrent.atomic.AtomicBoolean(false)
    private val syncVersion = java.util.concurrent.atomic.AtomicLong()
    private var touchAtStart = 0L
    private var lastScreen: ScreenSnapshot? = null
    private var hadImage = false

    fun requireResync() { pendingSync.set(true) }

    private fun checkTouch() {
        if (device.touchEpoch() != touchAtStart) throw HumanRequired()
    }

    private suspend fun resync(command: String): JsonObject {
        frames.clear()
        history.clear()
        results.feedback.reset()
        notAllowed("phone.screen")?.let { return it }
        val read = screens.screen(Params(JsonObject(mapOf("include_image" to JsonPrimitive(false),
            "upload" to JsonPrimitive(false), "ocr" to JsonPrimitive(false)))))
        val payload = read["payload"] as? JsonObject ?: return read
        checkTouch()
        if (epoch != gate.generation || "observation_id" !in payload || payload["tree_complete"] != JsonPrimitive(true))
            return fail("resync incomplete; read screen again")
        pendingSync.set(false)
        // Reject queued work without invalidating the observation just issued.
        syncVersion.incrementAndGet()
        val fresh = JsonObject(payload + ("resynced" to JsonPrimitive(true)))
        return if (command == "phone.screen") LinkResult.ok(fresh)
            else fail("resynced; command not executed, replan", fresh)
    }

    private fun guardWindow() {
        if (onHandoff != null && ScreenSafety.privateWindow(device.visiblePackages(), device.activePackage()))
            throw HumanRequired()
    }

    private suspend fun beforeInput() {
        checkTouch()
        val entry = active ?: throw InputStopped()
        if (epoch != gate.generation || notAllowed(entry.command) != null) throw InputStopped()
        guardWindow()
        if (onHandoff != null && inspected != stamp()) {
            // A new window must not inherit the coordinates authorized by an earlier observation.
            if (entry.command == "phone.tap") throw InputStopped()
            if (entry.command !in setOf("phone.home", "phone.back", "phone.open") &&
                (phone.snapshot() == null || inspected != stamp())) throw InputStopped()
            if (epoch != gate.generation || notAllowed(entry.command) != null) throw InputStopped()
        }
        checkTouch()
        device.controlLight(true)
        entry.attempted = true
    }
    private val phone = object : CheckedInputs(device, ::beforeInput) {
        override suspend fun tap(x: Double, y: Double, kind: TapKind, target: ScreenItem?): String? {
            checkTouch()
            val snap = lastScreen
            if (target != null && snap != null) {
                audit(this, snap, target)
                hadImage = false
            }
            return super.tap(x, y, kind, target)
        }
        override suspend fun snapshot(): ScreenSnapshot? {
            val start = clock.nowMs()
            guardWindow()
            val before = stamp()
            screenReads++
            val snap = try { device.snapshot() } finally { readMs += clock.nowMs() - start }
            if (onHandoff != null && snap != null) {
                if (ScreenSafety.privateWindow(snap.visiblePackages, snap.packageName) ||
                    snap.protectedContent || ScreenSafety.risky(snap.items)) throw HumanRequired()
                inspected = before.takeIf { !snap.incomplete && before == stamp() }
            }
            lastScreen = snap
            return snap
        }
        override suspend fun focusedField(): TextField? {
            guardWindow()
            return device.focusedField()?.also { if (onHandoff != null && it.password) throw HumanRequired() }
        }
        override suspend fun screenshot(request: ShotRequest): Screenshot {
            guardWindow()
            val start = clock.nowMs()
            return try {
                device.screenshot(request).also {
                    visionMs += request.vision?.elapsed ?: 0L
                    if (it is Screenshot.Local) captures += it.captures
                    if (it is Screenshot.Jpeg) {
                        encodes += it.encodes
                        captures += it.captures
                        imageBytes += it.bytes.size
                    }
                }
            } finally { imageMs += clock.nowMs() - start }
        }
    }
    private suspend fun audit(source: PhoneActions, snap: ScreenSnapshot, target: ScreenItem) {
        ConsistencyAudit.check(source, frames, snap, target, results.feedback.retrying(), hadImage)
    }

    private val frames = VisualFrame(this.phone, clock, gate, owner)
    private val history = DeltaHistory(clock)
    private val results = ActionResults(this.phone, clock, owner, frames, history) { settleMs += it }
    private val actions = ActionCommands(this.phone, clock, results, owner, frames)
    private val typing = TypeCommand(this.phone, clock, results, actions)
    private val screens = ScreenCommands(this.phone, results, owner, museConnected, frames, clock, history, trace) { bytes ->
        val start = clock.nowMs()
        try { upload(bytes) } finally { uploadMs += clock.nowMs() - start }
    }
    @Volatile private var running: Deferred<JsonObject>? = null
    @Volatile private var stopping = false

    suspend fun handle(command: String, params: JsonObject) = handlePaired("local", command, params)

    suspend fun handlePaired(scope: String, command: String, params: JsonObject): JsonObject {
        if (command == "device.health") return screens.health()
        if (command !in GadgetTools.names) return fail("unknown command: $command")
        val generation = gate.generation
        if (command !in GadgetTools.mutations && command != "phone.operation")
            return dispatch(command, params, null, generation)
        notAllowed(command)?.let { return JsonObject(it + ("payload" to JsonObject(mapOf(
            "delivery" to JsonPrimitive("not_sent"), "status" to JsonPrimitive("blocked"))))) }
        var cached: JsonObject? = null
        val op = operations.begin(scope, command, params) { cached = it } ?: return checkNotNull(cached)
        try {
            return checkNotNull(op.finish(dispatch(command, params, op, generation)))
        } finally {
            if (op.state == "in_flight") op.finish(null)
        }
    }

    private suspend fun dispatch(command: String, params: JsonObject, op: Operations.Entry?, generation: Long): JsonObject {
        val arrived = clock.nowMs()
        val version = syncVersion.get()
        val touch = device.touchEpoch()
        val ticket = gate.reserve(CommandLimits.queueLimitMs(GadgetTools.timeoutSeconds(command), command))
        listener.started(command)
        if (!gate.enter(ticket)) {
            return done(command, arrived, fail("another phone action is still running (queue timeout)"))
        }
        val queue = clock.nowMs() - arrived
        touchAtStart = touch
        lastScreen = null
        active = op
        results.feedback.begin(command, params)
        inspected = null
        epoch = generation
        readMs = 0
        screenReads = 0
        visionMs = 0L
        settleMs = 0
        imageMs = 0
        captures = 0
        encodes = 0
        imageBytes = 0
        uploadMs = 0
        steps = emptyList()
        try {
            val result = try {
                hadImage = command in setOf("phone.tap", "phone.type", "phone.run") && frames.hasFreshImage()
                if (generation != gate.generation || version != syncVersion.get()) fail("stale command")
                else notAllowed(command) ?: stoppable {
                    if (!(command == "phone.tap" && "frame_id" in params) &&
                        !(command in setOf("phone.tap", "phone.type") && "observation_id" in params)) frames.clear()
                    checkTouch()
                    guardWindow()
                    if (pendingSync.get()) resync(command) else {
                        listener.progress(command, 0, 0)
                        perform(command, Params(params), arrived).also { checkTouch() }
                    }
                }
            } catch (_: HumanRequired) {
                requireResync()
                gate.expireAll()
                frames.clear()
                history.clear()
                onHandoff?.invoke()
                fail("human_required", mapOf("requires_human" to JsonPrimitive(true)))
            } catch (conflict: AuditBlocked) {
                frames.clear()
                history.clear()
                conflict.result()
            } catch (_: InputStopped) {
                fail("input stopped by owner or session change")
            }
            return done(command, arrived, result, queue)
        } finally {
            if (op?.attempted == true) device.controlLight(false, generation != gate.generation)
            lastScreen = null
            active = null
            gate.leave()
        }
    }

    /** The owner pressed Stop: the running command ends and the waiting ones are dropped. */
    fun stopAll() {
        device.controlLight(false, immediate = true)
        stopping = true
        gate.expireAll()
        running?.cancel()
    }

    /** Muse went away: what waits in line would run for no one. */
    fun museGone() {
        gate.expireAll()
        device.controlLight(false, immediate = true)
    }

    private fun done(command: String, arrived: Long, result: JsonObject, queue: Long? = null): JsonObject {
        val ok = result["ok"]?.jsonPrimitive?.boolean == true
        val error = (result["error"] as? JsonPrimitive)?.content
        val elapsed = clock.nowMs() - arrived
        val body = result["payload"] as? JsonObject
        val entry = CommandTrace.Entry(command, ok, CommandTrace.code(if (ok) null else error), elapsed, arrived)
        trace.note(if (queue == null) entry.copy(queueMs = elapsed) else entry.copy(queueMs = queue,
            readMs = readMs, settleMs = settleMs, imageMs = imageMs, uploadMs = uploadMs, steps = steps,
            recovered = body?.get("recovered") == JsonPrimitive(true) || body?.get("via") == JsonPrimitive("launcher_fallback"),
            unverified = body?.get("expect_matched") == JsonPrimitive(false) ||
                (body?.get("expect_matched") != JsonPrimitive(true) &&
                    (body?.get("outcome") == JsonPrimitive("foreground_only") || body?.containsKey("loop_warning") == true)),
            visionMs = visionMs, screenReads = screenReads,
            captures = captures, encodes = encodes, imageBytes = imageBytes))
        listener.finished(command, ok)
        return result
    }

    private fun notAllowed(command: String): JsonObject? {
        if (!phone.readiness().accessibility) return fail(NOT_READY)
        val policy = owner()
        if (policy.paused) { requireResync(); return fail("paused by the owner") }
        // Leaving a blocked app is allowed; its screen is still never read (ActionResults.readable).
        val leaves = command == "phone.home" || command == "phone.back" || command == "phone.open"
        if (!leaves && policy.blocksAny(phone.visiblePackages())) return fail(ActionCommands.BLOCKED)
        return null
    }

    private suspend fun stoppable(work: suspend () -> JsonObject): JsonObject = coroutineScope {
        stopping = false
        val job = async { work() }
        running = job
        try {
            job.await()
        } catch (e: CancellationException) {
            if (!currentCoroutineContext().isActive || !stopping) throw e
            if (pendingSync.get() && device.touchEpoch() != touchAtStart)
                fail("human_required", mapOf("requires_human" to JsonPrimitive(true)))
            else fail("stopped by the owner")
        } finally {
            running = null
        }
    }

    private suspend fun perform(command: String, p: Params, arrived: Long): JsonObject = when (command) {
        "phone.screen" -> screens.screen(p)
        "phone.wait" -> PageQueries(phone, clock, owner).waitFor(p, screens::sample)
        "phone.read_list" -> PageQueries(phone, clock, owner).readList(p)
        "camera.capture" -> screens.capture(p)
        "phone.tap" -> actions.tap(p)
        "phone.type" -> typing.run(p)
        "phone.key" -> actions.key(p)
        "phone.swipe" -> actions.swipe(p)
        "phone.back" -> actions.back(p)
        "phone.home" -> actions.home()
        "phone.open" -> actions.open(p)
        "phone.run" -> PlanCommand(phone, clock, owner, operations, results, listener, ::checkTouch) { steps = it }
            .run(p, arrived, checkNotNull(active))
        else -> fail("unknown command: $command")
    }

    companion object {
        const val NOT_READY = "Android not ready: turn on MuseDive in Settings > Accessibility"
    }
}
