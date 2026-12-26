/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.ditrix.edt.mcp.server.tools.hierarchy.CallerExpansion;
import com.ditrix.edt.mcp.server.tools.hierarchy.CallerReport;
import com.ditrix.edt.mcp.server.tools.hierarchy.CandidateModules;
import com.ditrix.edt.mcp.server.tools.hierarchy.HierarchyRequest;
import com.ditrix.edt.mcp.server.tools.hierarchy.InvocationText;
import com.ditrix.edt.mcp.server.tools.hierarchy.OutgoingCalls;
import java.util.HashMap;
import java.util.Map;

import org.eclipse.core.runtime.ILogListener;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Platform;
import org.junit.Test;
import org.osgi.framework.FrameworkUtil;

import com._1c.g5.v8.dt.bsl.model.BslFactory;
import com._1c.g5.v8.dt.bsl.model.DynamicFeatureAccess;
import com._1c.g5.v8.dt.bsl.model.StaticFeatureAccess;
import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.utils.BslCallTargetResolver;
import com.ditrix.edt.mcp.server.utils.HeadlessReadFixture;

/**
 * Tests for {@link GetMethodCallHierarchyTool}.
 * <p>
 * Covers tool metadata, the input schema, and the argument-validation branches
 * that return before any live EDT access. {@code execute()} validates
 * projectName, fqn, the direction value and (for callers/callees) methodName
 * before the first {@code PlatformUI.getWorkbench()} call, so those returns are
 * reachable headlessly. Project/module resolution and the reference-finder walk need
 * a live workbench and are covered by the E2E suite.
 * <p>
 * The {@code outgoing} direction adds an aggregated outgoing-calls mode: methodName
 * is optional there, and the pure qualifier-classification / ext-API helpers
 * ({@link OutgoingCalls#qualifierKey} /
 * {@link OutgoingCalls#isExtApi}) are exercised here with in-memory
 * {@code BslFactory}-built model objects (no live workbench, editor or injector) —
 * matching the seam convention used by {@code SymbolInfoServiceTest}.
 */
public class GetMethodCallHierarchyToolTest
{
    @Test
    public void missingMethodIsAnErrorInEveryDirectionAndTheTransitiveRoot() throws Exception
    {
        try (HeadlessReadFixture fixture = new HeadlessReadFixture())
        {
            var module = BslFactory.eINSTANCE.createModule();
            var sibling = BslFactory.eINSTANCE.createProcedure();
            sibling.setName("AvailableSibling"); module.getMethods().add(sibling);
            int[] loads = {0};
            var tool = new GetMethodCallHierarchyTool((p, path) -> {
                assertTrue("Root loading must stay inside a BM read", fixture.depth > 0);
                loads[0]++;
                return module;
            });
            for (String direction : java.util.List.of("callers", "callees", "outgoing"))
            {
                assertMissingMethodError(fixture.call(tool, Map.of("fqn", "CommonModule.EnglishName",
                    "methodName", "Missing", "direction", direction)));
            }
            assertMissingMethodError(fixture.call(tool, missingMethodRequest("3")));
            assertEquals("Each refusal loads the root once", 4, loads[0]);
            assertEquals("Each request owns its address read plus one BM read and scans no candidates", 8, fixture.reads);
            assertEquals("Every read boundary must be released", 0, fixture.depth);
        }
    }

    private static void assertMissingMethodError(String result)
    {
        var error = com.google.gson.JsonParser.parseString(result).getAsJsonObject();
        assertFalse(error.get("success").getAsBoolean());
        String message = error.get("error").getAsString();
        assertTrue(message, message.contains("Missing"));
        assertTrue(message, message.contains("CommonModule.EnglishName Module"));
        assertTrue(message, message.contains("Available methods"));
        assertTrue(message, message.contains("- AvailableSibling"));
        assertFalse("message must not contain nested error JSON", message.startsWith("{"));
    }
    @Test
    public void testName()
    {
        assertEquals("get_method_call_hierarchy", new GetMethodCallHierarchyTool().getName()); //$NON-NLS-1$
    }

    @Test
    public void testNameConstant()
    {
        assertEquals(GetMethodCallHierarchyTool.NAME, new GetMethodCallHierarchyTool().getName());
    }

