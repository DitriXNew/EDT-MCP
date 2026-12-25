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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.Map;

import org.eclipse.jface.text.contentassist.ICompletionProposal;
import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;

/**
 * Tests for {@link GetContentAssistTool}.
 * <p>
 * Covers tool metadata, the input schema, and the argument-validation branches
 * that return before any live EDT access. {@code execute()} validates
 * projectName, fqn, and the numeric/positive line+column before the first
 * {@code ResourcesPlugin.getWorkspace()} / {@code PlatformUI.getWorkbench()}
 * call. The actual content-assist invocation needs a live workbench/editor and
 * is covered by the E2E suite.
 */
public class GetContentAssistToolTest
{
    @Test
    public void testName()
    {
        assertEquals("get_content_assist", new GetContentAssistTool().getName()); //$NON-NLS-1$
    }

    @Test
    public void testNameConstant()
    {
        assertEquals(GetContentAssistTool.NAME, new GetContentAssistTool().getName());
    }

    @Test
    public void testResponseTypeJson()
    {
        assertEquals(ResponseType.JSON, new GetContentAssistTool().getResponseType());
    }

    @Test
    public void testDescriptionNotEmpty()
    {
        String desc = new GetContentAssistTool().getDescription();
        assertNotNull(desc);
        assertTrue(desc.length() > 0);
    }

    @Test
    public void testSchemaDeclaresParameters()
    {
        String schema = new GetContentAssistTool().getInputSchema();
        assertNotNull(schema);
        assertTrue(schema.contains("\"projectName\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"fqn\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"moduleType\"")); //$NON-NLS-1$
        assertFalse(schema.contains("\"modulePath\"")); //$NON-NLS-1$
        assertFalse(schema.contains("\"filePath\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"line\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"column\"")); //$NON-NLS-1$
    }

    @Test
    public void testDescriptionPointsToGuide()
    {
        // The slimmed description must keep the standard pointer to the on-demand guide.
        String desc = new GetContentAssistTool().getDescription();
        assertTrue(desc.contains("get_tool_guide('get_content_assist')")); //$NON-NLS-1$
    }

    @Test
    public void testGuideHasMigratedDetail()
    {
        // The exhaustive detail removed from description/schema must live in the guide
        // (now served from the bundled guides/get_content_assist.md). The renderer adds
        // the auto "## Parameters" table itself, so the guide body uses "## Parameter
        // details" for its prose.
        String guide = new GetContentAssistTool().getGuide();
        assertNotNull(guide);
        assertFalse(guide.isEmpty());
        assertTrue(guide.contains("## Parameter details")); //$NON-NLS-1$
        assertTrue(guide.contains("extendedDocumentation")); //$NON-NLS-1$
        // The position/readiness nuance that no longer clutters the schema.
        assertTrue(guide.contains("1-based")); //$NON-NLS-1$
        assertTrue(guide.contains("retry")); //$NON-NLS-1$
    }

    @Test
    public void testInputSchemaDeclaresPaginationAndFilterParameters()
    {
        // The lean schema must still surface the pagination/filter/doc knobs so a client
        // can drive offset/limit/contains/extendedDocumentation without reading the guide.
        String schema = new GetContentAssistTool().getInputSchema();
        assertTrue(schema.contains("\"limit\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"offset\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"contains\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"extendedDocumentation\"")); //$NON-NLS-1$
    }

