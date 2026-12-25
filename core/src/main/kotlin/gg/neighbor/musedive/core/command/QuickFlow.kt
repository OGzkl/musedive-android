package gg.neighbor.musedive.core.command

import kotlinx.coroutines.CancellationException

/** Local navigation only. No arbitrary intents, user-supplied scripts or text entry. */
enum class QuickTask(val pkg: String, val labels: Set<String>, val target: String? = null) {
    WIFI("com.android.settings", setOf("WLAN", "Wi-Fi", "无线局域网", "Wi‑Fi")),
    BLUETOOTH("com.android.settings", setOf("蓝牙", "Bluetooth", "ブルートゥース")),
    DISPLAY("com.android.settings", setOf("显示", "显示与亮度", "Display", "Display & brightness", "ディスプレイ")),
    STORAGE("com.android.settings", setOf("存储空间", "存储", "Storage", "ストレージ")),
    SEARCH("com.tencent.mm", setOf("取消", "搜索指定内容", "Cancel"), "搜索"),
    CONTACTS("com.tencent.mm", setOf("新的朋友", "群聊", "New Friends"), "通讯录"),
    SOUND("com.android.settings", setOf("声音与振动", "声音和振动", "声音", "Sound & vibration", "Sound")),
    LOCATION("com.android.settings", setOf("位置信息", "定位服务", "位置", "Location")),
    DATE("com.android.settings", setOf("日期和时间", "日期与时间", "Date & time")),
    APPS("com.android.settings", setOf("应用管理", "应用列表", "所有应用", "Manage apps", "All apps")),
    ACCESS("com.android.settings", setOf("无障碍", "无障碍功能", "辅助功能", "Accessibility")),
    BATTERY("com.android.settings", setOf("电池", "电量和性能", "省电模式", "Battery", "Battery Saver")),
    HOME("", emptySet()),
    APP("", emptySet()),
}

