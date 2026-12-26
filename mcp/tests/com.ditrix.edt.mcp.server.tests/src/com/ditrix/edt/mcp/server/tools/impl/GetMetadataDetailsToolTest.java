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

import com.ditrix.edt.mcp.server.tools.metadata.details.AssignableProperties;
import com.ditrix.edt.mcp.server.tools.metadata.details.PropertyState;
import com.ditrix.edt.mcp.server.tools.metadata.details.ControlledMismatches;
import com.ditrix.edt.mcp.server.tools.metadata.details.FormDetails;
import com.ditrix.edt.mcp.server.tools.metadata.details.MetadataDetailsRead;
import com.ditrix.edt.mcp.server.tools.metadata.details.MetadataResolution;
import com.ditrix.edt.mcp.server.tools.metadata.details.PredefinedItemView;
import com.ditrix.edt.mcp.server.tools.metadata.details.SectionCommands;
import com.ditrix.edt.mcp.server.tools.metadata.details.TypeSpecificProperties;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EEnumLiteral;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.junit.Test;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com._1c.g5.v8.dt.rights.IRightInfosService;
import com._1c.g5.v8.dt.rights.model.RightsFactory;
import com.ditrix.edt.mcp.server.utils.EdtAccess;

import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogCodeType;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogForm;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCharacteristicTypes;
import com._1c.g5.v8.dt.metadata.mdclass.CommonForm;
import com._1c.g5.v8.dt.metadata.mdclass.CommonModule;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.Constant;
import com._1c.g5.v8.dt.metadata.mdclass.Indexing;
import com._1c.g5.v8.dt.metadata.mdclass.InformationRegister;
import com._1c.g5.v8.dt.metadata.mdclass.InformationRegisterDimension;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.ReturnValuesReuse;
import com._1c.g5.v8.dt.metadata.mdclass.ScheduledJob;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.utils.ControlledMetadataProperties.Row;
import com.ditrix.edt.mcp.server.utils.ControlledMetadataProperties.Status;
import com.ditrix.edt.mcp.server.utils.FormMemberAddress;
import com.ditrix.edt.mcp.server.utils.HeadlessReadFixture;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataScopeTestFixtures;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;
import com.google.gson.JsonPrimitive;

/**
 * Tests for {@link GetMetadataDetailsTool}.
 * <p>
 * Covers tool metadata, the input/output schema, the pure {@code getResultFileName}
 * override, the pure failure-formatting helpers, and the projectName/objectFqns
 * required-argument validation (presence, precedence, discovery hint, structured
 * error envelope, empty-array branch) that returns before the first
 * {@code PlatformUI.getWorkbench()} call — the EDT boundary. Resolving the objects
 * needs a live configuration and is covered by the E2E suite.
 */
public class GetMetadataDetailsToolTest
{
    @Test
    public void objectRightReadsDefaultsInBothDialectsAndPagesRoles() throws Exception
    {
        try (var fixture = new HeadlessReadFixture())
        {
            var tool = new GetMetadataDetailsTool();
            var md = MdClassFactory.eINSTANCE;
            var target = md.createCatalog();
            target.setName("Товары");
            target.getSynonym().put("en", "Goods");
            fixture.config.getCatalogs().add(target);
            var attribute = md.createCatalogAttribute();
            attribute.setName("Price");
            target.getAttributes().add(attribute);
            var infos = mock(IRightInfosService.class);
            when(EdtAccess.editors().getRightInfosService()).thenReturn(infos);
            var rights = RightsFactory.eINSTANCE;
            var read = rights.createRight();
            read.setName("Read");
            read.setNameRu("Чтение");
            var view = rights.createRight();
            view.setName("View");
            when(infos.getEClassRights(target, target.eClass())).thenReturn(java.util.Set.of(read));
            when(infos.getEClassRights(attribute, attribute.eClass())).thenReturn(java.util.Set.of(view));
            for (String name : List.of("Sales", "Кассир"))
            {
                var role = md.createRole();
                role.setName(name);
                var matrix = rights.createRoleDescription();
                matrix.setSetForNewObjects(name.equals("Sales"));
                matrix.setSetForAttributesByDefault(name.equals("Кассир"));
                role.setRights(matrix);
                fixture.config.getRoles().add(role);
            }
            String first = fixture.callWindowed(tool, Map.of("objectFqns", "[\"Catalog.Товары\"]", "right", "Read", "limit", "1"));
            fixture.assertWindowedReadsStayedOnCaller(false);
            assertTrue(first, first.contains("**Roles:** 2 (showing 1-1 of 2; next page: offset=1)"));
            assertTrue(first, first.contains("| Role.Sales | Read | allowed | set rights for new objects | no |"));
            assertFalse(first, first.contains("Кассир"));
            String second = fixture.call(tool, Map.of("objectFqns", "[\"Справочник.Товары\"]",
                "right", "Чтение", "offset", "1"));
            assertTrue(second, second.contains("| Role.Кассир | Read | denied | set rights for new objects | no |"));
            assertFalse(second, second.contains("Sales"));
            String member = fixture.call(tool, Map.of("objectFqns", "[\"Catalog.Товары.Attribute.Price\"]", "right", "View"));
            assertTrue(member, member.contains("| Role.Кассир | View | allowed | set rights for attributes by default | no |"));
            assertTrue(member, member.contains("| Role.Sales | View | denied | set rights for attributes by default | no |"));
            String refused = fixture.call(tool, Map.of("objectFqns", "[\"Catalog.Goods\"]", "right", "Read"));
            assertTrue(refused, refused.contains("Cannot resolve rights target 'Catalog.Goods'"));
            target.setObjectBelonging(ObjectBelonging.ADOPTED);
            String adopted = fixture.call(tool, Map.of("objectFqns", "[\"Catalog.Товары\"]", "right", "Read"));
            assertTrue(adopted, adopted.contains("| Role.Sales | Read | denied | adoption default | no |"));
        }
    }

    @Test
    public void rightRequiresOneTargetAndExcludesOtherViews()
    {
        for (String key : List.of("assignable", "full", "controlledMismatches", "roleObjectOffset"))
        {
            String result = new GetMetadataDetailsTool().execute(Map.of("projectName", "Test",
                "objectFqns", "[\"Catalog.Goods\"]", "right", "Read", key, key.equals("roleObjectOffset") ? "1" : "true"));
            assertTrue(result, result.contains("Omit full, assignable, controlledMismatches and roleObjectOffset"));
        }
    }

    @Test
    public void testName()
    {
        assertEquals("get_metadata_details", new GetMetadataDetailsTool().getName()); //$NON-NLS-1$
    }

    @Test
    public void testNameConstant()
    {
        assertEquals(GetMetadataDetailsTool.NAME, new GetMetadataDetailsTool().getName());
    }

    @Test
    public void testResponseTypeMarkdown()
    {
        assertEquals(ResponseType.MARKDOWN, new GetMetadataDetailsTool().getResponseType());
    }

    @Test
    public void testConnectsToInfobaseIsFalse()
    {
        // #270: get_metadata_details reads EDT/workspace metadata only — it must NOT arm
        // the auth-dialog suppressor's activity window.
        assertFalse(new GetMetadataDetailsTool().connectsToInfobase());
    }

    /**
     * A MARKDOWN tool returns content, not structured data, so it leaves the
     * {@code outputSchema} at the interface default ({@code null}); pinning this
     * guards against a future edit declaring an output schema the tool never fills.
     */
    @Test
    public void testOutputSchemaIsNullForMarkdownTool()
    {
        assertNull(new GetMetadataDetailsTool().getOutputSchema());
    }

    @Test
    public void testDescriptionNotEmpty()
    {
        String desc = new GetMetadataDetailsTool().getDescription();
        assertNotNull(desc);
        assertTrue(desc.length() > 0);
    }

    @Test
    public void testDescriptionAdvertisesTheCommandInterface()
    {
        assertTrue(new GetMetadataDetailsTool().getDescription().contains("command interface")); //$NON-NLS-1$
    }

    @Test
    public void testMisaddressedCommandInterfaceIsRecognizedInBothLanguages()
    {
        assertTrue(SectionCommands.isMisaddressedCommandInterface("Catalog.Products.CommandInterface")); //$NON-NLS-1$
        assertTrue(SectionCommands.isMisaddressedCommandInterface("Справочник.Товары.КомандныйИнтерфейс")); //$NON-NLS-1$
        assertTrue(SectionCommands.isMisaddressedCommandInterface("Configuration.Sales.CommandInterface")); //$NON-NLS-1$
    }

    @Test
    public void testRealAndUnrelatedAddressesAreNotMisaddressed()
    {
        // A real section address takes the command-interface view instead.
        assertFalse(SectionCommands.isMisaddressedCommandInterface("Subsystem.Sales.CommandInterface")); //$NON-NLS-1$
        assertFalse(SectionCommands.isMisaddressedCommandInterface("Подсистема.Продажи.КомандныйИнтерфейс")); //$NON-NLS-1$
        // An object or a member whose Name is CommandInterface is an ordinary address.
        assertFalse(SectionCommands.isMisaddressedCommandInterface("Catalog.CommandInterface")); //$NON-NLS-1$
        assertFalse(SectionCommands.isMisaddressedCommandInterface("Catalog.Products.Attribute.CommandInterface")); //$NON-NLS-1$
        assertFalse(SectionCommands.isMisaddressedCommandInterface("Catalog.Products.Attribute")); //$NON-NLS-1$
        assertFalse(SectionCommands.isMisaddressedCommandInterface(null));
    }

    @Test
    public void testSchemaDeclaresParameters()
    {
        String schema = new GetMetadataDetailsTool().getInputSchema();
        assertNotNull(schema);
        assertTrue(schema.contains("\"projectName\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"objectFqns\"")); //$NON-NLS-1$
    }

    /**
     * The optional flags ({@code full}, {@code assignable}, {@code language}) are
     * part of the always-loaded contract; pin them so a rename can't silently drop
     * a parameter the description/guide still advertises.
     */
    @Test
    public void testSchemaDeclaresOptionalParameters()
    {
        String schema = new GetMetadataDetailsTool().getInputSchema();
        assertTrue(schema.contains("\"full\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"assignable\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"language\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"controlledMismatches\""));
        assertTrue(schema.contains("\"limit\""));
        assertTrue(schema.contains("\"offset\""));
        assertTrue("assignable mode should advertise managed-form root addresses", //$NON-NLS-1$
            schema.contains("Catalog.Products.Form.ItemForm") //$NON-NLS-1$
                && schema.contains("CommonForm.Main")); //$NON-NLS-1$
    }

    @Test
    public void testUnknownProjectStillReportsNotFoundThroughReadDispatch() throws Exception
    {
        try (HeadlessReadFixture fixture = new HeadlessReadFixture())
        {
            String result = new GetMetadataDetailsTool().execute(Map.of(
                "projectName", "NoSuchProject_zz", "objectFqns", "[\"Catalog.Goods\"]"));
            assertTrue(result, result.contains("Project not found: NoSuchProject_zz"));
            assertTrue(result, result.contains("\"success\":false"));
        }
    }

