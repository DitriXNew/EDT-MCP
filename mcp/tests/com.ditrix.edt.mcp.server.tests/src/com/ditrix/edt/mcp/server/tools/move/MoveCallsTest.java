/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.move;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Set;

import org.junit.Test;

import com._1c.g5.v8.dt.bsl.model.BslContextDefFactory;
import com._1c.g5.v8.dt.bsl.model.BslFactory;
import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.tools.move.MoveCalls.Edit;
import com.ditrix.edt.mcp.server.tools.move.MoveCalls.Note;
import com.ditrix.edt.mcp.server.tools.move.MoveCalls.Result;
import com.ditrix.edt.mcp.server.utils.BslCallTargetResolver;
import com.ditrix.edt.mcp.server.utils.BslCallTargetResolverTest;
import com.ditrix.edt.mcp.server.utils.BslTestModules;

/** EDT's real grammar and node offsets, with no index entries unless a test supplies them. */
public class MoveCallsTest
{
    private static final String FROM = "CommonModules/OldModule/Module.bsl";
    private static final String TO = "CommonModules/NewModule/Module.bsl";
    private static final String CALLER = "Documents/Order/Forms/Item/Module.bsl";
    private static final String EXPORT = "Procedure SendOrder() Export\nEndProcedure\n";

    private static MoveCalls move(boolean callersOnly)
    {
        return new MoveCalls("OldModule", "NewModule", List.of("SendOrder"), callersOnly,
            new BslCallTargetResolver((access, expired) -> List.of()));
    }

    private static Module parse(String text)
    {
        // BslTestModules adds one LF. Keep every other character, including CRLF and leading BOM.
        return BslTestModules.parse(List.of(text.substring(0, text.length() - 1)));
    }

    private static Result scan(MoveCalls plan, String path, String text)
    {
        return plan.inspect(parse(text), path, text, FROM.equals(path), TO.equals(path), () -> false);
    }

    private static String apply(String text, Result result)
    {
        assertTrue(result.notes().toString(), result.complete());
        assertFalse(result.notes().toString(), result.notes().stream().anyMatch(Note::blocking));
        return MoveTransfer.rewrite(text, result.edits(), 0, Set.of());
    }

    @Test
    public void preservesSeparatorsStringDataAndCommentsAndChangesMultipleCallsOnOneLine()
    {
        MoveCalls plan = move(false);
        assertEquals(EXPORT, apply(EXPORT, scan(plan, FROM, EXPORT)));
        String text = "Procedure Run()\r\n"
            + "  OldModule // OldModule.SendOrder()\r\n"
            + "  . sendOrder (\"OldModule.SendOrder\", OLDMODULE.SENDORDER()); OldModule.SendOrder();\r\n"
            + "  // OldModule.SendOrderExtra\r\nEndProcedure\r\n";
        Result result = plan.inspect(parse("\uFEFF" + text), CALLER, text, false, false, () -> false);
        assertEquals("Procedure Run()\r\n"
            + "  NewModule // OldModule.SendOrder()\r\n"
            + "  . sendOrder (\"OldModule.SendOrder\", NewModule.SENDORDER()); NewModule.SendOrder();\r\n"
            + "  // OldModule.SendOrderExtra\r\nEndProcedure\r\n", apply(text, result));
        assertEquals(List.of(new Note(2, "SendOrder", "Comment", false),
            new Note(3, "SendOrder", "String literal", false)), result.notes());
        assertEquals(List.of("OldModule.sendOrder", "OLDMODULE.SENDORDER", "OldModule.SendOrder"),
            result.edits().stream().map(Edit::oldText).toList());
        assertEquals(List.of(2, 3, 3), result.edits().stream().map(Edit::line).toList());
    }

    @Test
    public void caseInsensitiveRussianDeclarationsAndCallsUseTheSameIdentity()
    {
        var plan = new MoveCalls("СтарыйМодуль", "НовыйМодуль", List.of("МЕТОД"), false,
            new BslCallTargetResolver((access, expired) -> List.of()));
        String source = "Процедура Метод() Экспорт\nКонецПроцедуры\n"
            + "Процедура Запуск()\n    метод();\nКонецПроцедуры\n";
        assertEquals(source.replace("    метод();", "    НовыйМодуль.метод();"),
            apply(source, scan(plan, FROM, source)));
        String text = "Процедура Запуск()\n    СтарыйМодуль.Метод(); старыймодуль.МЕТОД();\nКонецПроцедуры\n";
        assertEquals("Процедура Запуск()\n    НовыйМодуль.Метод(); НовыйМодуль.МЕТОД();\nКонецПроцедуры\n",
            apply(text, scan(plan, CALLER, text)));
    }

