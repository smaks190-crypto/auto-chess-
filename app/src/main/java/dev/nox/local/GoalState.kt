package dev.nox.local

import java.math.BigInteger

/** Independent, deliberately narrow verifier. Unknown goals remain unverified. */
internal data class GoalNode(val resource: String, val label: String,
    val id: String = "", val hint: String = "", val description: String = "", val kind: String = "",
    val enabled: Boolean = true, val clickable: Boolean = false, val editable: Boolean = false,
    val text: String? = null)
internal data class GoalObservation(val seq: Long, val pkg: String, val nodes: List<GoalNode>)
internal class GoalState(private val request: String, interpretedSearch: SearchNavigation.Request? = null) {
    companion object {
        private const val CALC = "com.sec.android.app.popupcalculator"
        private const val FORMULA = "$CALC:id/calc_edt_formula"
        private const val KEY = "$CALC:id/calc_keypad_btn_"
        private val expression = Regex("(?<![0-9.,-])([0-9]{1,12})\\s*([+−-])\\s*([0-9]{1,12})(?![0-9.,])")
        private val numberWords = mapOf("ноль" to "0", "один" to "1", "два" to "2", "три" to "3", "четыре" to "4", "пять" to "5", "шесть" to "6", "семь" to "7", "восемь" to "8", "девять" to "9")
    }
    val screenGoal = UserScreenGoal.parse(request)
    val screenTarget: String? get() = screenGoal?.app
    private val searchRequest = if (screenGoal != null) null else SearchNavigation.request(request) ?:
        interpretedSearch?.takeIf { proposed ->
            proposed.query != null && SearchNavigation.interpretedRequest(request,
                "SEARCH\n${proposed.app}\n${proposed.query}") == proposed
        }
    private val telegramDraft = if (screenGoal == null) TelegramDraft.request(request) else null
    val telegramOpenWrite = screenGoal == null && TelegramDraft.openWriteNeedsClarification(request)
    private val clickRequest = ExplicitClick.parse(request).takeIf {
        screenGoal == null && searchRequest == null && telegramDraft == null && !telegramOpenWrite
    }
    val explicitClick: Boolean get() = clickRequest != null
    val clickApp = clickRequest?.app
    fun clickLaunchPackage(candidates: Map<String, String>): String? {
        val target = clickApp ?: return null
        return candidates.entries.singleOrNull { SearchNavigation.matchesApp(target, it.value, it.key) }?.key
    }
    private val normalized = request.lowercase().let { original ->
        var s = original
        fun wordPattern(word: String) = Regex("(?<![\\p{L}\\p{N}_])" + Regex.escape(word) + "(?![\\p{L}\\p{N}_])")
        for ((word, digit) in numberWords) s = s.replace(wordPattern(word), digit)
        s.replace(wordPattern("плюс"), "+").replace(wordPattern("минус"), "-")
    }
    private val match = expression.findAll(normalized).toList().singleOrNull()
        ?.takeIf { m ->
            val remainder = normalized.removeRange(m.range)
            screenGoal == null && searchRequest == null && clickRequest == null && (normalized.contains("calculator") || normalized.contains("калькулятор")) &&
                remainder.none { it.isDigit() || it in "+−-*/×÷=" } &&
                m.groupValues[1].let { it == "0" || !it.startsWith("0") } &&
                m.groupValues[3].let { it == "0" || !it.startsWith("0") }
        }
    private val formula = match?.let { it.groupValues[1] + it.groupValues[2].replace('−','-') + it.groupValues[3] }
    private val expected = match?.let {
        val a = BigInteger(it.groupValues[1]); val b = BigInteger(it.groupValues[3])
        (if (it.groupValues[2] == "+") a + b else a - b).toString()
    }
    // Only unambiguous, explicitly requested calculator jobs use the shortcut.
    // Other requests continue through the normal model/executor path.
    private val fastArithmetic = formula != null && run {
        val expr = "[0-9]{1,12}\\s*[+−-]\\s*[0-9]{1,12}"
        val en = "(?:open (?:the )?calculator and calculate\\s+$expr(?:\\s+using (?:the )?buttons)?|calculate\\s+$expr\\s+(?:in|using) (?:the )?calculator)"
        val ru = "(?:(?:открой|запусти) калькулятор и (?:посчитай|вычисли|рассчитай|сложи)\\s+$expr(?:\\s+(?:кнопками|с помощью кнопок))?|(?:посчитай|вычисли|рассчитай)\\s+$expr\\s+в калькуляторе)"
        Regex("(?:$en|$ru)[.!]?").matches(normalized.trim())
    }
    val exactArithmetic: Boolean get() = fastArithmetic
    // Reuse the already independently recognized exact goal, not a planner guess.
    val knownInitialPackage: String? get() = when {
        exactArithmetic -> CALC
        publicAvitoLookup -> CLOUD_AVITO_PACKAGE
        else -> null
    }
    // The existing Russian command grammar recognizes a single explicit app launch.
    // Follow-up actions and unknown requests remain on the ordinary guarded path.
    val directOpenTarget: String? = if (screenGoal == null && searchRequest == null && telegramDraft == null && !telegramOpenWrite && !explicitClick)
        (PhoneCommands.parse(request) as? PhoneCommand.Open)?.app else null
    val requiresNoModel: Boolean get() = telegramDraftGoal || telegramOpenWrite || directOpenTarget != null || searchNavigation || explicitClick
    fun directOpenPackage(candidates: Map<String, String>): String? {
        val target = directOpenTarget ?: return null
        return candidates.entries.singleOrNull { SearchNavigation.matchesApp(target, it.value, it.key) }?.key
    }
    private val openTarget = if (screenGoal != null) null else if (telegramOpenWrite) "Telegram" else directOpenTarget ?: Regex("^(?:открой|запусти|open|launch)\\s+([\\p{L}0-9 ._-]+?)[.!?]?\\s*$", RegexOption.IGNORE_CASE)
        .matchEntire(request.trim())?.groupValues?.get(1)?.trim()
        ?.takeUnless { Regex("(?i)\\s+(?:and|then|и|потом|затем)\\s+").containsMatchIn(it) }
    /** The user's explicitly named app authorizes this task only, not its mutations.
     * Resolve against the installed inventory; never trust a package guessed by a model. */
    fun explicitlyRequestedLaunch(pkg: String, candidates: Map<String, String>): Boolean {
        if (!allowsLaunch(pkg) || pkg !in candidates) return false
        if (directOpenPackage(candidates) == pkg || searchLaunchPackage(candidates) == pkg ||
            clickLaunchPackage(candidates) == pkg || screenLaunchPackage(candidates) == pkg ||
            (exactArithmetic && pkg == CALC) ||
            (publicAvitoLookup && pkg == CLOUD_AVITO_PACKAGE)) return true
        val target = (PhoneCommands.parse(request) as? PhoneCommand.OpenWithFollowUp)?.app ?: return false
        return candidates.entries.singleOrNull { SearchNavigation.matchesApp(target, it.value, it.key) }?.key == pkg
    }
    private var volumeApprovalConsumed = false
    fun claimExplicitVolumeApproval(arg: String): Boolean {
        if (volumeApprovalConsumed) return false
        val direction = (PhoneCommands.parse(request) as? PhoneCommand.Volume)?.direction ?: return false
        if (!((arg == "up" && direction > 0) || (arg == "down" && direction < 0))) return false
        volumeApprovalConsumed = true
        return true
    }
    val searchTarget = searchRequest?.app
    val searchQuery = searchRequest?.query
    fun searchLaunchPackage(candidates: Map<String, String>): String? {
        val target = searchTarget ?: return null
        return candidates.entries.singleOrNull { SearchNavigation.matchesApp(target, it.value, it.key) }?.key
    }
    val searchNavigation: Boolean get() = searchTarget != null
    val telegramDraftText = telegramDraft?.text
    val telegramSendRequested = telegramDraft?.send == true
    val telegramDraftGoal: Boolean get() = telegramDraft != null
    val supported: Boolean get() = screenGoal != null || formula != null || openTarget != null || searchNavigation || telegramDraftGoal || explicitClick
    fun matchesSearchApp(pkg: String, label: String): Boolean =
        if (telegramOpenWrite) TelegramDraft.isTelegram(pkg)
        else (screenTarget ?: directOpenTarget ?: searchTarget ?: clickApp)?.let { SearchNavigation.matchesApp(it, label, pkg) } ?: true
    val arithmetic: Boolean get() = formula != null
    val publicAvitoLookup = RequestRouter.publicAvitoLookup(request)
    fun allowsLaunch(pkg: String) = (!arithmetic || pkg == CALC) &&
        (!publicAvitoLookup || pkg == CLOUD_AVITO_PACKAGE) && (!explicitClick || clickApp != null)
    private var verifiedClickSeq: Long? = null
    private var verifiedClickPkg: String? = null
    private fun matchingClickNode(o: GoalObservation): GoalNode? {
        val requested = clickRequest ?: return null
        if (requested.app != null && (o.pkg != launchPkg || !matchesSearchApp(o.pkg, launchName.orEmpty()))) return null
        return ExplicitClick.node(requested, o.nodes)
    }
    fun explicitClickNode(o: GoalObservation): GoalNode? =
        if (o.seq > lastMutation && verifiedClickSeq == null) matchingClickNode(o) else null
    /** Called only after the executor independently observed the confirmed click's effect. */
    fun clickObserved(before: GoalObservation, after: GoalObservation, target: GoalNode): Boolean {
        if (!explicitClick || verifiedClickSeq != null || before.seq >= lastMutation ||
            after.seq <= lastMutation || before.pkg != after.pkg || matchingClickNode(before) != target) return false
        verifiedClickSeq = after.seq
        verifiedClickPkg = after.pkg
        return true
    }
    private var verifiedEqualsSeq: Long? = null
    private var verifiedDraftSeq: Long? = null
    private var verifiedDraftField: GoalNode? = null
    private var verifiedDraftPkg: String? = null
    private val finishEvidence = EvidenceStore()
    private var lastMutation = -1L
    private var nextSeq = 0L
    private var launchName: String? = null
    private var launchPkg: String? = null
    fun screenLaunchPackage(candidates: Map<String, String>): String? {
        val target = screenTarget ?: return null
        return candidates.entries.singleOrNull { SearchNavigation.matchesApp(target, it.value, it.key) }?.key
    }
    fun screenScopeAllows(pkg: String): Boolean = screenGoal == null || pkg == launchPkg
    val screenAlreadySatisfied: Boolean get() = screenGoal != null && lastMutation < 0
    fun sequence() = ++nextSeq
    val hasLaunched: Boolean get() = launchPkg != null
    fun launched(pkg: String, label: String) { launchPkg = pkg; launchName = label }
    fun searchScreen(o: GoalObservation): Boolean = searchNavigation && o.pkg == launchPkg &&
        matchesSearchApp(o.pkg, launchName.orEmpty())
    fun searchNext(o: GoalObservation): String? =
        if (searchScreen(o) && o.seq > lastMutation) SearchNavigation.next(o.nodes) else null
    /** Only a unique, explicitly requested search control/query. Back from a chat
     * remains individually approved because it might abandon a draft. */
    fun safeSearchAction(o: GoalObservation, action: String, id: String, text: String): Boolean =
        when (action) {
            "click" -> SearchNavigation.state(o.nodes) == SearchNavigation.State.LIST && searchNext(o) == id
            "type" -> searchQuery != null && searchQuery == text && searchInput(o) == id
            else -> false
        }
    fun searchAfter(before: GoalObservation, after: GoalObservation): Boolean =
        searchScreen(before) && searchScreen(after) && after.seq > lastMutation && after.seq > before.seq &&
            SearchNavigation.advanced(before.nodes, after.nodes)
    fun searchInput(o: GoalObservation): String? {
        val query = searchQuery ?: return null
        if (!searchScreen(o) || o.seq <= lastMutation) return null
        val field = SearchNavigation.inputField(o.nodes) ?: return null
        return field.id.takeIf { field.text != query }
    }
    fun searchTyped(before: GoalObservation, after: GoalObservation): Boolean {
        val query = searchQuery ?: return false
        return searchScreen(before) && searchScreen(after) && before.seq < lastMutation &&
            after.seq > lastMutation && SearchNavigation.inputField(before.nodes)?.let { it.text != query } == true &&
            SearchNavigation.inputField(after.nodes)?.text == query
    }
    fun mutation(): Long { verifiedEqualsSeq = null; verifiedDraftSeq = null; verifiedClickSeq = null; verifiedClickPkg = null; return sequence().also { lastMutation = it; finishEvidence.invalidate(it) } }
    fun telegramComposer(o: GoalObservation): GoalNode? {
        if (!telegramDraftGoal || telegramSendRequested || !TelegramDraft.isTelegram(o.pkg) || o.seq <= lastMutation) return null
        return TelegramDraft.composer(o.nodes)
    }
    /** Preparing exact text in the unique empty current-chat composer is not sending it.
     * Existing app grants, screen identity and the independent postcondition remain mandatory. */
    fun safeDraftAction(o: GoalObservation, action: String, id: String, text: String): Boolean {
        if (action != "type" || text != telegramDraftText) return false
        val composer = telegramComposer(o) ?: return false
        return composer.id.isNotBlank() && composer.id == id && TelegramDraft.empty(composer)
    }
    fun telegramTyped(before: GoalObservation, after: GoalObservation, text: String): Boolean {
        val requested = telegramDraftText ?: return false
        if (telegramSendRequested || text != requested || !TelegramDraft.isTelegram(before.pkg) ||
            before.pkg != after.pkg || before.seq >= lastMutation || after.seq <= lastMutation || after.seq <= before.seq) return false
        val field = TelegramDraft.composer(before.nodes) ?: return false
        val updated = matchingDraftField(after, field) ?: return false
        if (updated.text != requested) return false
        verifiedDraftField = updated
        verifiedDraftPkg = after.pkg
        verifiedDraftSeq = after.seq
        return true
    }
    private fun matchingDraftField(o: GoalObservation, field: GoalNode): GoalNode? {
        val candidates = o.nodes.filter { it.enabled && it.editable && it.kind == field.kind &&
            it.resource == field.resource }
        return candidates.singleOrNull()
    }
    private fun value(o: GoalObservation): String? {
        if (o.pkg != CALC) return null
        val raw = o.nodes.singleOrNull { it.resource == FORMULA }?.label ?: return null
        val field = raw.substringBefore(" / ").trim()
        val resultSuffix = Regex("\\s+(?:Результат вычисления|Calculation result|Result of calculation)$", RegexOption.IGNORE_CASE)
        val hasResultSuffix = resultSuffix.containsMatchIn(field)
        val v = field.replace(resultSuffix, "")
            .replace(Regex("^(?:Поле ввода в калькуляторе|Calculator input field)(?=\\s|$)", RegexOption.IGNORE_CASE), "")
            // Samsung speaks operator names in its Accessibility EditText.
            // Replace whole words only; never discard arbitrary unrecognized text.
            .replace(Regex("(?<!\\p{L})(?:плюс|plus)(?!\\p{L})", RegexOption.IGNORE_CASE), "+")
            .replace(Regex("(?<!\\p{L})(?:минус|minus)(?!\\p{L})", RegexOption.IGNORE_CASE), "-")
            .replace(" ", "").replace("\u00a0", "").replace("\u202f", "").replace('−','-')
        return v.takeIf {
            it.matches(Regex(if (hasResultSuffix) "-?[0-9]+" else "[0-9+\\-]*"))
        }
    }
    private fun wantedKey(o: GoalObservation): String? {
        val f = formula ?: return null
        val v = value(o) ?: return null
        if (v == f) return "equal"
        val prefix = if (v == "0" && !f.startsWith("0")) "" else v
        if (!f.startsWith(prefix) || prefix.length >= f.length) return "clear"
        return when (val ch = f[prefix.length]) { '+' -> "add"; '-' -> "sub"; else -> "0" + ch }
    }
    // Only an exact, already-recognized arithmetic task can authorize a batch.
    // A non-prefix display (including a prior result) is handled by the ordinary
    // single-action path; clearing the screen is not implicitly approved.
    fun approvedSequence(o: GoalObservation): List<String>? {
        if (!fastArithmetic || verifiedEqualsSeq != null || o.seq <= lastMutation) return null
        val f = formula ?: return null
        val v = value(o) ?: return null
        val prefix = if (v == "0" && !f.startsWith("0")) "" else v
        if (!f.startsWith(prefix)) return null
        return f.drop(prefix.length).map { ch ->
            KEY + when (ch) { '+' -> "add"; '-' -> "sub"; else -> "0" + ch }
        } + (KEY + "equal")
    }

