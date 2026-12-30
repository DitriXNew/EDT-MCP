/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyZeroInteractions;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.junit.Test;
import org.mockito.stubbing.Answer;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.validation.marker.IMarkerManager;
import com._1c.g5.v8.dt.validation.marker.Marker;
import com._1c.g5.v8.dt.validation.marker.MarkerIndex;
import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.tools.impl.ApplyQuickFixTool.MarkerMatch;
import com.ditrix.edt.mcp.server.tools.impl.ApplyQuickFixTool.SelectorArgument;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.BslModuleText;
import com.ditrix.edt.mcp.server.utils.BuildUtils.DiskExportState;
import com.ditrix.edt.mcp.server.utils.MarkerIndexFixture;
import com.ditrix.edt.mcp.server.utils.SearchFixtureProject;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.e1c.g5.v8.dt.check.qfix.FixProcessHandle;
import com.e1c.g5.v8.dt.check.qfix.FixVariantDescriptor;
import com.e1c.g5.v8.dt.check.qfix.IFixManager;
import com.e1c.g5.v8.dt.check.qfix.IFixVariant;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Quick-fix selection, verified edits and the export barrier with EDT's fix manager substituted. */
public class ApplyQuickFixToolTest
{
    @Test
    public void testNameConstant()
    {
        assertEquals("apply_quick_fix", new ApplyQuickFixTool().getName()); //$NON-NLS-1$
        assertEquals(ApplyQuickFixTool.NAME, new ApplyQuickFixTool().getName());
    }

    @Test
    public void testResponseType()
    {
        assertEquals(ResponseType.JSON, new ApplyQuickFixTool().getResponseType());
    }

    @Test
    public void testDescriptionPointsToGuide()
    {
        String desc = new ApplyQuickFixTool().getDescription();
        assertNotNull(desc);
        assertFalse(desc.isEmpty());
        assertTrue("description should point to get_tool_guide", //$NON-NLS-1$
            desc.contains("get_tool_guide('apply_quick_fix')")); //$NON-NLS-1$
    }

    @Test
    public void testInputSchemaContainsAllParameters()
    {
        String schema = new ApplyQuickFixTool().getInputSchema();
        assertNotNull(schema);
        assertTrue(schema.contains("\"projectName\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"checkId\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"fqn\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"moduleType\"")); //$NON-NLS-1$
        assertFalse(schema.contains("\"modulePath\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"line\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"index\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"variant\"")); //$NON-NLS-1$
    }

