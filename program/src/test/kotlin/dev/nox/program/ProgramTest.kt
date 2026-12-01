package dev.nox.program

import org.junit.Assert.*
import org.junit.Test

class ProgramTest {
    private val all = Capability.entries.toSet()
    private fun contract(caps: Set<Capability> = all) = ProgramContract("test goal",
        mapOf("app" to Parameter.App("fixture"), "query" to Parameter.Text("budget")), caps)
    // @ is a test-source placeholder for the DSL reference character, avoiding
    // Kotlin interpolation in readable raw test strings.
    private fun source(s: String) = s.replace('@', '$')
    private fun compile(s: String, c: ProgramContract = contract()): CompiledProgram =
        (ProgramCompiler.compile(source(s), c) as CompileResult.Ready).program
    private fun reject(s: String, code: CompileCode, c: ProgramContract = contract()) {
        val r = ProgramCompiler.compile(source(s), c)
        assertTrue("Expected rejection: " + r, r is CompileResult.Rejected)
        assertEquals(code, (r as CompileResult.Rejected).code)
    }
    private class FakeWorld(var nodes: List<WorldNode>, var scope: String = "fixture/window") : World {
        var version = 0L
        var reads = 0
        val actions = mutableListOf<WorldAction>()
        var onRead: ((Int) -> Unit)? = null
        var onAction: (WorldAction) -> DispatchOutcome = { DispatchOutcome.ObservedEffect }
        override fun observe(): Snapshot {
            reads++
            onRead?.invoke(reads)
            return Snapshot(++version, scope, nodes.toList())
        }
        override fun dispatch(action: WorldAction): DispatchOutcome {
            actions.add(action)
            return onAction(action)
        }
    }
    private fun node(key: String, role: String, text: String, click: Boolean = false,
        editable: Boolean = false, scroll: Boolean = false) =
        WorldNode(key, role, text, click, editable, scroll)

    @Test fun calculatorFixtureUsesSyntheticKeypadAndReadEvidence() {
        val keys = listOf("7", "×", "2", "=", "C")
        val w = FakeWorld(keys.map { node(it, "button", it, click = true) } + node("display", "display", "0"))
        val pressed = mutableListOf<String>()
        w.onAction = {
            if (it is WorldAction.Tap) {
                pressed += it.target.node.text
                if (pressed == listOf("7", "×", "2", "="))
                    w.nodes = w.nodes.map { n -> if (n.key == "display") n.copy(text = "14") else n }
            }
            DispatchOutcome.ObservedEffect
        }
        val p = compile("""(program 1 (launch @app)
            (for k ("7" "×" "2" "=") (block (find b "button" @k) (tap b)))
            (find d "display") (read d result) (assert (eq @result "14"))
            (finish @result))""")
        val result = ProgramRuntime(p, w).execute()
        assertEquals(RunStatus.SEGMENT_COMPLETE, result.status)
        assertEquals(listOf("7", "×", "2", "="), pressed)
        assertEquals(5, result.attempts.size)
        assertTrue(result.attempts.all { it.state == AttemptState.OBSERVED_EFFECT })
        assertEquals("14", result.evidence.single().text)
        assertEquals("display", result.evidence.single().nodeKey)
        assertEquals(listOf(1), result.reportedEvidenceIds)
        assertEquals(setOf(Capability.LAUNCH, Capability.OBSERVE, Capability.TAP), p.requiredCapabilities)
    }

    @Test fun readWithoutDestinationRecordsFreshEvidenceAndDoesNotMutate() {
        val w = FakeWorld(listOf(node("record", "text", "actual value")))
        val p = compile("""(program 1 (find h "text" "actual value") (read h) (finish))""")
        val result = ProgramRuntime(p, w).execute()
        assertTrue(result.finishRequested)
        assertEquals(RunStatus.SEGMENT_COMPLETE, result.status)
        assertEquals("actual value", result.evidence.single().text)
        assertEquals(2L, result.evidence.single().snapshotVersion)
        assertTrue(result.reportedEvidenceIds.isEmpty())
        assertTrue(w.actions.isEmpty())
        assertEquals(setOf(Capability.OBSERVE), p.requiredCapabilities)
    }

