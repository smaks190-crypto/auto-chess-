package dev.nox.local

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale
import java.util.concurrent.FutureTask

/** Opens public listings only. Resolve every gesture from a fresh Avito accessibility observation. */
internal object AvitoComparison {
    data class Result(val text: String, val verified: Boolean)

    fun run(
        context: Context,
        query: String,
        active: () -> Boolean,
        launch: (Intent) -> Boolean,
        beforeAction: (String) -> Unit,
        beforeMutation: () -> Unit,
        mutationObserved: (Boolean) -> Unit
    ): Result = Executor(context, query, active, launch, beforeAction, beforeMutation, mutationObserved).run()

    private val whitespace = Regex("[\\s\\p{Z}]+")
    private val price = Regex("^([0-9]{1,3}(?: [0-9]{3}){0,3}|[0-9]{1,12}) *(?:₽|руб\\.?|rub)$")
    private val token = Regex("[\\p{L}]+|[0-9]+")
    private const val ID = "$CLOUD_AVITO_PACKAGE:id/"

    internal fun rubles(value: String): Long? {
        val numbers = price.matchEntire(normalize(value))?.groupValues?.get(1) ?: return null
        return numbers.replace(" ", "").toLongOrNull()?.takeIf { it > 0L }
    }

    private fun normalize(value: String) = value.trim().lowercase(Locale.ROOT).replace(whitespace, " ").trim()
    private fun singleLine(value: String) = value.replace(whitespace, " ").filterNot(Char::isISOControl).trim()
    private fun tokens(value: String) = token.findAll(normalize(value)).map { it.value }.toSet()

    private data class Offer(val title: String, val amount: Long) {
        fun matches(other: Offer) = normalize(title) == normalize(other.title) && amount == other.amount
    }

    private data class Node(val path: List<Int>, val resource: String, val kind: String, val text: String,
                            val clickable: Boolean) {
        fun under(parent: Node) = path.size > parent.path.size && path.subList(0, parent.path.size) == parent.path
    }
    private data class Frame(val window: Int, val nodes: List<Node>)
    private data class Card(val node: Node, val offer: Offer)
    private enum class Dispatch { ACCEPTED, REJECTED, SKIPPED }

