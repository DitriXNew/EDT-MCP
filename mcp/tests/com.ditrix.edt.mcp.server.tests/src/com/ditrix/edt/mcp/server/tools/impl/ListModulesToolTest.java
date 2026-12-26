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
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.utils.HeadlessReadFixture;

/**
 * Tests for {@link ListModulesTool}.
 * <p>
 * Covers tool metadata, the input schema, the dynamic result file name, the argument validation,
 * and the listing over real workspace files: every row is a module address ({@code fqn} +
 * {@code moduleType}) or an outside-metadata file, never a module path.
 */
public class ListModulesToolTest
{
    @Test
    public void testName()
    {
        assertEquals("list_modules", new ListModulesTool().getName()); //$NON-NLS-1$
    }

    @Test
    public void testNameConstant()
    {
        assertEquals(ListModulesTool.NAME, new ListModulesTool().getName());
    }

    @Test
    public void testResponseTypeMarkdown()
    {
        assertEquals(ResponseType.MARKDOWN, new ListModulesTool().getResponseType());
    }

    @Test
    public void testDescriptionNotEmpty()
    {
        String desc = new ListModulesTool().getDescription();
        assertNotNull(desc);
        assertTrue(desc.length() > 0);
    }

    @Test
    public void testDescriptionSteersToGuideAndStructure()
    {
        String desc = new ListModulesTool().getDescription();
        // The lean description must point at the on-demand guide and at the
        // companion per-module tool, not duplicate the full parameter list.
        assertTrue("description must steer to the on-demand guide", //$NON-NLS-1$
            desc.contains("get_tool_guide('list_modules')")); //$NON-NLS-1$
        assertTrue("description must point at get_module_structure for in-module detail", //$NON-NLS-1$
            new ListModulesTool().getGuide().contains("get_module_structure")); //$NON-NLS-1$
    }

