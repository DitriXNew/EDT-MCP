/** Copyright (c) 2026 DitriX */
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.AdoptedModuleState;
import com.ditrix.edt.mcp.server.utils.BslModuleText;
import com.ditrix.edt.mcp.server.utils.BslSyntaxDiagnostics;
import com.ditrix.edt.mcp.server.utils.BslSyntaxDiagnostics.Check;
import com.ditrix.edt.mcp.server.utils.BslSyntaxDiagnostics.Error;
import com.ditrix.edt.mcp.server.utils.BslSyntaxDiagnostics.Mode;
import com.ditrix.edt.mcp.server.utils.ContentHash;
import com.ditrix.edt.mcp.server.utils.ResourceFakes;
import com.ditrix.edt.mcp.server.utils.ResourceFakes.DiskFile;
import com.ditrix.edt.mcp.server.utils.ResourceFakes.DiskWorkspace;
import com.ditrix.edt.mcp.server.utils.WriteStartGate;
import com.google.gson.JsonParser;

/** Tests the tool's input contract and actual success renderer, not an imitation response. */
public class WriteModuleSourceSyntaxErrorsTest
{
    /** A gate that never expires: these tests are about the write, not its wait. */
    private static final WriteStartGate OPEN = WriteStartGate.of(() -> false, () -> true, 1L);

    /** Use the diagnostics' existing parser seam without introducing a production parser setting. */
    private static Check attachCheck(WriteModuleSourceTool.WritePlan plan, Mode mode, String before,
        Function<String, List<Error>> parser) throws Exception
    {
        var start = BslSyntaxDiagnostics.class.getDeclaredMethod("start", //$NON-NLS-1$
            Mode.class, String.class, Function.class);
        start.setAccessible(true);
        Check check = (Check) start.invoke(null, mode, before, parser);
        var field = WriteModuleSourceTool.WritePlan.class.getDeclaredField("syntaxCheck"); //$NON-NLS-1$
        field.setAccessible(true);
        field.set(plan, check);
        return check;
    }

    @Test
    public void externalFixAfterPlanningMakesTheReintroducedErrorNewInBothDialects() throws Exception
    {
        for (String badLine : List.of("Return X * ;", "Возврат X * ;")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            var workspace = new DiskWorkspace();
            byte[] output = WriteModuleSourceTool.moduleBytes(List.of(badLine), true, "\r\n"); //$NON-NLS-1$
            var module = new DiskFile(workspace, "Module.bsl", output); //$NON-NLS-1$
            var plan = new WriteModuleSourceTool.WritePlan(null, List.of(badLine), true,
                "\r\n", 1, null, null); //$NON-NLS-1$
            Error error = new Error(1, 12, "Unexpected ';'", badLine); //$NON-NLS-1$
            Check check = attachCheck(plan, Mode.NEW, badLine, source -> {
                assertEquals("ran", workspace.journal.get(workspace.journal.size() - 1)); //$NON-NLS-1$
                return source.contains(badLine) ? List.of(error) : List.of();
            });
            AtomicBoolean committed = new AtomicBoolean();
            AtomicReference<String> hash = new AtomicReference<>();
            var landed = WriteModuleSourceTool.writeExisting(module.file(), false, () -> plan, () -> {
                workspace.journal.add("externalSave"); //$NON-NLS-1$
                module.savedOutside(WriteModuleSourceTool.moduleBytes(List.of("// fixed"), //$NON-NLS-1$
                    true, "\n")); //$NON-NLS-1$
            }, OPEN, new WriteModuleSourceTool.WriteProgress(new AtomicBoolean(), committed, hash));

            assertSame(plan, landed.plan);
            assertNull(landed.plan.error);
            assertTrue(committed.get());
            assertArrayEquals(output, module.disk);
            assertEquals(ContentHash.of(badLine + "\r\n"), hash.get()); //$NON-NLS-1$
            var report = check.finish(BslModuleText.decodeWrittenText(module.file(), module.disk));
            assertNull(report.failure());
            assertEquals(List.of(error), report.errors());
            assertTrue(response(false, report).contains("1 new syntax error")); //$NON-NLS-1$
            assertEquals(List.of("run", "externalSave", //$NON-NLS-1$ //$NON-NLS-2$
                "Module.bsl.getContents", //$NON-NLS-1$
                "Module.bsl.setContents:" + (IResource.FORCE | IResource.KEEP_HISTORY), //$NON-NLS-1$
                "ran"), workspace.journal); //$NON-NLS-1$
        }
    }

