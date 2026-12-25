package gg.neighbor.musedive.cue

import android.content.Context
import gg.neighbor.musedive.R
import kotlinx.coroutines.flow.MutableStateFlow

internal enum class TaskEnd(val message: Int) {
    DONE(R.string.end_done), FAILED(R.string.end_failed), STOP(R.string.end_stop),
    PAUSE(R.string.end_pause), LOST(R.string.end_lost), EXIT(R.string.end_exit),
    INTERRUPTED(R.string.end_interrupted), PAYMENT(R.string.end_payment), ACCESS(R.string.end_access),
    TIMEOUT(R.string.end_timeout), BLOCKED(R.string.end_blocked), HANDOFF(R.string.end_handoff);

    companion object {
        fun failure(code: String) = when {
            code.contains("timeout", true) || code.contains("timed out", true) -> TIMEOUT
            code.contains("blocked", true) || code.contains("excluded", true) -> BLOCKED
            else -> FAILED
        }
    }
}

/** Only a lifecycle marker and a reason code survive process death. Never persist the conversation. */
internal class TaskJournal(context: Context) {
    private val app = context.applicationContext as? gg.neighbor.musedive.MuseDiveApp
    private val prefs = context.getSharedPreferences("task_outcome", Context.MODE_PRIVATE)
    private val saved = prefs.getString("state", null)
    private var active = false
    val end = MutableStateFlow(if (saved == "active") TaskEnd.INTERRUPTED
        else TaskEnd.values().firstOrNull { it.name == saved })
    val dock = MutableStateFlow(false)

    @Synchronized fun begin() {
        active = true
        prefs.edit().putString("state", "active").apply()
        end.value = null
        dock.value = false
    }

    @Synchronized fun finish(reason: TaskEnd) {
        if (!active) return
        active = false
        prefs.edit().putString("state", reason.name).apply()
        end.value = reason
        if (app != null && app.prefs.agreed.value && app.pairing.paired.value)
            app.chat.add(app.getString(reason.message), notice = true)
        dock.value = true
    }

    @Synchronized fun newTurn() {
        if (!active) {
            end.value = null
            prefs.edit().remove("state").apply()
        }
    }

    @Synchronized fun clear() {
        active = false
        dock.value = false
        newTurn()
    }
}
