// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import gg.neighbor.musedive.core.command.ActionResults.Companion.fail
import gg.neighbor.musedive.core.link.GadgetTools
import gg.neighbor.musedive.core.plan.PlanExecutor
import gg.neighbor.musedive.core.plan.PlanText
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive

/** Told when Muse starts and ends a command, for the working and finished cues. */
interface CommandListener {
    fun started(command: String) {}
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

    private fun guardWindow() {
        if (onHandoff != null && ScreenSafety.privateWindow(device.visiblePackages(), device.activePackage()))
            throw HumanRequired()
    }

    private suspend fun beforeInput() {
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
        device.controlLight(true)
        entry.attempted = true
    }
    private val phone = object : CheckedInputs(device, ::beforeInput) {
        override suspend fun snapshot(): ScreenSnapshot? {
            val start = clock.nowMs()
            guardWindow()
            val before = stamp()
            val snap = try { device.snapshot() } finally { readMs += clock.nowMs() - start }
            if (onHandoff != null && snap != null) {
                if (ScreenSafety.privateWindow(snap.visiblePackages, snap.packageName) ||
                    snap.protectedContent || ScreenSafety.risky(snap.items)) throw HumanRequired()
                inspected = before.takeIf { !snap.incomplete && before == stamp() }
            }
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
                    if (it is Screenshot.Local) captures = it.captures
                    if (it is Screenshot.Jpeg) {
                        encodes = it.encodes
                        captures = it.captures
                        imageBytes = it.bytes.size
                    }
                }
            } finally { imageMs += clock.nowMs() - start }
        }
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
        val ticket = gate.reserve(CommandLimits.queueLimitMs(GadgetTools.timeoutSeconds(command), command))
        listener.started(command)
        if (!gate.enter(ticket)) {
            return done(command, arrived, fail("another phone action is still running (queue timeout)"))
        }
        val queue = clock.nowMs() - arrived
        active = op
        inspected = null
        epoch = generation
        readMs = 0
        settleMs = 0
        imageMs = 0
        captures = 0
        encodes = 0
        imageBytes = 0
        if (!(command == "phone.tap" && "frame_id" in params) &&
            !(command in setOf("phone.tap", "phone.type") && "observation_id" in params)) frames.clear()
        uploadMs = 0
        steps = emptyList()
        try {
            val result = try {
                if (generation != gate.generation) fail("stale command")
                else notAllowed(command) ?: stoppable { guardWindow(); perform(command, Params(params), arrived) }
            } catch (_: HumanRequired) {
                frames.clear()
                history.clear()
                onHandoff?.invoke()
                fail("human_required", mapOf("requires_human" to JsonPrimitive(true)))
            } catch (_: InputStopped) {
                fail("input stopped by owner or session change")
            }
            return done(command, arrived, result, queue)
        } finally {
            if (op?.attempted == true) device.controlLight(false, generation != gate.generation)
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
        val entry = CommandTrace.Entry(command, ok, CommandTrace.code(if (ok) null else error), elapsed, arrived)
        trace.note(if (queue == null) entry.copy(queueMs = elapsed) else entry.copy(queueMs = queue,
            readMs = readMs, settleMs = settleMs, imageMs = imageMs, uploadMs = uploadMs, steps = steps,
            captures = captures, encodes = encodes, imageBytes = imageBytes))
        listener.finished(command, ok)
        return result
    }

    private fun notAllowed(command: String): JsonObject? {
        if (!phone.readiness().accessibility) return fail(NOT_READY)
        val policy = owner()
        if (policy.paused) return fail("paused by the owner")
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
            fail("stopped by the owner")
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
        "phone.run" -> runPlan(p, arrived)
        else -> fail("unknown command: $command")
    }

    private suspend fun runPlan(p: Params, arrived: Long): JsonObject {
        val text = p.string("plan") ?: return fail("phone.run requires plan")
        val plan = try {
            PlanText.parse(text)
        } catch (e: PlanText.ParseError) {
            return fail("invalid plan: ${e.message}")
        }
        val limit = CommandLimits.planLimitMs(GadgetTools.timeoutSeconds("phone.run") ?: 120.0, clock.nowMs() - arrived)
        val start = clock.nowMs()
        val op = checkNotNull(active)
        val previous = operations.prepare(op, text, p.string("resume_from"))
        val offset = previous?.completed ?: 0
        if (p.has("resume_from")) {
            val rest = plan.steps.drop(offset)
            if (previous == null || previous.window < 0 || previous.pkg == null ||
                phone.windowId() != previous.window || phone.activePackage() != previous.pkg ||
                rest.lastOrNull() !is gg.neighbor.musedive.core.plan.PilotPlan.Step.See ||
                rest.any { it !is gg.neighbor.musedive.core.plan.PilotPlan.Step.See &&
                    it !is gg.neighbor.musedive.core.plan.PilotPlan.Step.Wait })
                return fail("resume requires matching plan, same window and read-only checks")
            op.completed = offset
            op.progress = previous.progress.take(offset)
        }
        val executor = PlanExecutor(phone, clock, owner, onCompleted = { index, baseline ->
            op.pkg = phone.activePackage()
            op.window = phone.windowId()
            op.baseline = baseline
            op.progress = op.progress + "ok"
            op.completed = index
        })
        val report = try {
            executor.run(plan, start + limit, offset, previous?.baseline)
        } catch (e: CancellationException) {
            executor.cancel()
            throw e
        }
        steps = report.steps.map { it.ms }
        if (report.failedStep != null) op.progress = op.progress + report.reason.wire
        if (previous != null && (phone.activePackage() != previous.pkg || phone.windowId() != previous.window))
            return fail("page changed during recovery")
        val fields = mapOf(
            "outcome" to JsonPrimitive(report.outcome.wire),
            "reason" to JsonPrimitive(report.reason.wire),
            "failed_step" to (report.failedStep?.let { JsonPrimitive(it) } ?: JsonNull),
        )
        return results.finish(start, null, fields, verified = report.outcome.wire == "verified",
            error = report.failureText(plan.steps.size))
    }

    companion object {
        const val NOT_READY = "Android not ready: turn on MuseDive in Settings > Accessibility"
    }
}