    /** Store only the position in the requested expression, never the accessibility field. */
    fun recoveryPrefix(o: GoalObservation): Int? {
        if (!fastArithmetic || verifiedEqualsSeq != null || o.seq <= lastMutation) return null
        val requested = formula ?: return null
        val observed = value(o) ?: return null
        // A bare number can be a coincidentally equal previous result. Require a live
        // binary expression prefix, including its operator, before accepting recovery.
        return observed.length.takeIf {
            it > 1 && requested.startsWith(observed) && observed.drop(1).any { ch -> ch == '+' || ch == '-' }
        }
    }

    /** Revalidation is read-only and cannot advance or mint a calculator permit.
     * Preserve the exact observed formula field as well as its parsed value. */
    fun sameArithmeticState(before: GoalObservation, fresh: GoalObservation, resource: String): Boolean {
        if (!fastArithmetic || fresh.pkg != before.pkg || fresh.seq <= before.seq) return false
        val originalField = before.nodes.singleOrNull { it.resource == FORMULA } ?: return false
        val freshField = fresh.nodes.singleOrNull { it.resource == FORMULA } ?: return false
        if (originalField != freshField || value(before) == null || value(before) != value(fresh)) return false
        val remaining = approvedSequence(before) ?: return false
        return remaining.firstOrNull() == resource && approvedSequence(fresh) == remaining &&
            fastResource(fresh) == resource && reject(fresh, "click", resource) == null
    }