    @Test
    public void testSchemaDeclaresParameters()
    {
        String schema = new ListModulesTool().getInputSchema();
        assertNotNull(schema);
        assertTrue(schema.contains("\"projectName\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"metadataType\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"fqn\"")); //$NON-NLS-1$
        assertFalse("objectName is retired", schema.contains("\"objectName\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(schema.contains("\"nameFilter\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"limit\"")); //$NON-NLS-1$
        // metadataType is now a declared enum (schema honours the closed value set).
        assertTrue("metadataType must declare an enum", schema.contains("\"enum\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("enum must list a known value", schema.contains("commonModules")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testSchemaEnumListsEveryHandledType()
    {
        // The closed metadataType value set must enumerate every type the execute()
        // switch handles (a mismatch would let a client send a value the tool rejects,
        // or omit one it accepts). "all" is the default whole-project scan.
        String schema = new ListModulesTool().getInputSchema();
        String[] types = { "all", "catalogs", "documents", "commonModules", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "informationRegisters", "accumulationRegisters", "enums", "reports", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "dataProcessors", "exchangePlans", "businessProcesses", "tasks", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "commonCommands", "commonForms", "webServices", "httpServices", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "constants", "chartsOfCharacteristicTypes", "chartsOfAccounts", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "chartsOfCalculationTypes", "accountingRegisters", "calculationRegisters", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "documentJournals", "sequences", "filterCriteria", "settingsStorages", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "externalDataSources", "integrationServices", "bots", "webSocketClients" }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        for (String type : types)
        {
            assertTrue("metadataType enum must list '" + type + "'", //$NON-NLS-1$ //$NON-NLS-2$
                schema.contains("\"" + type + "\"")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void testCommonTemplatesIsRefusedByListModulesButAcceptedBySearchInCode()
    {
        String schema = new ListModulesTool().getInputSchema();
        assertFalse("list_modules must not offer commonTemplates", //$NON-NLS-1$
            schema.contains("commonTemplates")); //$NON-NLS-1$

        Map<String, String> params = new HashMap<>();
        params.put("projectName", "P"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("metadataType", "commonTemplates"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new ListModulesTool().execute(params);
        assertTrue(result, result.contains("Unknown metadata type: commonTemplates")); //$NON-NLS-1$
        int supported = result.indexOf("Supported:"); //$NON-NLS-1$
        assertTrue(result, supported >= 0);
        assertFalse(result, result.substring(supported).contains("commonTemplates")); //$NON-NLS-1$

        // search_in_code still accepts it for its text-template mode.
        String search = new SearchInCodeTool().execute(Map.of(
            "projectName", "P", "query", "x", "metadataType", "commonTemplates")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertFalse(search, search.contains("Unknown metadataType")); //$NON-NLS-1$
        assertTrue(search, search.contains("requires includeTextTemplates=true")); //$NON-NLS-1$
    }

    @Test
    public void testMetadataTypeFiltersEveryModuleBearingKind() throws Exception
    {
        try (var fixture = new HeadlessReadFixture())
        {
            fixture.file("src/Enums/Choice/ManagerModule.bsl", ""); //$NON-NLS-1$ //$NON-NLS-2$
            fixture.file("src/ChartsOfAccounts/Accounts/ManagerModule.bsl", ""); //$NON-NLS-1$ //$NON-NLS-2$
            fixture.file("src/Sequences/Numbering/RecordSetModule.bsl", ""); //$NON-NLS-1$ //$NON-NLS-2$
            fixture.file("src/AccountingRegisters/Ledger/RecordSetModule.bsl", ""); //$NON-NLS-1$ //$NON-NLS-2$
            fixture.file("src/CalculationRegisters/Payroll/RecordSetModule.bsl", ""); //$NON-NLS-1$ //$NON-NLS-2$
            fixture.file("src/ChartsOfCharacteristicTypes/Kinds/ManagerModule.bsl", ""); //$NON-NLS-1$ //$NON-NLS-2$
            fixture.file("src/ChartsOfCalculationTypes/Rates/ManagerModule.bsl", ""); //$NON-NLS-1$ //$NON-NLS-2$
            fixture.file("src/DocumentJournals/Journal/ManagerModule.bsl", ""); //$NON-NLS-1$ //$NON-NLS-2$
            fixture.file("src/FilterCriteria/Filter/ManagerModule.bsl", ""); //$NON-NLS-1$ //$NON-NLS-2$
            fixture.file("src/SettingsStorages/Store/ManagerModule.bsl", ""); //$NON-NLS-1$ //$NON-NLS-2$
            fixture.file("src/ExternalDataSources/Source/Tables/T/ManagerModule.bsl", ""); //$NON-NLS-1$ //$NON-NLS-2$
            fixture.file("src/IntegrationServices/Service/Module.bsl", ""); //$NON-NLS-1$ //$NON-NLS-2$
            fixture.file("src/Bots/Bot/Module.bsl", ""); //$NON-NLS-1$ //$NON-NLS-2$
            fixture.file("src/WebSocketClients/Client/Module.bsl", ""); //$NON-NLS-1$ //$NON-NLS-2$
            String[][] filters = {
                { "enums", "Enum.Choice", "ManagerModule" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                { "chartsOfAccounts", "ChartOfAccounts.Accounts", "ManagerModule" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                { "sequences", "Sequence.Numbering", "RecordSetModule" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                { "accountingRegisters", "AccountingRegister.Ledger", "RecordSetModule" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                { "calculationRegisters", "CalculationRegister.Payroll", "RecordSetModule" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                { "chartsOfCharacteristicTypes", "ChartOfCharacteristicTypes.Kinds", "ManagerModule" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                { "chartsOfCalculationTypes", "ChartOfCalculationTypes.Rates", "ManagerModule" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                { "documentJournals", "DocumentJournal.Journal", "ManagerModule" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                { "filterCriteria", "FilterCriterion.Filter", "ManagerModule" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                { "settingsStorages", "SettingsStorage.Store", "ManagerModule" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                { "externalDataSources", "ExternalDataSource.Source.Table.T", "ManagerModule" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                { "integrationServices", "IntegrationService.Service", "Module" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                { "bots", "Bot.Bot", "Module" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                { "webSocketClients", "WebSocketClient.Client", "Module" } }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            for (String[] filter : filters)
            {
                String result = fixture.call(new ListModulesTool(), Map.of("metadataType", filter[0])); //$NON-NLS-1$
                String row = "| " + filter[1] + " | " + filter[2] + " |"; //$NON-NLS-1$ //$NON-NLS-2$
                assertTrue(result, result.contains(row));
                assertTrue(result, result.contains("**Total:** 1 modules")); //$NON-NLS-1$
            }
        }
    }

    @Test
    public void testOutputSchemaIsNullForMarkdownTool()
    {
        // A MARKDOWN tool returns content, not structuredContent, so it must leave
        // the output schema at the interface default of null.
        assertNull(new ListModulesTool().getOutputSchema());
    }

    @Test
    public void testGuideHasMigratedDetail()
    {
        String guide = new ListModulesTool().getGuide();
        assertNotNull(guide);
        assertTrue(guide.length() > 0);
        // Detail moved out of the description/schema into the on-demand guide.
        assertTrue(guide.contains("moduleType")); //$NON-NLS-1$
        assertTrue(guide.contains("outsideMetadata")); //$NON-NLS-1$
        assertTrue(guide.contains("nameFilter")); //$NON-NLS-1$
    }

    // ==================== Dynamic result file name (pure, no workbench) ====================

    @Test
    public void testResultFileNameUsesLowercasedProjectName()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("modules-myproject.md", //$NON-NLS-1$
            new ListModulesTool().getResultFileName(params));
    }

    @Test
    public void testResultFileNameFallsBackWhenProjectNameMissing()
    {
        // No projectName key → the static fallback file name.
        assertEquals("modules-list.md", //$NON-NLS-1$
            new ListModulesTool().getResultFileName(new HashMap<>()));
    }

    @Test
    public void testResultFileNameFallsBackOnBlankProjectName()
    {
        // An empty projectName is treated the same as a missing one.
        Map<String, String> params = new HashMap<>();
        params.put("projectName", ""); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("modules-list.md", //$NON-NLS-1$
            new ListModulesTool().getResultFileName(params));
    }

    // ==================== Argument validation (no live workbench needed) ====================

    @Test
    public void testMissingProjectName()
    {
        Map<String, String> params = new HashMap<>();
        String result = new ListModulesTool().execute(params);
        assertTrue(result.contains("projectName is required")); //$NON-NLS-1$
    }

    @Test
    public void testMissingProjectNameCarriesDiscoveryHint()
    {
        // The required-argument error must steer the caller to list_projects.
        String result = new ListModulesTool().execute(new HashMap<>());
        assertTrue("error must point at list_projects for discovery", //$NON-NLS-1$
            result.contains("Use list_projects")); //$NON-NLS-1$
    }

    @Test
    public void testBlankProjectNameIsError()
    {
        // An empty projectName is treated as missing and short-circuits before any
        // workbench access (extractStringArgument is empty → requireArgument fails).
        Map<String, String> params = new HashMap<>();
        params.put("projectName", ""); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new ListModulesTool().execute(params);
        assertTrue(result.contains("projectName is required")); //$NON-NLS-1$
    }

    @Test
    public void testNullParamsIsError()
    {
        // requireArgument tolerates a null params map and returns the error JSON
        // rather than throwing, well before any PlatformUI call.
        String result = new ListModulesTool().execute(null);
        assertTrue(result.contains("projectName is required")); //$NON-NLS-1$
    }
    @Test
    public void testUnknownMetadataTypeIsRefusedWithTheSupportedList()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "P"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("metadataType", "gadgets"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new ListModulesTool().execute(params);
        assertTrue(result, result.contains("Unknown metadata type: gadgets")); //$NON-NLS-1$
        assertTrue(result, result.contains("commonModules")); //$NON-NLS-1$
        assertTrue(result, result.contains("chartsOfAccounts")); //$NON-NLS-1$
        assertTrue(result, result.contains("sequences")); //$NON-NLS-1$
    }

    @Test public void headlessReadResolvesTheNamedObjectInBmAndListsAllFromCoreFiles() throws Exception
    {
        try (var fixture = new HeadlessReadFixture())
        {
            // The English type token on both Names, then the Russian one.
            for (String type : new String[] { "CommonModule", "\u041e\u0431\u0449\u0438\u0439\u041c\u043e\u0434\u0443\u043b\u044c" }) //$NON-NLS-1$ //$NON-NLS-2$
            {
                for (String name : new String[] { "EnglishName", "\u041a\u043e\u0434" }) //$NON-NLS-1$ //$NON-NLS-2$
                {
                    Map<String, String> request = Map.of("metadataType", "commonModules", "fqn", type + "." + name); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                    String result = fixture.call(new ListModulesTool(), request);
                    assertTrue(result, result.contains("| fqn | moduleType |")); //$NON-NLS-1$
                    assertTrue(result, result.contains("| CommonModule." + name + " | Module |")); //$NON-NLS-1$ //$NON-NLS-2$
                    assertTrue(result, result.contains("**Total:** 1 modules")); //$NON-NLS-1$
                    assertFalse(result, result.contains("src/") || result.contains(".bsl")); //$NON-NLS-1$ //$NON-NLS-2$
                    assertEquals(result, fixture.callWindowed(new ListModulesTool(), request));
                }
            }
            int reads = fixture.reads;
            String all = fixture.call(new ListModulesTool(), Map.of());
            assertTrue(all, all.contains("| CommonModule.\u041a\u043e\u0434 | Module |")); //$NON-NLS-1$
            assertTrue(all, all.contains("| CommonModule.EnglishName | Module |")); //$NON-NLS-1$
            assertEquals("Filesystem mode needs no BM task", reads, fixture.reads); //$NON-NLS-1$
            // A synonym is not a Name.
            String refused = fixture.call(new ListModulesTool(),
                Map.of("metadataType", "commonModules", "fqn", "CommonModule.Translated \u041a\u043e\u0434")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            assertTrue(refused, refused.contains("\"success\":false")); //$NON-NLS-1$
            assertFalse(refused, refused.contains("| CommonModule.\u041a\u043e\u0434 |")); //$NON-NLS-1$
        }
    }

    @Test
    public void testAnUnknownObjectAndAnObjectOfAnotherTypeAreRefused() throws Exception
    {
        try (var fixture = new HeadlessReadFixture())
        {
            String unknown = fixture.call(new ListModulesTool(), Map.of("fqn", "CommonModule.Missing")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(unknown, unknown.contains("No metadata object 'CommonModule.Missing' in project '" //$NON-NLS-1$
                + fixture.name() + "'")); //$NON-NLS-1$
            assertTrue(unknown, unknown.contains("get_metadata_objects")); //$NON-NLS-1$
            String mismatch = fixture.call(new ListModulesTool(),
                Map.of("metadataType", "catalogs", "fqn", "CommonModule.EnglishName")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            assertTrue(mismatch, mismatch.contains("'CommonModule.EnglishName' is not one of the catalogs")); //$NON-NLS-1$
            String badType = fixture.call(new ListModulesTool(), Map.of("fqn", "Gadget.X")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(badType, badType.contains("\"success\":false")); //$NON-NLS-1$
        }
    }

    @Test
    public void testNameFilterMatchesTheAddressLabel() throws Exception
    {
        try (var fixture = new HeadlessReadFixture())
        {
            String result = fixture.call(new ListModulesTool(), Map.of("nameFilter", "englishname module")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(result, result.contains("| CommonModule.EnglishName | Module |")); //$NON-NLS-1$
            assertFalse(result, result.contains("\u041a\u043e\u0434")); //$NON-NLS-1$
            assertTrue(result, result.contains("**Total:** 1 modules")); //$NON-NLS-1$
        }
    }

    /**
     * Every file is named by its address: a common form by itself, an object's form by its form, an object
     * module by its object. A file no address names - a base form's module, the Designer export layout - is
     * listed as an outside-metadata file.
     */
    @Test
    public void testRowsAreAddressesAndUnaddressableFilesAreOutsideMetadata() throws Exception
    {
        try (var fixture = new HeadlessReadFixture())
        {
            fixture.file("src/CommonForms/F/Module.bsl", ""); //$NON-NLS-1$ //$NON-NLS-2$
            fixture.file("src/Catalogs/X/Forms/F/Module.bsl", ""); //$NON-NLS-1$ //$NON-NLS-2$
            fixture.file("src/Catalogs/X/ObjectModule.bsl", ""); //$NON-NLS-1$ //$NON-NLS-2$
            fixture.file("src/Catalogs/X/Forms/F/BaseForm/Module.bsl", ""); //$NON-NLS-1$ //$NON-NLS-2$
            fixture.file("src/CommonForms/G/BaseForm/Module.bsl", ""); //$NON-NLS-1$ //$NON-NLS-2$
            fixture.file("src/Catalogs/X/Forms/F/Ext/Form/Module.bsl", ""); //$NON-NLS-1$ //$NON-NLS-2$
            String all = fixture.call(new ListModulesTool(), Map.of());
            assertTrue(all, all.contains("| CommonForm.F | Module |")); //$NON-NLS-1$
            assertTrue(all, all.contains("| Catalog.X.Form.F | Module |")); //$NON-NLS-1$
            assertTrue(all, all.contains("| Catalog.X | ObjectModule |")); //$NON-NLS-1$
            assertFalse(all, all.contains("FormModule")); //$NON-NLS-1$
            for (String unaddressable : new String[] { "src/Catalogs/X/Forms/F/BaseForm/Module.bsl", //$NON-NLS-1$
                "src/CommonForms/G/BaseForm/Module.bsl", "src/Catalogs/X/Forms/F/Ext/Form/Module.bsl" }) //$NON-NLS-1$ //$NON-NLS-2$
            {
                assertTrue(all, all.contains("| " + unaddressable + " | outsideMetadata |")); //$NON-NLS-1$ //$NON-NLS-2$
            }
            String forms = fixture.call(new ListModulesTool(), Map.of("metadataType", "commonForms")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(forms, forms.contains("| CommonForm.F | Module |")); //$NON-NLS-1$
            assertFalse(forms, forms.contains("Catalog.X")); //$NON-NLS-1$
        }
    }

    @Test
    public void testRestartFailureIsRetriedOnceAndSucceeds() throws Exception
    {
        try (HeadlessReadFixture fixture = new HeadlessReadFixture())
        {
            fixture.failConfigurationLookups(HeadlessReadFixture.restartNpe());
            String result = fixture.call(new ListModulesTool(),
                Map.of("metadataType", "commonModules", "fqn", "CommonModule.EnglishName"));
            assertFalse(result, result.contains("EDT was restarting"));
            assertTrue(result, result.contains("| CommonModule.EnglishName | Module |"));
            verify(fixture.configurations, times(2)).getConfiguration(fixture.project());
        }
    }

    @Test
    public void testRepeatedRestartFailureAnswersRetryableError() throws Exception
    {
        try (HeadlessReadFixture fixture = new HeadlessReadFixture())
        {
            fixture.failConfigurationLookups(HeadlessReadFixture.restartNpe(),
                HeadlessReadFixture.restartNpe());
            String result = fixture.call(new ListModulesTool(),
                Map.of("metadataType", "commonModules", "fqn", "CommonModule.EnglishName"));
            assertTrue(result, result.contains(
                "EDT was restarting the context of project '" + fixture.name() + "'"));
            assertTrue(result, result.contains("\"success\":false"));
            verify(fixture.configurations, times(2)).getConfiguration(fixture.project());
        }
    }

    @Test
    public void testOrdinaryFailureIsNotRetried() throws Exception
    {
        try (HeadlessReadFixture fixture = new HeadlessReadFixture())
        {
            fixture.failConfigurationLookups(new IllegalStateException("boom"));
            String result = fixture.call(new ListModulesTool(),
                Map.of("metadataType", "commonModules", "fqn", "CommonModule.EnglishName"));
            assertEquals(ToolResult.error("boom").toJson(), result);
            verify(fixture.configurations, times(1)).getConfiguration(fixture.project());
        }
    }

    @Test
    public void pageNamesTheNextOffsetAndSkipsThePreviousRows()
    {
        var modules = java.util.List.of(
            com.ditrix.edt.mcp.server.utils.ModuleAddressAnswer.ofPath("src/CommonModules/First/Module.bsl"),
            com.ditrix.edt.mcp.server.utils.ModuleAddressAnswer.ofPath("src/CommonModules/Второй/Module.bsl"));
        String first = ListModulesTool.formatOutput("P", modules, 1, 0, "all", "");
        assertTrue(first, first.contains("2 modules (showing 1-1 of 2; next page: offset=1)"));
        assertTrue(first.contains("| CommonModule.First | Module |"));
        assertFalse(first.contains("Второй"));
        String last = ListModulesTool.formatOutput("P", modules, 1, 1, "all", "");
        assertTrue(last, last.contains("2 modules (showing 2-2 of 2)"));
        assertTrue(last.contains("| CommonModule.Второй | Module |"));
        assertFalse(last.contains("First"));
    }
}
