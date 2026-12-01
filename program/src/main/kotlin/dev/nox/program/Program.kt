package dev.nox.program

/** Program v1 is data, not arbitrary code. */
enum class Capability { OBSERVE, LAUNCH, TAP, TYPE, SCROLL }

sealed interface Parameter {
    data class Text(val value: String) : Parameter
    /** Host-supplied app identity, never a program literal. */
    data class App(val value: String) : Parameter
}

class ProgramContract(
    val originalRequest: String,
    parameters: Map<String, Parameter>,
    capabilities: Set<Capability>
) {
    internal val parameters = parameters.toMap()
    internal val capabilities = capabilities.toSet()
}

internal enum class ValueType { TEXT, APP, HANDLE, OBSERVED_TEXT }
internal sealed interface Expr {
    data class Literal(val value: String) : Expr
    data class Ref(val name: String) : Expr
}
internal enum class Comparison { EQ, CONTAINS }
internal data class Predicate(val comparison: Comparison, val observed: String, val expected: Expr)

internal sealed interface Op {
    data class Launch(val app: Expr.Ref) : Op
    data object Observe : Op
    data class Find(val name: String, val role: String, val text: Expr?) : Op
    data class Read(val handle: String, val name: String?) : Op
    data class Let(val name: String, val value: Expr) : Op
    data class Tap(val handle: String) : Op
    data class Type(val handle: String, val value: Expr) : Op
    data class Scroll(val handle: String, val direction: Direction) : Op
    data class Assert(val predicate: Predicate) : Op
    data class If(val predicate: Predicate, val yes: List<Statement>, val no: List<Statement>) : Op
    data class For(val name: String, val values: List<Expr>, val body: List<Statement>) : Op
    data class Until(val max: Int, val predicate: Predicate, val body: List<Statement>) : Op
    data class Hole(val question: String) : Op
    data class Finish(val evidence: List<String>) : Op
}
internal data class Statement(val id: Int, val op: Op)

/** Construction is compiler-only within the isolated module. */
class CompiledProgram internal constructor(
    internal val statements: List<Statement>,
    internal val contract: ProgramContract,
    required: Set<Capability>
) {
    private val required = required.toSet()
    val requiredCapabilities: Set<Capability> get() = required.toSet()
}

enum class CompileCode { SOURCE_LIMIT, SYNTAX, VERSION, UNKNOWN_OP, TYPE, BOUNDS, CAPABILITY, CONTRACT }
/** Closed, content-free compiler diagnostics. The guidance is language syntax,
 * not a proposed user action. No input tokens or literal values are stored. */
enum class SyntaxIssue(val guidance: String) {
    EXPECTED_EXPRESSION("Write a complete parenthesized expression."),
    TRAILING_INPUT("Return exactly one (program 1 ...) root; no trailing text or second root."),
    UNCLOSED_LIST("Close every opening parenthesis with a matching closing parenthesis."),
    UNCLOSED_STRING("Close the double-quoted string."),
    CONTROL_IN_STRING("Use escaped newline or tab inside a string, not a literal control character."),
    INVALID_ESCAPE("Only escaped double quote, backslash, n and t are supported in strings."),
    MISSING_SEPARATOR("Separate arguments with a space. Do not put commas between arguments."),
    UNEXPECTED_CLOSE("Remove the unmatched closing parenthesis."),
    INVALID_ATOM("Use only bare ASCII identifiers, numeric bounds or variable references; quote roles and text. Do not use commas, brackets or JSON punctuation."),
    EXPECTED_LIST("Wrap each operation and predicate in parentheses; no bare statements."),
    EXPECTED_WORD("Use an unquoted operator name or identifier here."),
    EXPECTED_STRING("Use a double-quoted string here, including role names and hole questions."),
    INVALID_ROOT("Start with (program 1 followed by parenthesized operations and a final closing parenthesis."),
    EXPECTED_BLOCK("Use (block OPERATION...) for a branch or loop body."),
    EMPTY_STATEMENT("Remove the empty parentheses or put a valid operator inside."),
    PREDICATE_ARITY("Use (eq @observed \"text\") or (contains @observed \"text\")."),
    ARGUMENT_COUNT("Use the exact number and order of arguments shown for this operator.")
}

