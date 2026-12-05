/** Copyright (c) 2026 DitriX */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.BslSyntaxDiagnostics.Error;
import com.ditrix.edt.mcp.server.utils.BslSyntaxDiagnostics.Mode;
import com.google.gson.JsonParser;

/** Pins the multiset contract and honest skipped/unavailable paths without a live workspace. */
public class BslSyntaxDiagnosticsTest
{
    private static Error error(int line, String text)
    {
        return new Error(line, 9, "Unexpected ';'", text); //$NON-NLS-1$
    }

    @Test
    public void shiftedErrorIsNotNew()
    {
        assertTrue(BslSyntaxDiagnostics.newErrors(List.of(error(2, "Return X * ;")), //$NON-NLS-1$
            List.of(error(12, "Return X * ;"))).isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void additionalIdenticalOccurrenceIsNew()
    {
        Error second = error(8, "Return X * ;"); //$NON-NLS-1$
        assertEquals(List.of(second), BslSyntaxDiagnostics.newErrors(List.of(error(2, second.lineText())),
            List.of(error(5, second.lineText()), second)));
    }

    @Test
    public void fixedErrorsDisappearAndRemainingMultiplicityIsConsumed()
    {
        assertTrue(BslSyntaxDiagnostics.newErrors(List.of(error(2, "A = ;")), List.of()).isEmpty()); //$NON-NLS-1$
        var twoErrors = List.of(error(2, "A = ;"), error(3, "A = ;")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(BslSyntaxDiagnostics.newErrors(twoErrors,
            List.of(error(1, "A = ;"))).isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void differentLineTextOrMessageIsNewButColumnIsNotIdentity()
    {
        Error original = error(2, "A = ;"); //$NON-NLS-1$
        Error changedText = error(2, "B = ;"); //$NON-NLS-1$
        Error changedMessage = new Error(2, 9, "Other error", original.lineText()); //$NON-NLS-1$
        assertEquals(List.of(changedText, changedMessage), BslSyntaxDiagnostics.newErrors(List.of(original),
            List.of(new Error(8, 1, original.message(), original.lineText()), changedText, changedMessage)));
    }

    @Test
    public void defaultAndExplicitModesAreExact()
    {
        assertEquals(Mode.NEW, Mode.fromWire(null));
        assertEquals(Mode.NEW, Mode.fromWire("new")); //$NON-NLS-1$
        assertEquals(Mode.ALL, Mode.fromWire("all")); //$NON-NLS-1$
        assertEquals(Mode.NONE, Mode.fromWire("none")); //$NON-NLS-1$
        for (String invalid : List.of("", "NEW", " all ", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "syntax")) //$NON-NLS-1$
        {
            assertNull(invalid, Mode.fromWire(invalid));
        }
    }

    @Test
    public void newDefersBothParsesWhileAllOnlyParsesAfter()
    {
        AtomicInteger calls = new AtomicInteger();
        var check = BslSyntaxDiagnostics.start(Mode.NEW, "before", source -> //$NON-NLS-1$
        {
            calls.incrementAndGet();
            return List.of(error("before".equals(source) ? 1 : 10, "A = ;")); //$NON-NLS-1$ //$NON-NLS-2$
        });
        assertEquals(0, calls.get());
        assertTrue(check.finish("after").errors().isEmpty()); //$NON-NLS-1$
        assertEquals(2, calls.get());
        var all = BslSyntaxDiagnostics.start(Mode.ALL, "before", source -> //$NON-NLS-1$
        {
            calls.incrementAndGet();
            return List.of(error(10, "A = ;")); //$NON-NLS-1$
        });
        assertEquals(2, calls.get());
        assertEquals(1, all.finish("after").errors().size()); //$NON-NLS-1$
        assertEquals(3, calls.get());
    }

    @Test
    public void refreshedBaselineReplacesThePlanningTextWithoutParsingBeforeTheWrite()
    {
        AtomicInteger calls = new AtomicInteger();
        var check = BslSyntaxDiagnostics.start(Mode.NEW, "A = ;", source -> //$NON-NLS-1$
        {
            calls.incrementAndGet();
            return source.contains("A = ;") ? List.of(error(1, source)) : List.of(); //$NON-NLS-1$
        });
        check.captureBaseline(() -> "A = 1;"); //$NON-NLS-1$
        assertEquals(0, calls.get());
        assertEquals(List.of(error(1, "A = ;")), check.finish("A = ;").errors()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(2, calls.get());
    }

    @Test
    public void noneAndAllNeverReadTheBaseline()
    {
        for (Mode mode : List.of(Mode.NONE, Mode.ALL))
        {
            var check = BslSyntaxDiagnostics.start(mode, "before", source -> List.of(error(1, source))); //$NON-NLS-1$
            check.captureBaseline(() -> {
                throw new AssertionError("Baseline must not be read"); //$NON-NLS-1$
            });
            var report = check.finish("after"); //$NON-NLS-1$
            assertNull(report.failure());
            assertEquals(mode == Mode.ALL ? 1 : 0, report.errors().size());
        }
    }

    @Test
    public void failedFinalReadIsUnavailableWithoutUsingTheStaleBaseline()
    {
        var check = BslSyntaxDiagnostics.start(Mode.NEW, "before", source -> { //$NON-NLS-1$
            throw new AssertionError("Unknown baseline must not reach the parser"); //$NON-NLS-1$
        });
        check.captureBaseline(() -> {
            throw new java.io.IOException("Parser offline"); //$NON-NLS-1$
        });
        assertUnavailable(check.finish("after")); //$NON-NLS-1$
    }

    @Test
    public void noneNeverTouchesParserAndOmitsErrors()
    {
        var report = BslSyntaxDiagnostics.start(Mode.NONE, "before", source -> //$NON-NLS-1$
        {
            throw new AssertionError("Parser must not run"); //$NON-NLS-1$
        }).finish("after"); //$NON-NLS-1$
        FrontMatter fm = FrontMatter.create();
        report.putFrontMatter(fm);
        assertEquals("---\nsyntaxParser: notChecked\n---\n", fm.build()); //$NON-NLS-1$
        assertNull(report.warning());
    }

    @Test
    public void failedBaselineIsUnavailableRatherThanAnEmptySuccess()
    {
        var report = BslSyntaxDiagnostics.start(Mode.NEW, "before", source -> //$NON-NLS-1$
        {
            throw new IllegalStateException("Parser offline"); //$NON-NLS-1$
        }).finish("after"); //$NON-NLS-1$
        assertUnavailable(report);
    }

    @Test
    public void failedAfterParseIsUnavailableWithoutBlocking()
    {
        var check = BslSyntaxDiagnostics.start(Mode.ALL, "before", source -> //$NON-NLS-1$
        {
            throw new IllegalStateException("Parser offline"); //$NON-NLS-1$
        });
        assertUnavailable(check.finish("after")); //$NON-NLS-1$
    }

    private static void assertUnavailable(BslSyntaxDiagnostics.Report report)
    {
        FrontMatter fm = FrontMatter.create();
        report.putFrontMatter(fm);
        assertEquals("---\nsyntaxParser: unavailable\n---\n", fm.build()); //$NON-NLS-1$
        assertTrue(report.warning(), report.warning().contains("get_project_errors")); //$NON-NLS-1$
        assertTrue(report.warning(), report.warning().contains("Parser offline")); //$NON-NLS-1$
    }

    @Test
    public void objectRowsRemainAListAndEscapeMessagesWithoutLeakingSourceText()
    {
        String message = "Unexpected \";\" | :\nnext\\line\u007f\u0081\ufffe"; //$NON-NLS-1$
        var report = new BslSyntaxDiagnostics.Report(Mode.NEW,
            List.of(new Error(2, 3, message, "private source line")), null); //$NON-NLS-1$
        FrontMatter fm = FrontMatter.create();
        report.putFrontMatter(fm);
        String json = fm.build().lines().filter(line -> line.startsWith("syntaxErrors: ")) //$NON-NLS-1$
            .findFirst().orElseThrow().substring("syntaxErrors: ".length()); //$NON-NLS-1$
        assertFalse(json.contains("\u007f")); //$NON-NLS-1$
        assertFalse(json.contains("\u0081")); //$NON-NLS-1$
        assertFalse(json.contains("\ufffe")); //$NON-NLS-1$
        var rows = JsonParser.parseString(json).getAsJsonArray();
        assertEquals(1, rows.size());
        var row = rows.get(0).getAsJsonObject();
        assertEquals(3, row.size());
        assertEquals(2, row.get("line").getAsInt()); //$NON-NLS-1$
        assertEquals(3, row.get("column").getAsInt()); //$NON-NLS-1$
        assertEquals(message, row.get("message").getAsString()); //$NON-NLS-1$
        assertFalse(json.contains("private source line")); //$NON-NLS-1$
        assertTrue(report.warning().contains("1 new syntax error")); //$NON-NLS-1$
    }
}
