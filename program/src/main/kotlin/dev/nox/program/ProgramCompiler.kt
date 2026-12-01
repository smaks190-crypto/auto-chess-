package dev.nox.program

/** Strict, bounded s-expression grammar. All parsing/typechecking finishes before execution. */
object ProgramCompiler {
    private const val MAX_SOURCE = 16_000
    private const val MAX_TOKENS = 2_048
    private const val MAX_PARSE_DEPTH = 20
    private const val MAX_BLOCK_DEPTH = 6
    private const val MAX_STATEMENTS = 64
    private const val MAX_LOOP = 16
    private const val MAX_TEXT = 256
    private val namePattern = Regex("[A-Za-z][A-Za-z0-9_]{0,31}")
    private val wordPattern = Regex("[A-Za-z_0-9$-]+")

    private class Invalid(val code: CompileCode, val offset: Int,
        val syntax: SyntaxIssue? = null, val operator: SyntaxOperator? = null) : RuntimeException()
    private fun fail(code: CompileCode, offset: Int = 0): Nothing = throw Invalid(code, offset)
    private fun syntax(issue: SyntaxIssue, offset: Int, operator: SyntaxOperator? = null): Nothing =
        throw Invalid(CompileCode.SYNTAX, offset, issue, operator)

    private sealed interface Form {
        val offset: Int
        data class Atom(val text: String, val quoted: Boolean, override val offset: Int) : Form
        data class ListForm(val items: List<Form>, override val offset: Int) : Form
    }

    private class Reader(private val source: String) {
        private var pos = 0
        private var tokens = 0
        private fun space() { while (pos < source.length && source[pos].isWhitespace()) pos++ }
        fun parse(): Form {
            val root = form(0)
            space()
            if (pos != source.length) syntax(SyntaxIssue.TRAILING_INPUT, pos)
            return root
        }
        private fun form(depth: Int): Form {
            space()
            val at = pos
            if (depth > MAX_PARSE_DEPTH || ++tokens > MAX_TOKENS) fail(CompileCode.BOUNDS, at)
            if (pos >= source.length) syntax(SyntaxIssue.EXPECTED_EXPRESSION, at)
            return when (source[pos]) {
                '(' -> {
                    pos++
                    val items = mutableListOf<Form>()
                    space()
                    while (pos < source.length && source[pos] != ')') {
                        items.add(form(depth + 1))
                        space()
                    }
                    if (pos >= source.length) syntax(SyntaxIssue.UNCLOSED_LIST, at)
                    pos++
                    Form.ListForm(items.toList(), at)
                }
                '"' -> {
                    pos++
                    val value = StringBuilder()
                    while (pos < source.length && source[pos] != '"') {
                        val ch = source[pos++]
                        if (ch.code < 32) syntax(SyntaxIssue.CONTROL_IN_STRING, pos - 1)
                        if (ch == '\\') {
                            if (pos >= source.length) syntax(SyntaxIssue.INVALID_ESCAPE, pos)
                            value.append(when (source[pos++]) {
                                '"' -> '"'
                                '\\' -> '\\'
                                'n' -> '\n'
                                't' -> '\t'
                                else -> syntax(SyntaxIssue.INVALID_ESCAPE, pos - 1)
                            })
                        } else value.append(ch)
                        if (value.length > MAX_TEXT) fail(CompileCode.BOUNDS, at)
                    }
                    if (pos >= source.length) syntax(SyntaxIssue.UNCLOSED_STRING, at)
                    pos++
                    if (pos < source.length && !source[pos].isWhitespace() && source[pos] != ')')
                        syntax(SyntaxIssue.MISSING_SEPARATOR, pos)
                    Form.Atom(value.toString(), true, at)
                }
                ')' -> syntax(SyntaxIssue.UNEXPECTED_CLOSE, at)
                else -> {
                    while (pos < source.length && !source[pos].isWhitespace() && source[pos] !in charArrayOf('(', ')', '"')) pos++
                    val word = source.substring(at, pos)
                    if (word.isEmpty() || word.length > 64 || !wordPattern.matches(word)) syntax(SyntaxIssue.INVALID_ATOM, at)
                    if (pos < source.length && source[pos] == '"') syntax(SyntaxIssue.MISSING_SEPARATOR, pos)
                    Form.Atom(word, false, at)
                }
            }
        }
    }

