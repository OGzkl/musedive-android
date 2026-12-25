// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive

import gg.neighbor.musedive.core.command.ActionSpeed

import android.content.Context
import java.util.UUID
import gg.neighbor.musedive.core.command.OwnerPolicy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The owner's choices. Nothing secret lives here (pairing tokens are in [gg.neighbor.musedive.link.PairingStore]). */
class AppPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var setupStep: String?
        get() = prefs.getString("setup_step", null)
        set(value) = prefs.edit().putString("setup_step", value).apply()

    // Persist before sending the first note so a process restart cannot split the conversation.
    @Synchronized
    fun voiceChat(): UUID? {
        val key = "voice_side_chat"
        val saved = prefs.getString(key, null)
        if (saved != null) return runCatching { UUID.fromString(saved) }.getOrNull()
            ?.takeIf { it.version() == 4 && it.variant() == 2 && it.toString() == saved }
        val id = UUID.randomUUID()
        return id.takeIf { prefs.edit().putString(key, id.toString()).commit() }
    }

    private val resident = MutableStateFlow(prefs.getBoolean("resident", true))
    private val speedChoice = MutableStateFlow(ActionSpeed.entries.firstOrNull {
        it.name == prefs.getString("action_speed", null)
    } ?: ActionSpeed.BALANCED)
    val actionSpeed = speedChoice.asStateFlow()
    private val animations = MutableStateFlow(prefs.getBoolean("task_no_animation", false))
    private val keyboard = MutableStateFlow(prefs.getBoolean("task_no_keyboard", false))
    val taskNoAnimation = animations.asStateFlow()
    val taskNoKeyboard = keyboard.asStateFlow()

    fun setTaskNoAnimation(value: Boolean) {
        animations.value = value
        prefs.edit().putBoolean("task_no_animation", value).apply()
    }

    fun setTaskNoKeyboard(value: Boolean) {
        keyboard.value = value
        prefs.edit().putBoolean("task_no_keyboard", value).apply()
    }

    private val shizuku = MutableStateFlow(prefs.getBoolean(SHIZUKU_ENABLED, false))
    private val strict = MutableStateFlow(prefs.getBoolean(STRICT_FRESHNESS, false))
    val strictFreshness: StateFlow<Boolean> = strict.asStateFlow()
    fun setStrictFreshness(value: Boolean) {
        strict.value = value
        prefs.edit().putBoolean(STRICT_FRESHNESS, value).apply()
    }
    val shizukuEnabled: StateFlow<Boolean> = shizuku.asStateFlow()
    fun setShizukuEnabled(value: Boolean) {
        shizuku.value = value
        prefs.edit().putBoolean(SHIZUKU_ENABLED, value).apply()
    }
    fun setSpeed(value: ActionSpeed) {
        speedChoice.value = value
        prefs.edit().putString("action_speed", value.name).apply()
    }
    val showAvatar = resident.asStateFlow()
    private val taskAvatar = MutableStateFlow(prefs.getBoolean("task_avatar", true))
    val showTaskAvatar = taskAvatar.asStateFlow()

    fun setTaskAvatar(value: Boolean) {
        prefs.edit().putBoolean("task_avatar", value).apply()
        taskAvatar.value = value
    }

    fun setAvatar(value: Boolean) {
        prefs.edit().putBoolean("resident", value).apply()
        resident.value = value
    }

    private val _policy = MutableStateFlow(
        OwnerPolicy(prefs.getBoolean(PAUSED, false), prefs.getStringSet(BLOCKED, emptySet()).orEmpty().toSet()),
    )
    val policy: StateFlow<OwnerPolicy> = _policy.asStateFlow()

    private val _agreed = MutableStateFlow(prefs.getBoolean(AGREED, false))
    /** The prominent disclosure was accepted; no accessibility step comes before it. */
    val agreed: StateFlow<Boolean> = _agreed.asStateFlow()

    /** The owner pressed Start and has not quit: the link comes back after a reboot. */
    var shouldRun: Boolean
        get() = prefs.getBoolean(SHOULD_RUN, false)
        set(value) = prefs.edit().putBoolean(SHOULD_RUN, value).apply()

    fun setPaused(paused: Boolean) {
        prefs.edit().putBoolean(PAUSED, paused).apply()
        _policy.value = _policy.value.copy(paused = paused)
    }

    fun setBlocked(packages: Set<String>) {
        prefs.edit().putStringSet(BLOCKED, packages).apply()
        _policy.value = _policy.value.copy(blockedPackages = packages)
    }

    fun setAgreed(agreed: Boolean) {
        prefs.edit().putBoolean(AGREED, agreed).apply()
        _agreed.value = agreed
    }

    private companion object {
        const val PAUSED = "paused"
        const val BLOCKED = "blocked_packages"
        const val AGREED = "disclosure_agreed"
        const val SHOULD_RUN = "should_run"
        const val SHIZUKU_ENABLED = "shizuku_enabled"
        const val STRICT_FRESHNESS = "strict_freshness"
    }
}