    private class Executor(
        private val context: Context,
        private val query: String,
        private val active: () -> Boolean,
        private val launch: (Intent) -> Boolean,
        private val beforeAction: (String) -> Unit,
        private val beforeMutation: () -> Unit,
        private val mutationObserved: (Boolean) -> Unit
    ) {
        private val main = Handler(Looper.getMainLooper())
        private val grants = context.getSharedPreferences("nox_agent_grants", Context.MODE_PRIVATE)
        private val deadline = SystemClock.elapsedRealtime() + 45_000L
        private val wanted = tokens(query)
        private val confirmed = mutableListOf<Offer>()

        fun run(): Result {
            check(Looper.myLooper() != Looper.getMainLooper())
            if (query.isBlank() || query.length > 100 || query.any(Char::isISOControl) || wanted.isEmpty())
                return result("Уточни, какой товар сравнить в Avito.")
            if (grants.getString(CLOUD_AVITO_PACKAGE, null) == AppGrant.NEVER.name)
                return result("Управление Avito запрещено в настройках Нокса.")
            if (NoxNavigationService.current == null)
                return result("Для сравнения включи службу навигации Нокс в специальных возможностях Android.")
            checkActive()
            if (observe()?.let(::cards) == null) {
                val intent = Intent(Intent.ACTION_VIEW, Uri.Builder().scheme("https").authority("www.avito.ru")
                    .appendPath("rossiya").appendQueryParameter("q", query).build())
                    .setPackage(CLOUD_AVITO_PACKAGE).addCategory(Intent.CATEGORY_BROWSABLE)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (intent.resolveActivity(context.packageManager)?.packageName != CLOUD_AVITO_PACKAGE)
                    return result("Установленный Avito не открыл проверяемую ссылку поиска.")
                if (move("Открываю публичный поиск Avito", 9000, { cards(it)?.let { true } }) {
                        if (launch(intent)) Dispatch.ACCEPTED else Dispatch.REJECTED
                    } == null) return result("Avito не подтвердил открытие результатов по этому запросу.")
            }
            var scrolls = 0
            repeat(2) { index ->
                fun next(frame: Frame) = cards(frame)?.firstOrNull { card ->
                    confirmed.none { it.matches(card.offer) }
                }?.offer
                var candidate = waitFor(if (index == 0) 2200 else 500, proof = ::next)
                while (candidate == null && scrolls < 3) {
                    scrolls++
                    if (!scrollResults()) break
                    candidate = waitFor(500, proof = ::next)
                }
                val expected = candidate
                    ?: return result("Не удалось найти два различимых объявления с ценами в результатах Avito.")
                val offer = move("Открываю объявление ${index + 1}", 7000, { detail(it, expected) }) {
                    ui {
                        withFrame { service, frame, readDeadline ->
                            val card = cards(frame)?.singleOrNull { it.offer.matches(expected) } ?: return@withFrame Dispatch.SKIPPED
                            val freshRoot = service.rootInActiveWindow?.takeIf {
                                it.windowId == frame.window && it.packageName?.toString() == CLOUD_AVITO_PACKAGE && !it.isPassword
                            } ?: return@withFrame Dispatch.SKIPPED
                            val target = resolve(freshRoot, card.node.path, readDeadline) ?: return@withFrame Dispatch.SKIPPED
                            if (NoxNavigationService.current !== service || target.windowId != frame.window ||
                                target.packageName?.toString() != CLOUD_AVITO_PACKAGE ||
                                target.viewIdResourceName != ID + "advert_grid_root" ||
                                !target.canClick() || target.className?.toString() != "android.widget.FrameLayout")
                                return@withFrame Dispatch.SKIPPED
                            val freshNodes = collectNodes(target, readDeadline, card.node.path)
                            if (cardOffer(card.node, freshNodes)?.matches(expected) != true) return@withFrame Dispatch.SKIPPED
                            checkActive()
                            checkReadTime(readDeadline)
                            if (target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) Dispatch.ACCEPTED else Dispatch.REJECTED
                        } ?: Dispatch.SKIPPED
                    }
                } ?: return result("Не удалось отдельно подтвердить карточку и цену объявления ${index + 1}.")
                confirmed.add(offer)
                if (move("Возвращаюсь к результатам Avito", 5500, { frame ->
                        cards(frame)?.takeIf { rows -> rows.any { it.offer.matches(expected) } }?.let { true }
                    }) {
                        ui {
                            withFrame { service, frame, readDeadline ->
                                if (detail(frame, offer) == null || NoxNavigationService.current !== service)
                                    return@withFrame Dispatch.SKIPPED
                                val activeRoot = service.rootInActiveWindow ?: return@withFrame Dispatch.SKIPPED
                                if (activeRoot.windowId != frame.window || activeRoot.packageName?.toString() != CLOUD_AVITO_PACKAGE)
                                    return@withFrame Dispatch.SKIPPED
                                checkActive()
                                checkReadTime(readDeadline)
                                if (service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                                    Dispatch.ACCEPTED else Dispatch.REJECTED
                            } ?: Dispatch.SKIPPED
                        }
                    } == null) return result("Avito не подтвердил возврат к тем же результатам поиска.")
            }
            return result(null)
        }

        private fun Offer.key() = normalize(title) to amount

        private fun scrollResults(): Boolean {
            var before: List<String>? = null
            return move("Листаю публичные результаты Avito", 4000, { frame ->
                gridSignature(frame)?.takeIf { before != null && it != before }?.let { true }
            }) {
                ui {
                    withFrame { service, frame, readDeadline ->
                        val grid = resultGrid(frame) ?: return@withFrame Dispatch.SKIPPED
                        before = gridSignature(frame)?.takeIf { it.isNotEmpty() } ?: return@withFrame Dispatch.SKIPPED
                        val root = service.rootInActiveWindow?.takeIf {
                            it.windowId == frame.window && it.packageName?.toString() == CLOUD_AVITO_PACKAGE && !it.isPassword
                        } ?: return@withFrame Dispatch.SKIPPED
                        val target = resolve(root, grid.path, readDeadline) ?: return@withFrame Dispatch.SKIPPED
                        if (target.viewIdResourceName != ID + "recycler_view" ||
                            target.className?.toString() != "android.widget.GridView" || !target.canScroll() ||
                            NoxNavigationService.current !== service)
                            return@withFrame Dispatch.SKIPPED
                        checkActive()
                        checkReadTime(readDeadline)
                        if (target.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) Dispatch.ACCEPTED
                        else Dispatch.REJECTED
                    } ?: Dispatch.SKIPPED
                }
            } != null
        }

        private fun resultGrid(frame: Frame): Node? {
            if (cards(frame) == null) return null
            return frame.nodes.singleOrNull {
                it.resource == "recycler_view" && it.kind == "android.widget.GridView"
            }
        }

        private fun gridSignature(frame: Frame): List<String>? {
            val grid = resultGrid(frame) ?: return null
            return frame.nodes.filter { row -> row.resource == "advert_grid_root" && row.under(grid) }.mapNotNull { row ->
                frame.nodes.firstOrNull {
                    it.resource == "mainText" && it.under(row) && it.text.isNotBlank() && rubles(it.text) == null
                }?.text?.let(::normalize)
            }.takeIf { it.isNotEmpty() }
        }

        private fun result(problem: String?): Result {
            val text = buildString {
                confirmed.forEachIndexed { index, offer ->
                    appendLine("${index + 1}. ${offer.title} — ${format(offer.amount)} ₽.")
                }
                if (confirmed.size == 2) {
                    val difference = confirmed[0].amount - confirmed[1].amount
                    if (difference == 0L) appendLine("Цены одинаковые.")
                    else appendLine("Объявление ${if (difference < 0) 1 else 2} дешевле на ${format(kotlin.math.abs(difference))} ₽.")
                }
                if (problem != null) append(problem)
            }.trim()
            return Result(text, problem == null && confirmed.size == 2)
        }

        private fun format(value: Long) = String.format(Locale.forLanguageTag("ru-RU"), "%,d", value)

        private fun checkActive() {
            if (!active() || !DeviceInteraction.unlocked(context) ||
                grants.getString(CLOUD_AVITO_PACKAGE, null) == AppGrant.NEVER.name) throw AgentDenied()
        }

        private fun checkReadTime(readDeadline: Long) {
            if (SystemClock.elapsedRealtime() >= minOf(readDeadline, deadline)) throw AgentUiTimeout()
        }

        private fun <T : Any> move(label: String, timeout: Long, proof: (Frame) -> T?,
                                  mutate: () -> Dispatch): T? {
            checkActive()
            if (SystemClock.elapsedRealtime() >= deadline) return null
            beforeAction(label)
            checkActive()
            if (SystemClock.elapsedRealtime() >= deadline) return null
            val signal = NoxNavigationService.uiChanges.begin(CLOUD_AVITO_PACKAGE, null)
            try {
                beforeMutation()
                val marker = signal?.mark() ?: 0L
                when (try { mutate() } catch (_: AgentUiTimeout) { return null }) {
                    Dispatch.SKIPPED -> { mutationObserved(false); return null }
                    Dispatch.REJECTED -> return null
                    Dispatch.ACCEPTED -> Unit
                }
                val observed = waitFor(timeout, signal, marker, proof) ?: return null
                mutationObserved(true)
                return observed
            } finally {
                if (signal != null) NoxNavigationService.uiChanges.end(signal)
            }
        }

        private fun <T : Any> waitFor(timeout: Long, signal: UiChangeSignal? = null, marker: Long = 0L,
                                      proof: (Frame) -> T?): T? {
            val end = minOf(SystemClock.elapsedRealtime() + timeout, deadline)
            var sequence = marker
            while (SystemClock.elapsedRealtime() < end) {
                checkActive()
                observe()?.let(proof)?.let { return it }
                val remaining = (end - SystemClock.elapsedRealtime()).coerceIn(0L, 160L)
                if (remaining == 0L) return null
                try {
                    if (signal == null) Thread.sleep(remaining)
                    else sequence = signal.awaitAfter(sequence, remaining, ::checkActive)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw AgentDenied()
                }
            }
            return null
        }

        private fun observe(): Frame? = try {
            ui { withFrame { _, frame, _ -> frame } }
        } catch (_: AgentUiTimeout) { null }

        private fun <T> ui(block: () -> T): T {
            checkActive()
            val time = (deadline - SystemClock.elapsedRealtime()).coerceAtMost(750)
            if (time <= 0L) throw AgentUiTimeout()
            val task = FutureTask {
                checkActive()
                checkReadTime(deadline)
                block()
            }
            if (!main.post(task)) throw AgentUiTimeout()
            return try { awaitAgentUi(task, time) } finally { main.removeCallbacks(task) }
        }

        private fun <T : Any> withFrame(body: (NoxNavigationService, Frame, Long) -> T): T? {
            val nav = NoxNavigationService.current ?: return null
            val readDeadline = minOf(SystemClock.elapsedRealtime() + 500L, deadline)
            val root = nav.rootInActiveWindow ?: return null
            if (root.packageName?.toString() != CLOUD_AVITO_PACKAGE || root.isPassword) return null
            val nodes = collectNodes(root, readDeadline)
            checkActive()
            if (NoxNavigationService.current !== nav) return null
            return body(nav, Frame(root.windowId, nodes), readDeadline)
        }

        private fun collectNodes(root: AccessibilityNodeInfo, readDeadline: Long, rootPath: List<Int> = emptyList()): List<Node> {
            val nodes = mutableListOf<Node>()
            var visited = 0
            fun collect(node: AccessibilityNodeInfo, path: List<Int>, inSearchInput: Boolean) {
                checkReadTime(readDeadline)
                if (++visited > 500 || path.size > 24) throw AgentUiTimeout()
                if (node.isPassword || node.packageName?.toString() != CLOUD_AVITO_PACKAGE) return
                val resource = node.viewIdResourceName?.takeIf { it.startsWith(ID) }?.removePrefix(ID).orEmpty()
                val kind = node.className?.toString().orEmpty()
                val searchInput = inSearchInput || resource == "input_view"
                if (node.isVisibleToUser && (resource in observedResources ||
                        (searchInput && node.isEditable && kind == "android.widget.EditText"))) {
                    nodes.add(Node(path, resource, kind,
                        singleLine(node.text?.toString().orEmpty()).take(180), node.canClick()))
                }
                for (index in 0 until node.childCount) {
                    checkReadTime(readDeadline)
                    node.getChild(index)?.let { collect(it, path + index, searchInput) }
                }
            }
            collect(root, rootPath, false)
            return nodes
        }

        private fun resolve(root: AccessibilityNodeInfo, path: List<Int>, readDeadline: Long): AccessibilityNodeInfo? {
            var node = root
            for (index in path) {
                checkReadTime(readDeadline)
                node = node.getChild(index) ?: return null
                if (node.isPassword || node.packageName?.toString() != CLOUD_AVITO_PACKAGE) return null
            }
            return node
        }

        private fun cards(frame: Frame): List<Card>? {
            if (frame.nodes.any { it.resource == "advert_details_screen_root" }) return null
            val inputs = frame.nodes.filter { it.resource == "input_view" }
            val exactQuery = frame.nodes.singleOrNull { field ->
                field.kind == "android.widget.EditText" && normalize(field.text) == normalize(query) &&
                    inputs.any { field == it || field.under(it) }
            } ?: return null
            return frame.nodes.filter { node ->
                node.resource == "advert_grid_root" && node.kind == "android.widget.FrameLayout" &&
                    node.clickable && !exactQuery.under(node)
            }.mapNotNull { node -> cardOffer(node, frame.nodes)?.let { Card(node, it) } }
                .groupBy { it.offer.key() }.values.mapNotNull { it.singleOrNull() }
        }

        private fun cardOffer(root: Node, nodes: List<Node>): Offer? {
            val labels = nodes.filter { it.resource == "beduin_label" && it.under(root) }
            val fields = nodes.filter { field -> field.resource == "mainText" &&
                labels.any { field.under(it) } }
            val amount = fields.mapNotNull { rubles(it.text) }.distinct().singleOrNull() ?: return null
            val title = fields.map { it.text }.filter { matchesQuery(it) }.distinct().singleOrNull() ?: return null
            return Offer(title, amount)
        }

        private fun matchesQuery(title: String) = title.isNotBlank() && rubles(title) == null && tokens(title).containsAll(wanted)

        private fun detail(frame: Frame, expected: Offer): Offer? {
            val root = frame.nodes.singleOrNull { it.resource == "advert_details_screen_root" } ?: return null
            val recycler = frame.nodes.singleOrNull { it.resource == "advert_details_recycler" && it.under(root) } ?: return null
            val title = frame.nodes.singleOrNull {
                it.resource == "advert_details_title" && it.kind == "android.widget.TextView" && it.under(recycler)
            }?.text ?: return null
            val amount = frame.nodes.singleOrNull {
                it.resource == "current_price" && it.kind == "android.widget.TextView" && it.under(recycler)
            }?.text?.let(::rubles) ?: return null
            return Offer(title, amount).takeIf { matchesQuery(it.title) && it.matches(expected) }
        }

        private fun AccessibilityNodeInfo.canClick() = isEnabled && isVisibleToUser && isClickable && !isEditable &&
            actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }

        private fun AccessibilityNodeInfo.canScroll() = isEnabled && isVisibleToUser && isScrollable &&
            actionList.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD }
    }

    private val observedResources = setOf("input_view", "advert_grid_root", "beduin_label", "mainText",
        "advert_details_screen_root", "advert_details_recycler", "advert_details_title", "current_price", "recycler_view")
}