/** The compiler reports only a known operator, never an arbitrary source word. */
enum class SyntaxOperator(val form: String) {
    LAUNCH("(launch @app)"), OBSERVE("(observe)"),
    FIND("(find h \"role\") or (find h \"role\" \"label\")"),
    READ("(read h) or (read h v)"), LET("(let v \"text\")"), TAP("(tap h)"),
    TYPE("(type h \"text\")"), SCROLL("(scroll h down) or (scroll h up)"),
    ASSERT("(assert (eq @v \"text\"))"),
    IF("(if (eq @v \"text\") (block ...) (block ...)) or omit the second block"),
    FOR("(for k (\"A\" \"B\") (block ...))"),
    UNTIL("(until 3 (eq @v \"text\") (block ...))"),
    HOLE("(hole \"question\")")
}
sealed interface CompileResult {
    data class Ready(val program: CompiledProgram) : CompileResult
    data class Rejected(val code: CompileCode, val offset: Int,
        val syntax: SyntaxIssue? = null, val operator: SyntaxOperator? = null) : CompileResult
}

enum class Direction { UP, DOWN }

/** P0 keys and scope originate from the synthetic World port, not Android. */
data class WorldNode(val key: String, val role: String, val text: String,
    val clickable: Boolean = false, val editable: Boolean = false, val scrollable: Boolean = false)
data class Snapshot(val version: Long, val scope: String, val nodes: List<WorldNode>)
data class BoundTarget(val version: Long, val scope: String, val node: WorldNode)

sealed interface WorldAction {
    val capability: Capability
    data class Launch(val app: String) : WorldAction { override val capability = Capability.LAUNCH }
    data class Tap(val target: BoundTarget) : WorldAction { override val capability = Capability.TAP }
    data class Type(val target: BoundTarget, val text: String) : WorldAction { override val capability = Capability.TYPE }
    data class Scroll(val target: BoundTarget, val direction: Direction) : WorldAction { override val capability = Capability.SCROLL }
}

enum class DispatchRejection { PERMISSION, CONSTRAINT, TARGET_CHANGED, UNAVAILABLE, REPLAY_BLOCKED, OTHER }
sealed interface DispatchOutcome {
    /** Port reports an observed effect, not proof of the complete original goal. */
    data object ObservedEffect : DispatchOutcome
    data class Rejected(val reason: DispatchRejection) : DispatchOutcome
    data object Unknown : DispatchOutcome
}

/** Trust boundary: a future production adapter MUST enforce live scope, identity,
 * permissions, effects, durable attempt journal and postconditions itself.
 * P0 only has FakeWorld tests; this interface grants no device authority. */
interface World {
    fun observe(): Snapshot
    fun dispatch(action: WorldAction): DispatchOutcome
}

enum class RunStatus { SEGMENT_COMPLETE, NEEDS_SYNTHESIS, PARTIAL, REJECTED, SUSPEND_RECONCILE, CANCELLED }
enum class FaultCode { FUEL, LOOP_LIMIT, OBSERVATION_FAILED, OBSERVATION_INVALID,
    ABSENT, AMBIGUOUS, TARGET_CHANGED, CONTEXT_CHANGED, UNSUPPORTED_ACTION,
    ASSERTION_FAILED, DISPATCH_REJECTED, DISPATCH_UNKNOWN, CANCELLED }

data class ProgramFault(val statement: Int, val code: FaultCode, val rejection: DispatchRejection? = null)
enum class AttemptState { PENDING, OBSERVED_EFFECT, REJECTED_BEFORE_DISPATCH, UNKNOWN }
data class Attempt(val statement: Int, val capability: Capability, val state: AttemptState)

/** Historical read evidence, RAM-only, not a current-state assertion or success certificate. */
data class ReadEvidence(val id: Int, val statement: Int, val snapshotVersion: Long,
    val scope: String, val nodeKey: String, val text: String)
data class RunResult(
    val status: RunStatus, val fault: ProgramFault?, val question: String?,
    val evidence: List<ReadEvidence>, val reportedEvidenceIds: List<Int>,
    val attempts: List<Attempt>, val fuelUsed: Int, val latestSnapshot: Snapshot?,
    val finishRequested: Boolean = false
)
