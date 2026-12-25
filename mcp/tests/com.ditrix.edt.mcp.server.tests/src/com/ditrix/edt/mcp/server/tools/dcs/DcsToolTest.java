/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.dcs;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetFieldFolder;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetQuery;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionChart;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionChartOutputParameterValues;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com._1c.g5.v8.dt.dcs.model.settings.SettingsParameterValue;
import com._1c.g5.v8.dt.dcs.model.settings.SettingsVariant;
import com._1c.g5.v8.dt.form.model.DynamicListExtInfo;
import com._1c.g5.v8.dt.form.model.FormFactory;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.ToolAnnotations;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.ditrix.edt.mcp.server.utils.DcsReplaceTestCatalogues;
import com.ditrix.edt.mcp.server.utils.DcsAddress;
import com.ditrix.edt.mcp.server.utils.DcsModelComparison;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Exact public-contract tests for {@link DcsTool}. */
public class DcsToolTest
{
    @Test
    public void testXmlRoundTripRefusalNamesLostContentWithoutAssumingItsCause()
    {
        String path = "/DataCompositionSchema/settingsVariant/settings/item/groupItems";
        String error = DcsXmlMutation.xmlRoundTripLossError(path);
        assertTrue(error, error.contains(path));
        assertTrue(error, error.contains("dropped or changed submitted XML content"));
        assertTrue(error, error.contains("Check the value, type and namespace"));
        assertTrue(error, error.contains("retry; nothing was written"));
        assertFalse(error, error.contains("unrecognized"));
    }

    @Test
    public void testWriteResultWaitsForTheRecordedExportBeforeAnswering()
    {
        WriteScope scope = new WriteScope();
        scope.wrote("ActualProject");
        AtomicReference<String> disk = new AtomicReference<>("previous schema");
        String result = DcsCallBudget.finalizeWriteResult(scope, "**Export scheduled:** `true`", (project, budget) -> {
            assertEquals("ActualProject", project);
            assertTrue(budget > 0 && budget <= 60_000);
            disk.set("new schema");
            return com.ditrix.edt.mcp.server.utils.BuildUtils.DiskExportState.DRAINED;
        });
        assertEquals("new schema", disk.get());
        assertTrue(result, result.contains("**Export drained:** `true`"));
    }

    @Test
    public void testPendingAndUnobservableExportsCannotClaimDcsWriteSuccess()
    {
        for (var state : Arrays.asList(
            com.ditrix.edt.mcp.server.utils.BuildUtils.DiskExportState.PENDING,
            com.ditrix.edt.mcp.server.utils.BuildUtils.DiskExportState.UNOBSERVABLE))
        {
            WriteScope scope = new WriteScope();
            scope.wrote("TestConfiguration");
            String result = DcsCallBudget.finalizeWriteResult(scope, "**Export scheduled:** `true`",
                (project, budget) -> state);
            JsonObject error = JsonParser.parseString(result).getAsJsonObject();
            assertFalse(error.get("success").getAsBoolean());
            assertTrue(error.get("mutationCommitted").getAsBoolean());
            assertTrue(result, error.get("error").getAsString().contains("resync_to_disk"));
        }
    }

    @Test
    public void testFailedDcsRequestNeverWaitsForExports()
    {
        WriteScope scope = new WriteScope();
        scope.wrote("TestConfiguration");
        String result = DcsCallBudget.finalizeWriteResult(scope, ToolResult.error("write failed").toJson(),
            (project, budget) -> { throw new AssertionError("errors must not wait"); });
        assertTrue(JsonParser.parseString(result).getAsJsonObject().get("mutationCommitted").getAsBoolean());
    }

