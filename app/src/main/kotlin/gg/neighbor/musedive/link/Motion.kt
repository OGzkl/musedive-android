package gg.neighbor.musedive.link

import gg.neighbor.musedive.AppStatus
import gg.neighbor.musedive.MuseDiveApp
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlin.random.Random

internal data class HomeMotion(val clip: File? = null, val pending: Boolean = false) {
    companion object { val Waiting = HomeMotion(pending = true) }
}

internal class Motion(app: MuseDiveApp) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val status = app.status
    private val videos = app.pairing.portrait.videos
    private val available = combine(status.link, app.prefs.policy) { link, policy ->
        link == AppStatus.Link.Ready && !policy.paused
    }.distinctUntilChanged()

    val overlay = combine(videos, available, status.working) { files, ready, working ->
        if (ready && working) files["working"] else null
    }.distinctUntilChanged()

    private val schedule = WakeSchedule()
    private val completed = MutableStateFlow(0L)
    fun finished() { completed.value++ }

    private suspend fun FlowCollector<HomeMotion>.playOnce(file: File) {
        val previous = completed.value
        emit(HomeMotion(file))
        // Keep the schedule moving even if the surface is unavailable or playback fails.
        withTimeoutOrNull(7500) { completed.first { it != previous } }
        emit(HomeMotion())
    }
    fun started(file: File) {
        if (file.name.startsWith("waking-")) schedule.played = file
    }

    init {
        scope.launch { status.link.collect { if (it != AppStatus.Link.Ready) schedule.reset() } }
    }

    private val wake = combine(videos, app.pairing.portrait.displayName) { files, name ->
        if (name != null) files["waking"] else null
    }.distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    val home = combine(available, status.appInFront) { ready, front -> ready && front }
        .distinctUntilChanged().transformLatest { active ->
            emit(HomeMotion.Waiting)
            if (!active) return@transformLatest
            if (!schedule.timedOut) {
                val first = withTimeoutOrNull(4000) { wake.filterNotNull().first() }
                if (first == null) schedule.timedOut = true
            }
            emitAll(wake.transformLatest { file ->
                if (file != null && schedule.needsWake(file)) playOnce(file)
                else emit(HomeMotion())
                while (currentCoroutineContext().isActive) {
                    delay(Random.nextLong(15000, 35001))
                    videos.value["idle"]?.let { playOnce(it) }
                }
            })
        }
}

internal class WakeSchedule {
    var played: File? = null
    var timedOut = false

    fun reset() {
        played = null
        timedOut = false
    }

    fun needsWake(file: File): Boolean {
        // A late first download must not replace an already visible ready prompt.
        if (timedOut) {
            timedOut = false
            played = file
            return false
        }
        return played != file
    }
}
