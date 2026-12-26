/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.Map;

import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.core.resources.IProject;
import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.tools.UnknownArguments;
import com.ditrix.edt.mcp.server.utils.BreakpointUtils;
import com.ditrix.edt.mcp.server.utils.ModuleAddressSchema;

/**
 * Tests for {@link SetBreakpointTool}.
 * <p>
 * Covers tool metadata, the input schema, and the argument-validation
 * branches that return (as {@code ToolResult.error(...).toJson()}) before any
 * live workspace/debug access. Project/file resolution and breakpoint creation
 * need a live workspace and are covered by the E2E suite.
 */
public class SetBreakpointToolTest
{
    @Test
    public void theWireSchemaKeepsTheAddressAndProjectTextsAndNoPathParameter()
    {
        for (com.ditrix.edt.mcp.server.tools.IMcpTool tool : new com.ditrix.edt.mcp.server.tools.IMcpTool[] {
            new SetBreakpointTool(), new RemoveBreakpointTool() })
        {
            com.google.gson.JsonObject properties = com.ditrix.edt.mcp.server.protocol.InputSchemaCompactor.compact(
                tool.getName(), com.google.gson.JsonParser.parseString(tool.getInputSchema()))
                .getAsJsonObject().getAsJsonObject("properties"); //$NON-NLS-1$
            assertEquals(tool.getName(), ModuleAddressSchema.FQN_DESCRIPTION,
                properties.getAsJsonObject("fqn").get("description").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(tool.getName(), ModuleAddressSchema.MODULE_TYPE_DESCRIPTION,
                properties.getAsJsonObject("moduleType").get("description").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(tool.getName(), properties.getAsJsonObject("projectName").has("description")); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(tool.getName(), properties.has("modulePath")); //$NON-NLS-1$
            assertFalse(tool.getName(), properties.has("module")); //$NON-NLS-1$
        }
    }

    /** An old path argument is not read any more: dispatch refuses it as unknown before the tool runs. */
    @Test
    public void anOldModulePathIsRefusedAsAnUnknownArgument()
    {
        for (com.ditrix.edt.mcp.server.tools.IMcpTool tool : new com.ditrix.edt.mcp.server.tools.IMcpTool[] {
            new SetBreakpointTool(), new RemoveBreakpointTool() })
        {
            Map<String, Object> arguments = new java.util.LinkedHashMap<>();
            arguments.put("projectName", "P"); //$NON-NLS-1$ //$NON-NLS-2$
            arguments.put("modulePath", "CommonModules/Calc/Module.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
            arguments.put("module", "CommonModules/Calc/Module.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
            arguments.put("lineNumber", 3); //$NON-NLS-1$
            assertEquals(tool.getName(), java.util.List.of("modulePath", "module"), //$NON-NLS-1$ //$NON-NLS-2$
                UnknownArguments.find(tool.getName(), tool.getInputSchema(), arguments));
            assertFalse(tool.getName() + " is refused, not run", UnknownArguments.isReadOnly(tool)); //$NON-NLS-1$
        }
    }

    // ==================== the module address, before any model access ====================

    @Test
    public void englishAndRussianTokensPassTheAddressCheck()
    {
        for (String[] pair : new String[][] { { "Catalog.Goods", "ObjectModule" }, //$NON-NLS-1$ //$NON-NLS-2$
            { "Справочник.Товары", "МодульОбъекта" }, { "ОбщийМодуль.Расчет", null }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            { "CommonModule.Calc", "Модуль" } }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            String result = setAt(pair[0], pair[1]);
            assertTrue(result, result.contains(com.ditrix.edt.mcp.server.utils.ProjectContext.notFoundMessage(NO_PROJECT)));
        }
    }

    @Test
    public void theKindMayBeOmittedOnlyForAnOwnerWithOne()
    {
        String result = setAt("Справочник.Товары", null); //$NON-NLS-1$
        assertTrue(result, result.contains("'Catalog.Товары' has several modules: ObjectModule, ManagerModule. Pass moduleType.")); //$NON-NLS-1$
    }

    @Test
    public void aKindTheOwnerLacksIsRefusedWithItsKinds()
    {
        String result = setAt("ОбщийМодуль.Calc", "МодульОбъекта"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(result, result.contains("'CommonModule.Calc' has no ObjectModule; its modules: Module.")); //$NON-NLS-1$
    }

    @Test
    public void anUnknownOwnerTypeAndAPathAreRefused()
    {
        String unknown = setAt("Catalogg.Goods", "ObjectModule"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(unknown, unknown.contains("Catalogg")); //$NON-NLS-1$
        assertFalse(unknown, unknown.contains(com.ditrix.edt.mcp.server.utils.ProjectContext.notFoundMessage(NO_PROJECT)));
        String path = setAt("CommonModules/Calc/Module.bsl", null); //$NON-NLS-1$
        assertTrue(path, path.contains("\"success\":false")); //$NON-NLS-1$
        assertFalse(path, path.contains(com.ditrix.edt.mcp.server.utils.ProjectContext.notFoundMessage(NO_PROJECT)));
    }

    private static final String NO_PROJECT = "ZzNoSuchBreakpointProject"; //$NON-NLS-1$

    private static String setAt(String fqn, String moduleType)
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", NO_PROJECT); //$NON-NLS-1$
        params.put("fqn", fqn); //$NON-NLS-1$
        if (moduleType != null)
        {
            params.put("moduleType", moduleType); //$NON-NLS-1$
        }
        params.put("lineNumber", "3"); //$NON-NLS-1$ //$NON-NLS-2$
        return new SetBreakpointTool().execute(params);
    }

    @Test
    public void aCallAnsweredDuringTheLineCheckCreatesNoBreakpoint() throws Exception
    {
        org.eclipse.core.resources.IFile file = moduleFile();
        AtomicBoolean delivered = new AtomicBoolean();
        AtomicInteger created = new AtomicInteger();
        // The model read outlasts the call: the response goes out while the read is held, then the line checks out.
        BreakpointUtils.ReadBoundary slowRead = (project, task, work) -> {
            Integer placed = work.get();
            delivered.set(true);
            return placed;
        };
        assertThrows(InterruptedException.class, () -> SetBreakpointTool.createAtExecutableLine(file, 2,
            delivered::get, line -> BreakpointUtils.editorBreakpointLine(file, line, slowRead, f -> module(),
                (m, l) -> l),
            (f, l) -> { created.incrementAndGet(); return mock(org.eclipse.debug.core.model.IBreakpoint.class); }));
        assertEquals("no breakpoint after the caller was answered", 0, created.get()); //$NON-NLS-1$
    }

    @Test
    public void anActiveCallOnAnExecutableLineCreatesTheBreakpointAndAMovedLineCreatesNone() throws Exception
    {
        org.eclipse.core.resources.IFile file = moduleFile();
        AtomicInteger created = new AtomicInteger();
        org.eclipse.debug.core.model.IBreakpoint breakpoint = mock(org.eclipse.debug.core.model.IBreakpoint.class);
        BreakpointUtils.ReadBoundary read = (project, task, work) -> work.get();
        SetBreakpointTool.Creation creation = SetBreakpointTool.createAtExecutableLine(file, 2, () -> false,
            line -> BreakpointUtils.editorBreakpointLine(file, line, read, f -> module(), (m, l) -> l),
            (f, l) -> { created.incrementAndGet(); return breakpoint; });
        assertEquals(breakpoint, creation.breakpoint());
        assertEquals(1, created.get());
        SetBreakpointTool.Creation moved = SetBreakpointTool.createAtExecutableLine(file, 4, () -> false,
            line -> BreakpointUtils.editorBreakpointLine(file, line, read, f -> module(), (m, l) -> 5),
            (f, l) -> { created.incrementAndGet(); return breakpoint; });
        assertTrue(moved.refusal(), moved.refusal().contains("EDT places a breakpoint for it on line 5")); //$NON-NLS-1$
        assertEquals("a refused line creates nothing", 1, created.get()); //$NON-NLS-1$
    }

    private static org.eclipse.core.resources.IFile moduleFile()
    {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("Probe"); //$NON-NLS-1$
        org.eclipse.core.resources.IFile file = mock(org.eclipse.core.resources.IFile.class);
        when(file.getProject()).thenReturn(project);
        return file;
    }

    private static com._1c.g5.v8.dt.bsl.model.Module module()
    {
        com._1c.g5.v8.dt.bsl.model.Module module = mock(com._1c.g5.v8.dt.bsl.model.Module.class);
        when(module.eResource()).thenReturn(mock(org.eclipse.emf.ecore.resource.Resource.class));
        return module;
    }

    @Test
    public void waitsForTheResolvedProjectsModel() throws Exception
    {
        IProject project = mock(IProject.class);
        when(project.isAccessible()).thenReturn(true);
        when(project.getName()).thenReturn("Extension"); //$NON-NLS-1$
        AtomicInteger probes = new AtomicInteger();
        SetBreakpointTool.awaitBreakpointProject(project, () -> probes.incrementAndGet() == 2,
            () -> false, TimeUnit.SECONDS.toNanos(5));
        assertEquals(2, probes.get());
    }

    @Test
    public void missingModelFailsBeforeContinuingToBreakpointRegistration()
    {
        IProject project = mock(IProject.class);
        when(project.isAccessible()).thenReturn(true);
        when(project.getName()).thenReturn("Extension"); //$NON-NLS-1$
        var failure = assertThrows(SetBreakpointTool.BreakpointProjectNotReady.class,
            () -> SetBreakpointTool.awaitBreakpointProject(project, () -> false, () -> false, 0));
        var infoLog = new java.util.ArrayList<String>();
        String response = SetBreakpointTool.projectNotReadyResponse(failure, infoLog::add);
        assertTrue(response, response.contains("Extension")); //$NON-NLS-1$
        assertTrue(response, response.contains("list_projects")); //$NON-NLS-1$
        assertTrue(response, response.contains("No breakpoint changed")); //$NON-NLS-1$
        assertEquals(java.util.List.of(failure.getMessage()), infoLog);
    }

    @Test
    public void retriesTransientReadinessProbeFailure() throws Exception
    {
        IProject project = mock(IProject.class);
        when(project.isAccessible()).thenReturn(true);
        AtomicInteger probes = new AtomicInteger();
        SetBreakpointTool.awaitBreakpointProject(project, () ->
        {
            if (probes.incrementAndGet() == 1)
            {
                throw new IllegalStateException("Starting project"); //$NON-NLS-1$
            }
            return true;
        }, () -> false, TimeUnit.SECONDS.toNanos(5));
        assertEquals(2, probes.get());
    }

    @Test
    public void stopsWhenResponseIsDeliveredDuringTheReadinessProbe()
    {
        IProject project = mock(IProject.class);
        when(project.isAccessible()).thenReturn(true);
        AtomicBoolean delivered = new AtomicBoolean();
        assertThrows(InterruptedException.class,
            () -> SetBreakpointTool.awaitBreakpointProject(project, () ->
            {
                delivered.set(true);
                return true;
            }, delivered::get, TimeUnit.SECONDS.toNanos(5)));
    }

    @Test
    public void stopsBeforeProbingWhenAlreadyInterrupted()
    {
        IProject project = mock(IProject.class);
        when(project.isAccessible()).thenReturn(true);
        Thread.currentThread().interrupt();
        try
        {
            assertThrows(InterruptedException.class,
                () -> SetBreakpointTool.awaitBreakpointProject(project, () ->
                {
                    throw new AssertionError("Readiness must not be probed after interruption"); //$NON-NLS-1$
                }, () -> false, TimeUnit.SECONDS.toNanos(5)));
            assertTrue(Thread.currentThread().isInterrupted());
        }
        finally
        {
            Thread.interrupted();
        }
    }

    @Test
    public void testName()
    {
        assertEquals("set_breakpoint", new SetBreakpointTool().getName()); //$NON-NLS-1$
    }

    @Test
    public void testNameConstant()
    {
        assertEquals(SetBreakpointTool.NAME, new SetBreakpointTool().getName());
    }

    @Test
    public void testResponseTypeJson()
    {
        assertEquals(ResponseType.JSON, new SetBreakpointTool().getResponseType());
    }

    @Test
    public void testDescriptionNotEmpty()
    {
        String desc = new SetBreakpointTool().getDescription();
        assertNotNull(desc);
        assertTrue(desc.length() > 0);
    }

    @Test
    public void testSchemaDeclaresParameters()
    {
        String schema = new SetBreakpointTool().getInputSchema();
        assertNotNull(schema);
        assertTrue(schema.contains("\"projectName\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"fqn\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"moduleType\"")); //$NON-NLS-1$
        assertFalse(schema.contains("\"modulePath\"")); //$NON-NLS-1$
        assertFalse(schema.contains("\"module\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"lineNumber\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"condition\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"hitCount\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"hitCondition\"")); //$NON-NLS-1$
        assertTrue(schema.contains("EQUALS")); //$NON-NLS-1$
        assertTrue(schema.contains("EQUAL_OR_LESS")); //$NON-NLS-1$
        com.google.gson.JsonArray required = com.google.gson.JsonParser.parseString(schema).getAsJsonObject()
            .getAsJsonArray("required"); //$NON-NLS-1$
        assertTrue(String.valueOf(required), required.contains(new com.google.gson.JsonPrimitive("projectName"))); //$NON-NLS-1$
        assertTrue(String.valueOf(required), required.contains(new com.google.gson.JsonPrimitive("fqn"))); //$NON-NLS-1$
        assertTrue(schema.contains("EQUAL_OR_HIGHER")); //$NON-NLS-1$
        assertTrue(schema.contains("MULTIPLIER")); //$NON-NLS-1$
        assertTrue(schema.contains("8.3.24")); //$NON-NLS-1$
    }

    // ==================== Argument validation (no live workspace needed) ====================

    @Test
    public void testMissingModule()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", NO_PROJECT); //$NON-NLS-1$
        params.put("lineNumber", "10"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new SetBreakpointTool().execute(params);
        assertTrue(result, result.contains("fqn is required")); //$NON-NLS-1$
    }

    @Test
    public void testMissingLineNumber()
    {
        Map<String, String> params = new HashMap<>();
        params.put("fqn", "CommonModule.Foo"); //$NON-NLS-1$ //$NON-NLS-2$
        // lineNumber omitted -> defaults to -1 -> "lineNumber must be >= 1".
        // Assert on a prefix without '>': Gson escapes '>' as \u003e in the
        // serialized JSON, so matching the literal ">=" would never hit.
        String result = new SetBreakpointTool().execute(params);
        assertTrue(result.contains("lineNumber must be")); //$NON-NLS-1$
    }

    @Test
    public void testTheModuleRequiresProjectName()
    {
        Map<String, String> params = new HashMap<>();
        params.put("fqn", "CommonModule.Foo"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("lineNumber", "10"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new SetBreakpointTool().execute(params);
        assertTrue(result, result.contains("projectName is required: the module is resolved in that project.")); //$NON-NLS-1$
    }

    @Test
    public void testNegativeHitCountIsRejectedActionably()
    {
        Map<String, String> params = new HashMap<>();
        params.put("hitCount", "-3"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new SetBreakpointTool().execute(params);
        assertTrue(result.contains("Invalid hitCount -3")); //$NON-NLS-1$
        assertTrue(result.contains("positive integer")); //$NON-NLS-1$
        assertTrue(result.contains("0/omit hitCount")); //$NON-NLS-1$
    }

    /**
     * A value the shared parser cannot read comes back as the DEFAULT, and the default here means
     * "clear the hit count" - so without this refusal a malformed raw call would quietly
     * reconfigure an existing breakpoint and be answered with success. Dispatch does not validate
     * arguments against the advertised schema, so nothing upstream catches it either.
     */
    @Test
    public void testUnparseableHitCountIsRejectedInsteadOfClearingTheSetting()
    {
        for (String malformed : new String[] {"abc", "1.5", "12abc"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            Map<String, String> params = new HashMap<>();
            params.put("hitCount", malformed); //$NON-NLS-1$
            String result = new SetBreakpointTool().execute(params);
            assertTrue("a malformed hitCount must be named back: " + result,
                result.contains("Invalid hitCount '" + malformed + "'")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue("and the fix must be stated: " + result,
                result.contains("whole number")); //$NON-NLS-1$
        }
    }

    /**
     * A blank value for an INTEGER parameter is not a value, it is a value the caller got wrong,
     * and letting it through would clear a configured hit count and answer success - the same
     * silent reconfiguration the malformed cases above refuse. The sibling {@code condition} is a
     * STRING, where blank legitimately means "no condition"; that asymmetry is deliberate and the
     * next test pins its other half.
     */
    @Test
    public void testBlankHitCountIsRejectedRatherThanClearingTheSetting()
    {
        for (String blank : new String[] {"", "   "}) //$NON-NLS-1$ //$NON-NLS-2$
        {
            Map<String, String> params = new HashMap<>();
            params.put("hitCount", blank); //$NON-NLS-1$
            String result = new SetBreakpointTool().execute(params);
            assertTrue("a blank hitCount must be refused, not treated as clear: " + result,
                result.contains("Invalid hitCount")); //$NON-NLS-1$
            assertTrue("and the fix must be stated: " + result,
                result.contains("whole number")); //$NON-NLS-1$
        }
    }

    @Test
    public void testBlankConditionStillMeansClearNotAnError()
    {
        Map<String, String> params = new HashMap<>();
        params.put("condition", ""); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new SetBreakpointTool().execute(params);
        assertFalse("an empty condition clears it; only the line is missing here: " + result,
            result.contains("Invalid")); //$NON-NLS-1$
        assertTrue(result, result.contains("lineNumber must be")); //$NON-NLS-1$
    }

    @Test
    public void testExplicitZeroHitCountIsNotMistakenForAParseFailure()
    {
        // The mirror direction: 0 is the documented way to CLEAR the hit count, so it must not be
        // rejected as malformed. It gets past this validation and fails later, on the module.
        Map<String, String> params = new HashMap<>();
        params.put("hitCount", "0"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new SetBreakpointTool().execute(params);
        assertFalse("0 is a valid value, not a malformed one: " + result,
            result.contains("Invalid hitCount")); //$NON-NLS-1$
    }

    @Test
    public void testHitConditionWithoutPositiveHitCountIsRejected()
    {
        Map<String, String> params = new HashMap<>();
        params.put("hitCondition", "MULTIPLIER"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new SetBreakpointTool().execute(params);
        assertTrue(result.contains("hitCondition 'MULTIPLIER' requires a positive hitCount")); //$NON-NLS-1$
        assertTrue(result.contains("omit hitCondition")); //$NON-NLS-1$
    }

    @Test
    public void testUnknownHitConditionNamesAllValidLiterals()
    {
        Map<String, String> params = new HashMap<>();
        params.put("hitCount", "2"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("hitCondition", "AFTER"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new SetBreakpointTool().execute(params);
        assertTrue(result.contains("Unknown hitCondition 'AFTER'")); //$NON-NLS-1$
        assertTrue(result.contains("EQUALS")); //$NON-NLS-1$
        assertTrue(result.contains("EQUAL_OR_LESS")); //$NON-NLS-1$
        assertTrue(result.contains("EQUAL_OR_HIGHER")); //$NON-NLS-1$
        assertTrue(result.contains("MULTIPLIER")); //$NON-NLS-1$
    }

    /**
     * A creation that degraded says so; an UPDATE must not, because it looked up no class and
     * created nothing. The wrong spelling is asserted ABSENT, since both texts contain
     * "marker-only" and a substring check for it would pass either way.
     */
    @Test
    public void testDegradedWarningDoesNotClaimACreationOnTheUpdatePath()
    {
        String created = SetBreakpointTool.degradedWarning(true, 1, 1, false, false);
        assertTrue("a created fallback must say it was created: " + created,
            created.contains("created a marker-only breakpoint"));

        String updated = SetBreakpointTool.degradedWarning(false, 1, 1, false, false);
        assertFalse("an update created nothing, so it must not claim a creation: " + updated,
            updated.contains("created a marker-only"));
        assertFalse("an update looked up no class, so it must not blame one: " + updated,
            updated.contains("class not available"));
        assertTrue("an all-degraded update must say every registered breakpoint is: " + updated,
            updated.contains("Every breakpoint already registered at this line is marker-only"));
    }

    /**
     * A native breakpoint beside a marker-only twin is a MIXED set: the count must be named and
     * the surviving native member acknowledged, instead of condemning the whole line.
     */
    @Test
    public void testDegradedWarningNamesTheMixedSetInsteadOfCondemningTheLine()
    {
        String mixed = SetBreakpointTool.degradedWarning(false, 1, 2, true, false);
        assertTrue("a mixed set must count the degraded members: " + mixed,
            mixed.contains("1 of 2 breakpoints"));
        assertTrue("a mixed set must say the others still work: " + mixed,
            mixed.contains("the rest are native"));
        assertFalse("a mixed set is not an all-degraded one: " + mixed,
            mixed.contains("Every breakpoint already registered"));
        // The condition DID reach the native twin, so an unqualified "not applied" is wrong.
        assertTrue("a mixed set must say where the condition failed to land: " + mixed,
            mixed.contains("The condition was NOT applied to the marker-only breakpoints."));
        assertFalse("a mixed set must not report a hit count nobody asked for: " + mixed,
            mixed.contains("hit count"));

        String all = SetBreakpointTool.degradedWarning(false, 2, 2, true, true);
        assertTrue("an all-degraded set applied neither, with no qualifier: " + all,
            all.contains("The condition and hit count were NOT applied. "));
    }

    /**
     * A half-finished UPDATE leaves real mutations behind: the failure must hand back the ids of
     * what it had begun changing, or the caller cannot find them. A failed CREATION is withdrawn,
     * so its message must stay clean of that clause.
     */
    @Test
    public void testFailureMessageNamesTheBreakpointsAlreadyChanged()
    {
        String partial = SetBreakpointTool.failureMessage(
            new IllegalStateException("marker no longer exists"), //$NON-NLS-1$
            Arrays.asList(Long.valueOf(12L), Long.valueOf(15L)));
        assertTrue("the failure must carry the cause: " + partial,
            partial.contains("marker no longer exists"));
        assertTrue("both mutated ids must be named: " + partial,
            partial.contains("id(s) 12, 15"));
        // "may carry PART of", not "keep": the failure can land before the first setter wrote
        // anything, so a message asserting the settled state would claim what nobody knows.
        assertTrue("the caller must be told what is uncertain about them: " + partial,
            partial.contains("each may carry part of the new settings"));
        assertFalse("the message must not assert a state the call never established: " + partial,
            partial.contains("keep the new settings"));

        String clean = SetBreakpointTool.failureMessage(new IllegalStateException("boom"), //$NON-NLS-1$
            Collections.emptyList());
        assertFalse("nothing survived a failed creation, so nothing may be claimed: " + clean,
            clean.contains("already begun changing"));
        assertTrue("every failure still points at the Breakpoints view: " + clean,
            clean.contains("Breakpoints view"));
    }

    /**
     * A throw with no message - a raw NullPointerException is the realistic one - must not be
     * serialized as the literal "null". ToolResult.error cannot substitute anything of its own
     * here, because the composed string is not null, so the caller would be told nothing at all.
     */
    @Test
    public void testFailureMessageKeepsTheExceptionTypeWhenThereIsNoDetail()
    {
        String message = SetBreakpointTool.failureMessage(new NullPointerException(),
            Collections.emptyList());
        assertTrue("the type has to stand in for the missing detail: " + message,
            message.contains("NullPointerException"));
        assertFalse("the literal null must not reach the caller: " + message,
            message.contains("null"));
    }

    /**
     * A mixed set of legacy duplicates aggregates to "not applied" - and must still carry what
     * the NATIVE member wrote to marker attributes. Rebuilding that answer with an empty list
     * told the caller the condition had not applied, and did not tell them where it went.
     */
    @Test
    public void testAMixedSetKeepsTheFallbacksItAggregatesOver()
    {
        BreakpointUtils.LineBreakpointConfiguration mixed =
            SetBreakpointTool.aggregate(false, Arrays.asList("setCondition", "setHitCount"));
        assertFalse("a marker-only member makes the aggregate not-applied", mixed.isApplied());
        assertEquals("the fallbacks the native member used must survive the aggregate",
            Arrays.asList("setCondition", "setHitCount"), mixed.getMarkerFallbacks());
    }

    /**
     * A creation whose WITHDRAWAL also failed leaves a registered, half-configured breakpoint.
     * That arrives as a suppressed throwable, and the message has to spell it out: the next
     * call would find the leftover and answer 'updated' on a call that reported failure.
     */
    @Test
    public void testAFailedWithdrawalIsNamedInsteadOfOnlyLogged()
    {
        Exception failure = new IllegalStateException("setter refused"); //$NON-NLS-1$
        failure.addSuppressed(new SetBreakpointTool.WithdrawalFailed(
            new IllegalStateException("manager refused the removal"))); //$NON-NLS-1$
        String message = SetBreakpointTool.failureMessage(failure, Collections.emptyList());
        assertTrue("the original failure still leads: " + message, //$NON-NLS-1$
            message.contains("setter refused")); //$NON-NLS-1$
        assertTrue("the leftover has to be named: " + message, //$NON-NLS-1$
            message.contains("may still be registered")); //$NON-NLS-1$
        assertTrue("and why the withdrawal failed: " + message, //$NON-NLS-1$
            message.contains("manager refused the removal")); //$NON-NLS-1$
    }

    /**
     * And the mirror of it: a suppressed throwable that is NOT ours proves nothing. An EDT
     * setter may attach its own, and reading one as a failed withdrawal announced a leftover
     * breakpoint that an update - which creates nothing - could never have left.
     */
    @Test
    public void testAnUnrelatedSuppressedThrowableIsNotAWithdrawalFailure()
    {
        Exception failure = new IllegalStateException("setter refused"); //$NON-NLS-1$
        failure.addSuppressed(new IllegalStateException("closing the setter's own handle")); //$NON-NLS-1$
        String message = SetBreakpointTool.failureMessage(failure, Collections.emptyList());
        assertFalse("only OUR withdrawal failure may claim a leftover: " + message, //$NON-NLS-1$
            message.contains("may still be registered")); //$NON-NLS-1$
    }

    /**
     * And the applied aggregate carries them too: the union travels with BOTH answers.
     */
    @Test
    public void testAnAppliedAggregateAlsoCarriesItsFallbacks()
    {
        BreakpointUtils.LineBreakpointConfiguration applied =
            SetBreakpointTool.aggregate(true, Arrays.asList("setHitCondition"));
        assertTrue("every member applied it natively", applied.isApplied());
        assertEquals("the union is what the caller is shown",
            Arrays.asList("setHitCondition"), applied.getMarkerFallbacks());
    }

    @Test
    public void lastLineIsInRangeButFinalNewlineDoesNotCreateAnotherLine() throws Exception
    {
        try (var fixture = com.ditrix.edt.mcp.server.utils.SearchFixtureProject.create())
        {
            for (String name : java.util.List.of("Prices", "Цены"))
            {
                var file = fixture.file("src/CommonModules/" + name + "/Module.bsl", "\uFEFFOne();\r\n\r\nTwo();\r\n");
                org.junit.Assert.assertNull(SetBreakpointTool.lineRangeError(file, 3));
                assertEquals(com.ditrix.edt.mcp.server.protocol.ToolResult.error("lineNumber 4 is past the end of "
                    + "CommonModule." + name + " Module (totalLines: 3). Choose an executable line with read_module_source."
                    + " No breakpoint changed.").toJson(), SetBreakpointTool.lineRangeError(file, 4));
            }
        }
    }
}