class QuickFlow(
    private val phone: PhoneActions,
    private val clock: Clock,
    private val gate: CommandGate,
    private val trace: CommandTrace,
    private val policy: () -> OwnerPolicy,
) {
    enum class Result { OK, BUSY, BLOCKED, UNAVAILABLE, AMBIGUOUS, CHANGED, UNVERIFIED, FAILED,
        CANCELLED, TIMEOUT, NOT_REACHED, TARGET_MISSING, NO_EFFECT }

    suspend fun run(task: QuickTask, name: String = "",
        takeover: (suspend () -> Boolean)? = null,
        source: String = "快捷", reused: Boolean = false, recognitionMs: Long = 0,
        knownSelector: String? = null, rememberSelector: (String) -> Unit = {},
        dismissal: () -> Result? = { null },
        open: suspend (QuickTask) -> Boolean): Result {
        var pkg = task.pkg
        val start = clock.nowMs()
        if (!gate.enter(gate.reserve(100))) {
            trace.note(CommandTrace.Entry("local.run", false, "BUSY", clock.nowMs() - start, start, source = source))
            return Result.BUSY
        }
        gate.invalidateFrames()
        val began = clock.nowMs()
        var epoch = gate.generation
        var observations = 0
        var handoffs = 0
        var learned: String? = null
        var usedSelector = false
        suspend fun handover(): Boolean {
            val prompt = takeover ?: return false
            if (gate.generation != epoch) return false
            gate.isolate()
            phone.controlLight(false, immediate = true)
            handoffs++
            epoch = gate.generation
            return prompt() && epoch == gate.generation
        }
        val stages = mutableListOf<Long>()
        var reading = 0L
        var outcome = Result.FAILED
        fun allowed(): Boolean {
            val owner = policy()
            return epoch == gate.generation && !owner.paused && phone.readiness().accessibility &&
                pkg !in owner.blockedPackages && !owner.blocksAny(phone.visiblePackages())
        }
        suspend fun execute(): Result {
            if (!allowed()) return Result.BLOCKED
            val homes = if (task == QuickTask.HOME) phone.homePackages() else emptySet()
            if (task == QuickTask.APP) {
                val alias = LocalRoute.alias(name)
                val matches = phone.launcherApps().filter {
                    if (alias != null) it.packageName == alias else ScreenText.fold(it.label) == ScreenText.fold(name)
                }.distinctBy { it.packageName }
                if (matches.size > 1) return Result.AMBIGUOUS
                val app = matches.singleOrNull() ?: return Result.UNAVAILABLE
                pkg = app.packageName
                if (!allowed()) return Result.BLOCKED
                phone.controlLight(true)
                if (!phone.launch(app)) return Result.UNAVAILABLE
            } else if (task == QuickTask.HOME) {
                if (homes.isEmpty() || policy().blocksAny(homes)) return Result.BLOCKED
                phone.controlLight(true)
                if (!phone.global(GlobalAction.HOME)) return Result.FAILED
            } else {
                phone.controlLight(true)
                if (!open(task)) return Result.UNAVAILABLE
            }
            var last = clock.nowMs()
            stages += last - began
            var arrived = false
            var tapped = false
            var previous: ScreenItem? = null
            var deadline = began + 7000
            var manual = false
            var stable = 0
            var verifiedWindow: Int? = null
            var previousPage: PageShape? = null
            var verifiedPage: PageShape? = null
            while (true) {
                if (epoch != gate.generation) return Result.CANCELLED
                if (!allowed()) return Result.BLOCKED
                val event = phone.lastEventMs()
                val active = phone.activePackage()
                if (task == QuickTask.HOME && active in homes) pkg = active ?: return Result.CHANGED
                if (clock.nowMs() >= deadline) {
                    if (!arrived) return Result.NOT_REACHED
                    if (manual || takeover == null || task.target == null || active != pkg)
                        return Result.UNVERIFIED
                    if (!handover()) return dismissal() ?: if (tapped) Result.NO_EFFECT else Result.TARGET_MISSING
                    manual = true
                    previous = null
                    deadline = clock.nowMs() + 3500
                    continue
                }
                if (active == pkg) {
                    arrived = true
                    if (task == QuickTask.APP || task == QuickTask.HOME) {
                        if (++stable >= 3) {
                            stages += clock.nowMs() - last
                            return Result.OK
                        }
                        phone.awaitChange(clock, event, 150)
                        continue
                    }
                    val before = clock.nowMs()
                    observations++
                    val window = phone.windowId()
                    val screen = phone.snapshot()
                    reading += clock.nowMs() - before
                    if (screen != null && !screen.incomplete && screen.packageName == pkg && window >= 0 &&
                        phone.windowId() == window && phone.activePackage() == pkg) {
                        if (policy().blocksAny(screen.visiblePackages)) return Result.BLOCKED
                        val items = screen.items.filter { it.app == pkg && (it.windowId == null || it.windowId == window) }
                        val page = PageShape.from(pkg, window, items)
                        if (task.target != null && (screen.protectedContent || ScreenItems.protected(items) ||
                                items.any { it.text in setOf("登录", "Log In") })) {
                            if (manual || !handover()) return dismissal() ?: Result.UNVERIFIED
                            manual = true
                            previous = null
                            deadline = clock.nowMs() + 3500
                            continue
                        }
                        val verified = items.any { !it.editable && it.text in task.labels &&
                            it.centerY < screen.height * (if (task == QuickTask.CONTACTS) .65 else .35) }
                        val goal = verified && (task != QuickTask.SEARCH || items.any {
                            it.editable && it.focused && !it.password && it.centerY < screen.height * .4 })
                        if (goal && verifiedWindow == window && page.compatible(verifiedPage) && allowed()) {
                            if (!manual) learned?.let(rememberSelector)
                            stages += clock.nowMs() - last
                            return Result.OK
                        }
                        verifiedWindow = if (goal) window else null
                        verifiedPage = if (goal) page else null
                        if (goal) {
                            phone.awaitChange(clock, event, 90)
                            continue
                        }
                        if (!tapped && task.target != null) {
                            val tabs = items.filter { it.centerY > screen.height * .75 }.map { it.text }
                            val home = "微信" in tabs && "通讯录" in tabs && "发现" in tabs
                            val hits = items.filter { it.text == task.target && !it.editable && it.enabled &&
                                (if (task == QuickTask.SEARCH) it.centerY < screen.height * .25
                                 else it.centerY > screen.height * .75) }
                            val known = knownSelector?.let { key -> hits.singleOrNull { selector(it, pkg) == key } }
                            if (home && hits.size > 1 && known == null) return Result.AMBIGUOUS
                            val hit = (known ?: hits.singleOrNull())?.takeIf { home }
                            if (hit != null && previous == hit.copy(ref = null) && page.compatible(previousPage)) {
                                if (!allowed() || phone.activePackage() != task.pkg || phone.windowId() != window) return Result.CHANGED
                                learned = selector(hit, pkg)
                                usedSelector = known != null
                                phone.controlLight(true)
                                if (phone.tap(hit.centerX, hit.centerY, TapKind.Single, hit) == null) return Result.FAILED
                                tapped = true
                                stages += clock.nowMs() - last
                                last = clock.nowMs()
                            }
                            previous = hit?.copy(ref = null)
                            previousPage = page
                        }
                    } else {
                        previous = null
                        verifiedWindow = null
                    }
                } else if (arrived) return Result.CHANGED
                phone.awaitChange(clock, event, 150)
            }
        }
        try {
            outcome = execute()
            return outcome
        } catch (e: CancellationException) {
            outcome = Result.CANCELLED
            throw e
        } catch (_: Exception) {
            return Result.FAILED
        } finally {
            phone.controlLight(false, outcome != Result.OK)
            gate.leave()
            trace.note(CommandTrace.Entry("local.run", outcome == Result.OK, outcome.name,
                clock.nowMs() - start, start, began - start, reading, steps = stages.toList(),
                observations = observations, handoffs = handoffs, source = source,
                reused = reused || usedSelector, recognitionMs = recognitionMs))
        }
    }

    /** Never persist a label, row content or absolute position. */
    private fun selector(hit: ScreenItem, pkg: String): String? {
        val id = hit.resourceId?.takeIf { it.startsWith(pkg + ":id/") && it.length <= 160 } ?: return null
        if (hit.within == null && hit.role == null) return id
        val parent = hit.within?.takeIf { it.startsWith(pkg + ":id/") }.orEmpty()
        return listOf(id, parent, hit.role.orEmpty(), hit.clickable.toString()).joinToString("|")
    }
}