    @Test
    public void afterManualDeletionOnlyAQualifyingReceiverOrTheOldModuleItselfIsChanged()
    {
        var plan = move(true);
        String old = "Procedure Remaining()\nSendOrder();\nEndProcedure\n";
        assertEquals(old.replace("SendOrder();", "NewModule.SendOrder();"), apply(old, scan(plan, FROM, old)));
        String target = EXPORT + "Procedure More()\nOldModule.SendOrder(); SendOrder();\nEndProcedure\n";
        assertEquals(target.replace("OldModule.", "NewModule."), apply(target, scan(plan, TO, target)));
        String others = "Procedure WithParam(OLDMODULE)\nOldModule.SendOrder();\nEndProcedure\n"
            + "Procedure WithLocal()\nVar OldModule;\nOldModule.SendOrder();\nEndProcedure\n"
            + "Procedure WithImplicit()\noldmodule = Undefined;\nOldModule.SendOrder();\nEndProcedure\n"
            + "Procedure TestRun()\nNested.OldModule.SendOrder(); SendOrder();\n"
            + "  ModuleByName(\"OldModule\").SendOrder();\n  OldModule.SendOrder();\nEndProcedure\n";
        Result result = scan(plan, CALLER, others);
        assertEquals(others.replace("  OldModule.SendOrder();", "  NewModule.SendOrder();"), apply(others, result));
        assertEquals(1, result.edits().size());
        assertEquals(List.of(2, 6, 10, 13, 14), result.notes().stream().map(Note::line).toList());
    }

    @Test
    public void aNewQualifierCannotBeCapturedByAParameter()
    {
        Result result = scan(move(true), CALLER, "Procedure Run(NewModule)\nOldModule.SendOrder();\nEndProcedure\n");
        assertEquals(List.of(), result.edits());
        assertEquals(List.of(new Note(2, "SendOrder",
            "A variable or parameter would shadow the new qualifier. Rename it first.", true)), result.notes());
    }

    @Test
    public void callsWithinTheCopyAreLocalAndDependenciesOnRemainingExportsAreMandatory()
    {
        var plan = new MoveCalls("OldModule", "NewModule", List.of("SendOrder", "Emit"), false,
            new BslCallTargetResolver((access, expired) -> List.of()));
        String text = "Procedure SendOrder() Export\nEmit(); OldModule.Emit(); Helper();\nEndProcedure\n"
            + "Procedure Emit() Export\nSendOrder();\nEndProcedure\n"
            + "Procedure Helper() Export\nEmit();\nEndProcedure\n";
        Result result = scan(plan, FROM, text);
        assertEquals("Procedure SendOrder() Export\nEmit(); NewModule.Emit(); OldModule.Helper();\nEndProcedure\n"
            + "Procedure Emit() Export\nSendOrder();\nEndProcedure\n"
            + "Procedure Helper() Export\nNewModule.Emit();\nEndProcedure\n", apply(text, result));
        assertEquals(List.of(true, true, false), result.edits().stream().map(Edit::mandatory).toList());
    }

    @Test
    public void copyingTheBodyAndDeletingItLeaveNoCallUsingTheOldQualifier()
    {
        MoveCalls plan = move(false);
        String old = "Procedure SendOrder() Export\nEnsureReady();\nEndProcedure\n"
            + "Procedure EnsureReady() Export\nSendOrder();\nEndProcedure\n";
        String target = "Procedure Run()\nOldModule.SendOrder();\nEndProcedure\n";
        String from = apply(old, scan(plan, FROM, old));
        String to = apply(target, scan(plan, TO, target));
        var after = MoveTransfer.transfer(from, to, List.of("SendOrder"), false);
        assertEquals("Procedure EnsureReady() Export\nNewModule.SendOrder();\nEndProcedure\n", after.source());
        assertEquals("Procedure SendOrder() Export\nOldModule.EnsureReady();\nEndProcedure\n\n"
            + "Procedure Run()\nNewModule.SendOrder();\nEndProcedure\n", after.target());
    }