    @Test fun shortReadRequiresTypedHandleFreshIdentityAndObservationCapability() {
        reject("(program 1 (read missing))", CompileCode.TYPE)
        reject("""(program 1 (let h "literal") (read h))""", CompileCode.TYPE)
        reject("""(program 1 (find h "text") (read h) (finish @h))""", CompileCode.TYPE)
        reject("""(program 1 (find h "text") (read h v extra))""", CompileCode.SYNTAX)
        reject("""(program 1 (find h "text") (read h))""", CompileCode.CAPABILITY, contract(emptySet()))
        val w = FakeWorld(listOf(node("record", "text", "first")))
        w.onRead = { count -> if (count == 2) w.nodes = listOf(node("other", "text", "different")) }
        val result = ProgramRuntime(compile("""(program 1 (find h "text") (read h) (finish))"""), w).execute()
        assertEquals(FaultCode.TARGET_CHANGED, result.fault!!.code)
        assertTrue(result.evidence.isEmpty())
        assertFalse(result.finishRequested)
        assertTrue(w.actions.isEmpty())
    }

    @Test fun boundedSearchFixtureUsesObservedPredicateAndFreshReads() {
        val w = FakeWorld(listOf(node("search", "input", "", editable = true),
            node("list", "list", "", scroll = true), node("record", "text", "page 1")))
        var scrolls = 0
        w.onAction = {
            if (it is WorldAction.Scroll) {
                scrolls++
                w.nodes = w.nodes.map { n -> if (n.key == "record") n.copy(text = "page " + (scrolls + 1)) else n }
            }
            DispatchOutcome.ObservedEffect
        }
        // Generic bounded observation loop, not a production Avito extractor.
        val p = compile("""(program 1 (find q "input") (type q @query)
            (find r "text") (read r value)
            (until 3 (eq @value "page 3") (block
                (find l "list") (scroll l down) (find r "text") (read r value)))
            (assert (eq @value "page 3")) (finish @value))""")
        val result = ProgramRuntime(p, w).execute()
        assertEquals(RunStatus.SEGMENT_COMPLETE, result.status)
        assertEquals(2, scrolls)
        assertEquals(listOf("page 1", "page 2", "page 3"), result.evidence.map { it.text })
        assertEquals(listOf(3), result.reportedEvidenceIds)
        assertTrue(result.evidence.zipWithNext().all { (a,b) -> a.snapshotVersion < b.snapshotVersion })
    }

    @Test fun unfamiliarScreenStopsAtHoleWithoutExecutingSuffix() {
        val w = FakeWorld(listOf(node("note", "button", "Budget", click = true)))
        w.onAction = {
            w.scope = "fixture/details"
            w.nodes = listOf(node("body", "text", "new unknown layout"))
            DispatchOutcome.ObservedEffect
        }
        val p = compile("""(program 1 (find n "button" "Budget") (tap n)
            (hole "What is on the details screen?") (launch @app))""")
        val result = ProgramRuntime(p, w).execute()
        assertEquals(RunStatus.NEEDS_SYNTHESIS, result.status)
        assertEquals("What is on the details screen?", result.question)
        assertEquals("fixture/details", result.latestSnapshot!!.scope)
        assertEquals(1, w.actions.size)
    }

    @Test fun ifUsesReadValueAndDoesNotExecuteOtherBranch() {
        val w = FakeWorld(listOf(node("state", "text", "ready"), node("go", "button", "Go", click = true)))
        val p = compile("""(program 1 (find s "text") (read s v)
            (if (eq @v "ready") (block (find b "button" "Go") (tap b)) (block (launch @app)))
            (finish @v))""")
        assertEquals(RunStatus.SEGMENT_COMPLETE, ProgramRuntime(p, w).execute().status)
        assertTrue(w.actions.single() is WorldAction.Tap)
    }