    fun fastResource(o: GoalObservation): String? {
        if (!fastArithmetic || verifiedEqualsSeq != null || o.seq <= lastMutation) return null
        return wantedKey(o)?.let { KEY + it }
    }
    fun fastFinish(o: GoalObservation): Boolean = fastArithmetic && finish(o) != null

    fun hint(o: GoalObservation): String? = if (verifiedEqualsSeq != null) "Вычисление проверено. Заверши задачу." else wantedKey(o)?.let { key ->
        "Проверка цели: требуется кнопка " + KEY + key + ". Выбери её ID из текущего экрана."
    }
    fun reject(o: GoalObservation, action: String, resource: String): String? {
        if (formula == null || o.pkg != CALC) return null
        if (verifiedEqualsSeq != null) return "Вычисление уже подтверждено; заверши задачу."
        val key = wantedKey(o) ?: return "Не удалось прочитать поле формулы; обнови экран."
        return if (action == "click" && resource == KEY + key) null
            else "Выбранное действие не соответствует выражению. " + hint(o)
    }
    fun afterClick(before: GoalObservation, resource: String, after: GoalObservation): Boolean {
        if (!arithmetic) return true
        val previous = value(before) ?: return false
        val actual = value(after) ?: return false
        if (after.seq <= lastMutation || after.seq <= before.seq || resource != KEY + wantedKey(before)) return false
        val next = when (val key = resource.removePrefix(KEY)) {
            "clear" -> "0"
            "equal" -> expected
            "add" -> previous + "+"
            "sub" -> previous + "-"
            else -> (if (previous == "0" && formula?.startsWith("0") == false) "" else previous) + key.removePrefix("0")
        }
        if (resource == KEY + "clear") {
            if (actual != "" && actual != "0") return false
        } else if (actual != next) return false
        if (resource == KEY + "equal" && previous == formula) verifiedEqualsSeq = after.seq
        return true
    }
    fun finish(o: GoalObservation?): String? {
        if (o == null || o.seq <= lastMutation) return null
        // Only fresh, executor-owned evidence; repeated evaluation of the same immutable
        // snapshot is allowed, but an older/conflicting snapshot cannot replace it.
        if (finishEvidence.current() != o && !finishEvidence.record(o)) return null
        if (PredicateEvaluator.evaluate(finishEvidence.current(), lastMutation, o.pkg,
                listOf(ScreenCriterion.Foreground)) != PredicateVerdict.SATISFIED) return null
        screenGoal?.let { requested ->
            val pkg = launchPkg ?: return null
            if (!SearchNavigation.matchesApp(requested.app, launchName.orEmpty(), pkg) ||
                PredicateEvaluator.evaluate(finishEvidence.current(), lastMutation, pkg,
                    requested.criteria()) != PredicateVerdict.SATISFIED) return null
            val values = requested.texts.joinToString(" и ") { "«" + it + "»" }
            return if (screenAlreadySatisfied) "Нужный экран уже открыт. Подтверждён текст: " + values + "."
                else "На текущем экране приложения " + launchName + " подтверждён текст: " + values + "."
        }
        if (explicitClick) {
            val seq = verifiedClickSeq ?: return null
            return if (o.pkg == verifiedClickPkg && o.seq >= seq)
                "Нажатие «" + clickRequest?.label + "» выполнено; изменение интерфейса наблюдалось." else null
        }
        if (telegramDraftGoal) {
            if (telegramSendRequested || verifiedDraftSeq == null || o.seq < verifiedDraftSeq!! || o.pkg != verifiedDraftPkg) return null
            val field = matchingDraftField(o, verifiedDraftField ?: return null) ?: return null
            return if (field.text == telegramDraftText) "В текущем чате Telegram подготовлен черновик. Сообщение не отправлял." else null
        }
        if (formula != null) {
            if (verifiedEqualsSeq != null && o.seq >= verifiedEqualsSeq!! && value(o) == expected)
                return "В калькуляторе подтверждено: " + formula + " = " + expected + "."
            return null
        }
        if (searchNavigation) {
            if (!searchScreen(o) || SearchNavigation.state(o.nodes) != SearchNavigation.State.SEARCH) return null
            val query = searchQuery
            if (query != null) {
                if (SearchNavigation.inputField(o.nodes) == null ||
                    PredicateEvaluator.evaluate(finishEvidence.current(), lastMutation, o.pkg,
                        listOf(ScreenCriterion.NodeText(editable = true, expected = query))) != PredicateVerdict.SATISFIED) return null
                return "В приложении " + launchName + " подтверждён текст поиска: «" + query + "». Сообщения не отправлял."
            }
            return "В приложении " + launchName + " подтверждено открытие поиска. Сообщения не отправлял."
        }
        val target = openTarget ?: return null
        if (telegramOpenWrite) return if (o.pkg == launchPkg && TelegramDraft.isTelegram(o.pkg))
            "Telegram открыт. Уточни, кому написать и какой текст сообщения. Сообщение не отправлено." else null
        if (o.pkg == launchPkg && (SearchNavigation.matchesApp(target, launchName.orEmpty(), launchPkg.orEmpty()) || (o.pkg == CALC && target.equals("calculator", true)))) {
            return "Приложение открыто: " + launchName
        }
        return null
    }
}