    @Test
    public void testRequiredParametersInInputSchema()
    {
        // projectName/line/column are the required trio; the optional knobs must NOT be
        // listed in the required array (a client must be free to omit them).
        String schema = new GetContentAssistTool().getInputSchema();
        int requiredIdx = schema.indexOf("\"required\""); //$NON-NLS-1$
        assertTrue("schema must declare a required array", requiredIdx >= 0); //$NON-NLS-1$
        int open = schema.indexOf('[', requiredIdx);
        int close = schema.indexOf(']', open);
        assertTrue(open >= 0 && close > open);
        String requiredBlock = schema.substring(open, close + 1);
        assertTrue("projectName must be required", requiredBlock.contains("\"projectName\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("line must be required", requiredBlock.contains("\"line\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("column must be required", requiredBlock.contains("\"column\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("offset must NOT be required", requiredBlock.contains("\"offset\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("contains must NOT be required", requiredBlock.contains("\"contains\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("limit must NOT be required", requiredBlock.contains("\"limit\"")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testOutputSchemaIsDeclaredForJsonTool()
    {
        // A JSON tool puts its payload in structuredContent, so it MUST publish an output
        // schema (the IMcpTool default is null). Pin the success envelope + result fields.
        String schema = new GetContentAssistTool().getOutputSchema();
        assertNotNull("a JSON tool must override getOutputSchema()", schema); //$NON-NLS-1$
        assertFalse(schema.isEmpty());
        assertTrue("output must declare success", schema.contains("\"success\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("output must declare fqn", schema.contains("\"fqn\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("output must declare line", schema.contains("\"line\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("output must declare column", schema.contains("\"column\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("output must declare totalProposals", schema.contains("\"totalProposals\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("output must declare filteredOut", schema.contains("\"filteredOut\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("output must declare skipped", schema.contains("\"skipped\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("output must declare returnedProposals", //$NON-NLS-1$
            schema.contains("\"returnedProposals\"")); //$NON-NLS-1$
        assertTrue("output must declare proposals", schema.contains("\"proposals\"")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testResultFileNameDefaultsToToolNameMarkdown()
    {
        // Inherited IMcpTool default: getName() + ".md", independent of the params map.
        GetContentAssistTool tool = new GetContentAssistTool();
        assertEquals("get_content_assist.md", tool.getResultFileName(new HashMap<>())); //$NON-NLS-1$
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "Whatever"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("get_content_assist.md", tool.getResultFileName(params)); //$NON-NLS-1$
    }

    // ==================== Argument validation (no live workbench needed) ====================

    @Test
    public void testMissingProjectName()
    {
        Map<String, String> params = new HashMap<>();
        String result = new GetContentAssistTool().execute(params);
        assertTrue(result.contains("projectName is required")); //$NON-NLS-1$
    }

    @Test
    public void testMissingFqn()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new GetContentAssistTool().execute(params);
        assertTrue(result.contains("fqn is required")); //$NON-NLS-1$
    }

    @Test
    public void testNonNumericLineOrColumn()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("fqn", "CommonModule.Foo"); //$NON-NLS-1$ //$NON-NLS-2$
        // line/column omitted -> parse fails -> "Invalid line or column number"
        String result = new GetContentAssistTool().execute(params);
        assertTrue(result.contains("Invalid line or column number")); //$NON-NLS-1$
    }

    @Test
    public void testLineColumnMustBePositive()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("fqn", "CommonModule.Foo"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("line", "0"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("column", "1"); //$NON-NLS-1$ //$NON-NLS-2$
        // Source message is "Line and column must be >= 1"; assert on the prefix
        // without '>': ToolResult.toJson() (Gson) escapes '>' as > in JSON.
        String result = new GetContentAssistTool().execute(params);
        assertTrue(result.contains("Line and column must be")); //$NON-NLS-1$
    }

    @Test
    public void testColumnMustBePositive()
    {
        // Mirror of the line guard, but the failing coordinate is the column: line >= 1,
        // column 0 must still trip the "Line and column must be >= 1" branch.
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("fqn", "CommonModule.M"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("line", "5"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("column", "0"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new GetContentAssistTool().execute(params);
        assertTrue(result.contains("Line and column must be")); //$NON-NLS-1$
    }

    @Test
    public void testNegativeLineRejected()
    {
        // A negative line also fails the >= 1 guard (distinct from the 0 boundary).
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("fqn", "CommonModule.M"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("line", "-3"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("column", "2"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new GetContentAssistTool().execute(params);
        assertTrue(result.contains("Line and column must be")); //$NON-NLS-1$
    }

    @Test
    public void testDoubleFormatLineBelowOneRejected()
    {
        // A numeric coordinate below one keeps the established range error.
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("fqn", "CommonModule.M"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("line", "0.4"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("column", "2"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new GetContentAssistTool().execute(params);
        assertTrue(result.contains("Line and column must be")); //$NON-NLS-1$
    }

    @Test
    public void testNonNumericColumnIsInvalid()
    {
        // line parses fine, column "abc" throws NumberFormatException -> the combined
        // "Invalid line or column number" branch (column-side of the try).
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("fqn", "CommonModule.M"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("line", "10"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("column", "abc"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new GetContentAssistTool().execute(params);
        assertTrue(result.contains("Invalid line or column number")); //$NON-NLS-1$
    }

    @Test
    public void testFqnSatisfiesTheModuleRequirement()
    {
        // fqn alone satisfies the module requirement; the next stop is the numeric parse.
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("fqn", "\u041e\u0431\u0449\u0438\u0439\u041c\u043e\u0434\u0443\u043b\u044c.M"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new GetContentAssistTool().execute(params);
        assertFalse(result, result.contains("fqn is required")); //$NON-NLS-1$
        assertTrue(result, result.contains("Invalid line or column number")); //$NON-NLS-1$
    }

    /** The test has no workbench, so the call fails at the editor: the scopes must be gone by then. */
    @Test
    public void testScopesWithoutAnIndexAreDroppedBeforeTheEditorOpens() throws Exception
    {
        var scopes = new com._1c.g5.v8.dt.bsl.scoping.BslCachedScopeProvider();
        var services = mock(org.eclipse.xtext.resource.IResourceServiceProvider.class);
        when(services.get(com._1c.g5.v8.dt.bsl.scoping.BslCachedScopeProvider.class)).thenReturn(scopes);
        var registry = org.eclipse.xtext.resource.IResourceServiceProvider.Registry.INSTANCE.getExtensionToFactoryMap();
        Object previous = registry.put("bsl", services); //$NON-NLS-1$
        try (var fixture = new com.ditrix.edt.mcp.server.utils.HeadlessReadFixture())
        {
            var noIndex = com.ditrix.edt.mcp.server.utils.HeadlessReadFixture.restartNpe();
            scopes.addPropertyScope(fixture.project(),
                mock(org.eclipse.xtext.scoping.IScope.class, call -> { throw noIndex; }));

            String result = fixture.call(new GetContentAssistTool(),
                Map.of("fqn", "CommonModule.EnglishName", "line", "1", "column", "1")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$

            assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
            assertTrue("the scope without an index is gone", scopes.getPropertyScope(fixture.project()) == null); //$NON-NLS-1$
        }
        finally
        {
            if (previous == null)
            {
                registry.remove("bsl"); //$NON-NLS-1$
            }
            else
            {
                registry.put("bsl", previous); //$NON-NLS-1$
            }
        }
    }

    /** Runs the loop over the given computations; a {@code RuntimeException} entry is thrown. */
    private static GetContentAssistTool.Outcome settle(Object... computations)
    {
        var steps = java.util.List.of(computations).iterator();
        var outcome = new GetContentAssistTool.Outcome();
        settle(outcome, steps);
        return outcome;
    }

    private static void settle(GetContentAssistTool.Outcome outcome, java.util.Iterator<Object> steps)
    {
        GetContentAssistTool.settle(() -> {
            Object step = steps.next();
            if (step instanceof RuntimeException failure)
            {
                throw failure;
            }
            return (ICompletionProposal[])step;
        }, () -> { }, steps::hasNext, outcome);
    }

    @Test
    public void testOnlyAModuleLinkedWithoutAnIndexIsLinkedAgain()
    {
        for (boolean lost : new boolean[] {true, false})
        {
            var document = mock(org.eclipse.handly.xtext.ui.editor.IHandlyXtextDocument.class,
                call -> "tryReadOnly".equals(call.getMethod().getName()) ? Boolean.valueOf(lost) : null); //$NON-NLS-1$
            GetContentAssistTool.linkAgainAfterLostIndex(document);
            org.mockito.Mockito.verify(document, org.mockito.Mockito.times(lost ? 1 : 0))
                .reconcile(org.mockito.ArgumentMatchers.eq(true), org.mockito.ArgumentMatchers.any());
        }
    }

    @Test
    public void testOnlyAnEmptyListThatHidesAFailureIsRefused()
    {
        ICompletionProposal[] none = {};
        ICompletionProposal[] one = { proposal("Add") }; //$NON-NLS-1$
        var failure = new IllegalStateException("scope broke"); //$NON-NLS-1$

        String error = GetContentAssistTool.refuseHiddenFailure("ok", settle(none, failure), "M", false); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(error, error.contains("\"success\":false") && error.contains("scope broke") //$NON-NLS-1$ //$NON-NLS-2$
            && error.contains("get_project_errors")); //$NON-NLS-1$
        assertEquals("a later empty list is genuine", "ok", //$NON-NLS-1$ //$NON-NLS-2$
            GetContentAssistTool.refuseHiddenFailure("ok", settle(failure, none), "M", false)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("proposals were found", "ok", GetContentAssistTool.refuseHiddenFailure("ok", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            settle(one, failure), "M", true)); //$NON-NLS-1$

        error = GetContentAssistTool.refuseHiddenFailure("ok", settle(none, none), "M", true); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(error, error.contains("\"success\":false") && error.contains("Repeat the call")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The host call around the polling loop: the engine's failure and the scopes lost during it reach the answer. */
    @Test
    public void testAFailureDuringTheComputationIsNotAnsweredAsAnEmptySuccess() throws Exception
    {
        var scopes = new com._1c.g5.v8.dt.bsl.scoping.BslCachedScopeProvider();
        var services = mock(org.eclipse.xtext.resource.IResourceServiceProvider.class);
        when(services.get(com._1c.g5.v8.dt.bsl.scoping.BslCachedScopeProvider.class)).thenReturn(scopes);
        var registry = org.eclipse.xtext.resource.IResourceServiceProvider.Registry.INSTANCE.getExtensionToFactoryMap();
        Object previous = registry.put("bsl", services); //$NON-NLS-1$
        try (var fixture = new com.ditrix.edt.mcp.server.utils.HeadlessReadFixture())
        {
            var file = fixture.project().getFile("src/CommonModules/EnglishName/Module.bsl"); //$NON-NLS-1$
            var noIndex = com.ditrix.edt.mcp.server.utils.HeadlessReadFixture.restartNpe();
            Object none = new ICompletionProposal[0];

            String result = GetContentAssistTool.answerOnHost(file, outcome -> {
                scopes.addPropertyScope(fixture.project(),
                    mock(org.eclipse.xtext.scoping.IScope.class, call -> { throw noIndex; }));
                settle(outcome, java.util.List.of(none).iterator()); // Xtext hides the failure
                return "ok"; //$NON-NLS-1$
            });
            assertTrue(result, result.contains("Repeat the call")); //$NON-NLS-1$

            int[] runs = {0};
            result = GetContentAssistTool.answerOnHost(file, outcome -> {
                if (++runs[0] == 1)
                {
                    scopes.addPropertyScope(fixture.project(),
                        mock(org.eclipse.xtext.scoping.IScope.class, call -> { throw noIndex; }));
                }
                settle(outcome, java.util.List.of(none).iterator());
                return "run " + runs[0]; //$NON-NLS-1$
            });
            assertEquals("computed again once the scopes are dropped", "run 2", result); //$NON-NLS-1$ //$NON-NLS-2$

            Object failure = new IllegalStateException("scope broke"); //$NON-NLS-1$
            result = GetContentAssistTool.answerOnHost(file, outcome -> {
                settle(outcome, java.util.List.of(none, failure).iterator());
                return "ok"; //$NON-NLS-1$
            });
            assertTrue(result, result.contains("scope broke")); //$NON-NLS-1$
        }
        finally
        {
            if (previous == null)
            {
                registry.remove("bsl"); //$NON-NLS-1$
            }
            else
            {
                registry.put("bsl", previous); //$NON-NLS-1$
            }
        }
    }

    private static com.ditrix.edt.mcp.server.utils.ModuleAddressAnswer module(String fqn, String moduleType)
    {
        return com.ditrix.edt.mcp.server.utils.ModuleAddressAnswer.of(
            com.ditrix.edt.mcp.server.utils.BslModuleAddress.parse(fqn, moduleType));
    }

    // ==================== formatProposals (filter / offset / limit) ====================
    // Pure result-shaping over a mocked proposal array. Result JSON is built by
    // the shared ToolResult/Gson path (compact "key":value).

    private static ICompletionProposal proposal(String displayString)
    {
        ICompletionProposal p = mock(ICompletionProposal.class);
        when(p.getDisplayString()).thenReturn(displayString);
        return p;
    }

    @Test
    public void testFormatProposalsBasic()
    {
        ICompletionProposal[] props = {proposal("AddRow"), proposal("InsertRow"), proposal("CountRows")}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String json = GetContentAssistTool.formatProposals(props, 10, 0, null, false, 5, 2, module("CommonModule.Foo", null)); //$NON-NLS-1$
        assertTrue(json.contains("\"success\":true")); //$NON-NLS-1$
        assertTrue(json.contains("\"totalProposals\":3")); //$NON-NLS-1$
        assertTrue(json.contains("\"returnedProposals\":3")); //$NON-NLS-1$
        assertTrue(json.contains("\"filteredOut\":0")); //$NON-NLS-1$
        assertTrue(json.contains("\"skipped\":0")); //$NON-NLS-1$
        assertTrue(json.contains("\"line\":5")); //$NON-NLS-1$
        assertTrue(json.contains("\"column\":2")); //$NON-NLS-1$
        assertTrue(json.contains("\"displayString\":\"AddRow\"")); //$NON-NLS-1$
    }

    @Test
    public void testFormatProposalsLimit()
    {
        ICompletionProposal[] props = {proposal("A"), proposal("B"), proposal("C"), proposal("D")}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        String json = GetContentAssistTool.formatProposals(props, 2, 0, null, false, 1, 1, module("Catalog.Goods", "ManagerModule")); //$NON-NLS-1$
        assertTrue(json.contains("\"totalProposals\":4")); //$NON-NLS-1$
        assertTrue(json.contains("\"returnedProposals\":2")); //$NON-NLS-1$
        assertTrue(json.contains("\"displayString\":\"A\"")); //$NON-NLS-1$
        assertFalse(json.contains("\"displayString\":\"C\"")); //$NON-NLS-1$
    }

    @Test
    public void testFormatProposalsOffset()
    {
        ICompletionProposal[] props = {proposal("A"), proposal("B"), proposal("C"), proposal("D")}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        String json = GetContentAssistTool.formatProposals(props, 10, 2, null, false, 1, 1, module("Catalog.Goods", "ManagerModule")); //$NON-NLS-1$
        assertTrue(json.contains("\"skipped\":2")); //$NON-NLS-1$
        assertTrue(json.contains("\"returnedProposals\":2")); //$NON-NLS-1$
        assertTrue(json.contains("\"displayString\":\"C\"")); //$NON-NLS-1$
        assertTrue(json.contains("\"displayString\":\"D\"")); //$NON-NLS-1$
        assertFalse(json.contains("\"displayString\":\"A\"")); //$NON-NLS-1$
    }

    @Test
    public void testFormatProposalsSortsForDeterministicPagination()
    {
        // Proposals can arrive in a warm-up-dependent order; formatProposals sorts them
        // case-insensitively BEFORE offset/limit so pagination is reproducible. Unsorted input
        // [Delta, alpha, Charlie, bravo] -> sorted [alpha, bravo, Charlie, Delta]; with offset 1,
        // limit 2 the page is bravo, Charlie - NOT the input's positional slice.
        ICompletionProposal[] props = //$NON-NLS-1$
            {proposal("Delta"), proposal("alpha"), proposal("Charlie"), proposal("bravo")}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        String json = GetContentAssistTool.formatProposals(props, 2, 1, null, false, 1, 1, module("Catalog.Goods", "ManagerModule")); //$NON-NLS-1$
        assertTrue(json.contains("\"skipped\":1")); //$NON-NLS-1$
        assertTrue(json.contains("\"returnedProposals\":2")); //$NON-NLS-1$
        assertTrue(json.contains("\"displayString\":\"bravo\"")); //$NON-NLS-1$
        assertTrue(json.contains("\"displayString\":\"Charlie\"")); //$NON-NLS-1$
        assertFalse(json.contains("\"displayString\":\"alpha\"")); // consumed by offset //$NON-NLS-1$
        assertFalse(json.contains("\"displayString\":\"Delta\"")); // beyond the limit //$NON-NLS-1$
    }

    @Test
    public void testFormatProposalsContainsFilter()
    {
        ICompletionProposal[] props = {proposal("GetName"), proposal("SetName"), proposal("GetValue")}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        // case-insensitive substring filter on "get"
        String json = GetContentAssistTool.formatProposals(props, 10, 0, "get", false, 1, 1, module("Catalog.Goods", "ManagerModule")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(json.contains("\"filteredOut\":1")); //$NON-NLS-1$
        assertTrue(json.contains("\"returnedProposals\":2")); //$NON-NLS-1$
        assertTrue(json.contains("GetName")); //$NON-NLS-1$
        assertTrue(json.contains("GetValue")); //$NON-NLS-1$
        assertFalse(json.contains("SetName")); //$NON-NLS-1$
    }

    @Test
    public void testFormatProposalsEmpty()
    {
        String json = GetContentAssistTool.formatProposals(new ICompletionProposal[0], 10, 0, null, false, 1, 1, module("Catalog.Goods", "ManagerModule")); //$NON-NLS-1$
        assertTrue(json.contains("\"success\":true")); //$NON-NLS-1$
        assertTrue(json.contains("\"totalProposals\":0")); //$NON-NLS-1$
        assertTrue(json.contains("\"returnedProposals\":0")); //$NON-NLS-1$
        assertTrue(json.contains("\"proposals\":[]")); //$NON-NLS-1$
    }

    // ==================== formatProposals null-array guard (no proposal construction) ====================
    // formatProposals guards every dereference with proposals != null, so a null array is a
    // valid input (the engine can hand back null). These exercise the false side of the sort
    // guard, the count guard and the totalProposals computation without building any proposal.

    @Test
    public void testFormatProposalsNullArrayIsEmptySuccess()
    {
        String json = GetContentAssistTool.formatProposals(null, 10, 0, null, false, 7, 3, module("\u0414\u043e\u043a\u0443\u043c\u0435\u043d\u0442.Bar", "\u041c\u043e\u0434\u0443\u043b\u044c\u041e\u0431\u044a\u0435\u043a\u0442\u0430")); //$NON-NLS-1$
        assertTrue(json.contains("\"success\":true")); //$NON-NLS-1$
        assertTrue(json.contains("\"totalProposals\":0")); //$NON-NLS-1$
        assertTrue(json.contains("\"returnedProposals\":0")); //$NON-NLS-1$
        assertTrue(json.contains("\"filteredOut\":0")); //$NON-NLS-1$
        assertTrue(json.contains("\"skipped\":0")); //$NON-NLS-1$
        assertTrue(json.contains("\"proposals\":[]")); //$NON-NLS-1$
        // line/column/module are echoed straight through; the module as its canonical English pair.
        assertTrue(json.contains("\"line\":7")); //$NON-NLS-1$
        assertTrue(json.contains("\"column\":3")); //$NON-NLS-1$
        assertTrue(json, json.contains("\"fqn\":\"Document.Bar\"")); //$NON-NLS-1$
        assertTrue(json, json.contains("\"moduleType\":\"ObjectModule\"")); //$NON-NLS-1$
        assertFalse(json, json.contains(".bsl")); //$NON-NLS-1$
        assertFalse(json, json.contains("\"file\"")); //$NON-NLS-1$
    }

    @Test
    public void testFormatProposalsNullArrayWithFilterStaysEmpty()
    {
        // A contains filter is parsed before the (skipped) loop; with a null array there is
        // nothing to filter, so filteredOut stays 0 and the result is still an empty success.
        String json = GetContentAssistTool.formatProposals(null, 5, 2, "get,add", true, 1, 1, module("Catalog.Goods", "ManagerModule")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(json.contains("\"success\":true")); //$NON-NLS-1$
        assertTrue(json.contains("\"totalProposals\":0")); //$NON-NLS-1$
        assertTrue(json.contains("\"returnedProposals\":0")); //$NON-NLS-1$
        assertTrue(json.contains("\"filteredOut\":0")); //$NON-NLS-1$
        assertTrue(json.contains("\"proposals\":[]")); //$NON-NLS-1$
    }

    @Test
    public void fractionalAndOverflowingCoordinatesAreRefusedBeforeResolvingTheModule()
    {
        for (String key : java.util.List.of("line", "column"))
        {
            for (String value : java.util.List.of("12.7", "NaN", "Infinity", "2147483648", "1e100"))
            {
                java.util.Map<String, String> params = new java.util.HashMap<>(java.util.Map.of(
                    "projectName", "P", "fqn", "CommonModule.Calc", "line", "1", "column", "1"));
                params.put(key, value);
                String result = new GetContentAssistTool().execute(params);
                assertTrue(key + "=" + value + ": " + result, result.contains("Invalid line or column number"));
                assertTrue(result, result.contains("false"));
            }
        }
    }

    @Test
    public void fractionalCoordinatesBelowOneKeepTheRangeError()
    {
        for (String key : java.util.List.of("line", "column"))
        {
            var params = new java.util.HashMap<>(java.util.Map.of("projectName", "P",
                "fqn", "CommonModule.Calc", "line", "2", "column", "2"));
            params.put(key, "0.4");
            String result = new GetContentAssistTool().execute(params);
            assertTrue(result, result.contains("Line and column must be"));
        }
    }
}