    @Test fun unknownAndThrownDispatchSuspendWithoutReplay() {
        val p = compile("""(program 1 (for k ("A" "A") (block (find b "button" @k) (tap b))))""")
        for (throws in listOf(false, true)) {
            val w = FakeWorld(listOf(node("a", "button", "A", click = true)))
            w.onAction = { if (throws) error("uncertain") else DispatchOutcome.Unknown }
            val run = ProgramRuntime(p, w)
            val result = run.execute()
            assertEquals(RunStatus.SUSPEND_RECONCILE, result.status)
            assertEquals(FaultCode.DISPATCH_UNKNOWN, result.fault!!.code)
            assertEquals(AttemptState.UNKNOWN, result.attempts.single().state)
            assertEquals(1, w.actions.size)
            try { run.execute(); fail("Single-use runtime replayed") } catch (_: IllegalStateException) {}
            assertEquals(1, w.actions.size)
        }
    }

    @Test fun dynamicPermissionDenialIsNotRetried() {
        val w = FakeWorld(listOf(node("a", "button", "A", click = true)))
        w.onAction = { DispatchOutcome.Rejected(DispatchRejection.PERMISSION) }
        val result = ProgramRuntime(compile("""(program 1 (find b "button") (tap b) (tap b))"""), w).execute()
        assertEquals(RunStatus.REJECTED, result.status)
        assertEquals(DispatchRejection.PERMISSION, result.fault!!.rejection)
        assertEquals(AttemptState.REJECTED_BEFORE_DISPATCH, result.attempts.single().state)
        assertEquals(1, w.actions.size)
    }

    @Test fun ambiguousChangedOrWrongScopeTargetsNeverDispatch() {
        val a = node("a", "button", "A", click = true)
        val p = compile("""(program 1 (find b "button" "A") (tap b))""")
        for ((code, change) in listOf<Pair<FaultCode, (FakeWorld) -> Unit>>(
            FaultCode.AMBIGUOUS to { w -> w.nodes = listOf(a, a.copy(key = "b")) },
            FaultCode.TARGET_CHANGED to { w -> w.nodes = listOf(a.copy(key = "replacement")) },
            FaultCode.CONTEXT_CHANGED to { w -> w.scope = "other" },
            FaultCode.ABSENT to { w -> w.nodes = emptyList() })) {
            val w = FakeWorld(listOf(a))
            w.onRead = { if (it == 2) change(w) }
            val result = ProgramRuntime(p, w).execute()
            assertEquals(code, result.fault!!.code)
            assertTrue(w.actions.isEmpty())
        }
    }

    @Test fun unrelatedNodeChangeDoesNotSubstituteTarget() {
        val a = node("a", "button", "A", click = true)
        val w = FakeWorld(listOf(a, node("banner", "text", "old")))
        w.onRead = { if (it == 2) w.nodes = listOf(a, node("banner", "text", "new")) }
        val result = ProgramRuntime(compile("""(program 1 (find b "button" "A") (tap b))"""), w).execute()
        assertEquals(RunStatus.SEGMENT_COMPLETE, result.status)
        assertEquals(a, (w.actions.single() as WorldAction.Tap).target.node)
    }

    @Test fun staleVersionAndMalformedWorldAreRejected() {
        val p = compile("""(program 1 (find b "button") (tap b))""")
        val w = FakeWorld(listOf(node("a", "button", "A", click = true)))
        w.onRead = { if (it == 2) w.version-- }
        assertEquals(FaultCode.OBSERVATION_INVALID, ProgramRuntime(p, w).execute().fault!!.code)
        assertTrue(w.actions.isEmpty())
        val dup = FakeWorld(listOf(node("a", "button", "A"), node("a", "text", "B")))
        assertEquals(FaultCode.OBSERVATION_INVALID, ProgramRuntime(p, dup).execute().fault!!.code)
    }

    @Test fun fuelLoopLimitAndCancellationAreDistinct() {
        val p = compile("""(program 1 (find s "text") (read s v)
            (until 2 (eq @v "done") (block (observe))) (finish @v))""")
        val w = FakeWorld(listOf(node("a", "text", "pending")))
        val result = ProgramRuntime(p, w).execute()
        assertEquals(RunStatus.PARTIAL, result.status)
        assertEquals(FaultCode.LOOP_LIMIT, result.fault!!.code)
        assertEquals(FaultCode.FUEL, ProgramRuntime(p, w, fuel = 1).execute().fault!!.code)
        assertEquals(RunStatus.CANCELLED, ProgramRuntime(p, w, cancelled = { true }).execute().status)
        assertTrue(w.actions.isEmpty())
    }