    @Test
    public void aTargetVariableCannotCaptureTheQualifierInsertedForAnExportedHelper()
    {
        var plan = move(false);
        String old = "Procedure SendOrder() Export\nEnsureReady();\nEndProcedure\n"
            + "Procedure EnsureReady() Export\nEndProcedure\n";
        Result source = scan(plan, FROM, old);
        assertEquals(List.of("OldModule.EnsureReady"), source.edits().stream().map(Edit::newText).toList());
        Result target = scan(plan, TO, "Var OldModule;\nProcedure Run()\nEndProcedure\n");
        assertEquals(List.of(new Note(1, "SendOrder",
            "A target variable would capture a name in the moved code. Rename it first.", true)), target.notes());
    }

    @Test
    public void detectsPrivateDependencyAndSourceVariableWithoutEchoingTheSource()
    {
        String text = "Var LocalState;\nProcedure SendOrder() Export\nPrivateHelper();\n"
            + "Message(LocalState);\nEndProcedure\nProcedure PrivateHelper()\nEndProcedure\n";
        Result result = scan(move(false), FROM, text);
        assertTrue(result.complete());
        assertEquals(List.of(3, 4), result.notes().stream().filter(Note::blocking).map(Note::line).toList());
        assertFalse(result.notes().toString().contains("LocalState"));
        assertFalse(result.notes().toString().contains("PrivateHelper"));
    }

    @Test
    public void rejectsAnUnexportedTargetAndAnExtensionInterceptor()
    {
        var plan = move(true);
        Result target = scan(plan, TO, "Procedure SendOrder()\nEndProcedure\n");
        assertEquals(List.of(new Note(1, "SendOrder", "An exported declaration is required here.", true)),
            target.notes());
        String text = "&После(\"SendOrder\")\nПроцедура Расш_После()\nSendOrder();\nКонецПроцедуры\n";
        Result extension = plan.inspect(parse(text), FROM, text, false, false, () -> false);
        assertEquals(List.of(1), extension.notes().stream().filter(Note::blocking).map(Note::line).toList());
        assertEquals(List.of("NewModule.SendOrder"), extension.edits().stream().map(Edit::newText).toList());
    }

    @Test
    public void staleSavedTextAndExpiredScansFailClosed()
    {
        var plan = move(true);
        String text = "Procedure Run()\nOldModule.SendOrder();\nEndProcedure\n";
        Module module = parse(text);
        for (Result result : List.of(plan.inspect(module, CALLER, text.replace("\n", "\r\n"), false, false, () -> false),
            plan.inspect(module, CALLER, text, false, false, () -> true)))
        {
            assertFalse(result.complete());
            assertEquals(List.of(), result.edits());
            assertTrue(result.notes().get(0).blocking());
        }
    }

    @Test
    public void handlerExpressionsAreReportedOutsideInvocations()
    {
        String text = "Procedure Run()\nAddHandler Widget.Click, OldModule.SendOrder;\nEndProcedure\n";
        Result result = scan(move(true), CALLER, text);
        assertEquals(text, apply(text, result));
        assertEquals(List.of(new Note(2, "SendOrder", "Event handler reference. Check the binding manually.", false)),
            result.notes());
    }

    @Test
    public void linkingFailureCannotBeMistakenForAManuallyDeletedDeclaration()
    {
        var plan = new MoveCalls("OldModule", "NewModule", List.of("SendOrder"), true,
            new BslCallTargetResolver((access, expired) -> { throw new IllegalStateException("private"); }));
        Result result = scan(plan, CALLER, "Procedure Run()\nOldModule.SendOrder();\nEndProcedure\n");
        assertFalse(result.complete());
        assertEquals(List.of(), result.edits());
        assertFalse(result.notes().toString().contains("private"));
    }

    @Test
    public void resolverEvidenceForADifferentMethodOverridesTheApparentModuleName()
    {
        var foreign = BslContextDefFactory.eINSTANCE.createBslContextDefMockMethod();
        foreign.setSourceUri(BslCallTargetResolverTest.uri(TO).appendFragment("//@methods.1"));
        var entry = BslFactory.eINSTANCE.createFeatureEntry();
        entry.setFeature(foreign);
        var plan = new MoveCalls("OldModule", "NewModule", List.of("SendOrder"), true,
            new BslCallTargetResolver((access, expired) -> List.of(entry)));
        Result result = scan(plan, CALLER, "Procedure Run()\nOldModule.SendOrder();\nEndProcedure\n");
        assertFalse(result.complete());
        assertEquals(List.of(), result.edits());
        assertEquals(List.of(2), result.notes().stream().filter(Note::blocking).map(Note::line).toList());
    }
}