    @Test
    public void testRequiredParameters()
    {
        String schema = new ApplyQuickFixTool().getInputSchema();
        int requiredIdx = schema.indexOf("\"required\""); //$NON-NLS-1$
        assertTrue("schema must declare a required array", requiredIdx >= 0); //$NON-NLS-1$
        String tail = schema.substring(requiredIdx);
        assertTrue("projectName must be required", tail.contains("\"projectName\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("checkId must be required", tail.contains("\"checkId\"")); //$NON-NLS-1$ //$NON-NLS-2$
        // fqn/moduleType/line/index/variant are optional locator-narrowing / disambiguation params.
        assertFalse("fqn must NOT be required", tail.contains("\"fqn\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("variant must NOT be required", tail.contains("\"variant\"")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testOutputSchemaDeclaresResultKeys()
    {
        String schema = new ApplyQuickFixTool().getOutputSchema();
        assertNotNull(schema);
        var output = JsonParser.parseString(schema).getAsJsonObject();
        var verified = output.getAsJsonObject("properties").getAsJsonObject("verified");
        assertNotNull("verified must be declared", verified);
        assertEquals("boolean", verified.get("type").getAsString());
        // An error answer carries no verified, so only success is required.
        assertFalse(output.getAsJsonArray("required").contains(new com.google.gson.JsonPrimitive("verified")));
        assertTrue(schema.contains("\"success\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"checkId\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"fqn\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"moduleType\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"outsideMetadata\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"object\"")); //$NON-NLS-1$
        assertFalse(schema.contains("\"location\"")); //$NON-NLS-1$
        assertFalse(schema.contains("\"modulePath\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"appliedVariant\"")); //$NON-NLS-1$
    }

    // ---- chooseIndex: pure marker-index / fix-variant selection decision -----------------------

    @Test
    public void testChooseIndexNoSelectorSingleCandidateAutoSelects()
    {
        assertEquals(0, ApplyQuickFixTool.chooseIndex(1, -1));
    }

    @Test
    public void testChooseIndexNoSelectorMultipleCandidatesIsAmbiguous()
    {
        assertEquals(-1, ApplyQuickFixTool.chooseIndex(3, -1));
    }

    @Test
    public void testChooseIndexValidSelectorInRange()
    {
        assertEquals(0, ApplyQuickFixTool.chooseIndex(3, 1));
        assertEquals(2, ApplyQuickFixTool.chooseIndex(3, 3));
    }

    @Test
    public void testChooseIndexSelectorOutOfRangeIsRejected()
    {
        assertEquals(-1, ApplyQuickFixTool.chooseIndex(3, 4));
    }

    @Test
    public void testChooseIndexStaleSelectorAgainstSingleCandidateIsRejectedNotSilentlyResolved()
    {
        // The bug this guards: a selector left over from an earlier multi-candidate response (index=2,
        // say) must NOT be silently honored against a NOW-single candidate set - it must be rejected
        // as out of range, exactly like it would be against the original multi-candidate set.
        assertEquals(-1, ApplyQuickFixTool.chooseIndex(1, 2));
    }

    @Test
    public void testChooseIndexSelectorOfOneAgainstSingleCandidateIsAccepted()
    {
        // An explicit, IN-RANGE selector (1) against a single candidate is legitimate and must
        // still resolve - only an out-of-range selector is rejected.
        assertEquals(0, ApplyQuickFixTool.chooseIndex(1, 1));
    }

    // ---- extractSelectorArgument: presence-vs-default detection for index/variant/line ----------

    @Test
    public void testExtractSelectorArgumentOmittedYieldsNotGivenSentinel()
    {
        Map<String, String> params = new HashMap<>();
        SelectorArgument result = ApplyQuickFixTool.extractSelectorArgument(params, "index"); //$NON-NLS-1$
        assertFalse("an omitted argument must not be rejected", result.isRejected()); //$NON-NLS-1$
        assertEquals(-1, result.value);
    }

    @Test
    public void testExtractSelectorArgumentBlankYieldsNotGivenSentinel()
    {
        Map<String, String> params = new HashMap<>();
        params.put("index", ""); //$NON-NLS-1$ //$NON-NLS-2$
        SelectorArgument result = ApplyQuickFixTool.extractSelectorArgument(params, "index"); //$NON-NLS-1$
        assertFalse("a blank argument must be treated as omitted, not rejected", result.isRejected()); //$NON-NLS-1$
        assertEquals(-1, result.value);
    }

    @Test
    public void testExtractSelectorArgumentValidValuePassesThrough()
    {
        Map<String, String> params = new HashMap<>();
        params.put("index", "2"); //$NON-NLS-1$ //$NON-NLS-2$
        SelectorArgument result = ApplyQuickFixTool.extractSelectorArgument(params, "index"); //$NON-NLS-1$
        assertFalse(result.isRejected());
        assertEquals(2, result.value);
    }

    @Test
    public void testExtractSelectorArgumentExplicitZeroIsRejectedNotDefaulted()
    {
        // The bug this guards: index=0 (or variant=0 / line=0) is invalid (1-based), but
        // JsonUtils.extractIntArgument has no way to tell "explicit 0" from "omitted" - both would
        // otherwise silently resolve to the same default. An explicit 0 must be REJECTED here.
        Map<String, String> params = new HashMap<>();
        params.put("index", "0"); //$NON-NLS-1$ //$NON-NLS-2$
        SelectorArgument result = ApplyQuickFixTool.extractSelectorArgument(params, "index"); //$NON-NLS-1$
        assertTrue("explicit index=0 must be rejected, not silently defaulted", result.isRejected()); //$NON-NLS-1$
        assertNotNull(result.rejection);
        assertTrue(result.rejection.contains("index")); //$NON-NLS-1$
    }

    @Test
    public void testExtractSelectorArgumentExplicitZeroRejectedForVariantAndLine()
    {
        Map<String, String> variantParams = new HashMap<>();
        variantParams.put("variant", "0"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(ApplyQuickFixTool.extractSelectorArgument(variantParams, "variant").isRejected()); //$NON-NLS-1$

        Map<String, String> lineParams = new HashMap<>();
        lineParams.put("line", "0"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(ApplyQuickFixTool.extractSelectorArgument(lineParams, "line").isRejected()); //$NON-NLS-1$
    }

    @Test
    public void testExtractSelectorArgumentExplicitNegativeIsRejected()
    {
        Map<String, String> params = new HashMap<>();
        params.put("index", "-3"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(ApplyQuickFixTool.extractSelectorArgument(params, "index").isRejected()); //$NON-NLS-1$
    }

    @Test
    public void testExtractSelectorArgumentNullParamsMapYieldsNotGivenSentinel()
    {
        SelectorArgument result = ApplyQuickFixTool.extractSelectorArgument(null, "index"); //$NON-NLS-1$
        assertFalse(result.isRejected());
        assertEquals(-1, result.value);
        assertNull(result.rejection);
    }

    // ---- MarkerMatch.DETERMINISTIC_ORDER: index stability across marker-stream encounter order ---

    @Test
    public void testDeterministicOrderIsSameRegardlessOfEncounterOrder()
    {
        // The bug this guards: IMarkerManager.markers() makes no ordering promise, so an index
        // chosen from one call's listing must still resolve to the same marker on the next call
        // even if the stream happens to enumerate the same set in a different order.
        MarkerMatch a = new MarkerMatch(null, "check-a", "Module1.bsl", 5, "first"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        MarkerMatch b = new MarkerMatch(null, "check-b", "Module1.bsl", 10, "second"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        MarkerMatch c = new MarkerMatch(null, "check-c", "Module2.bsl", 1, "third"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        List<MarkerMatch> encounterOrder1 = new ArrayList<>(List.of(c, a, b));
        List<MarkerMatch> encounterOrder2 = new ArrayList<>(List.of(b, c, a));
        encounterOrder1.sort(MarkerMatch.DETERMINISTIC_ORDER);
        encounterOrder2.sort(MarkerMatch.DETERMINISTIC_ORDER);

        List<String> sortedIds1 = idsOf(encounterOrder1);
        List<String> sortedIds2 = idsOf(encounterOrder2);
        assertEquals("two different stream encounter orders of the same set must sort identically", //$NON-NLS-1$
            sortedIds1, sortedIds2);
        assertEquals(List.of("check-a", "check-b", "check-c"), sortedIds1); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testDeterministicOrderSortsNullModulePathAndLineFirst()
    {
        MarkerMatch withModule = new MarkerMatch(null, "check-a", "Module1.bsl", 1, "msg"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        MarkerMatch metadataOnly = new MarkerMatch(null, "check-b", null, null, "msg"); //$NON-NLS-1$ //$NON-NLS-2$
        MarkerMatch noLine = new MarkerMatch(null, "check-c", "Module1.bsl", null, "msg"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        List<MarkerMatch> matches = new ArrayList<>(List.of(withModule, noLine, metadataOnly));
        matches.sort(MarkerMatch.DETERMINISTIC_ORDER);

        assertEquals(List.of("check-b", "check-c", "check-a"), idsOf(matches)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private static List<String> idsOf(List<MarkerMatch> matches)
    {
        List<String> ids = new ArrayList<>();
        for (MarkerMatch m : matches)
        {
            ids.add(m.checkId);
        }
        return ids;
    }

    // ---- location(): an object-level marker must still identify its target ---------------------

    @Test
    public void testLocationPrefersModulePositionWhenAvailable()
    {
        MarkerMatch m = new MarkerMatch(null, "check-a", "Catalogs/Products/ObjectModule.bsl", 12, "msg"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        m.objectPresentation = "Catalog.Products"; //$NON-NLS-1$
        assertEquals("a BSL-positioned marker keeps its module:line locator, named by the pair", //$NON-NLS-1$
            "Catalog.Products ObjectModule:12", m.location()); //$NON-NLS-1$
        assertEquals("Catalog.Products", m.module().fqn()); //$NON-NLS-1$
        assertEquals("ObjectModule", m.module().moduleType()); //$NON-NLS-1$

        MarkerMatch russian = new MarkerMatch(null, "check-a", //$NON-NLS-1$
            "CommonModules/\u0420\u0430\u0441\u0447\u0435\u0442/Module.bsl", null, "msg"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("CommonModule.\u0420\u0430\u0441\u0447\u0435\u0442 Module", russian.location()); //$NON-NLS-1$

        // A base form's module has no pair: it is named by its file, flagged outside metadata.
        MarkerMatch baseForm = new MarkerMatch(null, "check-a", "Catalogs/P/Forms/F/BaseForm/Module.bsl", 3, "msg"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(baseForm.module().outsideMetadata());
        assertNull(new MarkerMatch(null, "check-a", null, null, "msg").module()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testLocationFallsBackToObjectPresentationForAnObjectLevelMarker()
    {
        // The bug this guards: an object/metadata-level marker has NO modulePath/line, so location()
        // used to degrade straight to the check id - and two such markers of the same check then
        // printed as an identical choice in the "several markers match" listing, leaving index=N
        // pointing at a target the caller could not identify.
        MarkerMatch m = new MarkerMatch(null, "check-a", null, null, "msg"); //$NON-NLS-1$ //$NON-NLS-2$
        m.objectPresentation = "Catalog.Products"; //$NON-NLS-1$
        assertEquals("Catalog.Products", m.location()); //$NON-NLS-1$
    }

    @Test
    public void testLocationFallsBackToCheckIdWhenNothingElseResolved()
    {
        MarkerMatch m = new MarkerMatch(null, "check-a", null, null, "msg"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("check-a", m.location()); //$NON-NLS-1$
    }

    @Test
    public void testDeterministicOrderSeparatesObjectLevelMarkersByTheirTarget()
    {
        // Two object-level markers of the SAME check with the SAME message differ only by their
        // target object. Without objectPresentation in the comparator they would tie, and their
        // printed order - hence what index=N selects - would fall back to the marker stream's own
        // unspecified order.
        MarkerMatch b = new MarkerMatch(null, "check-a", null, null, "same message"); //$NON-NLS-1$ //$NON-NLS-2$
        b.objectPresentation = "Catalog.Beta"; //$NON-NLS-1$
        MarkerMatch a = new MarkerMatch(null, "check-a", null, null, "same message"); //$NON-NLS-1$ //$NON-NLS-2$
        a.objectPresentation = "Catalog.Alpha"; //$NON-NLS-1$

        List<MarkerMatch> order1 = new ArrayList<>(List.of(b, a));
        List<MarkerMatch> order2 = new ArrayList<>(List.of(a, b));
        order1.sort(MarkerMatch.DETERMINISTIC_ORDER);
        order2.sort(MarkerMatch.DETERMINISTIC_ORDER);

        assertEquals("Catalog.Alpha", order1.get(0).objectPresentation); //$NON-NLS-1$
        assertEquals("Catalog.Beta", order1.get(1).objectPresentation); //$NON-NLS-1$
        assertEquals("both encounter orders must sort identically", //$NON-NLS-1$
            order1.get(0).objectPresentation, order2.get(0).objectPresentation);
    }

    // ---- sortVariantsDeterministically: variant=N stability across getApplicableFixVariants() ----
    // encounter order (the class of hazard the DETERMINISTIC_ORDER tests above cover for markers) --

    @Test
    public void testSortVariantsDeterministicallyIsStableAcrossEncounterOrder()
    {
        FixVariantDescriptor alpha = new FixVariantDescriptor("Alpha fix", null); //$NON-NLS-1$
        FixVariantDescriptor beta = new FixVariantDescriptor("Beta fix", null); //$NON-NLS-1$

        // Two opposite encounter orders, standing in for getApplicableFixVariants() enumerating
        // the SAME two variants differently on separate calls (it makes no ordering promise).
        List<FixVariantDescriptor> order1 = new ArrayList<>(List.of(beta, alpha));
        List<FixVariantDescriptor> order2 = new ArrayList<>(List.of(alpha, beta));
        ApplyQuickFixTool.sortVariantsDeterministically(order1);
        ApplyQuickFixTool.sortVariantsDeterministically(order2);

        assertEquals("both encounter orders must sort identically, so variant=1 always means " //$NON-NLS-1$
            + "the same fix", order1.get(0), order2.get(0)); //$NON-NLS-1$
        assertEquals("sorted by displayed description: 'Alpha fix' precedes 'Beta fix'", //$NON-NLS-1$
            alpha, order1.get(0));
        assertEquals(beta, order1.get(1));
    }

    @Test
    public void testSortVariantsDeterministicallyFallsBackToDetailsThenPlaceholder()
    {
        FixVariantDescriptor withDetailsOnly = new FixVariantDescriptor("", "Zeta details"); //$NON-NLS-1$ //$NON-NLS-2$
        FixVariantDescriptor unnamed = new FixVariantDescriptor(null, null);

        // "(unnamed fix)" < "Zeta details" lexically, so the unnamed placeholder sorts first -
        // this only needs to be DETERMINISTIC, not any particular order, but pins the behaviour.
        List<FixVariantDescriptor> variants = new ArrayList<>(List.of(withDetailsOnly, unnamed));
        ApplyQuickFixTool.sortVariantsDeterministically(variants);

        assertEquals(unnamed, variants.get(0));
        assertEquals(withDetailsOnly, variants.get(1));
    }

    @Test
    public void testSortVariantsDeterministicallyBreaksTiesOnDetailsWhenDescriptionsMatch()
    {
        // Two variants sharing the SAME non-empty description but different details: the
        // collapsed describe() text used as the sort key would tie them, leaving their relative
        // order exactly as unstable as getApplicableFixVariants()'s own encounter order - the
        // collision the two-level (description, details) comparator exists to close.
        FixVariantDescriptor toB = new FixVariantDescriptor("Rename variable", "to 'b'"); //$NON-NLS-1$ //$NON-NLS-2$
        FixVariantDescriptor toA = new FixVariantDescriptor("Rename variable", "to 'a'"); //$NON-NLS-1$ //$NON-NLS-2$

        List<FixVariantDescriptor> order1 = new ArrayList<>(List.of(toB, toA));
        List<FixVariantDescriptor> order2 = new ArrayList<>(List.of(toA, toB));
        ApplyQuickFixTool.sortVariantsDeterministically(order1);
        ApplyQuickFixTool.sortVariantsDeterministically(order2);

        assertEquals("both encounter orders must sort identically even though describe() text ties", //$NON-NLS-1$
            order1.get(0), order2.get(0));
        assertEquals(toA, order1.get(0));
        assertEquals(toB, order1.get(1));
    }

    // ---- describeForListing: the listing must SHOW what the ordering above relies on ----

    @Test
    public void testDescribeForListingSeparatesVariantsSharingOneDescription()
    {
        // Exactly the collision the comparator above orders by. Sorting alone is not enough: the
        // caller answers the listing with a bare number and the tool then MUTATES the source, so
        // two variants printed identically would be a coin flip.
        FixVariantDescriptor toA = new FixVariantDescriptor("Rename variable", "to 'a'"); //$NON-NLS-1$ //$NON-NLS-2$
        FixVariantDescriptor toB = new FixVariantDescriptor("Rename variable", "to 'b'"); //$NON-NLS-1$ //$NON-NLS-2$

        String labelA = ApplyQuickFixTool.describeForListing(toA);
        String labelB = ApplyQuickFixTool.describeForListing(toB);

        assertNotEquals("variants differing only in details must get distinguishable labels", //$NON-NLS-1$
            labelA, labelB);
        assertTrue("the label must keep the description: " + labelA, //$NON-NLS-1$
            labelA.contains("Rename variable")); //$NON-NLS-1$
        assertTrue("the label must add the details: " + labelA, labelA.contains("to 'a'")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testDescribeForListingDoesNotRepeatDetailsUsedAsTheDescriptionFallback()
    {
        // describe() already falls back to details when the description is empty; appending them
        // again would print the same text twice.
        FixVariantDescriptor detailsOnly = new FixVariantDescriptor("", "Extract method"); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("Extract method", ApplyQuickFixTool.describeForListing(detailsOnly)); //$NON-NLS-1$
    }

    @Test
    public void testDescribeForListingLeavesADescriptionOnlyVariantUnchanged()
    {
        FixVariantDescriptor descriptionOnly = new FixVariantDescriptor("Remove export", null); //$NON-NLS-1$

        assertEquals("Remove export", ApplyQuickFixTool.describeForListing(descriptionOnly)); //$NON-NLS-1$
    }

    // ---- hasUnresolvableAmbiguity: never hand out an index the caller cannot rely on ----

    @Test
    public void testUnresolvableAmbiguityWhenTwoObjectLevelTargetsDidNotResolve()
    {
        // The hazard: no module position to separate them and no resolved target either, so they
        // print identically AND sort arbitrarily - yet they may be different objects. An index over
        // this batch can select a different one on the retry, and this tool MUTATES what it selects.
        List<MarkerMatch> matches = new ArrayList<>(List.of(
            new MarkerMatch(null, "check-a", null, null, "same message"), //$NON-NLS-1$ //$NON-NLS-2$
            new MarkerMatch(null, "check-a", null, null, "same message"))); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(ApplyQuickFixTool.hasUnresolvableAmbiguity(matches));
    }

    @Test
    public void testResolvedObjectTargetsAreNotAnUnresolvableAmbiguity()
    {
        // Same shape, but the targets DID resolve: the comparator separates them and the listing
        // names them, so indexing is safe. This is the case a transaction-outcome flag would have
        // got wrong whenever the read merely opened.
        MarkerMatch alpha = new MarkerMatch(null, "check-a", null, null, "same message"); //$NON-NLS-1$ //$NON-NLS-2$
        MarkerMatch beta = new MarkerMatch(null, "check-a", null, null, "same message"); //$NON-NLS-1$ //$NON-NLS-2$
        alpha.objectPresentation = "Catalog.Alpha"; //$NON-NLS-1$
        beta.objectPresentation = "Catalog.Beta"; //$NON-NLS-1$
        List<MarkerMatch> matches = new ArrayList<>(List.of(alpha, beta));
        matches.sort(MarkerMatch.DETERMINISTIC_ORDER);

        assertFalse(ApplyQuickFixTool.hasUnresolvableAmbiguity(matches));
    }

    @Test
    public void testOneUnresolvedObjectMarkerAmongDistinguishableOnesIsNotRefused()
    {
        // Only ONE candidate lacks a module position, so nothing ties: the batch is fully ordered
        // and every label is unique. Refusing here would turn a workable disambiguation into a
        // failed fix for no safety gain.
        List<MarkerMatch> matches = new ArrayList<>(List.of(
            new MarkerMatch(null, "check-a", null, null, "object level"), //$NON-NLS-1$ //$NON-NLS-2$
            new MarkerMatch(null, "check-a", "CommonModules/A/Module.bsl", 10, "first"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            new MarkerMatch(null, "check-a", "CommonModules/B/Module.bsl", 3, "second"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        matches.sort(MarkerMatch.DETERMINISTIC_ORDER);

        assertFalse(ApplyQuickFixTool.hasUnresolvableAmbiguity(matches));
    }

    @Test
    public void testTiedBslMarkersAtTheSamePositionAreNotRefused()
    {
        // Two markers tying at the same module:line with the same check and message are the same
        // choice presented twice - the label is identical either way, so picking either is
        // equivalent and there is nothing unsafe to refuse.
        List<MarkerMatch> matches = new ArrayList<>(List.of(
            new MarkerMatch(null, "check-a", "CommonModules/A/Module.bsl", 10, "dup"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            new MarkerMatch(null, "check-a", "CommonModules/A/Module.bsl", 10, "dup"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertFalse(ApplyQuickFixTool.hasUnresolvableAmbiguity(matches));
    }

    @Test
    public void testSingleMatchIsNeverAnUnresolvableAmbiguity()
    {
        List<MarkerMatch> matches = new ArrayList<>(List.of(
            new MarkerMatch(null, "check-a", null, null, "only one"))); //$NON-NLS-1$ //$NON-NLS-2$

        assertFalse(ApplyQuickFixTool.hasUnresolvableAmbiguity(matches));
    }

    @Test
    public void testASuccessfulSourceFixIsNeverRefusedOverSomebodyElsesMetadataExport()
    {
        // The false-refusal guard (#406). A MODULE marker is fixed by editing that module, which
        // typically queues no .mdo export - so it must await nothing. Awaiting the project here
        // would let an unrelated metadata export still draining in that project turn a SUCCESSFUL
        // edit into a 60s "export not confirmed" error: a refusal of work that actually happened,
        // which is the most expensive mistake this barrier can make.
        assertTrue("a module-positioned fix must await no export at all", //$NON-NLS-1$
            ApplyQuickFixTool
                .undeterminableFallback("CommonModules/Calc/Module.bsl", "TestConfiguration") //$NON-NLS-1$ //$NON-NLS-2$
                .isEmpty());
    }

    @Test
    public void testAFixWithNoModulePositionIsWaitedForBecauseThatIsTheConservativeAnswer()
    {
        // The mirror, and the reason the answer above is not simply "never wait". An OBJECT-level
        // marker has no module position because it is raised on the MODEL, so its fix is
        // overwhelmingly likely to queue the same .mdo export every metadata write queues.
        // Answering "empty" for it too - which is what the first version of this rule did - lets the
        // caller commit a tree the fix has not finished writing.
        assertEquals("with no module position the conservative answer is to await the export", //$NON-NLS-1$
            Collections.singletonList("TestConfiguration"), //$NON-NLS-1$
            new ArrayList<>(ApplyQuickFixTool.undeterminableFallback("", "TestConfiguration"))); //$NON-NLS-1$ //$NON-NLS-2$

        // No discriminator at all is treated as object-level too: the safe direction is to wait,
        // because the alternative is answering early about a write.
        assertEquals("a fix with no reported position must be awaited, not skipped", //$NON-NLS-1$
            Collections.singletonList("TestConfiguration"), //$NON-NLS-1$
            new ArrayList<>(ApplyQuickFixTool.undeterminableFallback(null, "TestConfiguration"))); //$NON-NLS-1$
    }

    @Test
    public void testFindMatchesReadsOnlyTheProjectsMarkersThroughTheIndex()
    {
        IProject target = openProject("P"); //$NON-NLS-1$
        Marker mine = markerIn(target, "SU1"); //$NON-NLS-1$
        MarkerIndexFixture index = new MarkerIndexFixture(markerIn(openProject("Q"), "SU1"), mine, //$NON-NLS-1$ //$NON-NLS-2$
            markerIn(target, "SU2")); //$NON-NLS-1$

        List<MarkerMatch> matches = ApplyQuickFixTool.findMatches(index.manager(), null, target, "su1", null, 0); //$NON-NLS-1$

        assertEquals(1, matches.size());
        assertSame(mine, matches.get(0).marker);
        assertEquals("one index read, narrowed to the project", //$NON-NLS-1$
            Collections.singletonList(Collections.singleton(MarkerIndex.PROJECT)), index.indexesOf(0));
        assertEquals(1, index.calls().size());
    }

    @Test
    public void testFindMatchesInAProjectThatIsNotOpenReadsNoIndex()
    {
        IProject closed = mock(IProject.class);
        when(closed.getName()).thenReturn("Closed"); //$NON-NLS-1$
        IMarkerManager manager = mock(IMarkerManager.class);

        assertTrue(ApplyQuickFixTool.findMatches(manager, null, closed, "SU1", null, 0).isEmpty()); //$NON-NLS-1$
        verifyZeroInteractions(manager);
    }

    private static IProject openProject(String name)
    {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn(name);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        return project;
    }

    private static Marker markerIn(IProject project, String checkCode)
    {
        Marker marker = mock(Marker.class);
        when(marker.getProject()).thenReturn(project);
        when(marker.getCheckId()).thenReturn(checkCode);
        when(marker.getMessage()).thenReturn("msg"); //$NON-NLS-1$
        return marker;
    }

    @Test
    public void moduleFixMustChangeSavedTextAndAlwaysFinish() throws Exception
    {
        try (var fixture = SearchFixtureProject.create())
        {
            for (String path : List.of("CommonCommands/Проба/CommandModule.bsl", "CommonForms/Example/Module.bsl"))
            {
                String source = "Procedure Extra() Export\nEndProcedure\n";
                var file = fixture.file("src/" + path, source);
                var noop = new Fix(path, call -> null);
                JsonObject refusal = noop.run(fixture.project());
                assertEquals("Cannot verify the effect of quick-fix 'export-method-in-command-form-module' at " + noop.chosen.location()
                    + ". No saved edit was observed in this module. Check read_module_source, open editors and the project diff."
                    + " Other files or metadata may have changed. Review get_project_errors before retrying.",
                    refusal.get("error").getAsString());
                assertUnverified(refusal, noop.chosen.location());
                assertTrue(refusal.get("mutationOutcomeUnknown").getAsBoolean());
                assertFalse(refusal.has("mutationCommitted"));
                assertEquals(source, BslModuleText.readFileText(file));
                assertEquals(List.of(fixture.name()), noop.tool.awaited);

                String changed = source.replace(" Export", "");
                var edit = new Fix(path, call -> {
                    file.setContents(new ByteArrayInputStream(changed.getBytes(StandardCharsets.UTF_8)), true, true, null);
                    return null;
                });
                edit.tool.state = DiskExportState.PENDING;
                var result = edit.run(fixture.project());
                assertTrue(result.toString(), result.get("success").getAsBoolean());
                assertEquals(new com.google.gson.JsonPrimitive(true), result.get("verified"));
                assertFalse(result.has("object"));
                assertEquals("Applied quick-fix 'Remove Export' at " + edit.chosen.location(), result.get("message").getAsString());
                assertEquals("Remove Export", result.get("appliedVariant").getAsString());
                assertEquals(changed, BslModuleText.readFileText(file));
                assertTrue(edit.scope.hasRecordedWrite());
                assertTrue(edit.tool.awaited.isEmpty());
                assertFalse(result.has("writtenProjects"));
            }
        }
    }

    private static final class ObservedFix extends ApplyQuickFixTool
    {
        final List<String> awaited = new ArrayList<>();
        DiskExportState state = DiskExportState.DRAINED;

        @Override
        protected IExportEnvironment exportEnvironment()
        {
            return (name, budget) -> {
                awaited.add(name);
                return state;
            };
        }

        JsonObject finish(IProject project, String answer, WriteScope scope)
        {
            return JsonParser.parseString(awaitDiskExport(Map.of("projectName", project.getName()), answer, scope))
                .getAsJsonObject();
        }
    }

    private static final class Fix
    {
        final IDtProject project = mock(IDtProject.class);
        final IFixManager manager = mock(IFixManager.class);
        final FixProcessHandle handle = new FixProcessHandle();
        final MarkerMatch chosen;
        final ObservedFix tool = new ObservedFix();
        final WriteScope scope = new WriteScope();

        Fix(String path, Answer<Void> edit)
        {
            chosen = new MarkerMatch(mock(Marker.class), "export-method-in-command-form-module", path, path == null ? null : 1, "");
            chosen.objectPresentation = "Catalog.Products";
            when(manager.prepareFix(chosen.marker, project)).thenReturn(handle);
            when(manager.getApplicableFixVariants(handle)).thenReturn(List.of(new FixVariantDescriptor("Remove Export", null)));
            org.mockito.Mockito.doReturn(mock(IFixVariant.class))
                .when(manager).getSelectedFixVariant(handle);
            org.mockito.Mockito.doAnswer(edit).when(manager).executeFix(org.mockito.Mockito.eq(handle), org.mockito.Mockito.any());
        }

        JsonObject run(IProject workspaceProject)
        {
            return run(workspaceProject, null);
        }

        JsonObject run(IProject workspaceProject, Predicate<IFile> dirty)
        {
            var answer = new AtomicReference<String>();
            WriteScope.runWithScope(scope, () -> answer.set(
                dirty == null ? ApplyQuickFixTool.applyFix(manager, project, chosen, 1, workspaceProject)
                    : ApplyQuickFixTool.applyFix(manager, project, chosen, 1, workspaceProject, dirty)));
            org.mockito.Mockito.verify(manager).executeFix(org.mockito.Mockito.eq(handle), org.mockito.Mockito.any());
            org.mockito.Mockito.verify(manager).finishFix(handle);
            return tool.finish(workspaceProject, answer.get(), scope);
        }
    }

    private static void assertUnverified(JsonObject result, String location)
    {
        assertFalse(result.toString(), result.get("success").getAsBoolean());
        String error = result.get("error").getAsString();
        assertTrue(error, error.contains("export-method-in-command-form-module") && error.contains(location));
        assertTrue(error, error.contains("get_project_errors"));
        assertFalse(error, error.contains("unchanged") || error.contains("Applied"));
        assertFalse(result.has("verified"));
        assertFalse(result.has("appliedVariant"));
        assertFalse(result.has("writtenProjects"));
    }

    @Test
    public void modelOnlyFixWaitsForExportEvenWithAnIdenticalModule() throws Exception
    {
        try (var fixture = SearchFixtureProject.create())
        {
            String path = "CommonModules/Цены/Module.bsl";
            var module = fixture.file("src/" + path, "Procedure P()\nEndProcedure\n");
            var model = mock(IBmModel.class);
            var tx = mock(IBmTransaction.class);
            Answer<Object> task = invocation ->
                invocation.<IBmTask<?>>getArgument(0).execute(tx, null);
            when(model.execute(org.mockito.Mockito.any())).thenAnswer(task);
            when(model.executeReadonlyTask(org.mockito.Mockito.any())).thenAnswer(task);
            var catalog = MdClassFactory.eINSTANCE.createCatalog();
            var fix = new Fix(path, call -> {
                BmTransactions.write(model, "Fix catalog", (transaction, monitor) -> {
                    catalog.setName("Products");
                    return null;
                });
                return null;
            });
            fix.tool.state = DiskExportState.PENDING;
            JsonObject result = fix.run(fixture.project());
            assertEquals("Products", BmTransactions.read(model, "Read catalog", (transaction, monitor) -> catalog.getName()));
            assertTrue(result.get("mutationCommitted").getAsBoolean());
            assertFalse(result.has("mutationOutcomeUnknown"));
            assertEquals("Procedure P()\nEndProcedure\n", BslModuleText.readFileText(module));
            assertEquals(List.of(fixture.name()), fix.tool.awaited);
            assertEquals("PENDING", result.get("exportState").getAsString());
            assertUnverified(result, "CommonModule.Цены Module:1");

            var objectFix = new Fix(null, call -> {
                BmTransactions.write(model, "Rename catalog", (transaction, monitor) -> {
                    catalog.setName("Goods");
                    return null;
                });
                return null;
            });
            JsonObject objectResult = objectFix.run(fixture.project());
            assertEquals("Goods", BmTransactions.read(model, "Read catalog", (transaction, monitor) -> catalog.getName()));
            assertTrue(objectFix.scope.hasRecordedWrite());
            assertEquals(List.of(fixture.name()), objectFix.tool.awaited);
            assertObjectExecution(objectResult);
        }
    }

    @Test
    public void readbackFailureStillDrainsAndPreservesTheDiagnostic() throws Exception
    {
        try (var fixture = SearchFixtureProject.create())
        {
            String path = "CommonModules/Prices/Module.bsl";
            var module = fixture.file("src/" + path, "// initial\n");
            var fix = new Fix(path, call -> {
                module.delete(true, null);
                return null;
            });
            fix.tool.state = DiskExportState.UNOBSERVABLE;
            JsonObject result = fix.run(fixture.project());
            assertFalse(module.exists());
            assertEquals(List.of(fixture.name()), fix.tool.awaited);
            assertEquals("UNOBSERVABLE", result.get("exportState").getAsString());
            assertUnverified(result, "CommonModule.Prices Module:1");
            assertTrue(result.toString(), result.get("error").getAsString().contains("Cannot verify"));
        }
    }

    @Test
    public void objectFixWithoutAnyEffectIsNeverReportedAsApplied() throws Exception
    {
        try (var fixture = SearchFixtureProject.create())
        {
            var fix = new Fix(null, call -> null);
            JsonObject result = fix.run(fixture.project());
            assertEquals(List.of(fixture.name()), fix.tool.awaited);
            assertFalse(fix.scope.hasRecordedWrite());
            assertObjectExecution(result);
        }
    }

    @Test
    public void anotherFileCanChangeWithoutAnEditToTheAddressedModule() throws Exception
    {
        try (var fixture = SearchFixtureProject.create())
        {
            String path = "CommonModules/Prices/Module.bsl";
            fixture.file("src/" + path, "// initial\n");
            var other = fixture.file("src/CommonModules/Other/Module.bsl", "// before\n");
            var fix = new Fix(path, call -> {
                other.setContents(new ByteArrayInputStream("// after\n".getBytes(StandardCharsets.UTF_8)), true, true, null);
                return null;
            });
            JsonObject result = fix.run(fixture.project());
            assertEquals("// after\n", BslModuleText.readFileText(other));
            assertUnverified(result, "CommonModule.Prices Module:1");
            assertEquals(List.of(fixture.name()), fix.tool.awaited);
            assertFalse(result.has("exportState"));
        }
    }

    @Test
    public void editorOnlyFixWarnsOfUnsavedTextAndNeverSavesIt() throws Exception
    {
        try (var fixture = SearchFixtureProject.create())
        {
            String path = "CommonModules/Prices/Module.bsl";
            var module = fixture.file("src/" + path, "// saved\n");
            var buffer = new StringBuilder("// saved\n");
            var fix = new Fix(path, call -> {
                buffer.append("// unsaved\n");
                return null;
            });
            JsonObject result = fix.run(fixture.project(), file -> {
                assertEquals(module, file);
                return buffer.toString().contains("unsaved");
            });
            assertEquals("// saved\n// unsaved\n", buffer.toString());
            assertEquals("// saved\n", BslModuleText.readFileText(module));
            assertUnverified(result, "CommonModule.Prices Module:1");
            assertTrue(result.get("error").getAsString().contains("The editor has unsaved changes."));
            assertTrue(result.get("mutationOutcomeUnknown").getAsBoolean());
            assertFalse(result.has("mutationCommitted"));
            assertEquals(List.of(fixture.name()), fix.tool.awaited);
        }
    }

    @Test
    public void alreadyDirtyEditorBlocksExecutionBeforeAnyExportWait() throws Exception
    {
        try (var fixture = SearchFixtureProject.create())
        {
            String path = "CommonModules/Prices/Module.bsl";
            var module = fixture.file("src/" + path, "// saved\n");
            var fix = new Fix(path, call -> { throw new AssertionError("editor is dirty"); });
            var answer = new AtomicReference<String>();
            WriteScope.runWithScope(fix.scope, () -> answer.set(ApplyQuickFixTool.applyFix(fix.manager, fix.project,
                fix.chosen, 1, fixture.project(), module::equals)));
            JsonObject result = fix.tool.finish(fixture.project(), answer.get(), fix.scope);
            assertEquals("An open editor has unsaved changes at CommonModule.Prices Module:1."
                + " Save it and refresh get_project_errors before running the quick-fix.", result.get("error").getAsString());
            assertFalse(result.has("mutationCommitted"));
            assertFalse(result.has("mutationOutcomeUnknown"));
            assertTrue(fix.tool.awaited.isEmpty());
            org.mockito.Mockito.verify(fix.manager).finishFix(fix.handle);
        }
    }

    /** A clone Xtext's dirty-state manager forgot is refused before the fix session starts (#1684). */
    @Test
    public void anUnsavedCloneOrASilentWorkbenchStopsTheFixBeforeItsSession() throws Exception
    {
        try (var fixture = SearchFixtureProject.create())
        {
            for (String name : List.of("Prices", "Цены"))
            {
                String path = "CommonModules/" + name + "/Module.bsl";
                fixture.file("src/" + path, "// saved\n");
                var chosen = new Fix(path, call -> { throw new AssertionError("editor is dirty"); }).chosen;
                assertEquals(ToolResult.error("An open editor has unsaved changes at CommonModule." + name + " Module:1."
                    + " Save it and refresh get_project_errors before running the quick-fix.").toJson(),
                    ApplyQuickFixTool.workbenchEditorError(fixture.project(), chosen, java.util.Set::copyOf));
                assertNull(ApplyQuickFixTool.workbenchEditorError(fixture.project(), chosen, files -> java.util.Set.of()));
                assertEquals(ToolResult.error("EDT did not answer in time whether an open editor has unsaved changes."
                    + " Retry once its window responds. No quick-fix was run.").toJson(),
                    ApplyQuickFixTool.workbenchEditorError(fixture.project(), chosen,
                        files -> { throw new IllegalStateException("TIMED_OUT"); }));
            }
        }
        var metadataOnly = new MarkerMatch(null, "check-b", null, null, "msg");
        assertNull(ApplyQuickFixTool.workbenchEditorError(null, metadataOnly,
            files -> { throw new AssertionError("no module to ask about"); }));
    }

    @Test
    public void savedEditDoesNotSuppressAnIndependentModelCommit() throws Exception
    {
        try (var fixture = SearchFixtureProject.create())
        {
            String path = "CommonModules/Prices/Module.bsl";
            var module = fixture.file("src/" + path, "// before\n");
            var fix = new Fix(path, call -> {
                WriteScope.recordMutationCommitted();
                module.setContents(new ByteArrayInputStream("// after\n".getBytes(StandardCharsets.UTF_8)), true, true, null);
                return null;
            });
            JsonObject result = fix.run(fixture.project());
            assertEquals("// after\n", BslModuleText.readFileText(module));
            assertEquals(List.of(fixture.name()), fix.tool.awaited);
            assertTrue(result.get("success").getAsBoolean());
            assertFalse(result.has("writtenProjects"));
        }
    }

    @Test
    public void throwAfterExecutionStillRequiresAnExportWait() throws Exception
    {
        try (var fixture = SearchFixtureProject.create())
        {
            var failure = new IllegalStateException("failed after write");
            var fix = new Fix(null, call -> { throw failure; });
            var thrown = org.junit.Assert.assertThrows(IllegalStateException.class, () -> fix.run(fixture.project()));
            assertSame(failure, thrown);
            org.mockito.Mockito.verify(fix.manager).finishFix(fix.handle);
            var result = fix.tool.finish(fixture.project(),
                com.ditrix.edt.mcp.server.protocol.ToolResult.error(thrown.getMessage()).toJson(), fix.scope);
            assertEquals(List.of(fixture.name()), fix.tool.awaited);
            assertTrue(result.get("mutationOutcomeUnknown").getAsBoolean());
            assertFalse(result.has("mutationCommitted"));
        }
    }

    @Test
    public void savedChangeAndDirtyEditorAreBothReported() throws Exception
    {
        try (var fixture = SearchFixtureProject.create())
        {
            String path = "CommonModules/Prices/Module.bsl";
            var module = fixture.file("src/" + path, "// before\n");
            var dirty = new java.util.concurrent.atomic.AtomicBoolean();
            var fix = new Fix(path, call -> {
                module.setContents(new ByteArrayInputStream("// after\n".getBytes(StandardCharsets.UTF_8)), true, true, null);
                dirty.set(true);
                return null;
            });
            JsonObject result = fix.run(fixture.project(), file -> dirty.get());
            assertEquals("// after\n", BslModuleText.readFileText(module));
            assertUnverified(result, "CommonModule.Prices Module:1");
            assertTrue(result.get("error").getAsString().contains("Saved text changed. The editor has unsaved changes."));
            assertTrue(result.get("mutationCommitted").getAsBoolean());
            assertFalse(result.has("mutationOutcomeUnknown"));
            assertEquals(List.of(fixture.name()), fix.tool.awaited);
        }
    }

    private static void assertObjectExecution(JsonObject result)
    {
        assertTrue(result.toString(), result.get("success").getAsBoolean());
        assertEquals(new com.google.gson.JsonPrimitive(false), result.get("verified"));
        assertEquals("Catalog.Products", result.get("object").getAsString());
        assertEquals("export-method-in-command-form-module", result.get("checkId").getAsString());
        assertEquals("Remove Export", result.get("appliedVariant").getAsString());
        assertEquals("Executed quick-fix 'Remove Export' at Catalog.Products. EDT does not report what it changed."
            + " After revalidation, confirm with get_project_errors that the marker is gone"
            + " and inspect the object with get_metadata_details.", result.get("message").getAsString());
        for (String key : List.of("error", "mutationCommitted", "mutationOutcomeUnknown", "writtenProjects",
            "fqn", "moduleType", "line", "file"))
        {
            assertFalse(result.toString(), result.has(key));
        }
    }

    @Test
    public void objectExecutionCannotBypassPendingExport() throws Exception
    {
        try (var fixture = SearchFixtureProject.create())
        {
            var fix = new Fix(null, call -> null);
            fix.tool.state = DiskExportState.PENDING;
            JsonObject result = fix.run(fixture.project());
            assertEquals(List.of(fixture.name()), fix.tool.awaited);
            assertFalse(result.get("success").getAsBoolean());
            assertTrue(result.get("mutationOutcomeUnknown").getAsBoolean());
            assertTrue(result.get("error").getAsString().contains("export to disk was not confirmed"));
            assertFalse(result.has("verified"));
            assertFalse(result.has("appliedVariant"));
        }
    }
}