    @Test fun syntaxDiagnosticsIdentifyActualGrammarViolationWithoutEchoingText() {
        val cases = listOf(
            "(program 1 (observe)) (program 1 (observe))" to SyntaxIssue.TRAILING_INPUT,
            "(program 1 (observe)" to SyntaxIssue.UNCLOSED_LIST,
            "(program 1 (hole \"unfinished" to SyntaxIssue.UNCLOSED_STRING,
            "(program 1 (find h \"button\",\"secret\"))" to SyntaxIssue.MISSING_SEPARATOR,
            "(program 1 (find h button))" to SyntaxIssue.EXPECTED_STRING,
            "(program 1 (find h [button]))" to SyntaxIssue.INVALID_ATOM,
            "(program 1 (tap))" to SyntaxIssue.ARGUMENT_COUNT,
            "(program 1 observe)" to SyntaxIssue.EXPECTED_LIST,
            "(program 1 (\"observe\"))" to SyntaxIssue.EXPECTED_WORD,
            "(program 1 ())" to SyntaxIssue.EMPTY_STATEMENT
        )
        for ((source, expected) in cases) {
            val result = ProgramCompiler.compile(source, contract()) as CompileResult.Rejected
            assertEquals(source, CompileCode.SYNTAX, result.code)
            assertEquals(source, expected, result.syntax)
            assertTrue(result.offset in source.indices)
            assertFalse(result.toString().contains("secret"))
        }
        val arity = ProgramCompiler.compile("(program 1 (find h))", contract()) as CompileResult.Rejected
        assertEquals(SyntaxOperator.FIND, arity.operator)
        assertEquals(SyntaxIssue.ARGUMENT_COUNT, arity.syntax)
    }

    @Test fun compilerRejectsUnknownOperationsBoundsAndWrongTypesBeforeExecution() {
        reject("(program 2 (observe))", CompileCode.VERSION)
        reject("(program 1 (shell \"anything\"))", CompileCode.UNKNOWN_OP)
        reject("(program 1 (launch \"fixture\"))", CompileCode.TYPE)
        reject("(program 1 (tap missing))", CompileCode.TYPE)
        reject("""(program 1 (let v "94") (assert (eq @v "94")))""", CompileCode.TYPE)
        reject("""(program 1 (let query "override"))""", CompileCode.TYPE)
        reject("""(program 1 (find h "text") (read h v) (until 17 (eq @v "x") (block (observe))))""", CompileCode.BOUNDS)
        reject("(program 1 " + "(observe) ".repeat(65) + ")", CompileCode.BOUNDS)
        reject("(program 1 (observe)) (program 1 (observe))", CompileCode.SYNTAX)
        reject("(program 1 (observe))", CompileCode.CAPABILITY, contract(emptySet()))
        reject("""(program 1 (find h "button") (tap h))""", CompileCode.CAPABILITY, contract(setOf(Capability.OBSERVE)))
    }

    @Test fun branchBindingsDoNotLeakAndEvenUnreachableEffectsAreChecked() {
        reject("""(program 1 (find s "text") (read s v)
            (if (eq @v "x") (block (find b "button"))) (tap b))""", CompileCode.TYPE)
        reject("""(program 1 (hole "continue") (launch @app))""", CompileCode.CAPABILITY, contract(setOf(Capability.OBSERVE)))
    }

    @Test fun assertionFailureRetainsOnlyObservedEvidenceNoFinishClaim() {
        val w = FakeWorld(listOf(node("display", "display", "56")))
        val p = compile("""(program 1 (find d "display") (read d r)
            (assert (eq @r "94")) (finish @r))""")
        val result = ProgramRuntime(p, w).execute()
        assertEquals(FaultCode.ASSERTION_FAILED, result.fault!!.code)
        assertEquals("56", result.evidence.single().text)
        assertTrue(result.reportedEvidenceIds.isEmpty())
    }
}