    @Test
    public void testAggregationKeyIsCaseInsensitive()
    {
        // BSL identifiers are case-insensitive: Module.Method and module.method aggregate as one target.
        assertEquals(OutgoingCalls.aggregationKey("MyModule", "DoWork"), //$NON-NLS-1$ //$NON-NLS-2$
            OutgoingCalls.aggregationKey("mymodule", "dowork")); //$NON-NLS-1$ //$NON-NLS-2$
        // Distinct qualifiers or methods still map to distinct keys.
        assertFalse(OutgoingCalls.aggregationKey("A", "X") //$NON-NLS-1$ //$NON-NLS-2$
            .equals(OutgoingCalls.aggregationKey("B", "X"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(OutgoingCalls.aggregationKey("A", "X") //$NON-NLS-1$ //$NON-NLS-2$
            .equals(OutgoingCalls.aggregationKey("A", "Y"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testResponseTypeMarkdown()
    {
        assertEquals(ResponseType.MARKDOWN, new GetMethodCallHierarchyTool().getResponseType());
    }

    @Test
    public void testDescriptionNotEmpty()
    {
        String desc = new GetMethodCallHierarchyTool().getDescription();
        assertNotNull(desc);
        assertTrue(desc.length() > 0);
        // The slim description points at the on-demand guide channel.
        assertTrue(desc.contains("get_tool_guide('get_method_call_hierarchy')")); //$NON-NLS-1$
    }

    @Test
    public void testGuideHasMigratedDetail()
    {
        // Exhaustive detail moved out of the description/schema and into getGuide().
        String guide = new GetMethodCallHierarchyTool().getGuide();
        assertNotNull(guide);
        assertTrue(guide.length() > 0);
        assertTrue(guide.contains("callers")); //$NON-NLS-1$
        assertTrue(guide.contains("callees")); //$NON-NLS-1$
        // The caller-discovery rationale (resolved feature entries) now lives only here.
        assertTrue(guide.contains("feature entry")); //$NON-NLS-1$
    }

    @Test
    public void testSchemaDeclaresParameters()
    {
        String schema = new GetMethodCallHierarchyTool().getInputSchema();
        assertNotNull(schema);
        assertTrue(schema.contains("\"projectName\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"fqn\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"moduleType\"")); //$NON-NLS-1$
        assertFalse(schema.contains("\"modulePath\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"methodName\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"direction\"")); //$NON-NLS-1$
    }

    @Test
    public void testSchemaDeclaresOutgoingDirectionAndExtApiPrefix()
    {
        // The aggregated outgoing mode adds a third direction enum value and the
        // optional extApiPrefix knob; both must be visible to schema-driven clients.
        String schema = new GetMethodCallHierarchyTool().getInputSchema();
        assertTrue("direction enum includes 'outgoing'", schema.contains("outgoing")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("extApiPrefix property declared", schema.contains("\"extApiPrefix\"")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testSchemaNoLongerRequiresMethodName()
    {
        // methodName was dropped from required[] (it is optional in outgoing mode).
        // The required[] list still holds projectName + fqn, so assert methodName
        // is absent from that JSON array specifically (not from the whole schema, where
        // it still appears as a declared-but-optional property).
        String schema = new GetMethodCallHierarchyTool().getInputSchema();
        String required = extractRequiredArray(schema);
        assertNotNull("schema has a required[] array", required); //$NON-NLS-1$
        assertTrue("projectName still required", required.contains("projectName")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("fqn still required", required.contains("fqn")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("methodName is no longer required", required.contains("methodName")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // ==================== Argument validation (no live workbench needed) ====================

    @Test
    public void testMissingProjectName()
    {
        Map<String, String> params = new HashMap<>();
        String result = new GetMethodCallHierarchyTool().execute(params);
        assertTrue(result.contains("projectName is required")); //$NON-NLS-1$
    }

    @Test
    public void testMissingFqn()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new GetMethodCallHierarchyTool().execute(params);
        assertTrue(result.contains("fqn is required")); //$NON-NLS-1$
    }

    @Test
    public void testCallerRowsNameTheModuleByItsAddress()
    {
        assertEquals("CommonModule.Calc Module", CallerReport.moduleAnswer("CommonModules/Calc/Module.bsl").label()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Document.\u0417\u0430\u043a\u0430\u0437 ManagerModule", //$NON-NLS-1$
            CallerReport.moduleAnswer("Documents/\u0417\u0430\u043a\u0430\u0437/ManagerModule.bsl").label()); //$NON-NLS-1$
    }

    @Test
    public void testMissingMethodName()
    {
        // With the default direction (callers) a missing methodName is still an error.
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("fqn", "CommonModule.Foo"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new GetMethodCallHierarchyTool().execute(params);
        assertTrue(result.contains("methodName is required")); //$NON-NLS-1$
    }

    @Test
    public void testMissingMethodNameCalleesStillErrors()
    {
        // direction=callees + blank methodName -> the callers/callees methodName guard.
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("fqn", "CommonModule.Foo"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("methodName", ""); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("direction", "callees"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new GetMethodCallHierarchyTool().execute(params);
        assertTrue(result.contains("methodName is required for callers/callees")); //$NON-NLS-1$
    }

    @Test
    public void testOutgoingWithoutMethodNameSkipsMethodNameGuard()
    {
        // direction=outgoing makes methodName OPTIONAL: execute() must NOT return the
        // methodName-required error. It may still fail later on the live model (no
        // workbench here) - that is fine; we only assert it is not the methodName guard.
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("fqn", "CommonModule.Foo"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("direction", "outgoing"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = runWithoutLiveModel(() -> new GetMethodCallHierarchyTool().execute(params));
        // Whatever comes back (an error from the live-model path, or null), it must not
        // be the methodName-required message that guards callers/callees.
        if (result != null)
        {
            assertFalse("outgoing must not trip the methodName guard", //$NON-NLS-1$
                result.contains("methodName is required")); //$NON-NLS-1$
        }
    }

    @Test
    public void testInvalidDirection()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("fqn", "CommonModule.Foo"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("methodName", "DoWork"); //$NON-NLS-1$ //$NON-NLS-2$
        // A non-empty direction that is none of the accepted values is rejected before any
        // workbench access (an empty/missing direction defaults to callers).
        params.put("direction", "sideways"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new GetMethodCallHierarchyTool().execute(params);
        assertTrue(result.contains("direction must be")); //$NON-NLS-1$
        // The error now enumerates all three accepted values.
        assertTrue(result.contains("outgoing")); //$NON-NLS-1$
    }

    // ==================== Call-qualifier derivation (pure logic) ====================

    @Test
    public void testExtractModuleNameCommonModule()
    {
        // The qualifier used in "Module.Method(...)" calls is the metadata object name,
        // i.e. the folder above the .bsl file.
        assertEquals("AccountingClientServer", //$NON-NLS-1$
            InvocationText.extractModuleName("CommonModules/AccountingClientServer/Module.bsl")); //$NON-NLS-1$
    }

    @Test
    public void testExtractModuleNameManagerModule()
    {
        assertEquals("SalesOrder", //$NON-NLS-1$
            InvocationText.extractModuleName("Documents/SalesOrder/ManagerModule.bsl")); //$NON-NLS-1$
    }

    @Test
    public void testExtractModuleNameDegenerate()
    {
        assertNull(InvocationText.extractModuleName(null));
        assertNull(InvocationText.extractModuleName("Module.bsl")); //$NON-NLS-1$
    }

    // ==================== isExtApi — the bilingual ext-API prefix guard (pure) ====================

    @Test
    public void testIsExtApiDefaultPrefixMatchesCyrillicMember()
    {
        // A qualifier that starts with the default Cyrillic service-API prefix is ext-API.
        assertTrue(OutgoingCalls.isExtApi(
            "ПрограммныйИнтерфейсСервисаТовары", //$NON-NLS-1$ ПрограммныйИнтерфейсСервисаТовары
            HierarchyRequest.DEFAULT_EXT_API_PREFIX));
    }

    @Test
    public void testIsExtApiOrdinaryModuleIsNotExtApi()
    {
        // An ordinary common-module qualifier does not start with the prefix.
        assertFalse(OutgoingCalls.isExtApi(
            "AccountingClientServer", //$NON-NLS-1$
            HierarchyRequest.DEFAULT_EXT_API_PREFIX));
    }

    @Test
    public void testIsExtApiIsCaseInsensitive()
    {
        // The startsWith comparison is case-insensitive: a lower-cased spelling of the
        // default prefix is still recognized as ext-API.
        assertTrue(OutgoingCalls.isExtApi(
            "программныйинтерфейссервиса", //$NON-NLS-1$ программныйинтерфейссервиса (lower)
            HierarchyRequest.DEFAULT_EXT_API_PREFIX));
    }

    @Test
    public void testIsExtApiWithCustomPrefix()
    {
        // A caller-supplied prefix wins over the default (still literal + case-insensitive).
        assertTrue(OutgoingCalls.isExtApi("PublicApiOrders", "publicapi")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(OutgoingCalls.isExtApi("AccountingClientServer", "publicapi")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testIsExtApiLocalAndExprTokensAreNeverExtApi()
    {
        // The synthetic '(local)' / '(expr)' qualifier tokens are always non-ext-API,
        // regardless of prefix (they cannot literally start with a real prefix word).
        assertFalse(OutgoingCalls.isExtApi("(local)", //$NON-NLS-1$
            HierarchyRequest.DEFAULT_EXT_API_PREFIX));
        assertFalse(OutgoingCalls.isExtApi("(expr)", //$NON-NLS-1$
            HierarchyRequest.DEFAULT_EXT_API_PREFIX));
    }

    // ==================== qualifierKey — call-shape classification (pure, in-memory model) ====================

    @Test
    public void testQualifierKeyUnqualifiedLocalCall()
    {
        // An unqualified local call: the method access is a StaticFeatureAccess -> '(local)'.
        StaticFeatureAccess sfa = BslFactory.eINSTANCE.createStaticFeatureAccess();
        sfa.setName("DoWork"); //$NON-NLS-1$
        assertEquals("(local)", OutgoingCalls.qualifierKey(sfa)); //$NON-NLS-1$
    }

    @Test
    public void testQualifierKeyQualifiedModuleCall()
    {
        // "MyModule.DoWork(...)": a DynamicFeatureAccess whose source is a StaticFeatureAccess
        // (the module reference) -> the qualifier is that module name.
        StaticFeatureAccess moduleRef = BslFactory.eINSTANCE.createStaticFeatureAccess();
        moduleRef.setName("MyModule"); //$NON-NLS-1$

        DynamicFeatureAccess dfa = BslFactory.eINSTANCE.createDynamicFeatureAccess();
        dfa.setName("DoWork"); //$NON-NLS-1$
        dfa.setSource(moduleRef);

        assertEquals("MyModule", OutgoingCalls.qualifierKey(dfa)); //$NON-NLS-1$
    }

    @Test
    public void testQualifierKeyChainedExpressionCall()
    {
        // A chained/expression call ("Foo().Bar()" or "a.b.Method()"): the source of the
        // DynamicFeatureAccess is NOT a StaticFeatureAccess -> '(expr)'.
        DynamicFeatureAccess chainedSource = BslFactory.eINSTANCE.createDynamicFeatureAccess();
        chainedSource.setName("Intermediate"); //$NON-NLS-1$

        DynamicFeatureAccess dfa = BslFactory.eINSTANCE.createDynamicFeatureAccess();
        dfa.setName("Method"); //$NON-NLS-1$
        dfa.setSource(chainedSource);

        assertEquals("(expr)", OutgoingCalls.qualifierKey(dfa)); //$NON-NLS-1$
    }

    @Test
    public void testQualifierKeyDynamicWithNoSourceIsExpr()
    {
        // Defensive: a DynamicFeatureAccess with no source (null) must not NPE - it falls
        // through to the '(expr)' token like any non-StaticFeatureAccess source.
        DynamicFeatureAccess dfa = BslFactory.eINSTANCE.createDynamicFeatureAccess();
        dfa.setName("Method"); //$NON-NLS-1$
        assertEquals("(expr)", OutgoingCalls.qualifierKey(dfa)); //$NON-NLS-1$
    }

    // ==================== getResultFileName (pure, no live workbench) ====================

    @Test
    public void testResultFileNameWithMethodAndDirection()
    {
        // methodName + an explicit direction → "call-hierarchy-<method>-<direction>.md",
        // with the method name lower-cased and the direction appended verbatim.
        Map<String, String> params = new HashMap<>();
        params.put("methodName", "DoWork"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("direction", "callees"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("call-hierarchy-dowork-callees.md", //$NON-NLS-1$
            new GetMethodCallHierarchyTool().getResultFileName(params));
    }

    @Test
    public void testResultFileNameWithMethodDefaultsDirectionToCallers()
    {
        // methodName present but NO direction argument → the direction segment
        // defaults to "callers" (the (direction != null ? direction : KEY_CALLERS) branch).
        Map<String, String> params = new HashMap<>();
        params.put("methodName", "Calculate"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("call-hierarchy-calculate-callers.md", //$NON-NLS-1$
            new GetMethodCallHierarchyTool().getResultFileName(params));
    }

    @Test
    public void testResultFileNameLowercasesMethodName()
    {
        // The method-name segment is always lower-cased, so a mixed-case ru/en spelling
        // produces a stable, case-insensitive file name.
        Map<String, String> params = new HashMap<>();
        params.put("methodName", "ПолучитьДанные"); //$NON-NLS-1$ ПолучитьДанные
        params.put("direction", "callers"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("call-hierarchy-получитьданные-callers.md", //$NON-NLS-1$ получитьданные
            new GetMethodCallHierarchyTool().getResultFileName(params));
    }

    @Test
    public void testResultFileNameOutgoingWithMethod()
    {
        // methodName + direction=outgoing → the direction segment is appended verbatim.
        Map<String, String> params = new HashMap<>();
        params.put("methodName", "DoWork"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("direction", "outgoing"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("call-hierarchy-dowork-outgoing.md", //$NON-NLS-1$
            new GetMethodCallHierarchyTool().getResultFileName(params));
    }

    @Test
    public void testResultFileNameBlankDirectionDefaultsToCallers()
    {
        // A blank (empty or whitespace-only) direction is normalized to null the same way
        // execute() does, so the direction segment falls back to "callers" instead of
        // leaking whitespace into the file name. Mirrors execute()'s defaulting.
        Map<String, String> params = new HashMap<>();
        params.put("methodName", "DoWork"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("direction", "   "); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("call-hierarchy-dowork-callers.md", //$NON-NLS-1$
            new GetMethodCallHierarchyTool().getResultFileName(params));
    }

    @Test
    public void testResultFileNameOutgoingWhenMethodNameMissing()
    {
        // No methodName argument but direction=outgoing → the module-wide outgoing scope
        // has a distinct, descriptive file name (there is no method to name, so the
        // generic per-method pattern does not apply). Pins the dedicated outgoing branch.
        Map<String, String> params = new HashMap<>();
        params.put("direction", "outgoing"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("call-hierarchy-outgoing.md", //$NON-NLS-1$
            new GetMethodCallHierarchyTool().getResultFileName(params));
    }

    @Test
    public void testResultFileNameDefaultWhenMethodNameEmpty()
    {
        // An explicitly empty methodName also falls back to the generic name
        // (the !methodName.isEmpty() guard).
        Map<String, String> params = new HashMap<>();
        params.put("methodName", ""); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("call-hierarchy.md", //$NON-NLS-1$
            new GetMethodCallHierarchyTool().getResultFileName(params));
    }

    @Test
    public void testResultFileNameDefaultWhenParamsEmpty()
    {
        // The no-arguments case (neither methodName nor direction) returns the constant fallback.
        assertEquals("call-hierarchy.md", //$NON-NLS-1$
            new GetMethodCallHierarchyTool().getResultFileName(new HashMap<>()));
    }

    // ==================== depth: schema + the callers-only guard ====================

    @Test
    public void testSchemaDeclaresDepth()
    {
        String schema = new GetMethodCallHierarchyTool().getInputSchema();
        assertTrue("depth property declared", schema.contains("\"depth\"")); //$NON-NLS-1$ //$NON-NLS-2$
        // The schema must say that depth>1 changes what `limit` MEANS, because it stops being an
        // output cap and becomes an execution budget.
        assertTrue("schema warns that limit bounds the walk itself", //$NON-NLS-1$
            schema.contains("execution budget")); //$NON-NLS-1$
    }

    @Test
    public void testDescriptionAdvertisesTransitiveDepth()
    {
        // InputSchemaCompactor strips this tool's `depth` prose at the tools/list boundary - only
        // `direction` and `methodName` are on its KEEP list - so the SCHEMA assertions above hold
        // for the source but not for the wire. That leaves the description as the single
        // always-loaded statement that this tool can answer transitively at all. Without it an
        // agent asking "what breaks 3 levels up" sees a bare {"type":"integer"} named depth and
        // falls back to the sequential single-hop calls that #422 exists to remove.
        String desc = new GetMethodCallHierarchyTool().getDescription();
        assertTrue("the description must advertise transitive walking", //$NON-NLS-1$
            desc.contains("transitively")); //$NON-NLS-1$
        assertTrue("the ceiling is silent (a larger value is clamped), so it must be stated", //$NON-NLS-1$
            desc.contains("max " + HierarchyRequest.MAX_DEPTH)); //$NON-NLS-1$
        // depth>1 on 'callees'/'outgoing' is REJECTED outright by validate(), before any lookup -
        // the same "schema-valid call the tool refuses" shape that put `methodName` on this tool's
        // InputSchemaCompactor.KEEP list. Since `depth` itself is NOT on that list, the wire shows
        // a bare {"type":"integer"} and this clause is the only surviving statement of the rule.
        assertTrue("the description must scope depth to callers, since the wire schema cannot", //$NON-NLS-1$
            desc.contains("callers only")); //$NON-NLS-1$
    }

    @Test
    public void testDescriptionWarnsThatDynamicCallsAreInvisible()
    {
        // A caller reading "complete" must not read it as "nothing else calls this method": a
        // static scan cannot see Execute/Eval or a handler named by string. This belongs in the
        // contract the agent reads, not only in the response body - the depth=1 path renders no
        // "Not covered" footer at all, so the description is its only carrier.
        //
        // The EXAMPLES of dynamic dispatch (Execute/Eval, a handler named by string, platform
        // dispatch) are deliberately NOT asserted here: they are capability index, which #430
        // moved out of always-loaded text on measurement. They live in getGuide() and in the
        // transitive output's "Not covered" footer. Kept here is only the load-bearing half -
        // the boundary on how far a "complete" answer may be trusted.
        String desc = new GetMethodCallHierarchyTool().getDescription();
        assertTrue(desc.contains("STATIC invocations only")); //$NON-NLS-1$
        assertTrue("the description must bound what 'complete' proves", //$NON-NLS-1$
            desc.contains("does not prove nothing else calls")); //$NON-NLS-1$
    }

    @Test
    public void testDepthAboveOneIsRejectedForCallees()
    {
        // Rejected BEFORE any workbench access: the callees path reports raw invocation names and
        // never resolves them to a defining module, so recursing it would invent a graph.
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("fqn", "CommonModule.Foo"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("methodName", "DoWork"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("direction", "callees"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("depth", "3"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new GetMethodCallHierarchyTool().execute(params);
        assertTrue(result.contains("depth above 1")); //$NON-NLS-1$
        // The error must point at what DOES work, not just refuse.
        assertTrue(result.contains("callers")); //$NON-NLS-1$
    }

    @Test
    public void testDepthAboveOneIsRejectedForOutgoing()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("fqn", "CommonModule.Foo"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("direction", "outgoing"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("depth", "2"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new GetMethodCallHierarchyTool().execute(params);
        assertTrue(result.contains("depth above 1")); //$NON-NLS-1$
    }

    @Test
    public void testDepthClampedBackToOneIsAcceptedForEveryDirection()
    {
        // depth=0 clamps to 1, i.e. it asks for the single hop every direction supports. Rejecting
        // it would refuse a request that is identical to omitting the parameter.
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("fqn", "CommonModule.Foo"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("methodName", "DoWork"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("direction", "callees"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("depth", "0"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = runWithoutLiveModel(() -> new GetMethodCallHierarchyTool().execute(params));
        if (result != null)
        {
            assertFalse("a clamped-to-1 depth must not trip the callers-only guard", //$NON-NLS-1$
                result.contains("depth above 1")); //$NON-NLS-1$
        }
    }

    @Test
    public void testDepthAboveMaxIsClampedNotRejected()
    {
        // A depth beyond the ceiling is clamped (house style for integer knobs), so it must reach
        // the live-model path rather than come back as an argument error.
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("fqn", "CommonModule.Foo"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("methodName", "DoWork"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("depth", "99"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = runWithoutLiveModel(() -> new GetMethodCallHierarchyTool().execute(params));
        if (result != null)
        {
            assertFalse(result.contains("depth above 1")); //$NON-NLS-1$
            assertFalse(result.contains("depth must be")); //$NON-NLS-1$
        }
    }

    @Test
    public void testDepthCeilingIsFive()
    {
        assertEquals(5, HierarchyRequest.MAX_DEPTH);
        assertEquals(1, HierarchyRequest.DEFAULT_DEPTH);
    }

    // ==================== the whole-identifier prefilter (pure) ====================

    @Test
    public void testPrefilterMatchesAWholeIdentifier()
    {
        assertTrue(CandidateModules.mentionsAnyIdentifier(
            "Результат = Add(1, 2);", names("add"))); //$NON-NLS-1$ //$NON-NLS-2$ Результат
    }

    @Test
    public void testPrefilterIsCaseInsensitive()
    {
        // BSL identifiers are case-insensitive, so the prefilter must not care how the call is spelled.
        assertTrue(CandidateModules.mentionsAnyIdentifier("X = ADD(1);", names("add"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(CandidateModules.mentionsAnyIdentifier("X = aDd(1);", names("add"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testPrefilterSurvivesUnusualSpacingAndLineBreaks()
    {
        // The token is the identifier, not the call shape: whitespace, newlines and a gap before the
        // parenthesis must not hide it. This is the "obviously true" claim that has to be pinned,
        // because the whole level-batched prefilter rests on it.
        assertTrue(CandidateModules.mentionsAnyIdentifier(
            "Результат =\r\n\t Add \t (1,\n 2);", names("add"))); //$NON-NLS-1$ //$NON-NLS-2$ Результат
        assertTrue("a call at the very end of the text still ends an identifier", //$NON-NLS-1$
            CandidateModules.mentionsAnyIdentifier("Add", names("add"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("a call at the very start is found too", //$NON-NLS-1$
            CandidateModules.mentionsAnyIdentifier("Add(1);", names("add"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testPrefilterRejectsASubstringOfALongerIdentifier()
    {
        // This is what makes ONE pass per level enough instead of one per name: a substring test
        // would parse this module for nothing. A real call to Add always writes Add as a whole token.
        assertFalse(CandidateModules.mentionsAnyIdentifier(
            "AddItem(1); ПодготовитьAddressКлиента();", names("add"))); //$NON-NLS-1$ //$NON-NLS-2$ ПодготовитьAddressКлиента
        assertFalse(CandidateModules.mentionsAnyIdentifier("Add_2();", names("add"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(CandidateModules.mentionsAnyIdentifier("PreAdd();", names("add"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testPrefilterMatchesACyrillicIdentifier()
    {
        // 1C code is routinely written in Russian; the identifier class must include Cyrillic
        // letters, or a whole dialect would silently stop being prefiltered.
        assertTrue(CandidateModules.mentionsAnyIdentifier(
            "Х = Вычисление.Маркер();", names("маркер"))); //$NON-NLS-1$ //$NON-NLS-2$ Х = Вычисление.Маркер(); маркер
        assertFalse(CandidateModules.mentionsAnyIdentifier(
            "МаркерОтгрузки();", names("маркер"))); //$NON-NLS-1$ //$NON-NLS-2$ МаркерОтгрузки маркер
    }

    @Test
    public void testPrefilterMatchesAnyOfSeveralNamesInOnePass()
    {
        // The level-batched search tests the WHOLE frontier against each file in one scan.
        assertTrue(CandidateModules.mentionsAnyIdentifier(
            "Z = Third();", names("first", "second", "third"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertFalse(CandidateModules.mentionsAnyIdentifier(
            "Z = Fourth();", names("first", "second", "third"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    @Test
    public void testPrefilterHandlesDegenerateInput()
    {
        assertFalse(CandidateModules.mentionsAnyIdentifier(null, names("add"))); //$NON-NLS-1$
        assertFalse(CandidateModules.mentionsAnyIdentifier("Add(1);", null)); //$NON-NLS-1$
        assertFalse(CandidateModules.mentionsAnyIdentifier("Add(1);", //$NON-NLS-1$
            new java.util.HashSet<>()));
        assertFalse(CandidateModules.mentionsAnyIdentifier("", names("add"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("punctuation only must terminate cleanly", //$NON-NLS-1$
            CandidateModules.mentionsAnyIdentifier("=== ;;; ///", names("add"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testPrefilterSplitsOnACharacterBslCannotPutInAnIdentifier()
    {
        // A supplementary-plane letter is NOT a BSL identifier character - EDT's lexer treats it as
        // invalid input and still tokenizes the identifier next to it. The prefilter must therefore
        // SPLIT there, so the real call is still found and the file still becomes a candidate.
        //
        // The two possible mistakes are not symmetric, and that asymmetry is the whole rule:
        // splitting too eagerly costs one wasted module parse, while joining too eagerly hides a
        // real call behind a token that matches nothing - a lost caller with no trace in the
        // report. This test pins the safe direction.
        String outsideBmp = new String(Character.toChars(0x10400));
        assertTrue("the call to Add next to an invalid character must still be found", //$NON-NLS-1$
            CandidateModules.mentionsAnyIdentifier(
                "X = " + outsideBmp + "Add(1);", names("add"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        // Ordinary whole-identifier behaviour is unaffected on either side of the split.
        assertFalse(CandidateModules.mentionsAnyIdentifier(
            "X = " + outsideBmp + "AddItem(1);", names("add"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    // ==================== case folding: ONE relation, not two ====================

    @Test
    public void testFoldCaseAgreesWithEqualsIgnoreCase()
    {
        // The batched search looks a target up in a hash map and then judges it with
        // equalsIgnoreCase. If the two relations disagree anywhere, the map never offers the
        // target to the predicate and the caller goes missing with nothing to show it was skipped.
        // Samples the scripts BSL is actually written in, plus a SUPPLEMENTARY-plane pair, which
        // is where a per-char fold and equalsIgnoreCase part company. No BSL identifier reaches
        // outside the BMP, so that pair is defensive rather than a real caller being rescued - it
        // just removes the need to argue about where the two relations diverge.
        String[][] equalPairs = {
            {"DoWork", "dowork"}, //$NON-NLS-1$ //$NON-NLS-2$
            {"DoWork", "DOWORK"}, //$NON-NLS-1$ //$NON-NLS-2$
            {"ПолучитьДанные", "получитьданные"}, //$NON-NLS-1$ ПолучитьДанные получитьданные
            {"Маркер", "МАРКЕР"}, //$NON-NLS-1$ Маркер МАРКЕР
            {"Работа_2", "работа_2"}, //$NON-NLS-1$ Работа_2 работа_2
            // Deseret capital vs small long I: one code point each, outside the BMP.
            {new String(Character.toChars(0x10400)), new String(Character.toChars(0x10428))},
        };
        for (String[] pair : equalPairs)
        {
            assertTrue("equalsIgnoreCase says these are the same identifier: " //$NON-NLS-1$
                + pair[0] + " / " + pair[1], pair[0].equalsIgnoreCase(pair[1])); //$NON-NLS-1$
            assertEquals("so foldCase must map them to the same key: " //$NON-NLS-1$
                + pair[0] + " / " + pair[1], //$NON-NLS-1$
                CandidateModules.foldCase(pair[0]),
                CandidateModules.foldCase(pair[1]));
        }

        // And the converse: genuinely different identifiers must NOT collide.
        assertFalse(CandidateModules.foldCase("Add") //$NON-NLS-1$
            .equals(CandidateModules.foldCase("AddItem"))); //$NON-NLS-1$
        assertFalse(CandidateModules.foldCase("Маркер") //$NON-NLS-1$ Маркер
            .equals(CandidateModules.foldCase("Marker"))); //$NON-NLS-1$
    }

    @Test
    public void testFoldCaseHandlesDegenerateInput()
    {
        assertEquals("", CandidateModules.foldCase("")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("_", CandidateModules.foldCase("_")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("123", CandidateModules.foldCase("123")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // ==================== length gate, ordered parallel prefilter, exactTotal ====================

    @Test
    public void testFoldingKeepsTheLengthOfEveryBmpIdentifierCharacter()
    {
        // The prefilter skips a token whose length no searched name has; that is only sound while
        // folding never changes the length of an identifier character.
        for (char c = 0; c < Character.MAX_VALUE; c++)
        {
            if (Character.isLetterOrDigit(c) || c == '_')
            {
                assertEquals("U+" + Integer.toHexString(c), 1, //$NON-NLS-1$
                    CandidateModules.foldCase(String.valueOf(c)).length());
            }
        }
    }

    @Test
    public void testLengthGateFindsNamesOfDifferentLengths()
    {
        String text = "A = Foo(1); B = LongerName(); C = Mid_1();"; //$NON-NLS-1$
        assertTrue(CandidateModules.mentionsAnyIdentifier(text, names("longername", "zz"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(CandidateModules.mentionsAnyIdentifier(text, names("qqqqqqqqqqqq", "foo"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(CandidateModules.mentionsAnyIdentifier(text, names("mid_1"))); //$NON-NLS-1$
        assertFalse(CandidateModules.mentionsAnyIdentifier(text, names("longname", "fo", "mid_12"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testPrefilterKeepsInputOrderOnAPool()
    {
        java.util.List<Integer> files = new java.util.ArrayList<>();
        for (int i = 0; i < 1000; i++)
        {
            files.add(i);
        }
        byte[] verdicts = CandidateModules.prefilterInOrder(files,
            i -> i % 7 == 0 ? null : (i % 3 == 0 ? "Call(" + i + ");" : "Other();"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            text -> text.startsWith("Call"), () -> false, 4); //$NON-NLS-1$
        assertEquals(files.size(), verdicts.length);
        for (int i = 0; i < verdicts.length; i++)
        {
            byte expected = i % 7 == 0 ? CandidateModules.PREFILTER_UNREADABLE
                : i % 3 == 0 ? CandidateModules.PREFILTER_MENTIONS
                : CandidateModules.PREFILTER_NO_MENTION;
            assertEquals("file " + i, expected, verdicts[i]); //$NON-NLS-1$
        }
    }

    @Test
    public void testPrefilterMarksFilesTheBudgetReachedFirst()
    {
        java.util.List<Integer> files = java.util.stream.IntStream.range(0, 200).boxed().toList();
        java.util.concurrent.atomic.AtomicInteger checks = new java.util.concurrent.atomic.AtomicInteger();
        byte[] verdicts = CandidateModules.prefilterInOrder(files, i -> "Call();", //$NON-NLS-1$
            text -> true, () -> checks.incrementAndGet() > 50, 1);
        for (int i = 0; i < verdicts.length; i++)
        {
            assertEquals("file " + i, i < 50 ? CandidateModules.PREFILTER_MENTIONS //$NON-NLS-1$
                : CandidateModules.PREFILTER_NOT_EXAMINED, verdicts[i]);
        }
    }

    @Test
    public void testPrefilterOnAPoolKeepsTheExaminedFilesAPrefixWhenTheBudgetRunsOut()
    {
        // File 64 (batch 1, another thread) waits until file 0 is inside its read, then ends the budget;
        // file 0 stays in its read until file 64 is read. So batch 1 has a verdict while batch 0 stops at file 1.
        int later = 64;
        java.util.List<Integer> files = java.util.stream.IntStream.range(0, 200).boxed().toList();
        java.util.concurrent.CountDownLatch firstEntered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch laterRead = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean expired = new java.util.concurrent.atomic.AtomicBoolean();
        byte[] verdicts = CandidateModules.prefilterInOrder(files, i -> {
            if (i == 0)
            {
                firstEntered.countDown();
                try
                {
                    assertTrue("file 64 read on another thread", //$NON-NLS-1$
                        laterRead.await(10, java.util.concurrent.TimeUnit.SECONDS));
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
            }
            else if (i == later)
            {
                try
                {
                    assertTrue("file 0 entered its read", //$NON-NLS-1$
                        firstEntered.await(10, java.util.concurrent.TimeUnit.SECONDS));
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
                expired.set(true);
                laterRead.countDown();
            }
            return "Call();"; //$NON-NLS-1$
        }, text -> true, expired::get, 4);
        assertEquals(CandidateModules.PREFILTER_MENTIONS, verdicts[0]);
        for (int i = 1; i < verdicts.length; i++)
        {
            assertEquals("file " + i, CandidateModules.PREFILTER_NOT_EXAMINED, verdicts[i]); //$NON-NLS-1$
        }
    }

    @Test
    public void testPrefilterPropagatesAReaderFailure()
    {
        java.util.List<Integer> files = java.util.stream.IntStream.range(0, 300).boxed().toList();
        IllegalStateException failure = new IllegalStateException("context restart"); //$NON-NLS-1$
        IllegalStateException thrown = org.junit.Assert.assertThrows(IllegalStateException.class,
            () -> CandidateModules.prefilterInOrder(files, i -> {
                if (i == 150)
                {
                    throw failure;
                }
                return "x"; //$NON-NLS-1$
            }, text -> false, () -> false, 3));
        org.junit.Assert.assertSame(failure, thrown);
    }

    @Test
    public void testPrefilterReportsTheReaderFailureNotTheCancellationItsStopCausesInAnEarlierRead()
    {
        java.util.List<Integer> files = java.util.stream.IntStream.range(0, 3 * 64).boxed().toList();
        IllegalStateException failure = new IllegalStateException("context restart"); //$NON-NLS-1$
        java.util.concurrent.CountDownLatch heldStarted = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch runningStarted = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<Thread> failed = new java.util.concurrent.atomic.AtomicReference<>();
        IllegalStateException thrown = org.junit.Assert.assertThrows(IllegalStateException.class,
            () -> CandidateModules.prefilterInOrder(files, i -> {
                if (i == 5)
                {
                    // Held until the failed thread is idle, its failure recorded: the read after this one does not start.
                    heldStarted.countDown();
                    awaitTestCondition(() -> failed.get() != null && (failed.get().getState() == Thread.State.WAITING
                        || failed.get().getState() == Thread.State.TIMED_WAITING
                        || failed.get().getState() == Thread.State.TERMINATED));
                }
                if (i == 64 + 5)
                {
                    // A read the stop interrupts fails the way readCandidateText's catch fails it.
                    runningStarted.countDown();
                    awaitTestCondition(() -> Thread.currentThread().isInterrupted());
                    CandidateModules.rethrowIfContextRestart(
                        new java.nio.channels.ClosedByInterruptException(), "P"); //$NON-NLS-1$
                }
                if (i == 2 * 64 + 5)
                {
                    // The reads before the held one must have started before the failure, or they would not.
                    awaitTestCondition(() -> heldStarted.getCount() == 0 && runningStarted.getCount() == 0);
                    failed.set(Thread.currentThread());
                    throw failure;
                }
                return "x"; //$NON-NLS-1$
            }, text -> false, () -> false, 3));
        org.junit.Assert.assertSame(failure, thrown);
    }

    @Test
    public void testPrefilterClassifiesAReadFailureOnThePoolWithTheCallersReadScope() throws Exception
    {
        var pluginField = com.ditrix.edt.mcp.server.Activator.class.getDeclaredField("plugin"); //$NON-NLS-1$
        pluginField.setAccessible(true);
        Object savedPlugin = pluginField.get(null);
        try (var journal = new com.ditrix.edt.mcp.server.utils.ProjectRestartEvidence())
        {
            var activator = org.mockito.Mockito.mock(com.ditrix.edt.mcp.server.Activator.class);
            org.mockito.Mockito.when(activator.getProjectRestartEvidence()).thenReturn(journal);
            pluginField.set(null, activator);
            journal.record(com.ditrix.edt.mcp.server.utils.RestartEvidenceTestSupport.context("Base"), //$NON-NLS-1$
                com._1c.g5.v8.dt.lifecycle.ServiceState.STARTED);
            NullPointerException failure = new NullPointerException();
            failure.setStackTrace(new StackTraceElement[0]);
            java.util.List<Integer> files = java.util.stream.IntStream.range(0, 10).boxed().toList();
            // A file of the extension fails as a restart of its base does, the way readCandidateText's catch sees it.
            java.util.function.Function<Integer, String> reader = i -> {
                if (i == 5)
                {
                    CandidateModules.rethrowIfContextRestart(failure, "Ext"); //$NON-NLS-1$
                    return null;
                }
                return "x"; //$NON-NLS-1$
            };

            byte[] unscoped = CandidateModules.prefilterInOrder(files, reader, text -> false,
                () -> false, 2);
            assertEquals("outside a read scope only the file's own project counts", //$NON-NLS-1$
                CandidateModules.PREFILTER_UNREADABLE, unscoped[5]);
            NullPointerException thrown = org.junit.Assert.assertThrows(NullPointerException.class,
                () -> com.ditrix.edt.mcp.server.utils.ProjectRestartEvidence.withReadScope("Ext", "Base", //$NON-NLS-1$ //$NON-NLS-2$
                    () -> CandidateModules.prefilterInOrder(files, reader, text -> false, () -> false, 2)));
            org.junit.Assert.assertSame("the pool thread sees the caller's scope, base included", failure, thrown); //$NON-NLS-1$
        }
        finally
        {
            pluginField.set(null, savedPlugin);
        }
    }

    /** Spins until {@code condition} holds; the ceiling is reached only when the code under test is broken. */
    private static void awaitTestCondition(java.util.function.BooleanSupplier condition)
    {
        long ceiling = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean())
        {
            if (System.nanoTime() - ceiling > 0)
            {
                throw new AssertionError("the awaited state was never reached"); //$NON-NLS-1$
            }
            Thread.onSpinWait();
        }
    }

    @Test
    public void testPrefilterOfAnInterruptedCallerReadsNoFile()
    {
        java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();
        Thread.currentThread().interrupt();
        try
        {
            org.junit.Assert.assertThrows(org.eclipse.core.runtime.OperationCanceledException.class,
                () -> CandidateModules.prefilterInOrder(java.util.stream.IntStream.range(0, 300).boxed()
                    .toList(), i -> {
                        reads.incrementAndGet();
                        return "Call();"; //$NON-NLS-1$
                    }, text -> true, () -> false, 3));
            assertTrue("the interrupt is kept", Thread.currentThread().isInterrupted()); //$NON-NLS-1$
        }
        finally
        {
            Thread.interrupted();
        }
        assertEquals(0, reads.get());
    }

    @Test
    public void testPrefilterIsCancelledByAnInterruptWhileItReads()
    {
        Thread caller = Thread.currentThread();
        try
        {
            org.junit.Assert.assertThrows(org.eclipse.core.runtime.OperationCanceledException.class,
                () -> CandidateModules.prefilterInOrder(java.util.stream.IntStream.range(0, 300).boxed()
                    .toList(), i -> {
                        if (i == 100)
                        {
                            caller.interrupt();
                        }
                        return "Call();"; //$NON-NLS-1$
                    }, text -> true, () -> false, 3));
            assertTrue("the interrupt is kept", Thread.currentThread().isInterrupted()); //$NON-NLS-1$
        }
        finally
        {
            Thread.interrupted();
        }
    }

    @Test
    public void testExactTotalIsRefusedWhereNoExactTotalExists()
    {
        for (String[] args : new String[][] { { "callers", "2" }, { "callees", "1" }, { "outgoing", "1" } }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        {
            Map<String, String> params = new HashMap<>();
            params.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("fqn", "CommonModule.Foo"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("methodName", "Bar"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("direction", args[0]); //$NON-NLS-1$
            params.put("depth", args[1]); //$NON-NLS-1$
            params.put("exactTotal", "true"); //$NON-NLS-1$ //$NON-NLS-2$
            String result = new GetMethodCallHierarchyTool().execute(params);
            assertTrue(args[0] + ": " + result, result.contains("exactTotal=true applies to direction 'callers'")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void testSchemaDeclaresExactTotal()
    {
        String schema = new GetMethodCallHierarchyTool().getInputSchema();
        assertTrue(schema.contains("\"exactTotal\"")); //$NON-NLS-1$
        assertTrue(schema.contains("at least N")); //$NON-NLS-1$
    }

    /** The fixture module's method, which the other fixture module and a third one call. */
    private static final String MARKER = "\u041c\u0430\u0440\u043a\u0435\u0440"; //$NON-NLS-1$

    /**
     * Asks for the callers of {@code CommonModule.EnglishName :: Marker} with limit 1. The
     * walk meets the root module, then two modules with two calls each.
     *
     * @param exactTotal the value of the parameter
     * @param listingDepths receives the BM read depth at every listing of the request's resource set
     * @return the answer
     */
    private static String callersWithLimitOne(String exactTotal, java.util.List<Integer> listingDepths)
        throws Exception
    {
        return callersWithLimitOne(exactTotal, listingDepths, null);
    }

    /**
     * As {@link #callersWithLimitOne(String, java.util.List)}; with {@code windowed} non-null, the
     * call runs in the windowed host and the fixture's on-caller check is handed to it.
     */
    private static String callersWithLimitOne(String exactTotal, java.util.List<Integer> listingDepths,
        java.util.function.Consumer<HeadlessReadFixture> windowed) throws Exception
    {
        try (HeadlessReadFixture fixture = new HeadlessReadFixture())
        {
            var third = fixture.project().getFolder("src/CommonModules/Third"); //$NON-NLS-1$
            third.create(true, true, null);
            third.getFile("Module.bsl").create(new java.io.ByteArrayInputStream( //$NON-NLS-1$
                ("EnglishName." + MARKER + "();\n").getBytes(java.nio.charset.StandardCharsets.UTF_8)), true, null); //$NON-NLS-1$ //$NON-NLS-2$
            boolean[] armed = { false };
            var resources = new org.eclipse.emf.ecore.resource.impl.ResourceSetImpl()
            {
                @Override
                public org.eclipse.emf.common.util.EList<org.eclipse.emf.ecore.resource.Resource> getResources()
                {
                    if (armed[0])
                    {
                        listingDepths.add(fixture.depth);
                    }
                    return super.getResources();
                }
            };
            var root = BslFactory.eINSTANCE.createModule();
            var method = BslFactory.eINSTANCE.createFunction();
            method.setName(MARKER);
            method.setExport(true);
            root.getMethods().add(method);
            addModule(resources, fixture.name(), "EnglishName", root); //$NON-NLS-1$
            for (String caller : java.util.List.of("Third", "\u041a\u043e\u0434")) //$NON-NLS-1$ //$NON-NLS-2$
            {
                var module = com.ditrix.edt.mcp.server.utils.BslCallTargetResolverTest.moduleWithCall(
                    com.ditrix.edt.mcp.server.utils.BslCallTargetResolverTest.variableCall("EnglishName", MARKER)); //$NON-NLS-1$
                var statement = BslFactory.eINSTANCE.createSimpleStatement();
                statement.setLeft(com.ditrix.edt.mcp.server.utils.BslCallTargetResolverTest.variableCall(
                    "EnglishName", MARKER)); //$NON-NLS-1$
                module.getMethods().get(0).getStatements().add(statement);
                addModule(resources, fixture.name(), caller, module);
            }
            var tool = new GetMethodCallHierarchyTool((project, path) -> root,
                new com.ditrix.edt.mcp.server.utils.BslCallTargetResolver((access, expired) -> java.util.List.of()));
            armed[0] = true;
            Map<String, String> request = Map.of("fqn", "CommonModule.EnglishName", //$NON-NLS-1$ //$NON-NLS-2$
                "methodName", MARKER, "limit", "1", "exactTotal", exactTotal); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            if (windowed == null)
            {
                return fixture.call(tool, request);
            }
            String result = fixture.callWindowed(tool, request);
            windowed.accept(fixture);
            return result;
        }
    }

    private static void addModule(org.eclipse.emf.ecore.resource.ResourceSet resources, String project, String module,
        com._1c.g5.v8.dt.bsl.model.Module content)
    {
        var resource = content.eResource() != null ? content.eResource()
            : new org.eclipse.emf.ecore.resource.impl.ResourceImpl();
        resource.setURI(org.eclipse.emf.common.util.URI.createPlatformResourceURI(
            project + "/src/CommonModules/" + module + "/Module.bsl", true)); //$NON-NLS-1$ //$NON-NLS-2$
        if (content.eResource() == null)
        {
            resource.getContents().add(content);
        }
        resources.getResources().add(resource);
    }

    @Test
    public void testExactTotalFromTheRequestDecidesWhetherTheCallersWalkStopsAtTheLimit() throws Exception
    {
        String stopped = callersWithLimitOne("false", new java.util.ArrayList<>()); //$NON-NLS-1$
        assertTrue(stopped, stopped.contains("**Total references found:** at least 2 ")); //$NON-NLS-1$
        String exact = callersWithLimitOne("true", new java.util.ArrayList<>()); //$NON-NLS-1$
        assertTrue(exact, exact.contains("**Total references found:** 4")); //$NON-NLS-1$
        assertFalse(exact, exact.contains("at least")); //$NON-NLS-1$
    }

    @Test
    public void testTheRequestResourceSetIsListedOnlyInsideAModelRead() throws Exception
    {
        java.util.List<Integer> depths = new java.util.ArrayList<>();
        String result = callersWithLimitOne("true", depths); //$NON-NLS-1$
        assertTrue(result, result.contains("**Total references found:** 4")); //$NON-NLS-1$
        assertFalse(depths.isEmpty());
        assertFalse("listed outside a BM read: " + depths, depths.contains(0)); //$NON-NLS-1$
    }

    @Test
    public void testWindowedCallersWalkParsesEveryChunkOnTheCallingThreadInsideABmRead() throws Exception
    {
        java.util.List<Integer> depths = new java.util.ArrayList<>();
        String headless = callersWithLimitOne("true", new java.util.ArrayList<>()); //$NON-NLS-1$
        String windowed = callersWithLimitOne("true", depths, //$NON-NLS-1$
            fixture -> fixture.assertWindowedReadsStayedOnCaller(false));
        assertEquals(headless, windowed);
        assertFalse(depths.isEmpty());
        assertFalse("listed outside a BM read: " + depths, depths.contains(0)); //$NON-NLS-1$
    }

    @Test
    public void testWindowedOutgoingAndCalleesReadOnTheCallingThreadInsideABmRead() throws Exception
    {
        try (HeadlessReadFixture fixture = new HeadlessReadFixture())
        {
            var module = BslFactory.eINSTANCE.createModule();
            var method = BslFactory.eINSTANCE.createProcedure();
            method.setName(MARKER);
            module.getMethods().add(method);
            var tool = new GetMethodCallHierarchyTool((project, path) -> module);
            for (String direction : new String[] { "outgoing", "callees" }) //$NON-NLS-1$ //$NON-NLS-2$
            {
                String result = fixture.callWindowed(tool, Map.of("fqn", "CommonModule.EnglishName", //$NON-NLS-1$ //$NON-NLS-2$
                    "methodName", MARKER, "direction", direction)); //$NON-NLS-1$ //$NON-NLS-2$
                assertFalse(result, result.contains("\"success\":false")); //$NON-NLS-1$
                fixture.assertWindowedReadsStayedOnCaller(false);
            }
        }
    }

    // ========== Extension interception footer ==========

    private static final String INTERCEPTS_FOOTER =
        "\n> **Extension interception** \u2014 `ext_CalcPrice` intercepts core method `CalcPrice` via `&Around`\n"; //$NON-NLS-1$

    private static final String INTERCEPTED_FOOTER =
        "\n> **Intercepted by extension** `Ext`: `ext_CalcPrice` via `&Around`\n"; //$NON-NLS-1$

    /** A footer reader that answers {@code footer} for {@code target} only and records the BM read depth of each call. */
    private static java.util.function.BiFunction<com._1c.g5.v8.dt.bsl.model.Module, com._1c.g5.v8.dt.bsl.model.Method,
        String> footerFor(com._1c.g5.v8.dt.bsl.model.Method target, String footer, HeadlessReadFixture fixture,
            java.util.List<Integer> depths)
    {
        return (module, method) -> {
            depths.add(fixture.depth);
            return method == target ? footer : null;
        };
    }

    @Test
    public void testCalleesAndScopedOutgoingEndWithTheMethodsInterceptionFooter() throws Exception
    {
        try (HeadlessReadFixture fixture = new HeadlessReadFixture())
        {
            var module = BslFactory.eINSTANCE.createModule();
            var method = BslFactory.eINSTANCE.createProcedure();
            method.setName("ext_CalcPrice"); //$NON-NLS-1$
            module.getMethods().add(method);
            java.util.List<Integer> depths = new java.util.ArrayList<>();
            var tool = new GetMethodCallHierarchyTool((project, path) -> module, new BslCallTargetResolver(),
                footerFor(method, INTERCEPTS_FOOTER, fixture, depths));
            for (String direction : new String[] { "callees", "outgoing" }) //$NON-NLS-1$ //$NON-NLS-2$
            {
                String result = fixture.call(tool, Map.of("fqn", "CommonModule.EnglishName", //$NON-NLS-1$ //$NON-NLS-2$
                    "methodName", "ext_CalcPrice", "direction", direction)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                assertTrue(direction + ": " + result, result.endsWith(INTERCEPTS_FOOTER));
            }
            String moduleWide = fixture.call(tool, Map.of("fqn", "CommonModule.EnglishName", //$NON-NLS-1$ //$NON-NLS-2$
                "direction", "outgoing")); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(moduleWide, moduleWide.contains("Extension interception")); //$NON-NLS-1$
            assertEquals("the module-wide outgoing scope asks for no footer", 2, depths.size()); //$NON-NLS-1$
            assertFalse("the footer was read outside a BM read: " + depths, depths.contains(0)); //$NON-NLS-1$
        }
    }

    @Test
    public void testCalleesWithoutInterceptionHaveNoFooter() throws Exception
    {
        try (HeadlessReadFixture fixture = new HeadlessReadFixture())
        {
            var module = BslFactory.eINSTANCE.createModule();
            var method = BslFactory.eINSTANCE.createProcedure();
            method.setName("CalcPrice"); //$NON-NLS-1$
            module.getMethods().add(method);
            var tool = new GetMethodCallHierarchyTool((project, path) -> module, new BslCallTargetResolver(),
                (m, target) -> null);
            String result = fixture.call(tool, Map.of("fqn", "CommonModule.EnglishName", //$NON-NLS-1$ //$NON-NLS-2$
                "methodName", "CalcPrice", "direction", "callees")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            assertTrue(result, result.endsWith("No calls found in this method.\n")); //$NON-NLS-1$
            assertFalse(result, result.contains("> **")); //$NON-NLS-1$
        }
    }

    @Test
    public void testCallersAtEveryDepthEndWithTheBaseMethodsInterceptionFooter() throws Exception
    {
        for (String depth : new String[] { "1", "2" }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            try (HeadlessReadFixture fixture = new HeadlessReadFixture())
            {
                var resources = new org.eclipse.emf.ecore.resource.impl.ResourceSetImpl();
                var root = BslFactory.eINSTANCE.createModule();
                var method = BslFactory.eINSTANCE.createFunction();
                method.setName("CalcPrice"); //$NON-NLS-1$
                method.setExport(true);
                root.getMethods().add(method);
                addModule(resources, fixture.name(), "EnglishName", root); //$NON-NLS-1$
                java.util.List<Integer> depths = new java.util.ArrayList<>();
                var tool = new GetMethodCallHierarchyTool((project, path) -> root,
                    new BslCallTargetResolver((access, expired) -> java.util.List.of()),
                    footerFor(method, INTERCEPTED_FOOTER, fixture, depths));
                String result = fixture.call(tool, Map.of("fqn", "CommonModule.EnglishName", //$NON-NLS-1$ //$NON-NLS-2$
                    "methodName", "CalcPrice", "depth", depth)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                assertTrue("depth " + depth + ": " + result, result.endsWith(INTERCEPTED_FOOTER)); //$NON-NLS-1$ //$NON-NLS-2$
                assertEquals("the root asks for the footer once", 1, depths.size()); //$NON-NLS-1$
                assertFalse("the footer was read outside a BM read: " + depths, depths.contains(0)); //$NON-NLS-1$
            }
        }
    }

    // ==================== helpers ====================

    /**
     * Builds the name set the prefilter takes, folded exactly the way the production caller folds
     * it. Building it with a different folding would test a set the tool never actually passes.
     *
     * @param values the identifiers to look for, in any case
     * @return the folded set
     */
    private static java.util.Set<String> names(String... values)
    {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (String v : values)
        {
            out.add(CandidateModules.foldCase(v));
        }
        return out;
    }


    /**
     * Extracts the {@code "required":[...]} array literal from a built JSON schema so a
     * test can assert membership of that specific array (not the whole schema, where an
     * optional-but-declared property name also appears under {@code "properties"}).
     *
     * @param schema the JSON schema string
     * @return the text between the {@code required} array's brackets, or {@code null} when absent
     */
    private static String extractRequiredArray(String schema)
    {
        int key = schema.indexOf("\"required\""); //$NON-NLS-1$
        if (key < 0)
        {
            return null;
        }
        int open = schema.indexOf('[', key);
        int close = schema.indexOf(']', open);
        if (open < 0 || close < 0)
        {
            return null;
        }
        return schema.substring(open, close + 1);
    }

    /**
     * Runs a supplier that may touch the live workbench, swallowing the class of failures
     * that only happen headlessly (no {@code PlatformUI} workbench / no injector). The
     * outgoing-mode test only cares that argument validation ran to completion without the
     * methodName guard firing; any downstream live-model failure is not this test's concern.
     *
     * @param call the tool invocation to run
     * @return the tool result, or {@code null} when a headless-only failure was thrown
     */
    private static String runWithoutLiveModel(java.util.function.Supplier<String> call)
    {
        try
        {
            return call.get();
        }
        catch (Exception | LinkageError e)
        {
            // No live workbench in this headless test - the argument-validation branch we
            // care about already ran (and returned an error string if it fired) before any
            // PlatformUI access, so a thrown workbench failure just means we got past it.
            return null;
        }
    }

    @Test
    public void testUnknownProjectStillReportsNotFoundThroughReadDispatch() throws Exception
    {
        try (HeadlessReadFixture fixture = new HeadlessReadFixture())
        {
            String result = new GetMethodCallHierarchyTool().execute(Map.of("projectName", "NoSuchProject_zz",
                "fqn", "CommonModule.X", "direction", "outgoing"));
            assertTrue(result, result.contains("Project not found: NoSuchProject_zz"));
            assertTrue(result, result.contains("\"success\":false"));
        }
    }

    // ========== EDT context-restart retry (#1058) ==========

    /** A loader that fails with the restart NPE {@code failures} times, then answers a module. */
    private static java.util.function.BiFunction<org.eclipse.core.resources.IProject, String,
        com._1c.g5.v8.dt.bsl.model.Module> restartingLoader(int failures, int[] calls)
    {
        var module = BslFactory.eINSTANCE.createModule();
        var sibling = BslFactory.eINSTANCE.createProcedure();
        sibling.setName("AvailableSibling");
        module.getMethods().add(sibling);
        return (project, path) -> {
            if (++calls[0] <= failures)
            {
                throw HeadlessReadFixture.restartNpe();
            }
            return module;
        };
    }

    private static Map<String, String> missingMethodRequest(String depth)
    {
        return Map.of("fqn", "CommonModule.EnglishName", "direction", "callers",
            "methodName", "Missing", "depth", depth);
    }

    @Test
    public void testSingleHopRestartFailureIsRetriedOnce() throws Exception
    {
        try (HeadlessReadFixture fixture = new HeadlessReadFixture())
        {
            int[] calls = new int[1];
            var tool = new GetMethodCallHierarchyTool(restartingLoader(1, calls));
            String result = fixture.call(tool, missingMethodRequest("1"));
            assertEquals(2, calls[0]);
            assertFalse(result, result.contains("EDT was restarting"));
            assertTrue(result, result.contains("Available methods"));
        }
    }

    @Test
    public void testTransitiveRootRestartFailureIsRetriedOnce() throws Exception
    {
        try (HeadlessReadFixture fixture = new HeadlessReadFixture())
        {
            int[] calls = new int[1];
            var tool = new GetMethodCallHierarchyTool(restartingLoader(1, calls));
            String result = fixture.call(tool, missingMethodRequest("3"));
            assertEquals(2, calls[0]);
            assertFalse(result, result.contains("EDT was restarting"));
            assertTrue(result, result.contains("Available methods"));
        }
    }

    @Test
    public void testTransitiveRootRepeatedRestartFailureAnswersRetryableError() throws Exception
    {
        try (HeadlessReadFixture fixture = new HeadlessReadFixture())
        {
            int[] calls = new int[1];
            var tool = new GetMethodCallHierarchyTool(restartingLoader(2, calls));
            String result = fixture.call(tool, missingMethodRequest("3"));
            assertEquals(2, calls[0]);
            assertTrue(result, result.contains(
                "EDT was restarting the context of project '" + fixture.name() + "'"));
            assertTrue(result, result.contains("\"success\":false"));
        }
    }

    @Test
    public void testTransitiveDeadlineIsCountedFromTheCallStart()
    {
        long started = 1_000L;
        long deadline = CallerExpansion.transitiveDeadlineNanos(started);

        assertEquals(started + CallerExpansion.TRANSITIVE_TIME_BUDGET_MS * 1_000_000L, deadline);
        // 12 s spent on a root retry are gone from the walk's share of the budget.
        long afterRetry = started + 12_000L * 1_000_000L;
        assertEquals(CallerExpansion.TRANSITIVE_TIME_BUDGET_MS - 12_000L,
            (deadline - afterRetry) / 1_000_000L);
    }

    @Test
    public void testEmptyIncompleteWalkIsNotReportedAsNoCallers()
    {
        String incomplete = CallerReport.emptyTransitiveCallersLine(false, "CommonModules/M/Module.bsl", "T"); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(incomplete, incomplete.startsWith("No static callers found.")); //$NON-NLS-1$
        assertTrue(incomplete, incomplete.contains("did not complete")); //$NON-NLS-1$
        assertTrue(incomplete, incomplete.contains("NOT evidence")); //$NON-NLS-1$
        assertFalse(incomplete, incomplete.contains("time limit")); //$NON-NLS-1$

        assertEquals(CallerReport.noStaticCallersLine("CommonModules/M/Module.bsl", "T"), //$NON-NLS-1$ //$NON-NLS-2$
            CallerReport.emptyTransitiveCallersLine(true, "CommonModules/M/Module.bsl", "T")); //$NON-NLS-1$ //$NON-NLS-2$
    }
    @Test
    public void testPartialResultCatchPropagatesStacklessFailureOnlyWithProjectEvidence() throws Exception
    {
        var pluginField = com.ditrix.edt.mcp.server.Activator.class.getDeclaredField("plugin"); //$NON-NLS-1$
        pluginField.setAccessible(true);
        Object savedPlugin = pluginField.get(null);
        try (var journal = new com.ditrix.edt.mcp.server.utils.ProjectRestartEvidence())
        {
            var activator = org.mockito.Mockito.mock(com.ditrix.edt.mcp.server.Activator.class);
            org.mockito.Mockito.when(activator.getProjectRestartEvidence()).thenReturn(journal);
            pluginField.set(null, activator);
            var context = com.ditrix.edt.mcp.server.utils.RestartEvidenceTestSupport.context("Base"); //$NON-NLS-1$
            journal.record(context, com._1c.g5.v8.dt.lifecycle.ServiceState.STARTED);
            NullPointerException failure = new NullPointerException();
            failure.setStackTrace(new StackTraceElement[0]);
            try
            {
                CandidateModules.rethrowIfContextRestart(failure, "Base"); //$NON-NLS-1$
                org.junit.Assert.fail("must reach the dispatcher instead of a partial result"); //$NON-NLS-1$
            }
            catch (NullPointerException thrown)
            {
                org.junit.Assert.assertSame(failure, thrown);
            }
            CandidateModules.rethrowIfContextRestart(failure, "Other"); //$NON-NLS-1$
            CandidateModules.rethrowIfContextRestart(new NullPointerException(), "Base"); //$NON-NLS-1$
        }
        finally
        {
            pluginField.set(null, savedPlugin);
        }
    }

    @Test
    public void failedOutgoingWalkNeverClaimsAnEmptyOrCompleteResult() throws Exception
    {
        try (HeadlessReadFixture fixture = new HeadlessReadFixture())
        {
            var module = org.mockito.Mockito.mock(com._1c.g5.v8.dt.bsl.model.Module.class);
            var failure = new IllegalStateException("private detail");
            org.mockito.Mockito.when(module.eAllContents()).thenThrow(failure);
            String answer = outgoingWithWarning(fixture, module, "CommonModule.EnglishName", failure);
            assertTrue(answer, answer.contains("**Complete:** no - outgoing scan stopped (IllegalStateException)."));
            assertTrue(answer, answer.contains("**Distinct targets seen:** 0"));
            assertFalse(answer, answer.contains("No outgoing calls found"));
            assertFalse(answer, answer.contains("Total distinct targets"));
            assertFalse(answer, answer.contains("private detail"));
        }
    }

    @Test
    public void outgoingWalkKeepsTheTargetBeforeTheFailure() throws Exception
    {
        try (HeadlessReadFixture fixture = new HeadlessReadFixture())
        {
            var module = org.mockito.Mockito.mock(com._1c.g5.v8.dt.bsl.model.Module.class);
            var call = BslFactory.eINSTANCE.createInvocation();
            var access = BslFactory.eINSTANCE.createStaticFeatureAccess();
            access.setName("Calculate");
            call.setMethodAccess(access);
            @SuppressWarnings("unchecked")
            org.eclipse.emf.common.util.TreeIterator<org.eclipse.emf.ecore.EObject> walk =
                org.mockito.Mockito.mock(org.eclipse.emf.common.util.TreeIterator.class);
            org.mockito.Mockito.when(module.eAllContents()).thenReturn(walk);
            var failure = new IllegalStateException("private detail");
            org.mockito.Mockito.when(walk.hasNext()).thenReturn(true).thenThrow(failure);
            org.mockito.Mockito.when(walk.next()).thenReturn(call);
            String answer = outgoingWithWarning(fixture, module, "ОбщийМодуль.Код", failure);
            assertTrue(answer, answer.contains("**Complete:** no"));
            assertTrue(answer, answer.contains("**Distinct targets seen:** 1"));
            assertTrue(answer, answer.contains("| (local) | Calculate | 1 |"));
            assertFalse(answer.contains("Total distinct targets"));
        }
    }

    private static String outgoingWithWarning(HeadlessReadFixture fixture, com._1c.g5.v8.dt.bsl.model.Module module,
        String fqn, Exception failure) throws Exception
    {
        var recorded = new java.util.ArrayList<IStatus>();
        var log = Platform.getLog(FrameworkUtil.getBundle(OutgoingCalls.class));
        ILogListener listener = (status, plugin) -> {
            if (status.getException() == failure) recorded.add(status);
        };
        log.addLogListener(listener);
        try
        {
            String answer = fixture.callWindowed(new GetMethodCallHierarchyTool((project, path) -> module),
                Map.of("direction", "outgoing", "fqn", fqn));
            assertFalse(answer, answer.contains("private detail"));
            assertEquals("the partial answer must have exactly one matching diagnostic", 1, recorded.size());
            IStatus warning = recorded.get(0);
            assertEquals(IStatus.WARNING, warning.getSeverity());
            assertEquals("Outgoing call scan stopped in " + fixture.name() + " at CommonModule."
                + fqn.substring(fqn.indexOf('.') + 1) + " Module", warning.getMessage());
            org.junit.Assert.assertSame(failure, warning.getException());
            assertTrue(warning.getException().getStackTrace().length > 0);
            return answer;
        }
        finally
        {
            log.removeLogListener(listener);
        }
    }
}