    private static final Set<String> PROPERTIES = new LinkedHashSet<>(Arrays.asList(
        "projectName", "fqn", "action", "type", "body", "expectedHash", "language", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
        "format", "limit", "offset")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    private static final Set<String> ACTIONS = new LinkedHashSet<>(Arrays.asList(
        "get", "options", "upsert", "update", "replace", "remove")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$

    private static final Set<String> TYPES = new LinkedHashSet<>(Arrays.asList(
        "schema", "dynamicList", "dataSource", "dataSet", "field", "fieldFolder", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        "parameter", //$NON-NLS-1$
        "calculatedField", "totalField", "variant", "grouping", "selection", "filter", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        "dataParameter", "order", "conditionalAppearance", "table", "chart", "userField", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        "outputParameter", "userSettings")); //$NON-NLS-1$ //$NON-NLS-2$

    @Test
    public void testNameDescriptionAndResponseType()
    {
        DcsTool tool = new DcsTool();
        assertEquals("dcs", tool.getName()); //$NON-NLS-1$
        assertEquals(DcsTool.NAME, tool.getName());
        assertEquals(ResponseType.MARKDOWN, tool.getResponseType());
        // The description carries the protocol a caller cannot infer from the schema: read first,
        // carry the hash into a destructive or index-addressed write, and where the body shapes are.
        // Capability lists belong in the guide, so pin only these clauses.
        assertTrue(tool.getDescription().contains("get_tool_guide('dcs')")); //$NON-NLS-1$
        assertTrue(tool.getDescription().contains("expectedHash")); //$NON-NLS-1$
        assertTrue(tool.getDescription().contains("action='get'")); //$NON-NLS-1$
        assertTrue(tool.getDescription().contains("autoFillFields=true")); //$NON-NLS-1$
        assertTrue(tool.getDescription().contains("fields and parameters")); //$NON-NLS-1$

        Map<String, String> xmlGet = baseGet("Report.Sales", "schema"); //$NON-NLS-1$ //$NON-NLS-2$
        xmlGet.put("format", "xml"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(ResponseType.JSON, tool.getResponseType(xmlGet));
        assertEquals(ResponseType.MARKDOWN, tool.getResponseType(baseGet("Report.Sales", "schema"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testGuideDocumentsOwnerDerivedStructureCollectionTypes()
    {
        String guide = new DcsTool().getGuide();
        assertTrue(guide, guide.contains("every named holder reads by its own type")); //$NON-NLS-1$
        assertTrue(guide, guide.contains("#/variants/<name>/settings/<holder>/items")); //$NON-NLS-1$
        assertTrue(guide, guide.contains("takes its read type")); //$NON-NLS-1$
        assertTrue(guide, guide.contains("from its owner")); //$NON-NLS-1$
        assertTrue(guide, guide.contains("type='userSettings'")); //$NON-NLS-1$
        assertTrue(guide, guide.contains(
            "#/variants/<name>/settings/items/<group-index>/items")); //$NON-NLS-1$
        assertTrue(guide, guide.contains(
            "#/variants/<name>/settings/items/<table-index>/rows")); //$NON-NLS-1$
        assertTrue(guide, guide.contains(
            "#/variants/<name>/settings/items/<table-index>/columns")); //$NON-NLS-1$
        assertTrue(guide, guide.contains("#/variants/<name>/settings/items/<index>")); //$NON-NLS-1$
    }

    @Test
    public void testGuideSaysANullKindPeriodBoundIsNotSet()
    {
        // #672: the caller has to learn which value clears a grouping field's period bound. One
        // substring on purpose: the behaviour itself is pinned by DcsSettingsWriterTest and the e2e.
        String guide = new DcsTool().getGuide();
        assertTrue(guide, guide.contains("`{kind:'null'}` means the bound is not set")); //$NON-NLS-1$
    }

    @Test
    public void testDynamicWriteAppliedClaimRequiresMatchingPostCommitModel()
    {
        DynamicListExtInfo actual = FormFactory.eINSTANCE.createDynamicListExtInfo();
        DataCompositionSettings settings = com._1c.g5.v8.dt.dcs.model.settings.DcsFactory
            .eINSTANCE.createDataCompositionSettings();
        settings.setSelection(com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createDataCompositionSelectedFields());
        actual.setListSettings(settings);
        DynamicListExtInfo expected = DcsModelComparison.snapshot(actual);
        String address = "Catalog.Products.Form.ListForm.Attribute.List"; //$NON-NLS-1$

        assertNotSame("the verification snapshot must not retain the transaction-owned settings", //$NON-NLS-1$
            settings, expected.getListSettings());
        assertNull(DcsListVerification.dynamicCommitVerificationError(expected, actual, address));

        settings.setSelection(null);
        String error = DcsListVerification.dynamicCommitVerificationError(expected, actual, address);
        assertNotNull(error);
        assertTrue(error, error.contains("Applied is withheld")); //$NON-NLS-1$
        assertTrue(error, error.contains("post-commit read")); //$NON-NLS-1$
        assertTrue(error, error.contains("requested content is attached")); //$NON-NLS-1$
        assertTrue(error, error.contains("Re-run dcs action='get' before any retry")); //$NON-NLS-1$
        assertTrue(error, error.contains(address));
        assertTrue(error, error.contains("root/listSettings/selection")); //$NON-NLS-1$
    }

    @Test
    public void testMutationExitDerivesMarkerFromTheRecordedWrite()
    {
        WriteScope scope = new WriteScope();
        String genericCatch = ToolResult.error("post-commit scheduling threw").toJson(); //$NON-NLS-1$

        assertEquals(genericCatch, DcsCallBudget.finalizeWriteResult(scope, genericCatch));

        scope.wrote("TestConfiguration"); //$NON-NLS-1$
        JsonObject marked = JsonParser.parseString(
            DcsCallBudget.finalizeWriteResult(scope, genericCatch)).getAsJsonObject();
        assertFalse(marked.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(marked.get("mutationCommitted").getAsBoolean()); //$NON-NLS-1$
        assertEquals("post-commit scheduling threw", marked.get("error").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testReadDispatchRaceReturnsStructuredActionableError()
    {
        DcsAddress target = address("Report.Sales"); //$NON-NLS-1$
        for (String action : Arrays.asList("get", "options")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            AtomicReference<String> result = new AtomicReference<>();
            String response = DcsCallBudget.dispatchResult(action, target, null, result, () -> {
                throw new IllegalStateException("Display disposed between check and syncExec"); //$NON-NLS-1$
            }, DcsCallBudget.monotonicMs());

            JsonObject error = JsonParser.parseString(response).getAsJsonObject();
            assertFalse(error.get("success").getAsBoolean()); //$NON-NLS-1$
            String message = error.get("error").getAsString(); //$NON-NLS-1$
            assertTrue(message, message.contains("action='" + action + "'")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(message, message.contains("Report.Sales")); //$NON-NLS-1$
            assertTrue(message, message.contains("Display disposed")); //$NON-NLS-1$
            assertTrue(message, message.contains("re-open or clean the project")); //$NON-NLS-1$
            assertTrue(message, message.contains("retry")); //$NON-NLS-1$
        }
    }

    @Test
    public void testExactSchemaPropertiesRequiredAndEnums()
    {
        JsonObject schema = JsonParser.parseString(new DcsTool().getInputSchema()).getAsJsonObject();
        JsonObject properties = schema.getAsJsonObject("properties"); //$NON-NLS-1$
        assertEquals(PROPERTIES, properties.keySet());
        assertEquals(new LinkedHashSet<>(Arrays.asList("projectName", "fqn", "action", "type")), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            strings(schema.getAsJsonArray("required"))); //$NON-NLS-1$
        assertEquals(ACTIONS, strings(properties.getAsJsonObject("action").getAsJsonArray("enum"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(TYPES, strings(properties.getAsJsonObject("type").getAsJsonArray("enum"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(new LinkedHashSet<>(Arrays.asList("md", "xml")), //$NON-NLS-1$ //$NON-NLS-2$
            strings(properties.getAsJsonObject("format").getAsJsonArray("enum"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("object", properties.getAsJsonObject("body").get("type").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        JsonObject position = properties.getAsJsonObject("body").getAsJsonObject("properties")
            .getAsJsonObject("insertPosition");
        assertEquals("integer", position.get("type").getAsString());
        assertEquals(1, position.get("minimum").getAsInt());
        assertEquals("integer", properties.getAsJsonObject("limit").get("type").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("integer", properties.getAsJsonObject("offset").get("type").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        // The action prose must warn about the two destructive verbs, since their semantics are not
        // recoverable from the enum tokens alone.
        String actionDescription =
            properties.getAsJsonObject("action").get("description").getAsString(); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(actionDescription, actionDescription.contains("replace")); //$NON-NLS-1$
        assertTrue(actionDescription, actionDescription.contains("remove")); //$NON-NLS-1$
        String limitDescription =
            properties.getAsJsonObject("limit").get("description").getAsString(); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(limitDescription, limitDescription.contains("XML chunk characters")); //$NON-NLS-1$
        assertTrue(limitDescription, limitDescription.contains("default 100, maximum 1000")); //$NON-NLS-1$
        assertTrue(limitDescription, limitDescription.contains("default 40000")); //$NON-NLS-1$
    }

    @Test
    public void testMarkdownLimitPreservesOmissionAndLargeCharacterRequest()
    {
        assertNull(DcsXmlArguments.requestedLimit("md", false, 0)); //$NON-NLS-1$
        assertEquals(Integer.valueOf(100_000),
            DcsXmlArguments.requestedLimit("md", true, 100_000)); //$NON-NLS-1$
        assertEquals(Integer.valueOf(40_000),
            DcsXmlArguments.requestedLimit("xml", false, 40_000)); //$NON-NLS-1$
    }

    @Test
    public void testQueryEditsRequireAnExactDataSetUpdateWithoutQuery()
    {
        String node = "Report.Sales#/dataSets/Sales";
        for (String[] call : new String[][] {
            {"get", "dataSet", node}, {"options", "dataSet", node}, {"remove", "dataSet", node},
            {"replace", "dataSet", node}, {"upsert", "dataSet", node}, {"update", "field", node},
            {"update", "schema", "Report.Sales"}, {"update", "dataSet", "Report.Sales#/dataSets"},
            {"update", "dataSet", node + "/query"}
        })
        {
            var params = baseGet(call[2], call[1]);
            params.put("action", call[0]);
            params.put("body", "{\"queryEdits\":[{\"oldText\":\"1\",\"newText\":\"2\"}]}");
            String result = new DcsTool().execute(params);
            assertTrue(result, ToolResult.isErrorPayload(result));
            String error = JsonParser.parseString(result).getAsJsonObject().get("error").getAsString();
            assertTrue(error, error.contains("body.queryEdits"));
            assertTrue(error, error.contains("action='update', type='dataSet'"));
            assertTrue(error, error.contains("#/dataSets/<name>"));
        }
        var params = baseGet(node, "dataSet");
        params.put("action", "update");
        params.put("body", "{\"query\":\"SELECT 1\",\"queryEdits\":[{\"oldText\":\"1\",\"newText\":\"2\"}]}");
        String result = new DcsTool().execute(params);
        assertTrue(result, ToolResult.isErrorPayload(result));
        assertTrue(result, result.contains("Pass only one of body.queryEdits and body.query"));
    }

    @Test
    public void testAMutationIsRefusedWhileTheModelIsComputed()
    {
        // The metadata writers' gate runs before any EDT hand-off (the display included): a refused write
        // reaches no model.
        String building = "Project is building: the model or the reference index is still being computed. " //$NON-NLS-1$
            + "Please wait and retry."; //$NON-NLS-1$
        List<String> asked = new CopyOnWriteArrayList<>();
        var production = DcsDispatch.writeGate;
        DcsDispatch.writeGate = project -> {
            asked.add(project);
            return building;
        };
        try
        {
            String node = "Report.Sales#/dataSets/Sales"; //$NON-NLS-1$
            var update = baseGet(node, "dataSet"); //$NON-NLS-1$
            update.put("action", "update"); //$NON-NLS-1$ //$NON-NLS-2$
            update.put("body", "{\"query\":\"SELECT 1\"}"); //$NON-NLS-1$ //$NON-NLS-2$
            String refused = new DcsTool().execute(update);
            assertTrue(refused, ToolResult.isErrorPayload(refused));
            assertTrue(refused, refused.contains("still being computed")); //$NON-NLS-1$
            assertEquals(List.of("AnyProject"), asked); //$NON-NLS-1$
        }
        finally
        {
            DcsDispatch.writeGate = production;
        }
    }

    @Test
    public void testAnIllegalProjectNameIsAnsweredInARead()
    {
        var call = baseGet("Report.Sales#/dataSets/Sales", "dataSet"); //$NON-NLS-1$ //$NON-NLS-2$
        call.put("projectName", "bad/name"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(ToolResult.error(ProjectContext.notFoundMessage("bad/name")).toJson(), //$NON-NLS-1$
            new DcsTool().execute(call));
    }

    /** The workspace throws on such a name, so it is answered before the production gate resolves the project. */
    @Test
    public void testAnIllegalProjectNameIsAnsweredInAMutation()
    {
        var call = baseGet("Report.Sales#/dataSets/Sales", "dataSet"); //$NON-NLS-1$ //$NON-NLS-2$
        call.put("projectName", "bad/name"); //$NON-NLS-1$ //$NON-NLS-2$
        call.put("action", "update"); //$NON-NLS-1$ //$NON-NLS-2$
        call.put("body", "{\"query\":\"SELECT 1\"}"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(ToolResult.error(ProjectContext.notFoundMessage("bad/name")).toJson(), //$NON-NLS-1$
            new DcsTool().execute(call));
    }

    @Test
    public void testIndexAddressedMutationIsRefusedWithoutExpectedHash()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "AnyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("fqn", "Report.Sales#/variants/Main/settings/filter/items/0"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("action", "update"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("type", "filter"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("body", "{\"use\":false}"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new DcsTool().execute(params);
        assertTrue(result.contains("expectedHash is required")); //$NON-NLS-1$
        assertTrue(result.contains("action='get'")); //$NON-NLS-1$
    }

    @Test public void testInsertPositionRequiresTheObservedCollectionHash()
    {
        String result = new DcsTool().execute(Map.of("projectName", "AnyProject",
            "fqn", "Report.Sales#/defaultSettings/filter", "action", "upsert", "type", "filter",
            "body", "{\"insertPosition\":1,\"items\":[{}]}"));
        assertTrue(result, result.contains("expectedHash is required"));
        assertTrue(result, result.contains("body.insertPosition"));
        assertTrue(result, result.contains("action='get'"));
        assertTrue(ToolResult.isErrorPayload(result));
    }

    /**
     * A body at a node under the schema (a data-set link, a template, a grouping binding) is that
     * node's own body: it is not judged by the root member list, not trimmed to root members, and
     * not sent to the settings planner. Before #662 an update of #/dataSetLinks/0 was refused as
     * "Unknown schema body member", and a replace entered the settings planner.
     */
    @Test
    public void testASchemaNodeBodyIsNotRoutedAsARootBody()
    {
        String[][] cases = {
            {"update", "Report.Sales#/dataSetLinks/0", "{\"sourceExpression\":\"Key\"}"},
            {"replace", "Report.Sales#/dataSetLinks/0", "{\"sourceDataSet\":\"A\",\"destinationDataSet\":\"B\","
                + "\"sourceExpression\":\"K\",\"destinationExpression\":\"K\"}"},
            {"update", "Report.Sales#/templates/Totals", "{\"cells\":[{\"row\":0,\"col\":0,\"text\":\"x\"}]}"},
            {"replace", "Report.Sales#/groupTemplates/0", "{\"groupName\":\"G\",\"template\":\"T\"}"},
        };
        for (String[] item : cases)
        {
            JsonObject body = JsonParser.parseString(item[2]).getAsJsonObject();
            DcsSchemaRouting.SchemaBodyRoute route = DcsSchemaRouting.schemaBodyRoute(item[0], "schema", //$NON-NLS-1$
                DcsAddress.parse(item[1]).address(), body);
            assertNull(item[1] + ": " + route.membersError(), route.membersError());
            assertFalse(item[1], route.settingsWrite());
            assertEquals(item[1], body, route.schemaBody());
        }
        // The bare root keeps its split: settings members to the planner, the rest to the writer.
        JsonObject root = JsonParser.parseString("{\"templates\":[],\"defaultSettings\":{},\"bogus\":1}")
            .getAsJsonObject();
        DcsSchemaRouting.SchemaBodyRoute bare = DcsSchemaRouting.schemaBodyRoute("upsert", "schema", //$NON-NLS-1$ //$NON-NLS-2$
            DcsAddress.parse("Report.Sales").address(), root); //$NON-NLS-1$
        assertTrue(bare.membersError(), bare.membersError().contains("Unknown schema body member 'bogus'"));
        root.remove("bogus"); //$NON-NLS-1$
        bare = DcsSchemaRouting.schemaBodyRoute("upsert", "schema", DcsAddress.parse("Report.Sales").address(), root); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertNull(bare.membersError());
        assertTrue(bare.settingsWrite());
        assertTrue(bare.schemaBody().toString(), bare.schemaBody().has("templates")); //$NON-NLS-1$
        assertFalse(bare.schemaBody().toString(), bare.schemaBody().has("defaultSettings")); //$NON-NLS-1$
    }

    @Test
    public void testExactDataSetLinkMutationIsRefusedWithoutExpectedHash()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "AnyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("fqn", "Report.Sales#/dataSetLinks/0"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("action", "update"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("type", "schema"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("body", "{\"sourceDataSet\":\"Current\"}"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = new DcsTool().execute(params);

        assertTrue(result, result.contains("expectedHash is required")); //$NON-NLS-1$
        assertTrue(result, result.contains("Report.Sales#/dataSetLinks/0")); //$NON-NLS-1$
    }

    @Test
    public void testIdentityCollectionReplaceRequiresHashThroughStructuredErrorContract()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "AnyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("fqn", "Report.Sales#/dataSets"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("action", "replace"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("type", "dataSet"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("body", "{\"name\":\"Only\",\"type\":\"query\",\"query\":\"SELECT 1\"}"); //$NON-NLS-1$ //$NON-NLS-2$

        JsonObject result = JsonParser.parseString(new DcsTool().execute(params)).getAsJsonObject();

        assertFalse(result.get("success").getAsBoolean()); //$NON-NLS-1$
        String error = result.get("error").getAsString(); //$NON-NLS-1$
        assertTrue(error, error.contains("expectedHash is required")); //$NON-NLS-1$
        assertTrue(error, error.contains("Report.Sales#/dataSets")); //$NON-NLS-1$
        assertTrue(error, error.contains("action='get'")); //$NON-NLS-1$
    }

    @Test
    public void testStaleHashErrorNamesBothHashesAndTheFix()
    {
        DcsAddress.ParseResult parsed = DcsAddress.parse(
            "Report.Sales#/variants/Main/settings/filter/items/0"); //$NON-NLS-1$
        assertTrue(parsed.isSuccess());
        String error = DcsHashChecks.validateExpectedHash("aaaaaaaaaaaaaaaaaaaa", //$NON-NLS-1$
            "bbbbbbbbbbbbbbbbbbbb", parsed.address()); //$NON-NLS-1$
        assertNotNull(error);
        assertTrue(error.contains("aaaaaaaaaaaaaaaaaaaa")); //$NON-NLS-1$
        assertTrue(error.contains("bbbbbbbbbbbbbbbbbbbb")); //$NON-NLS-1$
        assertTrue(error.contains("Re-run dcs action='get'")); //$NON-NLS-1$
        assertTrue(error.contains("pass the new expectedHash")); //$NON-NLS-1$
        assertEquals(null, DcsHashChecks.validateExpectedHash("bbbbbbbbbbbbbbbbbbbb", //$NON-NLS-1$
            "bbbbbbbbbbbbbbbbbbbb", parsed.address())); //$NON-NLS-1$
    }

    @Test
    public void testBareSettingsReplaceWithAbsentRootDoesNotScanTheWholeDocument()
    {
        DcsAddress address = address("Report.Sales"); //$NON-NLS-1$
        DataCompositionSchema schema = schemaWithUnsupportedField();
        assertNull(DcsReplacementGuard.replaceRefusal(schema, null, "selection", address, DcsReplaceTestCatalogues.schema())); //$NON-NLS-1$

        DynamicListExtInfo dynamic = FormFactory.eINSTANCE.createDynamicListExtInfo();
        DataCompositionSchemaDataSetFieldFolder folder = com._1c.g5.v8.dt.dcs.model.schema
            .DcsFactory.eINSTANCE.createDataCompositionSchemaDataSetFieldFolder();
        folder.setDataPath("UnsupportedFolder"); //$NON-NLS-1$
        dynamic.getFields().add(folder);
        assertNull(DcsReplacementGuard.replaceRefusal(dynamic, null, "selection", address, DcsReplaceTestCatalogues.schema())); //$NON-NLS-1$
        assertNull(DcsReplacementGuard.replaceRefusal(dynamic, null, "userSettings", address, DcsReplaceTestCatalogues.schema())); //$NON-NLS-1$
    }

    @Test
    public void testBareUserSettingsAndVariantReplaceScanOnlyTheirActualTargets()
    {
        DcsAddress address = address("Report.Sales"); //$NON-NLS-1$
        DataCompositionSchema schema = schemaWithUnsupportedField();
        DataCompositionSettings settings = com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createDataCompositionSettings();
        schema.setDefaultSettings(settings);
        assertNull(DcsReplacementGuard.replaceRefusal(schema, settings, "userSettings", address, DcsReplaceTestCatalogues.schema())); //$NON-NLS-1$

        // A chart is modelled now; its nested output-parameter values are not.
        settings.getItems().add(com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createDataCompositionChart());
        assertNull("a fully modelled chart must not block a replacement", //$NON-NLS-1$
            DcsReplacementGuard.replaceRefusal(schema, settings, "userSettings", address, DcsReplaceTestCatalogues.schema())); //$NON-NLS-1$
        settings.getItems().add(chartWithNestedOutputParameter());
        assertNull(DcsReplacementGuard.replaceRefusal(schema, settings, "selection", address, DcsReplaceTestCatalogues.schema())); //$NON-NLS-1$
        String reportSettingsRefusal =
            DcsReplacementGuard.replaceRefusal(schema, settings, "userSettings", address, DcsReplaceTestCatalogues.schema()); //$NON-NLS-1$
        assertNotNull(reportSettingsRefusal);
        assertUnmodellableRefusal(reportSettingsRefusal);

        SettingsVariant variant = com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createSettingsVariant();
        variant.setName("Main"); //$NON-NLS-1$
        DataCompositionSettings variantSettings = com._1c.g5.v8.dt.dcs.model.settings.DcsFactory
            .eINSTANCE.createDataCompositionSettings();
        variant.setSettings(variantSettings);
        schema.getSettingsVariants().add(variant);
        assertNull(DcsReplacementGuard.replaceRefusal(schema, settings, "variant", address, DcsReplaceTestCatalogues.schema())); //$NON-NLS-1$

        variantSettings.getItems().add(chartWithNestedOutputParameter());
        String variantRefusal = DcsReplacementGuard.replaceRefusal(schema, settings, "variant", address, DcsReplaceTestCatalogues.schema()); //$NON-NLS-1$
        assertNotNull(variantRefusal);
        assertUnmodellableRefusal(variantRefusal);

        DynamicListExtInfo dynamic = FormFactory.eINSTANCE.createDynamicListExtInfo();
        dynamic.getFields().add(com._1c.g5.v8.dt.dcs.model.schema.DcsFactory.eINSTANCE
            .createDataCompositionSchemaDataSetFieldFolder());
        DataCompositionSettings listSettings = com._1c.g5.v8.dt.dcs.model.settings.DcsFactory
            .eINSTANCE.createDataCompositionSettings();
        dynamic.setListSettings(listSettings);
        assertNull(DcsReplacementGuard.replaceRefusal(dynamic, listSettings, "userSettings", address, DcsReplaceTestCatalogues.schema())); //$NON-NLS-1$
        listSettings.getItems().add(chartWithNestedOutputParameter());
        assertNull(DcsReplacementGuard.replaceRefusal(dynamic, listSettings, "selection", address, DcsReplaceTestCatalogues.schema())); //$NON-NLS-1$
        String listSettingsRefusal =
            DcsReplacementGuard.replaceRefusal(dynamic, listSettings, "userSettings", address, DcsReplaceTestCatalogues.schema()); //$NON-NLS-1$
        assertNotNull(listSettingsRefusal);
        assertUnmodellableRefusal(listSettingsRefusal);
    }

    @Test
    public void testDynamicListSettingsReplaceScansBareAndRelativePointerScopes()
    {
        String root = "Catalog.Products.Form.ListForm.Attribute.List"; //$NON-NLS-1$
        DynamicListExtInfo dynamic = FormFactory.eINSTANCE.createDynamicListExtInfo();
        DataCompositionSettings listSettings = com._1c.g5.v8.dt.dcs.model.settings.DcsFactory
            .eINSTANCE.createDataCompositionSettings();
        dynamic.setListSettings(listSettings);
        listSettings.getItems().add(chartWithNestedOutputParameter());

        String bare = DcsReplacementGuard.replaceRefusal(dynamic, listSettings, "userSettings", //$NON-NLS-1$
            address(root), DcsReplaceTestCatalogues.schema());
        assertNotNull("the established bare-root scan must remain guarded", bare); //$NON-NLS-1$
        assertUnmodellableRefusal(bare);

        String settingsPointer = DcsReplacementGuard.replaceRefusal(dynamic, listSettings, "userSettings", //$NON-NLS-1$
            address(root + "#/listSettings"), DcsReplaceTestCatalogues.schema()); //$NON-NLS-1$
        assertNotNull("a pointer to the whole non-containment settings root must be guarded", //$NON-NLS-1$
            settingsPointer);
        assertUnmodellableRefusal(settingsPointer);

        String itemPointer = DcsReplacementGuard.replaceRefusal(dynamic, listSettings, "grouping", //$NON-NLS-1$
            address(root + "#/listSettings/items/0"), DcsReplaceTestCatalogues.schema()); //$NON-NLS-1$
        assertNotNull("the relative pointer must line up with the scanned chart address", //$NON-NLS-1$
            itemPointer);
        assertUnmodellableRefusal(itemPointer);

        assertNull("a sibling holder replacement does not discard the chart", //$NON-NLS-1$
            DcsReplacementGuard.replaceRefusal(dynamic, listSettings, "selection", //$NON-NLS-1$
                address(root + "#/listSettings/selection"), DcsReplaceTestCatalogues.schema())); //$NON-NLS-1$
    }

    @Test
    public void testAnnotationsMatchFixedMixedReadWriteContract()
    {
        ToolAnnotations annotations = new DcsTool().getAnnotations();
        assertNotNull(annotations);
        assertEquals(Boolean.FALSE, annotations.getReadOnlyHint());
        assertEquals(Boolean.TRUE, annotations.getDestructiveHint());
        assertEquals(Boolean.FALSE, annotations.getOpenWorldHint());
    }

    @Test
    public void testXmlFormatRefusesFragmentAddress()
    {
        Map<String, String> params = baseGet("Report.Sales#/parameters/Period", "schema"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("format", "xml"); //$NON-NLS-1$ //$NON-NLS-2$

        assertXmlFormatRefusal(new DcsTool().execute(params), "action='get'", "type='schema'", //$NON-NLS-1$ //$NON-NLS-2$
            "#/parameters/Period"); //$NON-NLS-1$
    }

    @Test
    public void testXmlFormatRefusesNonSchemaType()
    {
        Map<String, String> params = baseGet("Report.Sales", "dataSet"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("format", "xml"); //$NON-NLS-1$ //$NON-NLS-2$

        assertXmlFormatRefusal(new DcsTool().execute(params), "action='get'", "type='dataSet'", //$NON-NLS-1$ //$NON-NLS-2$
            "Report.Sales"); //$NON-NLS-1$
    }

    @Test
    public void testXmlFormatRefusesWriteAction()
    {
        Map<String, String> params = baseGet("Report.Sales", "schema"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("action", "replace"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("format", "xml"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("body", "{\"xml\":\"<DataCompositionSchema/>\"}"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("expectedHash", "00000000000000000000"); //$NON-NLS-1$ //$NON-NLS-2$

        assertXmlFormatRefusal(new DcsTool().execute(params), "action='replace'", "type='schema'", //$NON-NLS-1$ //$NON-NLS-2$
            "Report.Sales"); //$NON-NLS-1$
    }

    @Test
    public void testXmlBodyIsMutuallyExclusiveWithStructuredSchemaMembers()
    {
        Map<String, String> params = baseGet("Report.Sales", "schema"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("action", "replace"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("body", "{\"xml\":\"<DataCompositionSchema/>\",\"parameters\":[]}"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("expectedHash", "00000000000000000000"); //$NON-NLS-1$ //$NON-NLS-2$

        String result = new DcsTool().execute(params);
        assertTrue(result, result.contains("body.xml is mutually exclusive")); //$NON-NLS-1$
        assertTrue(result, result.contains("parameters")); //$NON-NLS-1$
        assertTrue(result, result.contains("not both")); //$NON-NLS-1$
    }

    @Test
    public void testInvalidXmlBodyValuesExplainNoWriteAndRecovery()
    {
        for (String xml : new String[] {"\"\"", "\"   \"", "42", "true", "{}", "[]"})
        {
            var params = baseGet("Report.Sales", "schema");
            params.put("action", "replace");
            params.put("body", "{\"xml\":" + xml + "}");
            params.put("expectedHash", "00000000000000000000");

            String result = new DcsTool().execute(params);

            assertTrue(result, result.contains("body.xml must be a non-empty string"));
            assertTrue(result, result.contains("nothing was written"));
            assertTrue(result, result.contains("retry with the complete DataCompositionSchema XML"));
            assertTrue(result, result.contains("action='get', type='schema', format='xml'"));
        }
    }

    @Test
    public void testExactIntegerValidationPreservesPublicErrors()
    {
        for (String key : new String[] {"limit", "offset"})
        {
            for (String raw : new String[] {"1.0000000000000001", "2147483647.00000001", "1.5", "NaN", "2147483648"})
            {
                var params = baseGet("Report.Sales", "schema");
                params.put(key, raw);
                String error = JsonParser.parseString(new DcsTool().execute(params))
                    .getAsJsonObject().get("error").getAsString();
                assertEquals(key + " '" + raw + "' is not an integer. " + (key.equals("limit")
                    ? "Pass a whole number; Markdown collection reads clamp it to 1..1000 items, "
                        + "while exact-value and XML reads bound it by their serialized-character output envelope."
                    : "Pass a zero-based whole-number offset."), error);
            }
        }
        var negative = baseGet("Report.Sales", "schema");
        negative.put("offset", "-1.0");
        assertEquals("offset '-1' is negative. Pass offset=0 or a later zero-based collection offset.",
            JsonParser.parseString(new DcsTool().execute(negative)).getAsJsonObject().get("error").getAsString());
    }

    private static Map<String, String> baseGet(String fqn, String type)
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "AnyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("fqn", fqn); //$NON-NLS-1$
        params.put("action", "get"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("type", type); //$NON-NLS-1$
        return params;
    }

    private static DataCompositionSchema schemaWithUnsupportedField()
    {
        DataCompositionSchema schema = com._1c.g5.v8.dt.dcs.model.schema.DcsFactory.eINSTANCE
            .createDataCompositionSchema();
        DataCompositionSchemaDataSetQuery dataSet = com._1c.g5.v8.dt.dcs.model.schema.DcsFactory
            .eINSTANCE.createDataCompositionSchemaDataSetQuery();
        dataSet.setName("Sales"); //$NON-NLS-1$
        dataSet.setQuery("SELECT 1"); //$NON-NLS-1$
        DataCompositionSchemaDataSetFieldFolder folder = com._1c.g5.v8.dt.dcs.model.schema
            .DcsFactory.eINSTANCE.createDataCompositionSchemaDataSetFieldFolder();
        folder.setDataPath("UnsupportedFolder"); //$NON-NLS-1$
        dataSet.getFields().add(folder);
        schema.getDataSets().add(dataSet);
        return schema;
    }

    private static DcsAddress address(String value)
    {
        DcsAddress.ParseResult parsed = DcsAddress.parse(value);
        assertTrue(value, parsed.isSuccess());
        return parsed.address();
    }

    private static void assertXmlFormatRefusal(String result, String action, String type, String address)
    {
        assertTrue(result, result.contains("format='xml' is not allowed")); //$NON-NLS-1$
        assertTrue(result, result.contains(action));
        assertTrue(result, result.contains(type));
        assertTrue(result, result.contains(address));
        assertTrue(result, result.contains("only with action='get', type='schema'")); //$NON-NLS-1$
        assertTrue(result, result.contains("bare root FQN")); //$NON-NLS-1$
    }

    /** A chart whose chart-type output parameter carries nested values, which V1 cannot model. */
    private static DataCompositionChart chartWithNestedOutputParameter()
    {
        com._1c.g5.v8.dt.dcs.model.settings.DcsFactory factory =
            com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE;
        DataCompositionChart chart = factory.createDataCompositionChart();
        DataCompositionChartOutputParameterValues output =
            factory.createDataCompositionChartOutputParameterValues();
        SettingsParameterValue chartType = factory.createSettingsParameterValue();
        chartType.getNestedParameterValues().add(factory.createSettingsParameterValue());
        output.getItems().add(chartType);
        chart.setOutputParameters(output);
        return chart;
    }

    private static void assertUnmodellableRefusal(String error)
    {
        assertTrue(error, error.contains("cannot model")); //$NON-NLS-1$
        assertTrue(error, error.contains("SettingsParameterValue")); //$NON-NLS-1$
        assertTrue(error, error.contains("/outputParameters/items/0")); //$NON-NLS-1$
        assertFalse(error, error.contains("no public DCS type")); //$NON-NLS-1$
    }

    private static Set<String> strings(JsonArray values)
    {
        Set<String> result = new LinkedHashSet<>();
        for (JsonElement value : values)
        {
            result.add(value.getAsString());
        }
        return result;
    }
}
