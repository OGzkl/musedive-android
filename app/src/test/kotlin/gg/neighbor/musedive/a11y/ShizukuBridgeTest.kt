// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.a11y

import android.content.Context
import android.content.ServiceConnection
import gg.neighbor.musedive.AppPrefs
import gg.neighbor.musedive.a11y.shizuku.ShizukuBridge
import gg.neighbor.musedive.a11y.shizuku.ShizukuPhone
import gg.neighbor.musedive.a11y.shizuku.ShizukuState
import gg.neighbor.musedive.a11y.shizuku.ShizukuToggleResult
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import rikka.shizuku.Shizuku

@RunWith(RobolectricTestRunner::class)
class ShizukuBridgeTest {
    private class FakeBackend : ShizukuBridge.Backend {
        var installed = false
        var alive = false
        var permitted = false
        var requestedCodes = mutableListOf<Int>()
        var bindCalls = 0
        var unbindCalls = 0
        var onReady: (() -> Unit)? = null
        var onDead: (() -> Unit)? = null
        var onPerm: ((Int, Boolean) -> Unit)? = null

        override fun isInstalled(context: Context) = installed
        override fun isBinderAlive() = alive
        override fun hasPermission() = alive && permitted
        override fun requestPermission(requestCode: Int) { requestedCodes += requestCode }
        override fun registerListeners(
            onBinderReady: () -> Unit,
            onBinderDead: () -> Unit,
            onPermissionResult: (Int, Boolean) -> Unit,
        ) {
            onReady = onBinderReady
            onDead = onBinderDead
            onPerm = onPermissionResult
        }

        override fun bindUserService(args: Shizuku.UserServiceArgs, connection: ServiceConnection) { bindCalls++ }
        override fun unbindUserService(args: Shizuku.UserServiceArgs, connection: ServiceConnection) { unbindCalls++ }
    }

    private lateinit var app: Context
    private lateinit var prefs: AppPrefs
    private lateinit var backend: FakeBackend

    @Before fun setUp() {
        app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
        prefs = AppPrefs(app)
        backend = FakeBackend()
        ShizukuBridge.resetForTest(backend)
    }

    @After fun tearDown() {
        ShizukuBridge.resetForTest()
    }

    @Test fun refusesEnableWhenNotInstalledOrServiceStopped() {
        ShizukuBridge.init(app, prefs)
        assertEquals(ShizukuState.NOT_INSTALLED, ShizukuBridge.state.value)
        assertEquals(ShizukuToggleResult.NOT_INSTALLED, ShizukuBridge.requestEnable(app, prefs))
        assertFalse(prefs.shizukuEnabled.value)
        assertFalse(ShizukuBridge.isActive(prefs))

        backend.installed = true
        assertEquals(ShizukuToggleResult.SERVICE_NOT_RUNNING, ShizukuBridge.requestEnable(app, prefs))
        assertEquals(ShizukuState.SERVICE_NOT_RUNNING, ShizukuBridge.state.value)
        assertFalse(prefs.shizukuEnabled.value)
        assertEquals(0, backend.bindCalls)
    }

    @Test fun permissionFlowEnablesOnlyAfterGrantAndFallsBackOnDeadBinder() {
        backend.installed = true
        backend.alive = true
        backend.permitted = false
        ShizukuBridge.init(app, prefs)
        assertEquals(ShizukuState.PERMISSION_REQUIRED, ShizukuBridge.state.value)

        // Turning on triggers permission prompt, switch stays off until granted.
        assertEquals(ShizukuToggleResult.PENDING_PERMISSION, ShizukuBridge.requestEnable(app, prefs))
        assertFalse(prefs.shizukuEnabled.value)
        assertEquals(1, backend.requestedCodes.size)

        // Denial keeps switch off.
        backend.onPerm?.invoke(backend.requestedCodes.last(), false)
        assertFalse(prefs.shizukuEnabled.value)
        assertEquals(ShizukuToggleResult.PERMISSION_DENIED, ShizukuBridge.lastNotice.value)

        // Retry and grant enables switch and binds UserService.
        assertEquals(ShizukuToggleResult.PENDING_PERMISSION, ShizukuBridge.requestEnable(app, prefs))
        backend.permitted = true
        backend.onPerm?.invoke(backend.requestedCodes.last(), true)
        assertTrue(prefs.shizukuEnabled.value)
        assertTrue(ShizukuBridge.isActive(prefs))
        assertEquals(1, backend.bindCalls)

        // Binder death immediately deactivates acceleration for seamless accessibility fallback.
        backend.alive = false
        backend.onDead?.invoke()
        assertEquals(ShizukuState.SERVICE_NOT_RUNNING, ShizukuBridge.state.value)
        assertFalse(ShizukuBridge.isActive(prefs))

        // Manual disable unbinds cleanly.
        ShizukuBridge.disable(prefs)
        assertFalse(prefs.shizukuEnabled.value)
        assertEquals(1, backend.unbindCalls)
    }

    @Test fun parseSnapshotPreservesItemsAndFlagsProtectedContent() {
        val phone = ShizukuPhone(app, AccessibilityPhone(app))
        val json = """
            {
              "active": "com.example.demo",
              "keyboard": false,
              "incomplete": false,
              "visualFallback": false,
              "packages": ["com.example.demo"],
              "items": [
                {"text":"输入验证码","l":20,"t":100,"r":200,"b":140,"app":"com.example.demo","win":1,"cl":false},
                {"text":"提交","l":20,"t":200,"r":200,"b":250,"app":"com.example.demo","win":1,"cl":true,"rid":"com.example.demo:id/submit"}
              ]
            }
        """.trimIndent()
        val snap = phone.parseSnapshot(json, 411.0, 914.0)
        assertNotNull(snap)
        assertEquals("com.example.demo", snap!!.packageName)
        assertEquals(2, snap.items.size)
        assertTrue(snap.protectedContent)
    }
}