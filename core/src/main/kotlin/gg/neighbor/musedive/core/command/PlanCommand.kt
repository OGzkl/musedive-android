package gg.neighbor.musedive.core.command

import gg.neighbor.musedive.core.command.ActionResults.Companion.fail
import gg.neighbor.musedive.core.link.GadgetTools
import gg.neighbor.musedive.core.plan.PilotPlan.Step
import gg.neighbor.musedive.core.plan.PlanExecutor
import gg.neighbor.musedive.core.plan.PlanText
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.json.*

internal class PlanCommand(
    private val phone: PhoneActions,
    private val clock: Clock,
    private val owner: () -> OwnerPolicy,
    private val operations: Operations,
    private val results: ActionResults,
    private val listener: CommandListener,
    private val checkTouch: () -> Unit,
    private val onTimes: (List<Long>) -> Unit,
) {
    suspend fun run(p: Params, arrived: Long, op: Operations.Entry): JsonObject {
        val text = p.string("plan") ?: return fail("phone.run requires plan")
        val plan = try {
            PlanText.parse(text)
        } catch (e: PlanText.ParseError) {
            return fail("invalid plan: ${e.message}")
        }
        val limit = CommandLimits.planLimitMs(GadgetTools.timeoutSeconds("phone.run") ?: 120.0, clock.nowMs() - arrived)
        val start = clock.nowMs()
        val previous = operations.prepare(op, text, p.string("resume_from"))
        val offset = previous?.completed ?: 0
        if (p.has("resume_from")) {
            val rest = plan.steps.drop(offset)
            if (previous == null || previous.window < 0 || previous.pkg == null ||
                phone.windowId() != previous.window || phone.activePackage() != previous.pkg ||
                rest.lastOrNull() !is Step.See ||
                rest.any { it !is Step.See &&
                    it !is Step.Wait })
                return fail("resume requires matching plan, same window and read-only checks")
            op.completed = offset
            op.progress = previous.progress.take(offset)
        }
        val executor = PlanExecutor(phone, clock, owner, onStep = { index, step ->
            checkTouch()
            val name = when (step) {
                is Step.Tap, is Step.Ensure -> "phone.tap"
                is Step.Fill, is Step.Type, Step.Enter -> "phone.type"
                is Step.Scroll, is Step.ScrollUntil -> "phone.swipe"
                is Step.Open, is Step.OpenPage -> "phone.open"
                Step.Home, Step.Back -> "phone.back"
                else -> "phone.wait"
            }
            listener.progress(name, index, plan.steps.size)
        }, onCompleted = { index, baseline ->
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
        onTimes(report.steps.map { it.ms })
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
}
