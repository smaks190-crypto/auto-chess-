package dev.nox.program

/** Response transport only. Never search arbitrary prose for executable fragments.
 * The unchanged strict compiler validates every operator/type/capability. */
enum class ProgramSourceFormat { RAW, FENCED, EMPTY, OTHER, INVALID_FENCE, TOO_LONG }
enum class ProgramCompileStatus { ACCEPTED, REJECTED, SHAPE_REJECTED }
data class ProgramCompileReport(val call: Int, val format: ProgramSourceFormat,
    val status: ProgramCompileStatus, val chars: Int, val code: CompileCode? = null,
    val offset: Int? = null, val syntax: SyntaxIssue? = null,
    val operator: SyntaxOperator? = null)

internal data class DecodedProgram(val format: ProgramSourceFormat, val source: String?,
    val code: CompileCode? = null)

internal object ProgramEnvelope {
    private val fence = "```"
    private val headers = setOf("", "nox", "nox-dsl", "dsl", "lisp", "scheme", "sexp", "s-expression", "text", "plaintext")
    fun decode(raw: String): DecodedProgram {
        if (raw.length > 16_000)
            return DecodedProgram(ProgramSourceFormat.TOO_LONG, null, CompileCode.SOURCE_LIMIT)
        val s = raw.trim()
        if (s.isEmpty()) return DecodedProgram(ProgramSourceFormat.EMPTY, null, CompileCode.SYNTAX)
        if (s.startsWith("(")) return DecodedProgram(ProgramSourceFormat.RAW, s)
        if (!s.startsWith(fence)) return DecodedProgram(ProgramSourceFormat.OTHER, null, CompileCode.SYNTAX)
        val lines = s.lines()
        if (lines.size < 3 || lines.first().removePrefix(fence).trim().lowercase(java.util.Locale.ROOT) !in headers ||
            lines.last().trim() != fence || lines.subList(1, lines.lastIndex).any { it.trimStart().startsWith(fence) })
            return DecodedProgram(ProgramSourceFormat.INVALID_FENCE, null, CompileCode.SYNTAX)
        val body = lines.subList(1, lines.lastIndex).joinToString("\n").trim()
        return if (body.startsWith("(")) DecodedProgram(ProgramSourceFormat.FENCED, body)
        else DecodedProgram(ProgramSourceFormat.INVALID_FENCE, null, CompileCode.SYNTAX)
    }
}