    @Test
    public void externalErrorAfterPlanningIsNotReportedAsNew() throws Exception
    {
        String badLine = "Return X * ;"; //$NON-NLS-1$
        var workspace = new DiskWorkspace();
        byte[] output = WriteModuleSourceTool.moduleBytes(List.of(badLine), true, "\n"); //$NON-NLS-1$
        var module = new DiskFile(workspace, "Module.bsl", new byte[0]); //$NON-NLS-1$
        var plan = new WriteModuleSourceTool.WritePlan(null, List.of(badLine), true, "\n", 0, null, null); //$NON-NLS-1$
        Check check = attachCheck(plan, Mode.NEW, "", source -> source.contains(badLine) //$NON-NLS-1$
            ? List.of(new Error(1, 12, "Unexpected ';'", badLine)) : List.of()); //$NON-NLS-1$
        AtomicBoolean committed = new AtomicBoolean();
        WriteModuleSourceTool.writeExisting(module.file(), false, () -> plan, () -> module.savedOutside(output),
            OPEN, new WriteModuleSourceTool.WriteProgress(new AtomicBoolean(), committed, new AtomicReference<>()));
        assertTrue(committed.get());
        assertArrayEquals(output, module.disk);
        assertTrue(check.finish(BslModuleText.decodeWrittenText(module.file(), module.disk)).errors().isEmpty());
    }

    @Test
    public void failedFinalBaselineReadDoesNotBlockTheForcedWrite() throws Exception
    {
        var workspace = new DiskWorkspace();
        var written = new AtomicReference<byte[]>();
        IFile file = ResourceFakes.script()
            .on("getWorkspace", args -> workspace.workspace()) //$NON-NLS-1$
            .onChecked("getContents", args -> { //$NON-NLS-1$
                throw new java.io.IOException("unreadable baseline"); //$NON-NLS-1$
            })
            .on("getLocation", args -> null) //$NON-NLS-1$
            .onChecked("setContents", args -> { //$NON-NLS-1$
                assertEquals(IResource.FORCE | IResource.KEEP_HISTORY, args[1]);
                written.set(((java.io.InputStream) args[0]).readAllBytes());
                return null;
            }).as(IFile.class);
        var plan = new WriteModuleSourceTool.WritePlan(null, List.of("A = ;"), //$NON-NLS-1$
            true, "\n", 1, null, null); //$NON-NLS-1$
        Check check = attachCheck(plan, Mode.NEW, "A = ;", source -> { //$NON-NLS-1$
            throw new AssertionError("Unknown baseline must not be parsed"); //$NON-NLS-1$
        });
        AtomicBoolean committed = new AtomicBoolean();
        var landed = WriteModuleSourceTool.writeExisting(file, false, () -> plan, () -> { }, OPEN,
            new WriteModuleSourceTool.WriteProgress(new AtomicBoolean(), committed, new AtomicReference<>()));
        assertNull(landed.plan.error);
        assertTrue(committed.get());
        assertArrayEquals(WriteModuleSourceTool.moduleBytes(plan.newLines, true, "\n"), written.get()); //$NON-NLS-1$
        var report = check.finish("A = ;\n"); //$NON-NLS-1$
        assertNotNull(report.failure());
        assertTrue(response(false, report).contains("syntaxParser: unavailable")); //$NON-NLS-1$
    }

    @Test
    public void schemaExposesModesAndExplainsIndependentGuards()
    {
        var schema = JsonParser.parseString(new WriteModuleSourceTool().getInputSchema()).getAsJsonObject();
        var properties = schema.getAsJsonObject("properties"); //$NON-NLS-1$
        var parameter = properties.getAsJsonObject("syntaxErrors"); //$NON-NLS-1$
        assertEquals("[\"new\",\"all\",\"none\"]", parameter.get("enum").toString()); //$NON-NLS-1$ //$NON-NLS-2$
        String description = parameter.get("description").getAsString(); //$NON-NLS-1$
        assertTrue(description, description.contains("default")); //$NON-NLS-1$
        assertTrue(properties.getAsJsonObject("skipSyntaxCheck").toString() //$NON-NLS-1$
            .contains("block-balance")); //$NON-NLS-1$
    }