    fun compile(source: String, contract: ProgramContract): CompileResult {
        return try {
            if (source.length > MAX_SOURCE) fail(CompileCode.SOURCE_LIMIT)
            if (contract.originalRequest.isBlank() || contract.originalRequest.length > 4000 ||
                contract.parameters.size > 24) fail(CompileCode.CONTRACT)
            val types = linkedMapOf<String, ValueType>()
            for ((name, value) in contract.parameters) {
                if (!namePattern.matches(name)) fail(CompileCode.CONTRACT)
                val str = when (value) {
                    is Parameter.App -> value.value
                    is Parameter.Text -> value.value
                }
                if (str.length > MAX_TEXT || (value is Parameter.App && str.isBlank())) fail(CompileCode.CONTRACT)
                types[name] = if (value is Parameter.App) ValueType.APP else ValueType.TEXT
            }
            val root = Reader(source).parse().list()
            if (root.size < 3 || root[0].word() != "program") syntax(SyntaxIssue.INVALID_ROOT, 0)
            if (root[1].word() != "1") fail(CompileCode.VERSION, root[1].offset)
            val compiler = Checker(contract.parameters.keys)
            val statements = compiler.block(root.drop(2), types, 0)
            if (!contract.capabilities.containsAll(compiler.required)) fail(CompileCode.CAPABILITY)
            CompileResult.Ready(CompiledProgram(statements, contract, compiler.required))
        } catch (e: Invalid) {
            CompileResult.Rejected(e.code, e.offset, e.syntax, e.operator)
        }
    }

    private fun Form.list(): List<Form> = (this as? Form.ListForm)?.items ?: syntax(SyntaxIssue.EXPECTED_LIST, offset)
    private fun Form.word(): String {
        val a = this as? Form.Atom ?: syntax(SyntaxIssue.EXPECTED_WORD, offset)
        if (a.quoted) syntax(SyntaxIssue.EXPECTED_WORD, offset)
        return a.text
    }
    private fun Form.string(): String {
        val a = this as? Form.Atom ?: syntax(SyntaxIssue.EXPECTED_STRING, offset)
        if (!a.quoted) syntax(SyntaxIssue.EXPECTED_STRING, offset)
        return a.text
    }
    private fun Form.name(): String = word().also {
        if (!namePattern.matches(it)) fail(CompileCode.TYPE, offset)
    }
    private fun Form.ref(): String = word().let {
        if (!it.startsWith("$") || !namePattern.matches(it.drop(1))) fail(CompileCode.TYPE, offset)
        it.drop(1)
    }

