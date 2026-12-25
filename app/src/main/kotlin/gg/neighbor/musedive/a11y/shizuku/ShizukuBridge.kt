// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.a11y.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import gg.neighbor.musedive.AppPrefs
import gg.neighbor.musedive.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import rikka.shizuku.Shizuku

/** Live runtime availability of the optional Shizuku Shell accelerator. */
enum class ShizukuState {
    NOT_INSTALLED,
    SERVICE_NOT_RUNNING,
    PERMISSION_REQUIRED,
    READY,
}

/** Result of attempting to turn on the Shizuku switch in settings. */
enum class ShizukuToggleResult {
    ENABLED,
    PENDING_PERMISSION,
    NOT_INSTALLED,
    SERVICE_NOT_RUNNING,
    PERMISSION_DENIED,
}

/**
 * Manages optional Shizuku detection, permission gating and resident [IShizukuScreenService] binding.
 * Enforces the strict contract: the switch can only become enabled when a live Shizuku service is running
 * and authorized; if the service stops later, callers seamlessly fall back to [AccessibilityPhone].
 */
object ShizukuBridge {
    internal interface Backend {
        fun isInstalled(context: Context): Boolean
        fun isBinderAlive(): Boolean
        fun hasPermission(): Boolean
        fun requestPermission(requestCode: Int)
        fun registerListeners(onBinderReady: () -> Unit, onBinderDead: () -> Unit, onPermissionResult: (Int, Boolean) -> Unit)
        fun bindUserService(args: Shizuku.UserServiceArgs, connection: ServiceConnection)
        fun unbindUserService(args: Shizuku.UserServiceArgs, connection: ServiceConnection)
    }

    private object RealBackend : Backend {
        override fun isInstalled(context: Context): Boolean = runCatching {
            context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
            true
        }.getOrDefault(false)

        override fun isBinderAlive(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

        override fun hasPermission(): Boolean = runCatching {
            if (!Shizuku.pingBinder()) false
            else if (Shizuku.isPreV11()) false
            else Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

        override fun requestPermission(requestCode: Int) {
            runCatching { Shizuku.requestPermission(requestCode) }
        }

        override fun registerListeners(
            onBinderReady: () -> Unit,
            onBinderDead: () -> Unit,
            onPermissionResult: (Int, Boolean) -> Unit,
        ) {
            runCatching {
                Shizuku.addBinderReceivedListenerSticky { onBinderReady() }
                Shizuku.addBinderDeadListener { onBinderDead() }
                Shizuku.addRequestPermissionResultListener { code, result ->
                    onPermissionResult(code, result == PackageManager.PERMISSION_GRANTED)
                }
            }
        }

        override fun bindUserService(args: Shizuku.UserServiceArgs, connection: ServiceConnection) {
            runCatching { Shizuku.bindUserService(args, connection) }
        }

        override fun unbindUserService(args: Shizuku.UserServiceArgs, connection: ServiceConnection) {
            runCatching { Shizuku.unbindUserService(args, connection, true) }
        }
    }

    private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    private const val REQUEST_CODE = 0x5348

    @Volatile internal var backend: Backend = RealBackend
    @Volatile private var appContext: Context? = null
    @Volatile private var prefsRef: AppPrefs? = null
    @Volatile private var initialized = false
    @Volatile private var pendingEnable = false
    private val remote = MutableStateFlow<IShizukuScreenService?>(null)
    internal val taskConnection: StateFlow<IShizukuScreenService?> = remote
    private var boundService: IShizukuScreenService?
        get() = remote.value
        set(value) { remote.value = value }
    @Volatile private var binding = false
    private var serviceArgs: Shizuku.UserServiceArgs? = null

    private val _state = MutableStateFlow(ShizukuState.NOT_INSTALLED)
    val state: StateFlow<ShizukuState> = _state.asStateFlow()

    private val _lastNotice = MutableStateFlow<ShizukuToggleResult?>(null)
    val lastNotice: StateFlow<ShizukuToggleResult?> = _lastNotice.asStateFlow()

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            binding = false
            boundService = binder?.takeIf { it.pingBinder() }?.let { IShizukuScreenService.Stub.asInterface(it) }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            binding = false
            boundService = null
        }
    }