    @Test
    public void testControlledMismatchAuditExcludesTheOtherViews()
    {
        for (String flag : List.of("full", "assignable"))
        {
            String result = new GetMetadataDetailsTool().execute(Map.of("projectName", "Extension",
                "objectFqns", "[\"Catalog.Goods\"]", "controlledMismatches", "true", flag, "true"));
            assertTrue(result, result.contains("controlledMismatches:true requires full and assignable to be false"));
        }
    }

    @Test
    public void testControlledAuditResolvesAndPagesNestedMembersInBothLanguages()
    {
        var factory = MdClassFactory.eINSTANCE;
        var config = factory.createConfiguration();
        var catalog = factory.createCatalog();
        catalog.setName("\u0422\u043e\u0432\u0430\u0440\u044b");
        config.getCatalogs().add(catalog);
        var tabular = factory.createCatalogTabularSection();
        tabular.setName("Lines");
        catalog.getTabularSections().add(tabular);
        var adopted = factory.createTabularSectionAttribute();
        adopted.setName("\u0412\u0435\u0441");
        adopted.setObjectBelonging(ObjectBelonging.ADOPTED);
        tabular.getAttributes().add(adopted);
        var nativeMember = factory.createTabularSectionAttribute();
        nativeMember.setName("Native");
        tabular.getAttributes().add(nativeMember);
        var scope = MetadataScope.ofConfiguration(config);
        java.util.function.Function<com._1c.g5.v8.dt.metadata.mdclass.MdObject, List<Row>> compare = object ->
        {
            assertEquals(adopted, object);
            return List.of(new Row("type", "String(10, Variable)", "String(15, Variable)", Status.MISMATCH, true),
                new Row("checkedProperty", "old", "base unavailable", Status.UNAVAILABLE, false));
        };
        String canonical = "Catalog." + catalog.getName() + ".TabularSection.Lines.Attribute." + adopted.getName();
        for (String top : List.of("Catalog." + catalog.getName(), "\u0421\u043f\u0440\u0430\u0432\u043e\u0447\u043d\u0438\u043a." + catalog.getName()))
        {
            var fqns = List.of(top, canonical);
            String first = ControlledMismatches.renderControlledMismatches(scope, fqns,
                new ControlledMismatches.MismatchPage(1, 0), compare);
            assertTrue(first, first.contains("**Mismatches:** 1 · **Unavailable:** 1 · **Adopted objects scanned:** 1"));
            assertTrue(first, first.contains("next page: offset=1"));
            assertTrue(first, first.contains("| " + canonical + " | type | String(10, Variable) | String(15, Variable) | MISMATCH |"));
            assertFalse(first, first.contains("| checkedProperty |"));
            String second = ControlledMismatches.renderControlledMismatches(scope, fqns,
                new ControlledMismatches.MismatchPage(1, 1), compare);
            assertTrue(second, second.contains("| " + canonical + " | checkedProperty | old | base unavailable | UNAVAILABLE |"));
            assertFalse(second, second.contains("| type |"));
        }
        String missing = ControlledMismatches.renderControlledMismatches(scope, List.of(canonical + "Missing"),
            new ControlledMismatches.MismatchPage(1, 0), compare);
        assertTrue(missing, missing.contains("Missing") && missing.contains("get_metadata_objects"));
    }

    /**
     * Only the two genuinely-required parameters are in the required array; the
     * optional flags must stay out of it (an over-strict schema would make a
     * conformant client reject a valid basic-mode call).
     */
    @Test
    public void testRequiredArrayHoldsOnlyProjectNameAndObjectFqns()
    {
        String schema = new GetMetadataDetailsTool().getInputSchema();
        int requiredIdx = schema.indexOf("\"required\""); //$NON-NLS-1$
        assertTrue("schema must declare a required array", requiredIdx >= 0); //$NON-NLS-1$
        int open = schema.indexOf('[', requiredIdx);
        int close = schema.indexOf(']', open);
        assertTrue("required array must be well-formed", open >= 0 && close > open); //$NON-NLS-1$
        String requiredBlock = schema.substring(open, close + 1);
        assertTrue("projectName must be required", requiredBlock.contains("\"projectName\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("objectFqns must be required", requiredBlock.contains("\"objectFqns\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("full must NOT be required", requiredBlock.contains("\"full\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("assignable must NOT be required", requiredBlock.contains("\"assignable\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("language must NOT be required", requiredBlock.contains("\"language\"")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // ==================== Result file name (pure override, no live workbench needed) ====================

    /**
     * With a project name the EmbeddedResource file name carries the project,
     * lower-cased, between the fixed prefix and the {@code .md} extension.
     */
    @Test
    public void testOnlyAnAbsentLimitLeavesThePageSizeToTheDefault()
    {
        assertEquals(0, GetMetadataDetailsTool.pageLimit(Map.of()));
        for (String unusable : new String[] {"", "abc", "1.5"})
        {
            assertEquals(unusable, 0, GetMetadataDetailsTool.pageLimit(Map.of("limit", unusable)));
        }
        for (String least : new String[] {"-2147483648", "-2.147483648E9", "-1", "0", "1", "1.0"})
        {
            assertEquals(least, 1, GetMetadataDetailsTool.pageLimit(Map.of("limit", least)));
        }
        assertEquals(2, GetMetadataDetailsTool.pageLimit(Map.of("limit", "2")));
        assertEquals(Integer.MAX_VALUE, GetMetadataDetailsTool.pageLimit(Map.of("limit", "2147483647")));
    }

    @Test
    public void testResultFileNameIncludesLowerCasedProject()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        String fileName = new GetMetadataDetailsTool().getResultFileName(params);
        assertEquals("metadata-details-myproject.md", fileName); //$NON-NLS-1$
    }

    /**
     * With no project name the tool falls back to the generic file name rather than
     * the interface default ({@code get_metadata_details.md}).
     */
    @Test
    public void testResultFileNameFallsBackWithoutProject()
    {
        String fileName = new GetMetadataDetailsTool().getResultFileName(new HashMap<>());
        assertEquals("metadata-details.md", fileName); //$NON-NLS-1$
    }

    /**
     * A blank project name is treated like an absent one (the guard checks both
     * null and empty), so it also takes the generic-file-name fallback.
     */
    @Test
    public void testResultFileNameBlankProjectFallsBack()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", ""); //$NON-NLS-1$ //$NON-NLS-2$
        String fileName = new GetMetadataDetailsTool().getResultFileName(params);
        assertEquals("metadata-details.md", fileName); //$NON-NLS-1$
    }

    @Test
    public void testDescriptionPointsToGuide()
    {
        String desc = new GetMetadataDetailsTool().getDescription();
        assertTrue(desc.contains("get_tool_guide('get_metadata_details')")); //$NON-NLS-1$
        assertTrue(desc.contains("managed-form root")); //$NON-NLS-1$
    }

    /**
     * The exhaustive detail moved out of the always-loaded
     * description/schema and into the on-demand guide channel: the guide must be
     * non-empty and still carry the migrated specifics (full mode, the
     * {@code [truncated]} cap, the bilingual type token).
     */
    @Test
    public void testGuideNonEmptyAndCarriesMigratedDetail()
    {
        String guide = new GetMetadataDetailsTool().getGuide();
        assertNotNull(guide);
        assertTrue(guide.length() > 0);
        assertTrue(guide.contains("[truncated]")); //$NON-NLS-1$
        assertTrue(guide.contains("## Parameter details")); //$NON-NLS-1$
        assertTrue(guide.contains("full")); //$NON-NLS-1$
    }

    // ==================== Argument validation (no live workbench needed) ====================

    @Test
    public void testMissingProjectName()
    {
        Map<String, String> params = new HashMap<>();
        String result = new GetMetadataDetailsTool().execute(params);
        assertTrue(result.contains("projectName is required")); //$NON-NLS-1$
    }