    private class Checker(private val parameters: Set<String>) {
        val required = mutableSetOf<Capability>()
        private var count = 0
        private fun need(vararg c: Capability) { required.addAll(c) }
        private fun value(form: Form, types: Map<String, ValueType>, wanted: ValueType): Expr {
            if (form is Form.Atom && form.quoted) {
                if (wanted != ValueType.TEXT) fail(CompileCode.TYPE, form.offset)
                return Expr.Literal(form.text)
            }
            val name = form.ref()
            if (types[name] != wanted) fail(CompileCode.TYPE, form.offset)
            return Expr.Ref(name)
        }
        private fun bind(form: Form, type: ValueType, types: MutableMap<String, ValueType>): String {
            val name = form.name()
            if (name in parameters || (types[name] != null && types[name] != type))
                fail(CompileCode.TYPE, form.offset)
            types[name] = type
            return name
        }
        private fun handle(form: Form, types: Map<String, ValueType>): String = form.name().also {
            if (types[it] != ValueType.HANDLE) fail(CompileCode.TYPE, form.offset)
        }
        private fun predicate(form: Form, types: Map<String, ValueType>): Predicate {
            val a = form.list()
            if (a.size != 3) syntax(SyntaxIssue.PREDICATE_ARITY, form.offset)
            val comparison = when (a[0].word()) {
                "eq" -> Comparison.EQ
                "contains" -> Comparison.CONTAINS
                else -> fail(CompileCode.UNKNOWN_OP, a[0].offset)
            }
            val name = (value(a[1], types, ValueType.OBSERVED_TEXT) as Expr.Ref).name
            return Predicate(comparison, name, value(a[2], types, ValueType.TEXT))
        }
        private fun nested(form: Form, types: Map<String, ValueType>, depth: Int): List<Statement> {
            val a = form.list()
            if (a.isEmpty() || a[0].word() != "block") syntax(SyntaxIssue.EXPECTED_BLOCK, form.offset)
            return block(a.drop(1), types.toMutableMap(), depth)
        }
        fun block(forms: List<Form>, types: MutableMap<String, ValueType>, depth: Int): List<Statement> {
            if (depth > MAX_BLOCK_DEPTH) fail(CompileCode.BOUNDS)
            return forms.map { f ->
                val id = ++count
                if (count > MAX_STATEMENTS) fail(CompileCode.BOUNDS, f.offset)
                val a = f.list()
                if (a.isEmpty()) syntax(SyntaxIssue.EMPTY_STATEMENT, f.offset)
                val keyword = a[0].word()
                fun arity(vararg sizes: Int) {
                    if (a.size !in sizes) syntax(SyntaxIssue.ARGUMENT_COUNT, f.offset,
                        SyntaxOperator.entries.firstOrNull { it.name.equals(keyword, ignoreCase = true) })
                }
                val op = when (keyword) {
                    "launch" -> { arity(2); need(Capability.LAUNCH); Op.Launch(value(a[1], types, ValueType.APP) as Expr.Ref) }
                    "observe" -> { arity(1); need(Capability.OBSERVE); Op.Observe }
                    "find" -> {
                        arity(3, 4); need(Capability.OBSERVE)
                        val role = a[2].string()
                        if (role.isBlank() || role.length > 40) fail(CompileCode.BOUNDS, a[2].offset)
                        val text = a.getOrNull(3)?.let { value(it, types, ValueType.TEXT) }
                        Op.Find(bind(a[1], ValueType.HANDLE, types), role, text)
                    }
                    "read" -> {
                        arity(2, 3); need(Capability.OBSERVE)
                        Op.Read(handle(a[1], types), a.getOrNull(2)?.let { bind(it, ValueType.OBSERVED_TEXT, types) })
                    }
                    "let" -> {
                        arity(3)
                        val v = value(a[2], types, ValueType.TEXT)
                        Op.Let(bind(a[1], ValueType.TEXT, types), v)
                    }
                    "tap" -> { arity(2); need(Capability.OBSERVE, Capability.TAP); Op.Tap(handle(a[1], types)) }
                    "type" -> { arity(3); need(Capability.OBSERVE, Capability.TYPE); Op.Type(handle(a[1], types), value(a[2], types, ValueType.TEXT)) }
                    "scroll" -> {
                        arity(3); need(Capability.OBSERVE, Capability.SCROLL)
                        val direction = when (a[2].word()) {
                            "up" -> Direction.UP
                            "down" -> Direction.DOWN
                            else -> fail(CompileCode.TYPE, a[2].offset)
                        }
                        Op.Scroll(handle(a[1], types), direction)
                    }
                    "assert" -> { arity(2); Op.Assert(predicate(a[1], types)) }
                    "if" -> {
                        arity(3, 4)
                        Op.If(predicate(a[1], types), nested(a[2], types, depth + 1),
                            a.getOrNull(3)?.let { nested(it, types, depth + 1) } ?: emptyList())
                    }
                    "for" -> {
                        arity(4)
                        val name = a[1].name()
                        if (name in types) fail(CompileCode.TYPE, a[1].offset)
                        val values = a[2].list()
                        if (values.isEmpty() || values.size > MAX_LOOP) fail(CompileCode.BOUNDS, a[2].offset)
                        Op.For(name, values.map { value(it, types, ValueType.TEXT) },
                            nested(a[3], types + (name to ValueType.TEXT), depth + 1))
                    }
                    "until" -> {
                        arity(4)
                        val max = a[1].word().toIntOrNull()?.takeIf { it in 1..MAX_LOOP }
                            ?: fail(CompileCode.BOUNDS, a[1].offset)
                        Op.Until(max, predicate(a[2], types), nested(a[3], types, depth + 1))
                    }
                    "hole" -> {
                        arity(2); need(Capability.OBSERVE)
                        val question = a[1].string()
                        if (question.isBlank()) fail(CompileCode.TYPE, a[1].offset)
                        Op.Hole(question)
                    }
                    "finish" -> {
                        if (a.size > 17) fail(CompileCode.BOUNDS, f.offset)
                        Op.Finish(a.drop(1).map { (value(it, types, ValueType.OBSERVED_TEXT) as Expr.Ref).name })
                    }
                    else -> fail(CompileCode.UNKNOWN_OP, a[0].offset)
                }
                Statement(id, op)
            }
        }
    }
}