    fun init(context: Context, prefs: AppPrefs) {
        appContext = context.applicationContext ?: context
        prefsRef = prefs
        if (!initialized) {
            initialized = true
            backend.registerListeners(
                onBinderReady = {
                    val current = refresh(context)
                    if (current == ShizukuState.READY && prefs.shizukuEnabled.value) ensureServiceBound(context)
                },
                onBinderDead = {
                    setTaskBoost(context, prefs, false)
                    boundService = null
                    binding = false
                    pendingEnable = false
                    refresh(context)
                },
                onPermissionResult = { code, granted ->
                    if (code != REQUEST_CODE) return@registerListeners
                    val current = refresh(context)
                    if (pendingEnable) {
                        pendingEnable = false
                        if (granted && current == ShizukuState.READY) {
                            prefs.setShizukuEnabled(true)
                            _lastNotice.value = ShizukuToggleResult.ENABLED
                            ensureServiceBound(context)
                        } else {
                            prefs.setShizukuEnabled(false)
                            _lastNotice.value = if (current == ShizukuState.SERVICE_NOT_RUNNING || current == ShizukuState.NOT_INSTALLED) {
                                ShizukuToggleResult.SERVICE_NOT_RUNNING
                            } else {
                                ShizukuToggleResult.PERMISSION_DENIED
                            }
                        }
                    }
                },
            )
        }
        val current = refresh(context)
        if (current == ShizukuState.READY && prefs.shizukuEnabled.value) ensureServiceBound(context)
    }

    fun refresh(context: Context): ShizukuState {
        val ctx = context.applicationContext ?: context
        appContext = ctx
        val next = when {
            backend.isBinderAlive() -> if (backend.hasPermission()) ShizukuState.READY else ShizukuState.PERMISSION_REQUIRED
            backend.isInstalled(ctx) -> ShizukuState.SERVICE_NOT_RUNNING
            else -> ShizukuState.NOT_INSTALLED
        }
        _state.value = next
        if (next != ShizukuState.READY) {
            boundService?.let { runCatching { it.setTaskBoost(false, taskOwner) } }
            boundService = null
            binding = false
        }
        return next
    }

    /** Attempts to enable Shizuku mode; succeeds only when a live Shizuku service is running and authorized. */
    fun requestEnable(context: Context, prefs: AppPrefs): ShizukuToggleResult {
        prefsRef = prefs
        val current = refresh(context)
        val outcome = when (current) {
            ShizukuState.NOT_INSTALLED -> {
                prefs.setShizukuEnabled(false)
                ShizukuToggleResult.NOT_INSTALLED
            }
            ShizukuState.SERVICE_NOT_RUNNING -> {
                prefs.setShizukuEnabled(false)
                ShizukuToggleResult.SERVICE_NOT_RUNNING
            }
            ShizukuState.PERMISSION_REQUIRED -> {
                pendingEnable = true
                backend.requestPermission(REQUEST_CODE)
                ShizukuToggleResult.PENDING_PERMISSION
            }
            ShizukuState.READY -> {
                pendingEnable = false
                prefs.setShizukuEnabled(true)
                ensureServiceBound(context)
                ShizukuToggleResult.ENABLED
            }
        }
        _lastNotice.value = outcome
        return outcome
    }

    private val taskOwner = android.os.Binder()

    fun setTaskBoost(context: Context, prefs: AppPrefs, enabled: Boolean) {
        val remote = if (enabled) service(context, prefs) else boundService
        if (remote != null) runCatching { remote.setTaskBoost(enabled, taskOwner) }
    }

    fun recoverAccessibility(context: Context, prefs: AppPrefs, componentName: String): Boolean {
        val remote = service(context, prefs) ?: return false
        return runCatching { remote.recoverAccessibility(componentName) }.getOrDefault(false)
    }

    fun disable(prefs: AppPrefs) {
        pendingEnable = false
        prefs.setShizukuEnabled(false)
        _lastNotice.value = null
        boundService?.let { runCatching { it.setTaskBoost(false, taskOwner) } }
        unbindService()
    }

    fun clearNotice() {
        _lastNotice.value = null
    }

    fun isActive(prefs: AppPrefs): Boolean = prefs.shizukuEnabled.value && _state.value == ShizukuState.READY && backend.isBinderAlive()

    internal fun service(context: Context, prefs: AppPrefs): IShizukuScreenService? {
        if (!isActive(prefs)) return null
        val current = boundService
        if (current != null && runCatching { current.asBinder().pingBinder() }.getOrDefault(false)) return current
        boundService = null
        ensureServiceBound(context)
        return boundService
    }

    private fun ensureServiceBound(context: Context) {
        if (binding || boundService != null) return
        val ctx = context.applicationContext ?: context
        val args = serviceArgs ?: Shizuku.UserServiceArgs(
            ComponentName(ctx.packageName, ShizukuScreenService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("shizuku_screen")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE * 10 + 2)
            .also { serviceArgs = it }
        binding = true
        backend.bindUserService(args, connection)
    }

    private fun unbindService() {
        val args = serviceArgs
        boundService = null
        binding = false
        if (args != null) backend.unbindUserService(args, connection)
    }

    internal fun resetForTest(customBackend: Backend = RealBackend) {
        backend = customBackend
        initialized = false
        pendingEnable = false
        boundService = null
        binding = false
        serviceArgs = null
        _state.value = ShizukuState.NOT_INSTALLED
        _lastNotice.value = null
    }
}