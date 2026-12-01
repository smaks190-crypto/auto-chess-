package dev.nox.local

import dev.nox.program.*
import org.junit.Assert.*
import org.junit.Test

class ProgramPromptTest {
    @Test fun promptUsesTypedFeedbackAndObservedRolesRatherThanScripts() {
        val input = SynthesisInput("Read a record", "fixture", 2, 100,
            Snapshot(1, "fixture/window", listOf(WorldNode("private-key", "button", "Open", clickable = true))),
            SynthesisFeedback(SynthesisFeedbackCode.FAULT, fault = ProgramFault(4, FaultCode.ABSENT)),
            emptyList(), emptyList())
        val prompt = ProgramPrompt.build(input)
        assertTrue(prompt.contains("ABSENT"))
        assertTrue(prompt.contains("\"button\" \"Open\" click"))
        assertFalse(prompt.contains("private-key"))
    }
    @Test fun firstProgramUsesObservedScreenAndNoMandatoryModelLaunch() {
        val input = SynthesisInput("Read a record", "fixture", 1, 254,
            Snapshot(1, "fixture/window", listOf(WorldNode("key", "text", "actual label"))),
            SynthesisFeedback(SynthesisFeedbackCode.INITIAL), emptyList(), emptyList())
        val prompt = ProgramPrompt.build(input)
        assertTrue(prompt.contains("Приложение уже открыто ядром"))
        assertTrue(prompt.contains("actual label"))
        assertFalse(prompt.contains("launch параметра app"))
        assertTrue(prompt.contains("(program 1 (find n"))
    }
    @Test fun compilerRepairPromptNamesViolationAndExpectedOperator() {
        val input = SynthesisInput("Read record", "fixture", 2, 200,
            Snapshot(1, "fixture/window", emptyList()),
            SynthesisFeedback(SynthesisFeedbackCode.COMPILE_ERROR, CompileCode.SYNTAX, 26,
                sourceFormat = ProgramSourceFormat.RAW, syntax = SyntaxIssue.ARGUMENT_COUNT,
                operator = SyntaxOperator.FIND), emptyList(), emptyList())
        val prompt = ProgramPrompt.build(input)
        assertTrue(prompt.contains("ARGUMENT_COUNT"))
        assertTrue(prompt.contains("offset=26"))
        assertTrue(prompt.contains("Допустимая форма оператора: (find h"))
        assertTrue(prompt.contains("НЕ запятыми"))
        assertFalse(prompt.contains("[\"text\"]"))
    }
    @Test fun promptOffersDestinationFreeReadAsSimpleEvidencePath() {
        val input = SynthesisInput("Read record", "fixture", 1, 200,
            Snapshot(1, "fixture/window", emptyList()),
            SynthesisFeedback(SynthesisFeedbackCode.INITIAL), emptyList(), emptyList())
        val prompt = ProgramPrompt.build(input)
        assertTrue(prompt.contains("(read h) или (read h v)"))
        assertTrue(prompt.contains("(read n) (finish)"))
    }
    @Test fun naturalEndAndAbsentFeedbackExplainHowToContinue() {
        val input = SynthesisInput("Read record", "fixture", 2, 200,
            Snapshot(1, "fixture/window", emptyList()),
            SynthesisFeedback(SynthesisFeedbackCode.EXHAUSTED_SEGMENT), emptyList(), emptyList())
        val prompt = ProgramPrompt.build(input)
        assertTrue(prompt.contains("без hole"))
        assertTrue(prompt.contains("Предыдущий сегмент завершён, не вся задача"))
        val absent = input.copy(feedback = SynthesisFeedback(SynthesisFeedbackCode.FAULT,
            fault = ProgramFault(4, FaultCode.ABSENT)))
        assertTrue(ProgramPrompt.build(absent).contains("Элемент отсутствует на свежем экране"))
    }
    @Test fun reportDistinguishesCompileFailureAndPredispatchFault() {
        val base = SynthesisResult(SynthesisEnd.PARTIAL, 2, 1, 4, emptyList(), emptyList(),
            SynthesisFeedback(SynthesisFeedbackCode.COMPILE_ERROR, compileCode = CompileCode.TYPE))
        assertTrue(ProgramPrompt.report(base).contains("Причина: TYPE"))
        val fault = base.copy(feedback = SynthesisFeedback(SynthesisFeedbackCode.FAULT,
            fault = ProgramFault(3, FaultCode.DISPATCH_REJECTED, DispatchRejection.TARGET_CHANGED)))
        assertTrue(ProgramPrompt.report(fault).contains("DISPATCH_REJECTED / TARGET_CHANGED"))
    }
    @Test fun reportNeverConvertsModelFinishIntoVerifiedSuccess() {
        val r = SynthesisResult(SynthesisEnd.FINISH_REQUESTED, 2, 2, 20,
            listOf(ReadEvidence(1, 2, 3, "fixture/window", "key", "94")), emptyList(),
            SynthesisFeedback(SynthesisFeedbackCode.EXHAUSTED_SEGMENT))
        val report = ProgramPrompt.report(r)
        assertTrue(report.contains("независимо не подтверждено"))
        assertTrue(report.contains("94"))
        assertFalse(report.contains("fixture/window"))
    }
}