    @Test
    public void testMissingObjectFqns()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new GetMetadataDetailsTool().execute(params);
        assertTrue(result.contains("objectFqns is required")); //$NON-NLS-1$
    }

    /**
     * The missing-projectName error carries the shared discovery hint so the caller
     * is pointed at the tool that lists valid project names.
     */
    @Test
    public void testMissingProjectNameCarriesDiscoveryHint()
    {
        String result = new GetMetadataDetailsTool().execute(new HashMap<>());
        assertTrue("missing projectName must steer to list_projects", //$NON-NLS-1$
            result.contains("list_projects")); //$NON-NLS-1$
    }

    /**
     * A validation error returns the structured {@code {"success":false,...}}
     * envelope (recognised by the protocol's error diversion), never a partial
     * Markdown body.
     */
    @Test
    public void testValidationErrorIsStructuredFailureEnvelope()
    {
        String result = new GetMetadataDetailsTool().execute(new HashMap<>());
        assertTrue("error must be a structured failure envelope", //$NON-NLS-1$
            result.contains("\"success\"") && result.contains("false")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("a validation error must not emit the Markdown details header", //$NON-NLS-1$
            result.contains("# Metadata Details")); //$NON-NLS-1$
    }

    /**
     * projectName is validated before objectFqns: when BOTH are missing the
     * projectName error wins, so a caller fixes the most fundamental gap first.
     */
    @Test
    public void testProjectNameValidatedBeforeObjectFqns()
    {
        // objectFqns present, projectName absent -> projectName error.
        Map<String, String> onlyFqns = new HashMap<>();
        onlyFqns.put("objectFqns", "[\"Catalog.Products\"]"); //$NON-NLS-1$ //$NON-NLS-2$
        String r1 = new GetMetadataDetailsTool().execute(onlyFqns);
        assertTrue("projectName must be reported when it is the missing one", //$NON-NLS-1$
            r1.contains("projectName is required")); //$NON-NLS-1$
        assertFalse("objectFqns is present, so its error must not appear", //$NON-NLS-1$
            r1.contains("objectFqns is required")); //$NON-NLS-1$

        // Both missing -> still the projectName error (checked first).
        String r2 = new GetMetadataDetailsTool().execute(new HashMap<>());
        assertTrue("with both missing, projectName is reported first", //$NON-NLS-1$
            r2.contains("projectName is required")); //$NON-NLS-1$
        assertFalse("the objectFqns error must not pre-empt projectName", //$NON-NLS-1$
            r2.contains("objectFqns is required")); //$NON-NLS-1$
    }

    /**
     * An empty JSON array (and a comma-only string) parse to no FQNs, which is the
     * same "objectFqns is required" branch as an absent key — the empty-array case
     * the missing-key test does not exercise.
     */
    @Test
    public void testEmptyObjectFqnsArrayIsRequiredError()
    {
        Map<String, String> emptyArray = new HashMap<>();
        emptyArray.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        emptyArray.put("objectFqns", "[]"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("an empty JSON array must hit the required-objectFqns branch", //$NON-NLS-1$
            new GetMetadataDetailsTool().execute(emptyArray).contains("objectFqns is required")); //$NON-NLS-1$

        Map<String, String> commaOnly = new HashMap<>();
        commaOnly.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        commaOnly.put("objectFqns", " , , "); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("a comma-only string yields no FQNs and hits the same branch", //$NON-NLS-1$
            new GetMetadataDetailsTool().execute(commaOnly).contains("objectFqns is required")); //$NON-NLS-1$
    }

    // ==================== Per-object failure channel (no live workbench needed) ====================
    //
    // Object resolution needs a live configuration, but the dual-channel contract
    // (a per-object failure must be machine-distinguishable from data, never prose
    // mixed into the success body) is enforced by the pure formatting helpers below.

    @Test
    public void testResolutionFailureReasonForMalformedFqn()
    {
        String reason = MetadataResolution.describeResolutionFailure("NotAnFqn"); //$NON-NLS-1$
        assertTrue(reason.contains("Invalid FQN")); //$NON-NLS-1$
    }

    @Test
    public void testResolutionFailureReasonForMissingObject()
    {
        String reason = MetadataResolution.describeResolutionFailure("Catalog.NoSuchObject"); //$NON-NLS-1$
        // The reason is actionable: it states the object was not found AND points at the
        // discovery tool (get_metadata_objects) to obtain a valid FQN.
        assertTrue(reason.contains("Object not found")); //$NON-NLS-1$
        assertTrue(reason.contains("get_metadata_objects")); //$NON-NLS-1$
    }

    /** An unrecognised TYPE token is named as such, not reported as a missing object (#1354). */
    @Test
    public void testResolutionFailureReasonNamesAnUnknownTypeToken()
    {
        MetadataScope scope =
            MetadataScope.ofConfiguration(MdClassFactory.eINSTANCE.createConfiguration());
        String reason = MetadataResolution.describeResolutionFailure("ChartsOfAccountsX.Main", scope); //$NON-NLS-1$
        assertTrue(reason, reason.startsWith("Unknown metadata type 'ChartsOfAccountsX'")); //$NON-NLS-1$
        assertFalse(reason, reason.contains("Object not found")); //$NON-NLS-1$
        // The configuration root keeps its own handling.
        assertFalse(MetadataResolution.describeResolutionFailure("Configuration.X").startsWith("Unknown")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * An EXTERNAL-OBJECTS type asked of a CONFIGURATION project cannot resolve there at all, and
     * the reason says which project kind holds it instead of the bare "not found" that sent the
     * caller looking for a typo (issue #309).
     */
    @Test
    public void testResolutionFailureReasonNamesTheWrongProjectKind()
    {
        MetadataScope scope =
            MetadataScope.ofConfiguration(MdClassFactory.eINSTANCE.createConfiguration());

        String reason = MetadataResolution.describeResolutionFailure("ExternalDataProcessor.ExtProc", scope); //$NON-NLS-1$
        assertTrue(reason, reason.contains("Object not found")); //$NON-NLS-1$
        assertTrue(reason, reason.contains("external-objects")); //$NON-NLS-1$
        assertTrue(reason, reason.contains("list_projects")); //$NON-NLS-1$

        // A configuration type keeps the plain reason - the hint must not fire for everything.
        String plain = MetadataResolution.describeResolutionFailure("Catalog.NoSuchObject", scope); //$NON-NLS-1$
        assertFalse(plain, plain.contains("external-objects")); //$NON-NLS-1$
    }

    /**
     * A batch with one valid FQN (its formatted data already in the body) and one
     * broken FQN: the broken outcome must be machine-differentiable (a dedicated
     * {@code ## Errors} section with an ERROR status row carrying the FQN) and the
     * success body must contain no {@code **Error:**} prose.
     */
    @Test
    public void testBrokenObjectIsMachineDistinguishableNotProse()
    {

        // The valid FQN's data, as the formatter would emit it into the body.
        StringBuilder body = new StringBuilder();
        body.append("# Metadata Details: MyProject\n\n"); //$NON-NLS-1$
        body.append("## Catalog.Products\n\nSome data.\n"); //$NON-NLS-1$
        body.append("\n---\n\n"); //$NON-NLS-1$

        // The broken FQN goes into the dedicated machine-readable failures section.
        List<String[]> failures = new ArrayList<>();
        failures.add(new String[] { "Catalog.NoSuchObject", "Object not found" }); //$NON-NLS-1$ //$NON-NLS-2$
        body.append(MetadataResolution.formatFailures(failures));

        String result = body.toString();

        // Machine-differentiable: a delimited section and a structured ERROR row.
        assertTrue(result.contains("## Errors")); //$NON-NLS-1$
        assertTrue(result.contains("| ERROR |")); //$NON-NLS-1$
        assertTrue(result.contains("Catalog.NoSuchObject")); //$NON-NLS-1$
        // The valid object's data is still present.
        assertTrue(result.contains("Catalog.Products")); //$NON-NLS-1$
        // No prose error line buried in the success body.
        assertFalse(result.contains("**Error:**")); //$NON-NLS-1$
    }

    /**
     * A pipe in an FQN or reason must not break the failures table — the shared
     * table builder escapes every cell.
     */
    @Test
    public void testFailuresTableEscapesPipes()
    {
        List<String[]> failures = new ArrayList<>();
        failures.add(new String[] { "Catalog.A|B", "bad | reason" }); //$NON-NLS-1$ //$NON-NLS-2$
        String section = MetadataResolution.formatFailures(failures);
        assertTrue(section.contains("Catalog.A\\|B")); //$NON-NLS-1$
        assertTrue(section.contains("bad \\| reason")); //$NON-NLS-1$
        assertFalse(section.contains("**Error:**")); //$NON-NLS-1$
    }

    // ==================== Form-root assignable view (#549) ====================

    @Test
    public void testFormRootAssignableResolutionCoversOwnedAndAdditiveCommonContent()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        Catalog catalog = MdClassFactory.eINSTANCE.createCatalog();
        catalog.setName("X"); //$NON-NLS-1$
        CatalogForm owned = MdClassFactory.eINSTANCE.createCatalogForm();
        owned.setName("Y"); //$NON-NLS-1$
        catalog.getForms().add(owned);
        config.getCatalogs().add(catalog);
        CommonForm common = MdClassFactory.eINSTANCE.createCommonForm();
        common.setName("Y"); //$NON-NLS-1$
        config.getCommonForms().add(common);
        MetadataScope scope = MetadataScope.ofConfiguration(config);

        assertEquals(owned, FormDetails.resolveFormRootForAssignable(scope,
            MetadataTypeUtils.normalizeFqn("Catalog.X.Form.Y"))); //$NON-NLS-1$
        assertEquals(owned, FormDetails.resolveFormRootForAssignable(scope,
            MetadataTypeUtils.normalizeFqn("Справочник.X.Форма.Y"))); //$NON-NLS-1$
        assertEquals(common, FormDetails.resolveFormRootForAssignable(scope,
            MetadataTypeUtils.normalizeFqn("CommonForm.Y"))); //$NON-NLS-1$
    }

    @Test
    public void testFormRootAssignableListsRootProperties()
    {
        EObject formRoot = syntheticFormRoot();
        String md = AssignableProperties.formatAssignable(
            "Catalog.X.Form.Y", formRoot); //$NON-NLS-1$

        assertTrue(md.contains("## Assignable properties: Catalog.X.Form.Y")); //$NON-NLS-1$
        assertTrue(md.contains("| title |")); //$NON-NLS-1$
        assertTrue(md.contains("| autoTitle | BOOLEAN | false |")); //$NON-NLS-1$
        assertTrue(md.contains("| windowOpeningMode | ENUM | LockOwner |")); //$NON-NLS-1$
        assertTrue(md.contains("| saveDataInSettings | BOOLEAN | true |")); //$NON-NLS-1$
    }

    /**
     * The properties whose Current is the model default are named below the table - not in the Current
     * cell, which is sent back to modify_metadata as it is. A property holding a value of its own, and one
     * with nothing to show, are not named.
     */
    @Test
    public void testAssignableNamesThePropertiesAtTheModelDefaultBelowTheTable()
    {
        String md = AssignableProperties.formatAssignable("Catalog.X.Form.Y", syntheticFormRoot()); //$NON-NLS-1$

        String marker = "\nAt the model default (not written to the source file): "; //$NON-NLS-1$
        int at = md.indexOf(marker);
        assertTrue(md, at > md.lastIndexOf("| saveDataInSettings |")); //$NON-NLS-1$
        String line = md.substring(at + marker.length(), md.indexOf('\n', at + 1));
        assertEquals(md, "autoTitle, windowOpeningMode.", line); //$NON-NLS-1$
        assertTrue("the Current cell keeps the bare value: " + md, //$NON-NLS-1$
            md.contains("| autoTitle | BOOLEAN | false |")); //$NON-NLS-1$
        assertTrue(md, md.contains("| windowOpeningMode | ENUM | LockOwner |")); //$NON-NLS-1$
    }

    @Test
    public void testScheduleIsSetWhenAResolvedScheduleExistsNotByEIsSet()
    {
        com._1c.g5.v8.dt.metadata.mdclass.ScheduledJob job =
            com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory.eINSTANCE.createScheduledJob();
        EStructuralFeature schedule = com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage.Literals.SCHEDULED_JOB__SCHEDULE;
        assertFalse("no schedule file: a default", PropertyState.isSet(job, schedule));
        job.eSet(schedule, com._1c.g5.v8.dt.schedule.model.ScheduleFactory.eINSTANCE.createSchedule());
        assertTrue("a real Schedule is not a default", PropertyState.isSet(job, schedule));
        com._1c.g5.v8.dt.metadata.mdclass.ScheduledJob proxied =
            com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory.eINSTANCE.createScheduledJob();
        com._1c.g5.v8.dt.schedule.model.Schedule proxy =
            com._1c.g5.v8.dt.schedule.model.ScheduleFactory.eINSTANCE.createSchedule();
        ((org.eclipse.emf.ecore.InternalEObject)proxy).eSetProxyURI(
            com._1c.g5.v8.bm.core.BmUriUtil.createTopBmObjectUri("P", "ScheduledJob.Missing.Schedule"));
        proxied.eSet(schedule, proxy);
        assertTrue(proxied.eIsSet(schedule));
        assertFalse("a proxy of a missing file is a default", PropertyState.isSet(proxied, schedule));
    }

    @Test
    public void testAPropertyIsCalledADefaultOnlyWhenItsHolderSaysSo()
    {
        EObject root = syntheticFormRoot();
        EStructuralFeature saveData = root.eClass().getEStructuralFeature("saveDataInSettings"); //$NON-NLS-1$
        assertTrue(PropertyState.isSet(root, saveData));
        assertFalse(PropertyState.isSet(root, root.eClass().getEStructuralFeature("autoTitle"))); //$NON-NLS-1$
        assertTrue("no holder: never guessed to be a default", PropertyState.isSet(null, saveData)); //$NON-NLS-1$
        assertTrue("no feature: never guessed to be a default", PropertyState.isSet(root, null)); //$NON-NLS-1$
    }

    /** From 8.5.1 the file's windowOpeningMode / showTitle live in a twin feature; a set twin is not a default. */
    @Test
    public void testAPropertyHeldByItsVersionTwinIsNotADefault()
    {
        com._1c.g5.v8.dt.form.model.Form form = com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE.createForm();
        EStructuralFeature opening = com._1c.g5.v8.dt.form.model.FormPackage.Literals.FORM__WINDOW_OPENING_MODE;
        EStructuralFeature title = com._1c.g5.v8.dt.form.model.FormPackage.Literals.FORM__SHOW_TITLE;
        EStructuralFeature title851 = com._1c.g5.v8.dt.form.model.FormPackage.Literals.FORM__SHOW_TITLE851;
        assertFalse(PropertyState.isSet(form, opening));
        assertFalse(PropertyState.isSet(form, title));
        form.setOnFormWindowOpenLockMode(com._1c.g5.v8.dt.form.model.OnFormWindowOpenLockMode.LOCK_OWNER);
        form.eSet(title851, ((org.eclipse.emf.ecore.EEnum)title851.getEType()).getELiterals().get(1).getInstance());
        assertTrue("the file writes the twin under windowOpeningMode", PropertyState.isSet(form, opening)); //$NON-NLS-1$
        assertTrue("the file writes the twin under showTitle", PropertyState.isSet(form, title)); //$NON-NLS-1$
    }

    /** The bar's visibility comes from its owner, not from its own visible flag (#1136). */
    @Test
    public void testAutoCommandBarAssignableVisibleFollowsTheOwner()
    {
        com._1c.g5.v8.dt.form.model.AutoCommandBar bar =
            com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE.createAutoCommandBar();
        // The designer default bar of a form file: Left aligned and auto-filled (the model default is Auto/off).
        bar.setHorizontalAlign(com._1c.g5.v8.dt.form.model.ItemHorizontalAlignment.LEFT);
        bar.setAutoFill(true);
        String md = AssignableProperties.formatAssignable("Catalog.X.Form.Y.Group.FormCommandBar", bar); //$NON-NLS-1$
        assertTrue("no owner: shown: " + md, md.contains("| visible | BOOLEAN | true |")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(md, md.contains("does not use the command bar's own visible/enabled")); //$NON-NLS-1$
        assertTrue(md, md.contains("commandBarLocation (Taxi) or showCommandBar (8.5 interface)")); //$NON-NLS-1$
        assertFalse(md, md.contains("the platform shows the command bar")); //$NON-NLS-1$

        com._1c.g5.v8.dt.form.model.Form form = com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE.createForm();
        form.setAutoCommandBar(bar);
        form.setCommandBarLocation(com._1c.g5.v8.dt.form.model.FormElementCommandBarLocation.TOP);
        md = AssignableProperties.formatAssignable("Catalog.X.Form.Y.Group.FormCommandBar", bar); //$NON-NLS-1$
        assertTrue("Top: shown: " + md, md.contains("| visible | BOOLEAN | true |")); //$NON-NLS-1$ //$NON-NLS-2$

        form.setCommandBarLocation(com._1c.g5.v8.dt.form.model.FormElementCommandBarLocation.NONE);
        md = AssignableProperties.formatAssignable("Catalog.X.Form.Y.Group.FormCommandBar", bar); //$NON-NLS-1$
        assertTrue("None: hidden: " + md, md.contains("| visible | BOOLEAN | false |")); //$NON-NLS-1$ //$NON-NLS-2$

        // Even a visible=true stored on the bar does not show a bar its owner hides.
        bar.setVisible(true);
        md = AssignableProperties.formatAssignable("Catalog.X.Form.Y.Group.FormCommandBar", bar); //$NON-NLS-1$
        assertTrue(md, md.contains("| visible | BOOLEAN | false |")); //$NON-NLS-1$

        // Not the designer default (autoFill off): the editor keeps the bar visible.
        bar.setAutoFill(false);
        md = AssignableProperties.formatAssignable("Catalog.X.Form.Y.Group.FormCommandBar", bar); //$NON-NLS-1$
        assertTrue(md, md.contains("| visible | BOOLEAN | true |")); //$NON-NLS-1$
        bar.setAutoFill(true);

        // Unknown interface: showCommandBar is ignored, commandBarLocation decides.
        form.setCommandBarLocation(com._1c.g5.v8.dt.form.model.FormElementCommandBarLocation.AUTO);
        form.setShowCommandBar(Boolean.FALSE);
        md = AssignableProperties.formatAssignable("Catalog.X.Form.Y.Group.FormCommandBar", bar); //$NON-NLS-1$
        assertTrue("showCommandBar=false without the 8.5 interface: shown: " + md, //$NON-NLS-1$
            md.contains("| visible | BOOLEAN | true |")); //$NON-NLS-1$

        // The 8.5 interface: showCommandBar decides, commandBarLocation None does not hide.
        form.setInterfaceType(com._1c.g5.v8.dt.mcore.InterfaceType.VERSION8_5);
        md = AssignableProperties.formatAssignable("Catalog.X.Form.Y.Group.FormCommandBar", bar); //$NON-NLS-1$
        assertTrue("8.5 + showCommandBar=false: hidden: " + md, md.contains("| visible | BOOLEAN | false |")); //$NON-NLS-1$ //$NON-NLS-2$
        form.setShowCommandBar(Boolean.TRUE);
        form.setCommandBarLocation(com._1c.g5.v8.dt.form.model.FormElementCommandBarLocation.NONE);
        md = AssignableProperties.formatAssignable("Catalog.X.Form.Y.Group.FormCommandBar", bar); //$NON-NLS-1$
        assertTrue(md, md.contains("| visible | BOOLEAN | true |")); //$NON-NLS-1$
    }

    /** A table's bar is judged by the table's commandBarLocation (#1136). */
    @Test
    public void testTableAutoCommandBarAssignableVisibleFollowsTheTable()
    {
        com._1c.g5.v8.dt.form.model.AutoCommandBar bar =
            com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE.createAutoCommandBar();
        // The designer default bar of a form file: Left aligned and auto-filled (the model default is Auto/off).
        bar.setHorizontalAlign(com._1c.g5.v8.dt.form.model.ItemHorizontalAlignment.LEFT);
        bar.setAutoFill(true);
        com._1c.g5.v8.dt.form.model.Table table = com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE.createTable();
        table.setAutoCommandBar(bar);
        table.setCommandBarLocation(com._1c.g5.v8.dt.form.model.FormElementCommandBarLocation.NONE);
        String md = AssignableProperties.formatAssignable("Catalog.X.Form.Y.Group.ListCommandBar", bar); //$NON-NLS-1$
        assertTrue(md, md.contains("| visible | BOOLEAN | false |")); //$NON-NLS-1$
        table.setCommandBarLocation(com._1c.g5.v8.dt.form.model.FormElementCommandBarLocation.AUTO);
        md = AssignableProperties.formatAssignable("Catalog.X.Form.Y.Group.ListCommandBar", bar); //$NON-NLS-1$
        assertTrue(md, md.contains("| visible | BOOLEAN | true |")); //$NON-NLS-1$
    }

    /** enabled is shown as stored and the note says it has no effect (#1136). */
    @Test
    public void testAutoCommandBarAssignableEnabledIsShownAsStored()
    {
        com._1c.g5.v8.dt.form.model.AutoCommandBar bar =
            com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE.createAutoCommandBar();
        bar.setEnabled(false);
        String md = AssignableProperties.formatAssignable("Catalog.X.Form.Y.Group.FormCommandBar", bar); //$NON-NLS-1$
        assertTrue(md, md.contains("| enabled | BOOLEAN | false |")); //$NON-NLS-1$
        assertTrue(md, md.contains("enabled is shown as stored, or the model default")); //$NON-NLS-1$
    }

    @Test
    public void testCommonFormAssignableKeepsMdclassTableThenAddsContentRootSection()
    {
        CommonForm common = MdClassFactory.eINSTANCE.createCommonForm();
        common.setName("Y"); //$NON-NLS-1$
        String mdclass = AssignableProperties.formatAssignable("CommonForm.Y", common); //$NON-NLS-1$
        String contentRoot = AssignableProperties.formatFormContentRootAssignable(
            "CommonForm.Y", syntheticFormRoot()); //$NON-NLS-1$
        String combined = mdclass + "\n" + contentRoot; //$NON-NLS-1$

        assertTrue(combined.contains("## Assignable properties: CommonForm.Y")); //$NON-NLS-1$
        assertTrue(combined.contains("| usePurposes | MANY_ENUM |")); //$NON-NLS-1$
        assertTrue(combined.contains("PersonalComputer, MobileDevice")); //$NON-NLS-1$
        assertTrue(combined.contains(
            "## Form content root assignable properties: CommonForm.Y")); //$NON-NLS-1$
        assertTrue(combined.contains("| autoTitle | BOOLEAN | false |")); //$NON-NLS-1$
        assertTrue("the mdclass surface must render before the additive content-root surface", //$NON-NLS-1$
            combined.indexOf("## Assignable properties: CommonForm.Y") //$NON-NLS-1$
                < combined.indexOf("## Form content root assignable properties: CommonForm.Y")); //$NON-NLS-1$
    }

    @Test
    public void testMissingFormRootReasonNamesFormAndOwner()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        Catalog catalog = MdClassFactory.eINSTANCE.createCatalog();
        catalog.setName("X"); //$NON-NLS-1$
        config.getCatalogs().add(catalog);
        String normFqn = MetadataTypeUtils.normalizeFqn("Catalog.X.Form.Nope"); //$NON-NLS-1$
        assertNull(FormDetails.resolveFormRootForAssignable(
            MetadataScope.ofConfiguration(config), normFqn));
        String reason = FormDetails.formRootNotFoundReason(
            FormMemberAddress.parseFormPath(normFqn));
        assertTrue(reason, reason.contains("Form 'Nope' not found")); //$NON-NLS-1$
        assertTrue(reason, reason.contains("Catalog.X")); //$NON-NLS-1$
        assertTrue(reason, reason.contains("get_metadata_details")); //$NON-NLS-1$
        assertFalse(reason, reason.contains("Node not found")); //$NON-NLS-1$
    }

    private static EObject syntheticFormRoot()
    {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage pkg = f.createEPackage();
        pkg.setName("formroot"); //$NON-NLS-1$
        pkg.setNsPrefix("formroot"); //$NON-NLS-1$
        pkg.setNsURI("http://example.com/edt-mcp/formroot/549"); //$NON-NLS-1$

        EEnum openingMode = f.createEEnum();
        openingMode.setName("FormWindowOpeningMode"); //$NON-NLS-1$
        addLiteral(f, openingMode, "LockOwner", 0); //$NON-NLS-1$
        addLiteral(f, openingMode, "Independent", 1); //$NON-NLS-1$
        pkg.getEClassifiers().add(openingMode);

        EClass form = f.createEClass();
        form.setName("Form"); //$NON-NLS-1$
        addAttribute(f, form, "title", EcorePackage.Literals.ESTRING); //$NON-NLS-1$
        EAttribute autoTitle = addAttribute(f, form, "autoTitle", EcorePackage.Literals.EBOOLEAN); //$NON-NLS-1$
        EAttribute windowOpeningMode = addAttribute(f, form, "windowOpeningMode", openingMode); //$NON-NLS-1$
        EAttribute saveData = addAttribute(f, form, "saveDataInSettings", //$NON-NLS-1$
            EcorePackage.Literals.EBOOLEAN);
        pkg.getEClassifiers().add(form);

        EObject root = pkg.getEFactoryInstance().create(form);
        root.eSet(autoTitle, Boolean.FALSE);
        root.eSet(windowOpeningMode, openingMode.getEEnumLiteralByLiteral("LockOwner")); //$NON-NLS-1$
        root.eSet(saveData, Boolean.TRUE);
        return root;
    }

    private static EAttribute addAttribute(EcoreFactory factory, EClass owner, String name,
        org.eclipse.emf.ecore.EClassifier type)
    {
        EAttribute attribute = factory.createEAttribute();
        attribute.setName(name);
        attribute.setEType(type);
        owner.getEStructuralFeatures().add(attribute);
        return attribute;
    }

    // ==================== Form-member assignable view: the general reflective extInfo path (#235) ====================
    //
    // A form MEMBER (a group / field / table / decoration inside a form's editable content model) is
    // not an mdclass node, so its assignable schema is rendered from the ELEMENT's own features UNION
    // its <extInfo>'s layout properties. formatAssignable is widened to any EObject for exactly this;
    // resolving the live form needs a workbench + BM model (covered by the E2E suite), but the union
    // RENDERING is verified here headlessly on a synthetic UsualGroup whose UsualGroupExtInfo carries
    // the `group` (layout enum) and `united` (boolean) props that live inside <extInfo>.

    /**
     * {@code formatAssignable} on a form GROUP element lists BOTH the element's own features and the
     * layout properties nested in its {@code extInfo} (issue #235): a UsualGroup's {@code group} (an
     * enum, so its allowed literals are surfaced for modify_metadata to validate against) and
     * {@code united} appear in the assignable table.
     */
    @Test
    public void testFormGroupAssignableListsExtInfoLayoutProps()
    {
        EObject group = syntheticUsualGroupWithExtInfo();
        String md = AssignableProperties.formatAssignable(
            "Catalog.Catalog.Form.ItemForm.Group.G", group); //$NON-NLS-1$
        assertTrue("must render the assignable schema heading", //$NON-NLS-1$
            md.contains("Assignable properties")); //$NON-NLS-1$
        assertTrue("the extInfo layout enum 'group' must be listed as assignable", //$NON-NLS-1$
            md.contains("| group |")); //$NON-NLS-1$
        assertTrue("the extInfo 'united' layout flag must be listed as assignable", //$NON-NLS-1$
            md.contains("| united |")); //$NON-NLS-1$
        // `group` is an enum, so its allowed literals are surfaced so modify_metadata can validate.
        assertTrue("the group layout enum must surface its allowed literals", //$NON-NLS-1$
            md.contains("Horizontal")); //$NON-NLS-1$
    }

    /**
     * When the form GROUP element carries a LIVE extInfo with values SET, {@code formatAssignable}
     * renders those values in the Current column (issue #235): it feeds the live extInfo instance
     * through the instance-aware introspection, so a designer-authored {@code group=Horizontal} /
     * {@code united=true} shows up rather than a blank Current cell. Guards against regressing to the
     * EClass-only listing (which renders no current value for the extInfo props while the direct
     * features show theirs - the inconsistency the reviewer flagged).
     */
    @Test
    public void testFormGroupAssignableRendersExtInfoCurrentValue()
    {
        EObject group = syntheticUsualGroupWithExtInfo();
        // Set group=Horizontal + united=true on the live extInfo, mimicking a designer-authored layout.
        EObject extInfo = (EObject)group.eGet(group.eClass().getEStructuralFeature("extInfo")); //$NON-NLS-1$
        EStructuralFeature groupFeature = extInfo.eClass().getEStructuralFeature("group"); //$NON-NLS-1$
        EEnum grouping = (EEnum)((EAttribute)groupFeature).getEAttributeType();
        extInfo.eSet(groupFeature, grouping.getEEnumLiteralByLiteral("Horizontal")); //$NON-NLS-1$
        extInfo.eSet(extInfo.eClass().getEStructuralFeature("united"), Boolean.TRUE); //$NON-NLS-1$

        String md = AssignableProperties.formatAssignable(
            "Catalog.Catalog.Form.ItemForm.Group.G", group); //$NON-NLS-1$
        // The extInfo props must carry their CURRENT value, not a blank Current cell.
        assertTrue("the extInfo 'group' current value must render as the set literal", //$NON-NLS-1$
            md.contains("| group | ENUM | Horizontal |")); //$NON-NLS-1$
        assertTrue("the extInfo 'united' current value must render as true", //$NON-NLS-1$
            md.contains("| united | BOOLEAN | true |")); //$NON-NLS-1$
    }

    /**
     * Builds a synthetic form GROUP element whose {@code extInfo} is a {@code UsualGroupExtInfo}
     * carrying the {@code group} (a layout EEnum with Vertical / Horizontal literals) and
     * {@code united} (a boolean) layout properties - the reflective shape
     * {@code get_metadata_details(assignable)} renders from, so the union of element + extInfo features
     * is exercised WITHOUT a live workbench. The concrete {@code extInfo} instance is set so the
     * extInfo EClass resolves regardless of the resolver's abstract-type strategy.
     */
    private static EObject syntheticUsualGroupWithExtInfo()
    {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage pkg = f.createEPackage();
        pkg.setName("formlike"); //$NON-NLS-1$
        pkg.setNsPrefix("formlike"); //$NON-NLS-1$
        pkg.setNsURI("http://example.com/edt-mcp/formlike/235"); //$NON-NLS-1$

        EEnum groupEnum = f.createEEnum();
        groupEnum.setName("FormChildrenGroup"); //$NON-NLS-1$
        addLiteral(f, groupEnum, "Vertical", 0); //$NON-NLS-1$
        addLiteral(f, groupEnum, "Horizontal", 1); //$NON-NLS-1$
        pkg.getEClassifiers().add(groupEnum);

        EClass extInfo = f.createEClass();
        extInfo.setName("UsualGroupExtInfo"); //$NON-NLS-1$
        EAttribute groupAttr = f.createEAttribute();
        groupAttr.setName("group"); //$NON-NLS-1$
        groupAttr.setEType(groupEnum);
        extInfo.getEStructuralFeatures().add(groupAttr);
        EAttribute unitedAttr = f.createEAttribute();
        unitedAttr.setName("united"); //$NON-NLS-1$
        unitedAttr.setEType(EcorePackage.Literals.EBOOLEAN);
        extInfo.getEStructuralFeatures().add(unitedAttr);
        pkg.getEClassifiers().add(extInfo);

        EClass groupClass = f.createEClass();
        groupClass.setName("UsualGroup"); //$NON-NLS-1$
        EAttribute nameAttr = f.createEAttribute();
        nameAttr.setName("name"); //$NON-NLS-1$
        nameAttr.setEType(EcorePackage.Literals.ESTRING);
        groupClass.getEStructuralFeatures().add(nameAttr);
        EReference extInfoRef = f.createEReference();
        extInfoRef.setName("extInfo"); //$NON-NLS-1$
        extInfoRef.setEType(extInfo);
        extInfoRef.setContainment(true);
        groupClass.getEStructuralFeatures().add(extInfoRef);
        pkg.getEClassifiers().add(groupClass);

        EObject groupObj = pkg.getEFactoryInstance().create(groupClass);
        EObject extInfoObj = pkg.getEFactoryInstance().create(extInfo);
        groupObj.eSet(extInfoRef, extInfoObj);
        return groupObj;
    }

    private static void addLiteral(EcoreFactory f, EEnum eEnum, String name, int value)
    {
        EEnumLiteral literal = f.createEEnumLiteral();
        literal.setName(name);
        literal.setValue(value);
        literal.setLiteral(name);
        eEnum.getELiterals().add(literal);
    }

    // ==================== Type-specific properties: ScheduledJob / CommonModule / InformationRegister
    // dimension Indexing (issue #288) ====================
    //
    // get_metadata_details WRITES these via modify_metadata but used to render only Name/Synonym for
    // ScheduledJob/CommonModule in the default (non-full) view, and never showed a register dimension's
    // Indexing at all - reading them back was impossible. formatTypeSpecificProperties is the pure
    // rendering hook (package-private, called from processFqn right after the universal formatter and
    // before the ORIGIN footer); it needs only in-memory MdClassFactory objects, no live workbench.

    @Test
    public void testScheduledJobPropertiesRenderedInBasicMode()
    {
        ScheduledJob job = MdClassFactory.eINSTANCE.createScheduledJob();
        job.setMethodName("CommonModule.MyJob.Execute"); //$NON-NLS-1$
        job.setUse(true);
        job.setPredefined(false);
        job.setRestartCountOnFailure(3);
        job.setRestartIntervalOnFailure(60);
        job.setKey("JobKey"); //$NON-NLS-1$

        String md = TypeSpecificProperties.formatTypeSpecificProperties(job);

        assertTrue("must render the Properties section", md.contains("### Properties")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("methodName must be present", //$NON-NLS-1$
            md.contains("Method Name") && md.contains("CommonModule.MyJob.Execute")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("use=true must render as Yes", md.contains("| Use | Yes |")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("predefined=false must render as No, not be omitted", //$NON-NLS-1$
            md.contains("| Predefined | No |")); //$NON-NLS-1$
        assertTrue("restartCountOnFailure must render its int value", //$NON-NLS-1$
            md.contains("| Restart Count On Failure | 3 |")); //$NON-NLS-1$
        assertTrue("restartIntervalOnFailure must render its int value", //$NON-NLS-1$
            md.contains("| Restart Interval On Failure | 60 |")); //$NON-NLS-1$
        assertTrue("key must be present", md.contains("| Key | JobKey |")); //$NON-NLS-1$ //$NON-NLS-2$
        // No Schedule was set on this job, so its presence row must show the dash placeholder,
        // never a raw toString() dump of an absent/unresolvable cross-model object.
        assertTrue("an unset Schedule must render as the dash placeholder", //$NON-NLS-1$
            md.contains("| Schedule | - |")); //$NON-NLS-1$
        // A reference set to a proxy of a missing file (eIsSet true) is not a schedule either.
        com._1c.g5.v8.dt.schedule.model.Schedule proxy =
            com._1c.g5.v8.dt.schedule.model.ScheduleFactory.eINSTANCE.createSchedule();
        ((org.eclipse.emf.ecore.InternalEObject)proxy).eSetProxyURI(
            com._1c.g5.v8.bm.core.BmUriUtil.createTopBmObjectUri("P", "ScheduledJob.Missing.Schedule")); //$NON-NLS-1$ //$NON-NLS-2$
        job.eSet(com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage.Literals.SCHEDULED_JOB__SCHEDULE, proxy);
        assertTrue("a proxy of a missing file renders as the dash placeholder", //$NON-NLS-1$
            TypeSpecificProperties.formatTypeSpecificProperties(job).contains("| Schedule | - |")); //$NON-NLS-1$
        job.eSet(com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage.Literals.SCHEDULED_JOB__SCHEDULE,
            com._1c.g5.v8.dt.schedule.model.ScheduleFactory.eINSTANCE.createSchedule());
        assertTrue("a resolved Schedule renders as set", //$NON-NLS-1$
            TypeSpecificProperties.formatTypeSpecificProperties(job).contains("| Schedule | set |")); //$NON-NLS-1$
    }

    /**
     * A blank {@code methodName}/{@code key} must render as the dash placeholder, not an empty cell
     * (which would look identical to a table-formatting bug rather than "not set").
     */
    @Test
    public void testScheduledJobBlankStringsRenderAsDash()
    {
        ScheduledJob job = MdClassFactory.eINSTANCE.createScheduledJob();
        // methodName/key left unset (EMF default for an unset String feature is null/empty).

        String md = TypeSpecificProperties.formatTypeSpecificProperties(job);

        assertTrue("an unset Method Name must render as the dash placeholder", //$NON-NLS-1$
            md.contains("| Method Name | - |")); //$NON-NLS-1$
        assertTrue("an unset Key must render as the dash placeholder", //$NON-NLS-1$
            md.contains("| Key | - |")); //$NON-NLS-1$
    }

    @Test
    public void testCommonModulePropertiesRenderedInBasicMode()
    {
        CommonModule module = MdClassFactory.eINSTANCE.createCommonModule();
        module.setServer(true);
        module.setServerCall(false);
        module.setClientManagedApplication(true);
        module.setClientOrdinaryApplication(false);
        module.setExternalConnection(false);
        module.setGlobal(true);
        module.setPrivileged(false);
        module.setReturnValuesReuse(ReturnValuesReuse.DURING_SESSION);

        String md = TypeSpecificProperties.formatTypeSpecificProperties(module);

        assertTrue("must render the Properties section", md.contains("### Properties")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("server=true must render as Yes", md.contains("| Server | Yes |")); //$NON-NLS-1$ //$NON-NLS-2$
        // false is a real, meaningful value for these flags - it must render as No, never be omitted.
        assertTrue("serverCall=false must render as No, not be omitted", //$NON-NLS-1$
            md.contains("| Server Call | No |")); //$NON-NLS-1$
        assertTrue("clientManagedApplication=true must render as Yes", //$NON-NLS-1$
            md.contains("| Client (Managed Application) | Yes |")); //$NON-NLS-1$
        assertTrue("clientOrdinaryApplication=false must render as No", //$NON-NLS-1$
            md.contains("| Client (Ordinary Application) | No |")); //$NON-NLS-1$
        assertTrue("externalConnection=false must render as No", md.contains("| External Connection | No |")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("global=true must render as Yes", md.contains("| Global | Yes |")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("privileged=false must render as No", md.contains("| Privileged | No |")); //$NON-NLS-1$ //$NON-NLS-2$
        // The enum must render its LITERAL name (whatever ReturnValuesReuse.DURING_SESSION.toString()
        // is), never a raw Java object dump (e.g. containing '@' + a hashcode).
        assertTrue("returnValuesReuse must render its literal name", //$NON-NLS-1$
            md.contains(ReturnValuesReuse.DURING_SESSION.toString()));
        assertFalse("the enum cell must not be a raw object dump", md.contains("@")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * An InformationRegister's dimension Indexing must be visible in BOTH the default and full views:
     * the shared attributes-table Indexing column only recognizes DbObjectAttribute, and a register
     * dimension is a separate RegisterDimension sub-interface, so it never gets a value there in either
     * mode - this dedicated table is the only place it is visible.
     */
    @Test
    public void testInformationRegisterDimensionIndexingRenderedInBothModes()
    {
        InformationRegister register = MdClassFactory.eINSTANCE.createInformationRegister();
        InformationRegisterDimension indexed = MdClassFactory.eINSTANCE.createInformationRegisterDimension();
        indexed.setName("Indexed"); //$NON-NLS-1$
        indexed.setIndexing(Indexing.INDEX);
        InformationRegisterDimension notIndexed = MdClassFactory.eINSTANCE.createInformationRegisterDimension();
        notIndexed.setName("NotIndexed"); //$NON-NLS-1$
        notIndexed.setIndexing(Indexing.DONT_INDEX);
        register.getDimensions().add(indexed);
        register.getDimensions().add(notIndexed);

        String md = TypeSpecificProperties.formatTypeSpecificProperties(register);

        assertTrue("must render the Dimension Indexing section", md.contains("### Dimension Indexing")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the indexed dimension's row must carry its Indexing literal", //$NON-NLS-1$
            md.contains("Indexed") && md.contains(Indexing.INDEX.toString())); //$NON-NLS-1$
        assertTrue("the non-indexed dimension's row must carry its Indexing literal", //$NON-NLS-1$
            md.contains("NotIndexed") && md.contains(Indexing.DONT_INDEX.toString())); //$NON-NLS-1$
    }

    /**
     * A register with no dimensions renders no Dimension Indexing section (and, since an
     * InformationRegister is neither a ScheduledJob nor a CommonModule, no Properties table either) -
     * the whole type-specific section is empty.
     */
    @Test
    public void testInformationRegisterWithNoDimensionsRendersNothing()
    {
        InformationRegister register = MdClassFactory.eINSTANCE.createInformationRegister();

        String md = TypeSpecificProperties.formatTypeSpecificProperties(register);

        assertEquals("a register with no dimensions must add no section", "", md); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A type this method does not special-case (e.g. a plain Constant) must add nothing, in either
     * mode - the hook must be a true no-op for everything else, matching the ratchet other
     * section-formatter tests apply. (A Catalog IS special-cased for its Predefined items, but with
     * none authored it likewise renders nothing - see
     * {@link #testUnrelatedTypeCatalogWithNoPredefinedItemsRendersNothing} and the Predefined-items
     * tests below for the non-empty case, issue #293.)
     */
    @Test
    public void testUnrelatedTypeRendersNothing()
    {
        Constant constant = MdClassFactory.eINSTANCE.createConstant();
        constant.setName("Threshold"); //$NON-NLS-1$

        assertEquals("", TypeSpecificProperties.formatTypeSpecificProperties(constant)); //$NON-NLS-1$
    }

    /** A Catalog with no predefined content authored yet renders no Predefined-items section. */
    @Test
    public void testUnrelatedTypeCatalogWithNoPredefinedItemsRendersNothing()
    {
        Catalog catalog = MdClassFactory.eINSTANCE.createCatalog();
        catalog.setName("Products"); //$NON-NLS-1$

        assertEquals("", TypeSpecificProperties.formatTypeSpecificProperties(catalog)); //$NON-NLS-1$
    }

    // ==================== Predefined items section (issue #293) ====================

    /**
     * A Catalog with authored predefined items renders the "Predefined items" table (Name / Code /
     * Description / Folder / Parent), in BOTH basic and full mode - a mode must never carry less (the
     * same #288 lesson the ScheduledJob/CommonModule tables above rely on).
     */
    @Test
    public void testCatalogPredefinedItemsRenderedInBasicAndFullMode()
    {
        Catalog catalog = MdClassFactory.eINSTANCE.createCatalog();
        catalog.setName("Colors"); //$NON-NLS-1$
        catalog.setCodeType(CatalogCodeType.STRING);
        catalog.setCodeLength(9);

        catalog.setHierarchical(true);
        PredefinedWriter.ItemProps folderProps = new PredefinedWriter.ItemProps();
        folderProps.isFolder = true;
        folderProps.isFolderSet = true;
        PredefinedWriter.create(catalog, "Warm", folderProps, false); //$NON-NLS-1$

        PredefinedWriter.ItemProps childProps = new PredefinedWriter.ItemProps();
        childProps.parentName = "Warm"; //$NON-NLS-1$
        childProps.code = new JsonPrimitive("00001"); //$NON-NLS-1$
        childProps.codeSet = true;
        childProps.description = "Bright red"; //$NON-NLS-1$
        childProps.descriptionSet = true;
        PredefinedWriter.create(catalog, "Red", childProps, false); //$NON-NLS-1$

        String md = TypeSpecificProperties.formatTypeSpecificProperties(catalog);
        assertTrue("must render the section header", //$NON-NLS-1$
            md.contains("### Predefined items")); //$NON-NLS-1$
        assertTrue("must list the folder", md.contains("| Warm |")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("must render the folder flag", md.contains("| Yes |")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("must list the nested item with its code/description/parent", //$NON-NLS-1$
            md.contains("Red") && md.contains("00001") && md.contains("Bright red")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** {@code ChartOfCharacteristicTypes} likewise renders its Predefined items table. */
    @Test
    public void testChartOfCharacteristicTypesPredefinedItemsRendered()
    {
        ChartOfCharacteristicTypes types = MdClassFactory.eINSTANCE.createChartOfCharacteristicTypes();
        types.setName("Properties"); //$NON-NLS-1$
        types.setCodeLength(5);

        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.code = new JsonPrimitive("W001"); //$NON-NLS-1$
        props.codeSet = true;
        PredefinedWriter.create(types, "Weight", props, false); //$NON-NLS-1$

        String md = TypeSpecificProperties.formatTypeSpecificProperties(types);
        assertTrue(md.contains("### Predefined items")); //$NON-NLS-1$
        assertTrue(md.contains("Weight") && md.contains("W001")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A single predefined-item FQN ({@code Catalog.X.Predefined.ItemName}) renders that ONE item's
     * properties (Name / Code / Description / Folder / Parent) via
     * {@link GetMetadataDetailsTool#renderPredefinedItemViewBody}, resolving the owner from an
     * in-memory {@link Configuration}. Predefined items are plain containment on the resolved
     * Configuration, so the read needs NO BM transaction (unlike a form's content or a role's rights).
     */
    @Test
    public void testSinglePredefinedItemFqnRendersThatItem()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        Catalog catalog = MdClassFactory.eINSTANCE.createCatalog();
        catalog.setName("Colors"); //$NON-NLS-1$
        catalog.setCodeType(CatalogCodeType.STRING);
        catalog.setCodeLength(9);
        config.getCatalogs().add(catalog);

        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.code = new JsonPrimitive("00001"); //$NON-NLS-1$
        props.codeSet = true;
        props.description = "Bright blue"; //$NON-NLS-1$
        props.descriptionSet = true;
        PredefinedWriter.create(catalog, "Blue", props, false); //$NON-NLS-1$

        MetadataDetailsRead.RenderContext ctx =
            new MetadataDetailsRead.RenderContext(null, MetadataScope.ofConfiguration(config), null,
                "en", false, false, false, 0); //$NON-NLS-1$
        List<String[]> failures = new ArrayList<>();
        PredefinedWriter.PredefinedRef ref = PredefinedWriter.parseRef("Catalog.Colors.Predefined.Blue"); //$NON-NLS-1$

        String md = PredefinedItemView.renderPredefinedItemViewBody(ref, "Catalog.Colors.Predefined.Blue", //$NON-NLS-1$
            "Catalog.Colors.Predefined.Blue", failures, ctx); //$NON-NLS-1$

        assertTrue("no failure expected: " + failures, failures.isEmpty()); //$NON-NLS-1$
        assertNotNull(md);
        assertTrue(md.contains("## Predefined item: Catalog.Colors.Predefined.Blue")); //$NON-NLS-1$
        assertTrue(md.contains("00001")); //$NON-NLS-1$
        assertTrue(md.contains("Bright blue")); //$NON-NLS-1$
    }

    /** An unsupported owner TYPE (e.g. Document) reports an actionable failure, not a silent miss. */
    @Test
    public void testSinglePredefinedItemFqnUnsupportedOwnerTypeReportsFailure()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        MetadataDetailsRead.RenderContext ctx =
            new MetadataDetailsRead.RenderContext(null, MetadataScope.ofConfiguration(config), null,
                "en", false, false, false, 0); //$NON-NLS-1$
        List<String[]> failures = new ArrayList<>();
        PredefinedWriter.PredefinedRef ref = PredefinedWriter.parseRef("Document.Order.Predefined.X"); //$NON-NLS-1$

        String md = PredefinedItemView.renderPredefinedItemViewBody(ref, "Document.Order.Predefined.X", //$NON-NLS-1$
            "Document.Order.Predefined.X", failures, ctx); //$NON-NLS-1$

        assertNull(md);
        assertEquals(1, failures.size());
        assertTrue(failures.get(0)[1].contains("does not have predefined items")); //$NON-NLS-1$
    }

    /** An owner that does not exist reports an actionable failure. */
    @Test
    public void testSinglePredefinedItemFqnOwnerNotFoundReportsFailure()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        MetadataDetailsRead.RenderContext ctx =
            new MetadataDetailsRead.RenderContext(null, MetadataScope.ofConfiguration(config), null,
                "en", false, false, false, 0); //$NON-NLS-1$
        List<String[]> failures = new ArrayList<>();
        PredefinedWriter.PredefinedRef ref =
            PredefinedWriter.parseRef("Catalog.NoSuchCatalog.Predefined.X"); //$NON-NLS-1$

        String md = PredefinedItemView.renderPredefinedItemViewBody(ref, "Catalog.NoSuchCatalog.Predefined.X", //$NON-NLS-1$
            "Catalog.NoSuchCatalog.Predefined.X", failures, ctx); //$NON-NLS-1$

        assertNull(md);
        assertEquals(1, failures.size());
        assertTrue(failures.get(0)[1].contains("Owner object not found")); //$NON-NLS-1$
    }

    // ==================== nested subsystem chain (issue #708) ====================
    //
    // The default view resolved an object from the first two FQN segments only, so the address of a
    // NESTED subsystem rendered its parent. Sales -> Orders, linked like the platform model: the parent
    // only lists the child (a reference, not a containment) and the child points back.

    /** "Подсистема" (Subsystem), as Unicode escapes so a non-UTF-8 build cannot corrupt it. */
    private static final String RU_SUBSYSTEM = "\u041f\u043e\u0434\u0441\u0438\u0441\u0442\u0435\u043c\u0430"; //$NON-NLS-1$

    /** A configuration holding the top-level subsystem Sales with the nested Orders. */
    private static Configuration salesWithOrders()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        config.setName("Cfg"); //$NON-NLS-1$
        Subsystem sales = MdClassFactory.eINSTANCE.createSubsystem();
        sales.setName("Sales"); //$NON-NLS-1$
        Subsystem orders = MdClassFactory.eINSTANCE.createSubsystem();
        orders.setName("Orders"); //$NON-NLS-1$
        sales.getSubsystems().add(orders);
        orders.setParentSubsystem(sales);
        config.getSubsystems().add(sales);
        return config;
    }

    /** Runs the default view for one FQN; vendor support is not asked (no editing service). */
    private static String renderDefaultView(MetadataScope scope, String fqn, List<String[]> failures)
    {
        return renderDefaultView(scope, fqn, failures, false);
    }

    /** Runs the default view for one FQN, read in a configuration or in an extension project. */
    private static String renderDefaultView(MetadataScope scope, String fqn, List<String[]> failures,
        boolean isExtensionProject)
    {
        MetadataDetailsRead.RenderContext ctx = new MetadataDetailsRead.RenderContext(null, scope, null, "en", //$NON-NLS-1$
            false, false, isExtensionProject, 0);
        StringBuilder sb = new StringBuilder();
        VendorSupportGuard.setServiceForTests(() -> null);
        try
        {
            MetadataDetailsRead.processFqn(fqn, sb, failures, ctx);
        }
        finally
        {
            VendorSupportGuard.setServiceForTests(null);
        }
        return sb.toString();
    }

    @Test
    public void testAnExternalObjectsProjectNeverResolvesANestedChainInItsLinkedBase()
    {
        // The linked base configuration is not this project's root (issue #309): the chain resolves by
        // the shared rule (SubsystemUtils.resolveInScope, pinned in SubsystemUtilsTest), and this
        // project's own reason is what the row says.
        MetadataScope external = MetadataScopeTestFixtures.externalObjectsWithBase(salesWithOrders());

        List<String[]> failures = new ArrayList<>();
        assertEquals("", renderDefaultView(external, "Subsystem.Sales.Subsystem.Orders", failures)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, failures.size());
        assertTrue(failures.get(0)[1], failures.get(0)[1].contains("EXTERNAL-OBJECTS")); //$NON-NLS-1$
    }

    @Test
    public void testTheDefaultViewRendersTheNestedSubsystemNotItsParent()
    {
        MetadataScope scope = MetadataScope.ofConfiguration(salesWithOrders());
        for (String fqn : new String[] { "Subsystem.Sales.Subsystem.Orders", //$NON-NLS-1$
            RU_SUBSYSTEM + ".Sales." + RU_SUBSYSTEM + ".Orders" }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            List<String[]> failures = new ArrayList<>();
            String md = renderDefaultView(scope, fqn, failures);

            assertTrue("no failure expected for " + fqn + ": " + failures, failures.isEmpty()); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(md, md.contains("## Subsystem: Orders")); //$NON-NLS-1$
            assertFalse("the parent must not be rendered for the child's address: " + md, //$NON-NLS-1$
                md.contains("## Subsystem: Sales")); //$NON-NLS-1$
            assertTrue(md, md.contains("**Origin:** core")); //$NON-NLS-1$
        }
    }

    @Test
    public void testAnAdoptedCopySaysItListsOnlyWhatTheExtensionHolds()
    {
        // Read in an extension, an adopted copy renders like a whole object; its Origin line says it is
        // not one. No base project can be named here (no workspace project), so none is.
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        config.setName("Ext"); //$NON-NLS-1$
        config.setObjectBelonging(ObjectBelonging.ADOPTED);
        Catalog adopted = MdClassFactory.eINSTANCE.createCatalog();
        adopted.setName("Products"); //$NON-NLS-1$
        adopted.setObjectBelonging(ObjectBelonging.ADOPTED);
        config.getCatalogs().add(adopted);
        Catalog own = MdClassFactory.eINSTANCE.createCatalog();
        own.setName("ext_Channels"); //$NON-NLS-1$
        config.getCatalogs().add(own);
        MetadataScope scope = MetadataScope.ofConfiguration(config);

        List<String[]> failures = new ArrayList<>();
        String md = renderDefaultView(scope, "Catalog.Products", failures, true); //$NON-NLS-1$
        assertTrue(failures.toString(), failures.isEmpty());
        assertTrue(md, md.contains("\n**Origin:** core (adopted) - an adopted copy: it lists only the members " //$NON-NLS-1$
            + "this extension adopted or added; read the object in the base project for the rest.\n")); //$NON-NLS-1$

        String ownMd = renderDefaultView(scope, "Catalog.ext_Channels", failures, true); //$NON-NLS-1$
        assertTrue(failures.toString(), failures.isEmpty());
        assertTrue(ownMd, ownMd.contains("\n**Origin:** extension\n")); //$NON-NLS-1$
        assertFalse(ownMd, ownMd.contains("adopted copy")); //$NON-NLS-1$
    }

    @Test
    public void testAMissingNestedChainIsAFailureRowNeverItsParent()
    {
        List<String[]> failures = new ArrayList<>();
        String md = renderDefaultView(MetadataScope.ofConfiguration(salesWithOrders()),
            "Subsystem.Sales.Subsystem.Missing", failures); //$NON-NLS-1$

        assertEquals("nothing may be rendered for an address that resolves to nothing", "", md); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, failures.size());
        assertEquals("Subsystem.Sales.Subsystem.Missing", failures.get(0)[0]); //$NON-NLS-1$
        // How subsystems are addressed, in the sentence the subsystem refusals share.
        assertEquals("Subsystem not found - no subsystem exists at this chain. " //$NON-NLS-1$
            + SubsystemUtilsTest.ADDRESSING_HINT_TEXT, failures.get(0)[1]);
    }

    @Test
    public void testATopLevelSubsystemStillRendersThroughTheDefaultView()
    {
        List<String[]> failures = new ArrayList<>();
        String md = renderDefaultView(MetadataScope.ofConfiguration(salesWithOrders()), "Subsystem.Sales", failures); //$NON-NLS-1$

        assertTrue("no failure expected: " + failures, failures.isEmpty()); //$NON-NLS-1$
        assertTrue(md, md.contains("## Subsystem: Sales")); //$NON-NLS-1$
    }

    @Test
    public void testASubsystemAddressThatIsNoWholeChainIsAFailureRowNeverItsFirstLevel()
    {
        // A chain cut short, or one with a foreign segment: resolveObject reads the first two segments
        // only, so it rendered Sales for every one of these.
        MetadataScope scope = MetadataScope.ofConfiguration(salesWithOrders());
        for (String fqn : new String[] { "Subsystem.Sales.Subsystem", //$NON-NLS-1$
            "Subsystem.Sales.Subsystem.Orders.Subsystem", //$NON-NLS-1$
            RU_SUBSYSTEM + ".Sales." + RU_SUBSYSTEM, //$NON-NLS-1$
            "Subsystem.Sales.Attribute.Weight" }) //$NON-NLS-1$
        {
            List<String[]> failures = new ArrayList<>();
            String md = renderDefaultView(scope, fqn, failures);

            assertEquals("nothing may be rendered for " + fqn, "", md); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(fqn, 1, failures.size());
            assertEquals(fqn, failures.get(0)[0]);
            assertEquals("Not a subsystem address. " + SubsystemUtilsTest.ADDRESSING_HINT_TEXT, //$NON-NLS-1$
                failures.get(0)[1]);
        }
    }

    @Test
    public void testAnExternalObjectsProjectKeepsItsOwnReasonForACutSubsystemAddress()
    {
        // The project holds no subsystems at all, which is the reason worth giving there (issue #309).
        List<String[]> failures = new ArrayList<>();
        String md = renderDefaultView(MetadataScopeTestFixtures.externalObjectsWithBase(salesWithOrders()),
            "Subsystem.Sales.Subsystem", failures); //$NON-NLS-1$

        assertEquals("", md); //$NON-NLS-1$
        assertEquals(1, failures.size());
        assertTrue(failures.get(0)[1], failures.get(0)[1].contains("EXTERNAL-OBJECTS")); //$NON-NLS-1$
    }

    @Test
    public void testOnlyASubsystemAddressGoingPastItsNameWithoutAChainIsMalformed()
    {
        assertTrue(MetadataResolution.isMalformedSubsystemChain("Subsystem.Sales.Subsystem")); //$NON-NLS-1$
        assertTrue(MetadataResolution.isMalformedSubsystemChain(RU_SUBSYSTEM + ".Sales.Attribute.Weight")); //$NON-NLS-1$
        assertFalse("a top-level subsystem", MetadataResolution.isMalformedSubsystemChain("Subsystem.Sales")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("a whole chain", //$NON-NLS-1$
            MetadataResolution.isMalformedSubsystemChain("Subsystem.Sales.Subsystem.Orders")); //$NON-NLS-1$
        assertFalse("a whole Russian chain", MetadataResolution.isMalformedSubsystemChain( //$NON-NLS-1$
            RU_SUBSYSTEM + ".Sales." + RU_SUBSYSTEM + ".Orders")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("not a subsystem address", //$NON-NLS-1$
            MetadataResolution.isMalformedSubsystemChain("Catalog.Goods.Attribute.Weight")); //$NON-NLS-1$
        assertFalse(MetadataResolution.isMalformedSubsystemChain("Catalog.Goods.Subsystem")); //$NON-NLS-1$
        assertFalse(MetadataResolution.isMalformedSubsystemChain("Subsystem")); //$NON-NLS-1$
        assertFalse(MetadataResolution.isMalformedSubsystemChain(null));
    }

    // ===== FIELD_LIST rows (issue #740) =====

    private static com._1c.g5.v8.dt.mcore.Field offeredField(Catalog owner, String prefix, String name,
        String nameRu, com._1c.g5.v8.dt.mcore.SourceType... sources)
    {
        com._1c.g5.v8.dt.mcore.Field field = com._1c.g5.v8.dt.mcore.McoreFactory.eINSTANCE.createField();
        field.setName(name);
        field.setNameRu(nameRu);
        field.setFieldIdPrefix(prefix);
        field.getSourceTypes().addAll(java.util.Arrays.asList(sources));
        owner.getFields().add(field);
        return field;
    }

    /**
     * The assignable row of a field list: Kind FIELD_LIST, Current the stored addresses as the JSON
     * array modify_metadata takes, Allowed the addresses EDT offers - and the section header says how
     * a FIELD_LIST is set (missing 4).
     */
    @Test
    public void testAFieldListRowShowsTheStoredAndTheOfferedAddresses()
    {
        Catalog goods = MdClassFactory.eINSTANCE.createCatalog();
        goods.setName("Goods"); //$NON-NLS-1$
        offeredField(goods, "StandardAttribute", "Description", "\u041D\u0430\u0438\u043C\u0435\u043D\u043E\u0432\u0430\u043D\u0438\u0435", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            com._1c.g5.v8.dt.mcore.SourceType.INPUT_BY_STRING);
        goods.getInputByString().add(offeredField(goods, "StandardAttribute", "Code", "\u041A\u043E\u0434", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            com._1c.g5.v8.dt.mcore.SourceType.INPUT_BY_STRING));

        String md = AssignableProperties.formatAssignable("Catalog.Goods", goods); //$NON-NLS-1$

        assertTrue(md, md.contains("| inputByString | FIELD_LIST | [\"Catalog.Goods.StandardAttribute.Code\"] | " //$NON-NLS-1$
            + "Catalog.Goods.StandardAttribute.Description, Catalog.Goods.StandardAttribute.Code |")); //$NON-NLS-1$
        String header = md.substring(0, md.indexOf("| Property |")); //$NON-NLS-1$
        assertTrue(header, header.contains("FIELD_LIST")); //$NON-NLS-1$
    }

    /** missing 6: Allowed of a long lockable list is printed bounded, with the rest counted. */
    @Test
    public void testALongOfferedFieldListIsPrintedBounded()
    {
        Catalog goods = MdClassFactory.eINSTANCE.createCatalog();
        goods.setName("Goods"); //$NON-NLS-1$
        int total = com.ditrix.edt.mcp.server.utils.FieldListSupport.MAX_LISTED + 7;
        for (int i = 0; i < total; i++)
        {
            offeredField(goods, "Attribute", "A" + i, "A" + i, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                com._1c.g5.v8.dt.mcore.SourceType.FIELDS_FOR_LOCKING);
        }

        String md = AssignableProperties.formatAssignable("Catalog.Goods", goods); //$NON-NLS-1$
        String row = md.substring(md.indexOf("| dataLockFields |")); //$NON-NLS-1$
        row = row.substring(0, row.indexOf('\n'));

        assertTrue(row, row.contains("Catalog.Goods.Attribute.A0, ")); //$NON-NLS-1$
        assertTrue(row, row.contains(", ... (7 more)")); //$NON-NLS-1$
        assertFalse(row, row.contains("Catalog.Goods.Attribute.A" //$NON-NLS-1$
            + com.ditrix.edt.mcp.server.utils.FieldListSupport.MAX_LISTED + ","));
    }
    @Test public void headlessReadUsesBmAndBilingualNamesWithoutWorkbench() throws Exception
    {
        try (var fixture = new com.ditrix.edt.mcp.server.utils.HeadlessReadFixture())
        {
            for (String type : new String[] { "CommonModule", "ОбщийМодуль" })
            {
                for (String name : new String[] { "EnglishName", "Код" })
                {
                    String result = fixture.call(new GetMetadataDetailsTool(), Map.of("objectFqns", "[\"" + type + "." + name + "\"]"));
                    assertTrue(result, result.contains("## CommonModule: " + name));
                    assertTrue(result, result.contains("Translated " + name));
                    assertEquals(result, fixture.callWindowed(new GetMetadataDetailsTool(),
                        Map.of("objectFqns", "[\"" + type + "." + name + "\"]")));
                }
            }
            String refused = fixture.call(new GetMetadataDetailsTool(), Map.of("objectFqns", "[\"CommonModule.Translated Код\"]"));
            assertTrue(refused, refused.contains("| CommonModule.Translated Код | ERROR | Object not found"));
            assertTrue(fixture.reads >= 10);
        }
    }
    @Test public void headlessReadKeepsTheCapturedModelAcrossTheRequest() throws Exception
    {
        try (var fixture = new com.ditrix.edt.mcp.server.utils.HeadlessReadFixture())
        {
            var manager = com.ditrix.edt.mcp.server.Activator.getDefault().getBmModelManager();
            org.mockito.Mockito.when(manager.getModel(fixture.project())).thenReturn(fixture.model).thenReturn(null);
            String result = fixture.call(new GetMetadataDetailsTool(), Map.of("objectFqns", "[\"CommonModule.Код\"]"));
            assertTrue(result, result.contains("## CommonModule: Код"));
            org.mockito.Mockito.verify(manager, org.mockito.Mockito.times(1)).getModel(fixture.project());
        }
    }

    @Test
    public void testControlledAuditReadsTheExtensionRootOnItsOwn()
    {
        var factory = MdClassFactory.eINSTANCE;
        var config = factory.createConfiguration();
        config.setObjectBelonging(ObjectBelonging.ADOPTED);
        var catalog = factory.createCatalog();
        catalog.setName("Goods");
        catalog.setObjectBelonging(ObjectBelonging.ADOPTED);
        config.getCatalogs().add(catalog);
        var scope = MetadataScope.ofConfiguration(config);
        java.util.function.Function<com._1c.g5.v8.dt.metadata.mdclass.MdObject, List<Row>> compare = object ->
        {
            assertEquals("only the root is compared, never the objects of the configuration", config, object);
            return List.of(new Row("compatibilityMode", "Checked: 8.3.27", "8.5.1", Status.MISMATCH, false),
                new Row("interfaceCompatibilityMode", "Checked: Taxi", "Taxi", Status.MATCH, false),
                new Row("defaultRoles", "Extended: R", "-", Status.UNCHECKED, false));
        };
        String result = ControlledMismatches.renderControlledMismatches(scope, List.of("Configuration"),
            new ControlledMismatches.MismatchPage(10, 0), compare);
        assertTrue(result, result.contains("**Mismatches:** 1 · **Unavailable:** 0 · **Adopted objects scanned:** 1"));
        assertTrue(result, result.contains("| Configuration | compatibilityMode | Checked: 8.3.27 | 8.5.1 | MISMATCH |"));
        assertTrue(result, result.contains("| Configuration | interfaceCompatibilityMode | Checked: Taxi | Taxi | MATCH |"));
        assertTrue(result, result.contains("| Configuration | defaultRoles | Extended: R | - | UNCHECKED |"));
    }

    @Test
    public void assignableUsesWriteNamesAndTargetTypes()
    {
        var factory = MdClassFactory.eINSTANCE;
        var forms = com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE;
        assertTrue(AssignableProperties.formatAssignable("CommonForm.F", forms.createForm()).contains("| scale | DOUBLE |"));
        for (var item : List.<org.eclipse.emf.ecore.EObject>of(forms.createFormGroup(), forms.createFormAttribute()))
        {
            String md = AssignableProperties.formatAssignable("CommonForm.F.Group.G", item);
            assertTrue(md, md.contains("| name | STRING |"));
            assertFalse(md, md.contains("| id |"));
        }
        for (var template : List.of(factory.createCommonTemplate(), factory.createTemplate()))
        {
            String md = AssignableProperties.formatAssignable("Template", template);
            assertTrue(md, md.contains("| TextDocument, SpreadsheetDocument, DataCompositionSchema |"));
            assertFalse(md, md.contains("AddIn"));
        }
        var option = factory.createFunctionalOption();
        var location = factory.createConstant();
        location.setName("Enabled");
        option.setLocation(location);
        var cat = factory.createCatalog();
        cat.setName("Товар");
        var doc = factory.createDocument();
        doc.setName("Товар");
        option.getContent().add(cat);
        option.getContent().add(doc);
        String md = AssignableProperties.formatAssignable("FunctionalOption.F", option);
        assertTrue(md, md.contains("| location | REFERENCE | Constant.Enabled |"));
        assertTrue(md, md.contains("| content | MANY_REFERENCE | [\"Catalog.Товар\",\"Document.Товар\"] |"));
        assertFalse(md, md.contains("| Товар, Товар |"));
    }
}