    @Test
    public void invalidModeIsRefusedByArgumentValidation() throws Exception
    {
        Class<?> requestType = Class.forName(WriteModuleSourceTool.class.getName() + "$WriteRequest"); //$NON-NLS-1$
        var from = requestType.getDeclaredMethod("from", Map.class); //$NON-NLS-1$
        var validate = WriteModuleSourceTool.class.getDeclaredMethod("validateWriteArguments", //$NON-NLS-1$
            Map.class, requestType);
        from.setAccessible(true);
        validate.setAccessible(true);
        for (String invalid : List.of("", "ALL", "old", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            " new ")) //$NON-NLS-1$
        {
            var args = Map.of("projectName", "MissingProject", //$NON-NLS-1$ //$NON-NLS-2$
                "modulePath", "CommonModules/OK/Module.bsl", //$NON-NLS-1$ //$NON-NLS-2$
                "mode", "append", "source", "", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                "syntaxErrors", invalid, "awaitMarkers", "false"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            String result = (String) validate.invoke(null, args, from.invoke(null, args));
            assertTrue(result, result.contains("Invalid syntaxErrors '" + invalid + "'")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(result, result.contains("Use new, all or none")); //$NON-NLS-1$
        }
    }

    private static String response(boolean skip, BslSyntaxDiagnostics.Report syntax)
    {
        return WriteModuleSourceTool.buildSuccessResponse(new WriteModuleSourceTool.ModuleWrite("P", //$NON-NLS-1$
            "CommonModules/OK/Module.bsl", //$NON-NLS-1$
            "append", //$NON-NLS-1$
            skip, List.of("Return X * ;"), true, 1), //$NON-NLS-1$
            new WriteModuleSourceTool.TextReport("0123456789abcdef", null, null, syntax), //$NON-NLS-1$
            AdoptedModuleState.Result.notApplicable(), null, null, null);
    }

    @Test
    public void parserErrorsWarnWithoutChangingSuccessfulWriteOrHash()
    {
        String result = response(false, new BslSyntaxDiagnostics.Report(Mode.NEW,
            List.of(new Error(2, 16, "Unexpected ';'", "Return X * ;")), null)); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(result, result.contains("\nstatus: success\n")); //$NON-NLS-1$
        assertTrue(result, result.contains("\ncontentHash: 0123456789abcdef\n")); //$NON-NLS-1$
        assertTrue(result, result.contains("\nsyntaxCheck: passed\n")); //$NON-NLS-1$
        assertTrue(result,
            result.contains("\nsyntaxCheckScope: block balance and repeated method names only\n")); //$NON-NLS-1$
        assertTrue(result, result.contains("\nsyntaxParser: checked\nsyntaxErrors: [{")); //$NON-NLS-1$
        assertTrue(result, result.contains("Module written, but EDT reports 1 new syntax error.")); //$NON-NLS-1$
    }

    @Test
    public void noneExplicitlySaysParserNotCheckedAndOmitsErrors()
    {
        String result = response(false, new BslSyntaxDiagnostics.Report(Mode.NONE, List.of(), null));
        assertTrue(result, result.contains("\nsyntaxParser: notChecked\n")); //$NON-NLS-1$
        assertTrue(result,
            result.contains("\nsyntaxCheckScope: block balance and repeated method names only\n")); //$NON-NLS-1$
        assertFalse(result, result.contains("syntaxErrors:")); //$NON-NLS-1$
    }

    @Test
    public void skippingTextGuardsDoesNotSkipParserAndAllIsNotCalledNew()
    {
        String result = response(true, new BslSyntaxDiagnostics.Report(Mode.ALL,
            List.of(new Error(2, 16, "Unexpected ';'", "Return X * ;")), null)); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(result, result.contains("\nsyntaxCheck: skipped\n")); //$NON-NLS-1$
        assertTrue(result, result.contains("\nsyntaxParser: checked\n")); //$NON-NLS-1$
        assertTrue(result, result.contains("EDT reports 1 syntax error in the module.")); //$NON-NLS-1$
        assertFalse(result, result.contains("new syntax errors")); //$NON-NLS-1$
    }
}
