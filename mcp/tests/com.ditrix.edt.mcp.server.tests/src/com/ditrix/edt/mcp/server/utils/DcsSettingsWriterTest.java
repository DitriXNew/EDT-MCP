/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.UUID;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EReference;
import org.junit.Test;

import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IResourceLookup;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionAppearance;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionField;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionGroupType;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameterValue;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionPeriodAdditionType;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionTotalPlacement;
import com._1c.g5.v8.dt.dcs.model.core.LocalString;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DcsFactory;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionAppearanceField;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionChart;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionChartGroup;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionConditionalAppearance;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionConditionalAppearanceItem;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionFilterItem;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionFilterItemGroup;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionGroup;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionGroupField;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSelectedField;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSelectedFieldGroup;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettingsItemState;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionTable;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionTableGroup;
import com._1c.g5.v8.dt.dcs.model.settings.SettingsParameterValue;
import com._1c.g5.v8.dt.dcs.model.settings.SettingsVariant;
import com._1c.g5.v8.dt.dcs.model.settings.UserField;
import com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameter;
import com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameterCollection;
import com._1c.g5.v8.dt.dcs.parameters.output.DcsOutputParameters;
import com._1c.g5.v8.dt.dcs.path.DcsPathException;
import com._1c.g5.v8.dt.dcs.util.DcsV8Serializer;
import com._1c.g5.v8.dt.form.model.DynamicListExtInfo;
import com._1c.g5.v8.dt.form.model.FormFactory;
import com._1c.g5.v8.dt.mcore.ColorValue;
import com._1c.g5.v8.dt.mcore.DateValue;
import com._1c.g5.v8.dt.mcore.EnumValue;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.NullValue;
import com._1c.g5.v8.dt.mcore.NumberValue;
import com._1c.g5.v8.dt.mcore.StringValue;
import com._1c.g5.v8.dt.mcore.Structure;
import com._1c.g5.v8.dt.mcore.StructureProperty;
import com._1c.g5.v8.dt.mcore.UndefinedValue;
import com._1c.g5.v8.dt.mcore.Value;
import com._1c.g5.v8.dt.platform.version.Version;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Headless model tests for the single report/dynamic-list settings implementation. */
public class DcsSettingsWriterTest
{
    private static final DcsPresentationParser.LanguageContext LANGUAGES =
        new DcsPresentationParser.LanguageContext(Arrays.asList("en", "uk")); //$NON-NLS-1$ //$NON-NLS-2$

    private static final EReference PERIOD_BEGIN = com._1c.g5.v8.dt.dcs.model.settings.DcsPackage.Literals
        .DATA_COMPOSITION_GROUP_FIELD__PERIOD_ADDITION_BEGIN;

    private static final EReference PERIOD_END = com._1c.g5.v8.dt.dcs.model.settings.DcsPackage.Literals
        .DATA_COMPOSITION_GROUP_FIELD__PERIOD_ADDITION_END;

    /** The first group field of the first grouping, as the writer addresses it. */
    private static final java.util.List<String> GROUP_FIELD_ADDRESS = java.util.Collections.unmodifiableList(
        Arrays.asList("items", "0", "groupFields", "items", "0")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$

    /** EDT's serialized form of an UndefinedValue period bound: an empty element marked xsi:nil. */
    private static final Pattern XSI_NIL_BEGIN = Pattern.compile(
        "<(?:\\w+:)?periodAdditionBegin\\s+xsi:nil=\"true\"\\s*/>"); //$NON-NLS-1$

    @Test
    public void testSmallSettableSettingsMembersAreAuthoredAndRetained()
    {
        DcsSettingsWriter.SettingsResult result = DcsSettingsWriter.planSettings(null,
            java.util.Collections.<String>emptyList(), "upsert", "userSettings", json("{" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "\"items\":[{\"kind\":\"grouping\",\"name\":\"G\",\"id\":\"group-id\"," //$NON-NLS-1$
                + "\"groupState\":\"Disabled\"},{\"kind\":\"table\",\"name\":\"T\"," //$NON-NLS-1$
                + "\"id\":\"table-id\"}],\"additionalProperties\":{" //$NON-NLS-1$
                + "\"AgentMarker\":{\"kind\":\"string\",\"value\":\"kept\"}}}"), LANGUAGES); //$NON-NLS-1$

        assertTrue(result.error(), result.isSuccess());
        DataCompositionGroup group = (DataCompositionGroup)result.settings().getItems().get(0);
        DataCompositionTable table = (DataCompositionTable)result.settings().getItems().get(1);
        assertEquals("group-id", group.getId()); //$NON-NLS-1$
        assertEquals(DataCompositionSettingsItemState.DISABLED, group.getGroupState());
        assertEquals("table-id", table.getId()); //$NON-NLS-1$
        StructureProperty property = result.settings().getAdditionalProperties().getProperty().get(0);
        assertEquals("AgentMarker", property.getName()); //$NON-NLS-1$
        assertEquals("kept", ((StringValue)property.getValue()).getValue()); //$NON-NLS-1$
        assertTrue("all authored members must be reproducible by authoritative replace", //$NON-NLS-1$
            DcsReadProjection.unmodellableNodes(result.settings(), "Report.Small", DcsReplaceTestCatalogues.schema()).isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void testReportVariantAndDynamicListUseEquivalentSharedSettingsTree()
    {
        JsonObject settingsBody = settingsBody();
        DataCompositionSchema schema = DcsFactory.eINSTANCE.createDataCompositionSchema();
        JsonObject variantBody = json("{\"name\":\"Operational\",\"presentation\":{\"EN\":\"Operational\"}}"); //$NON-NLS-1$
        variantBody.add("settings", settingsBody.deepCopy()); //$NON-NLS-1$

        DcsSettingsWriter.SchemaResult report = DcsSettingsWriter.planSchema(schema, "upsert", //$NON-NLS-1$
            "variant", address("Report.Sales"), variantBody, LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(report.error(), report.isSuccess());
        report.plan().commit(schema);
        SettingsVariant variant = schema.getSettingsVariants().get(0);

        JsonObject dynamicBody = new JsonObject();
        dynamicBody.add("listSettings", settingsBody.deepCopy()); //$NON-NLS-1$
        DcsDynamicListWriter.Result dynamic = DcsDynamicListWriter.plan(null, "upsert", //$NON-NLS-1$
            "dynamicList", address("Catalog.Products.Form.ListForm.Attribute.List"), //$NON-NLS-1$ //$NON-NLS-2$
            dynamicBody, LANGUAGES, Version.LATEST);
        assertTrue(dynamic.error(), dynamic.isSuccess());

        assertEquals("both owner adapters must produce the same typed settings tree", //$NON-NLS-1$
            DcsHash.compute(variant.getSettings()), DcsHash.compute(dynamic.plan().settings()));
        assertEquals("en", variant.getPresentation().getLocalValue().getContent().keySet() //$NON-NLS-1$
            .iterator().next());
    }

    @Test
    public void testCreatingVariantWithoutPresentationIsRefused()
    {
        DataCompositionSchema schema = DcsFactory.eINSTANCE.createDataCompositionSchema();

        DcsSettingsWriter.SchemaResult result = DcsSettingsWriter.planSchema(schema, "upsert", //$NON-NLS-1$
            "variant", address("Report.Sales"), json("{\"name\":\"Operational\"}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertFalse(result.isSuccess());
        assertTrue(result.error(), result.error().contains("non-empty 'presentation'")); //$NON-NLS-1$
        assertTrue(result.error(), result.error().contains("string")); //$NON-NLS-1$
        assertTrue(result.error(), result.error().contains("{languageCode: text} map")); //$NON-NLS-1$
        assertTrue(schema.getSettingsVariants().isEmpty());
    }

    @Test
    public void testReplacingVariantWithoutPresentationIsRefused()
    {
        DataCompositionSchema schema = schemaWithVariant();
        String beforeHash = DcsHash.compute(schema);

        DcsSettingsWriter.SchemaResult result = DcsSettingsWriter.planSchema(schema, "replace", //$NON-NLS-1$
            "variant", address("Report.Sales#/variants/Operational"), //$NON-NLS-1$ //$NON-NLS-2$
            json("{\"name\":\"Operational\"}"), LANGUAGES); //$NON-NLS-1$

        assertFalse(result.isSuccess());
        assertTrue(result.error(), result.error().contains("non-empty 'presentation'")); //$NON-NLS-1$
        assertEquals(beforeHash, DcsHash.compute(schema));
    }

    /**
     * A presence-only guard is not enough: DcsPresentationParser reports SUCCESS with a null plan for
     * JSON null, for "" and for {} alike, so each of these supplies the member and still stores a
     * variant with no presentation - the shape that makes the platform's variant check throw.
     */
    @Test
    public void testCreatingVariantWithAnEmptyPresentationFormIsRefused()
    {
        for (String form : new String[] {"null", "\"\"", "{}"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            DataCompositionSchema schema = DcsFactory.eINSTANCE.createDataCompositionSchema();

            DcsSettingsWriter.SchemaResult result = DcsSettingsWriter.planSchema(schema, "upsert", //$NON-NLS-1$
                "variant", address("Report.Sales"), //$NON-NLS-1$ //$NON-NLS-2$
                json("{\"name\":\"Operational\",\"presentation\":" + form + "}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$

            assertFalse("presentation:" + form + " must not create a variant", result.isSuccess()); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(result.error(), result.error().contains("non-empty 'presentation'")); //$NON-NLS-1$
            assertTrue(schema.getSettingsVariants().isEmpty());
        }
    }

    /** Clearing a presentation an existing variant HAS would create the same broken shape. */
    @Test
    public void testClearingAnExistingVariantPresentationIsRefused()
    {
        DataCompositionSchema schema = schemaWithVariant();
        String beforeHash = DcsHash.compute(schema);

        DcsSettingsWriter.SchemaResult result = DcsSettingsWriter.planSchema(schema, "update", //$NON-NLS-1$
            "variant", address("Report.Sales#/variants/Operational"), //$NON-NLS-1$ //$NON-NLS-2$
            json("{\"presentation\":\"\"}"), LANGUAGES); //$NON-NLS-1$

        assertFalse(result.isSuccess());
        assertTrue(result.error(), result.error().contains("non-empty 'presentation'")); //$NON-NLS-1$
        assertEquals(beforeHash, DcsHash.compute(schema));
    }

    @Test
    public void testUpdatingExistingNullPresentationVariantMayOmitPresentation()
    {
        DataCompositionSchema schema = DcsFactory.eINSTANCE.createDataCompositionSchema();
        SettingsVariant legacy = com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createSettingsVariant();
        legacy.setName("Legacy"); //$NON-NLS-1$
        schema.getSettingsVariants().add(legacy);

        DcsSettingsWriter.SchemaResult result = DcsSettingsWriter.planSchema(schema, "update", //$NON-NLS-1$
            "variant", address("Report.Sales#/variants/Legacy"), json("{}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertTrue(result.error(), result.isSuccess());
        result.plan().commit(schema);
        assertNull(schema.getSettingsVariants().get(0).getPresentation());
    }

    @Test
    public void testSchemaBodyRefusesDuplicateVariantNaturalKeysBeforeApplyingEntries()
    {
        DataCompositionSchema schema = schemaWithVariant();
        String beforeHash = DcsHash.compute(schema);

        DcsSettingsWriter.SchemaResult result = DcsSettingsWriter.planSchema(schema, "replace", //$NON-NLS-1$
            "schema", address("Report.Sales"), //$NON-NLS-1$ //$NON-NLS-2$
            json("{\"variants\":[{\"name\":\"Duplicate\"},{\"name\":\"Duplicate\"}]}"), //$NON-NLS-1$
            LANGUAGES);

        assertFalse(result.isSuccess());
        assertTrue(result.error(), result.error().contains(
            "body names variant natural key 'Duplicate' more than once")); //$NON-NLS-1$
        assertTrue(result.error(), result.error().contains("Keep exactly one entry")); //$NON-NLS-1$
        assertEquals(beforeHash, DcsHash.compute(schema));
        assertEquals("Operational", schema.getSettingsVariants().get(0).getName()); //$NON-NLS-1$
    }

    @Test
    public void testRecursiveGroupsFilterGroupsFieldValueAndScaffolding()
    {
        JsonObject bilingualBody = settingsBody();
        String ukrainianSelection = MetadataLanguageUtils.cp(0x0412, 0x0438, 0x0431, 0x0456,
            0x0440); // Vybir
        bilingualBody.getAsJsonObject("selection") //$NON-NLS-1$
            .getAsJsonObject("userSettingPresentation") //$NON-NLS-1$
            .addProperty("UK", ukrainianSelection); //$NON-NLS-1$
        DataCompositionSettings settings = plan(bilingualBody);
        DataCompositionGroup outer = (DataCompositionGroup)settings.getItems().get(0);
        DataCompositionGroup inner = (DataCompositionGroup)outer.getItems().get(0);
        assertEquals("Outer", outer.getName()); //$NON-NLS-1$
        assertEquals("Inner", inner.getName()); //$NON-NLS-1$
        assertEquals("Customer", ((DataCompositionGroupField)outer.getGroupFields().getItems() //$NON-NLS-1$
            .get(0)).getField().getValue());

        DataCompositionSelectedField selected =
            (DataCompositionSelectedField)settings.getSelection().getItems().get(0);
        DataCompositionField field = selected.getField();
        assertEquals("Customer", field.getValue()); //$NON-NLS-1$

        DataCompositionFilterItemGroup and =
            (DataCompositionFilterItemGroup)settings.getFilter().getItems().get(0);
        DataCompositionFilterItemGroup or = (DataCompositionFilterItemGroup)and.getItems().get(1);
        assertEquals(2, and.getItems().size());
        assertEquals(1, or.getItems().size());
        assertEquals("selection", settings.getSelection().getUserSettingID()); //$NON-NLS-1$
        assertEquals("filter", settings.getFilter().getUserSettingID()); //$NON-NLS-1$
        assertEquals("order", settings.getOrder().getUserSettingID()); //$NON-NLS-1$
        assertEquals("appearance", settings.getConditionalAppearance().getUserSettingID()); //$NON-NLS-1$
        assertTrue(settings.getConditionalAppearance().getItems().isEmpty());
        assertEquals("Selection", settings.getSelection().getUserSettingPresentation() //$NON-NLS-1$
            .getLocalValue().getContent().get("en")); //$NON-NLS-1$
        assertEquals(ukrainianSelection, settings.getSelection().getUserSettingPresentation()
            .getLocalValue().getContent().get("uk")); //$NON-NLS-1$
        assertEquals(1, settings.getDataParameters().getItems().size());
    }

    @Test
    public void testExactNestedFilterIndexUpdatesOnlyThatItem()
    {
        DataCompositionSchema schema = schemaWithVariant();
        DataCompositionSettings before = schema.getSettingsVariants().get(0).getSettings();
        DataCompositionFilterItemGroup andBefore =
            (DataCompositionFilterItemGroup)before.getFilter().getItems().get(0);
        DataCompositionFilterItem firstBefore = (DataCompositionFilterItem)andBefore.getItems().get(0);
        BigDecimal untouched = ((NumberValue)firstBefore.getRight().get(0)).getValue();

        JsonObject update = json("{\"kind\":\"item\",\"right\":[{\"kind\":\"number\",\"value\":99}]}"); //$NON-NLS-1$
        DcsSettingsWriter.SchemaResult result = DcsSettingsWriter.planSchema(schema, "update", //$NON-NLS-1$
            "filter", address("Report.Sales#/variants/Operational/settings/filter/items/0/items/1/items/0"), //$NON-NLS-1$ //$NON-NLS-2$
            update, LANGUAGES);
        assertTrue(result.error(), result.isSuccess());
        result.plan().commit(schema);

        DataCompositionFilterItemGroup andAfter = (DataCompositionFilterItemGroup)schema
            .getSettingsVariants().get(0).getSettings().getFilter().getItems().get(0);
        DataCompositionFilterItem firstAfter = (DataCompositionFilterItem)andAfter.getItems().get(0);
        DataCompositionFilterItemGroup orAfter = (DataCompositionFilterItemGroup)andAfter.getItems().get(1);
        DataCompositionFilterItem changed = (DataCompositionFilterItem)orAfter.getItems().get(0);
        assertEquals(untouched, ((NumberValue)firstAfter.getRight().get(0)).getValue());
        assertEquals(new BigDecimal("99"), ((NumberValue)changed.getRight().get(0)).getValue()); //$NON-NLS-1$
        assertEquals("Amount", ((DataCompositionField)changed.getLeft()).getValue()); //$NON-NLS-1$
    }

    @Test
    public void testBadEnumNamesValueAndListsAllowedPlatformLiterals()
    {
        JsonObject body = json("{\"filter\":{\"items\":[{\"left\":{\"kind\":\"field\",\"value\":\"Amount\"}," //$NON-NLS-1$
            + "\"comparisonType\":\"Sideways\"}]}}"); //$NON-NLS-1$
        DcsSettingsWriter.SettingsResult result = DcsSettingsWriter.planSettings(null,
            java.util.Collections.emptyList(), "upsert", "userSettings", body, LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(result.isSuccess());
        assertTrue(result.error().contains("Sideways")); //$NON-NLS-1$
        assertTrue(result.error().contains("Equal")); //$NON-NLS-1$
        assertTrue(result.error().contains("platform literals")); //$NON-NLS-1$
    }

    @Test
    public void testConditionalAppearanceRuleIsAuthoredWithItsFieldsAndFilter()
    {
        JsonObject body = json("{\"conditionalAppearance\":{\"items\":[{\"use\":true," //$NON-NLS-1$
            + "\"selection\":{\"items\":[{\"field\":{\"kind\":\"field\",\"value\":\"Amount\"}}]}," //$NON-NLS-1$
            + "\"filter\":{\"items\":[{\"left\":{\"kind\":\"field\",\"value\":\"Amount\"}," //$NON-NLS-1$
            + "\"comparisonType\":\"Less\",\"right\":[{\"kind\":\"number\",\"value\":0}]}]}}]}}"); //$NON-NLS-1$
        DataCompositionSettings settings = plan(body);

        assertEquals(1, settings.getConditionalAppearance().getItems().size());
        DataCompositionConditionalAppearanceItem rule =
            settings.getConditionalAppearance().getItems().get(0);
        assertTrue(rule.isUse());
        assertEquals("Amount", ((DataCompositionAppearanceField)rule.getSelection().getItems() //$NON-NLS-1$
            .get(0)).getField().getValue());
        DataCompositionFilterItem condition = (DataCompositionFilterItem)rule.getFilter().getItems().get(0);
        assertEquals("Amount", ((DataCompositionField)condition.getLeft()).getValue()); //$NON-NLS-1$
        assertEquals(new BigDecimal("0"), ((NumberValue)condition.getRight().get(0)).getValue()); //$NON-NLS-1$
    }

    @Test
    public void testAppearanceBlockNeedsTheEdtRuntimeAndSaysSoInsteadOfAcceptingAnything()
    {
        // The accepted appearance keys come from the platform's own DcsAppearanceParameters, which
        // resolves mcore type proxies and therefore only loads inside a running EDT - not in this
        // headless fixture. What IS provable here is the safe degrade: the writer refuses the block
        // rather than waving unknown keys through. Whether a VALID key is accepted, and whether an
        // invalid one is named in the refusal, is provable only against a live workbench.
        JsonObject body = json("{\"conditionalAppearance\":{\"items\":[" //$NON-NLS-1$
            + "{\"appearance\":{\"NoSuchAppearanceKey\":true}}]}}"); //$NON-NLS-1$
        DcsSettingsWriter.SettingsResult result = DcsSettingsWriter.planSettings(null,
            java.util.Collections.emptyList(), "upsert", "userSettings", body, LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("an appearance block must never be accepted unvalidated", result.isSuccess()); //$NON-NLS-1$
        assertTrue(result.error(), result.error().contains("appearance")); //$NON-NLS-1$
    }

    @Test
    public void testAppearanceParameterUseLivesOnTheParameterValueAndAcceptsSiblingShape()
    {
        String russianTextColor = "ЦветТекста"; //$NON-NLS-1$
        DcsAvailableParameterCollection available = new DcsAvailableParameterCollection();
        ColorValue defaultColor = McoreFactory.eINSTANCE.createColorValue();
        addAvailableParameter(available, "TextColor", russianTextColor, defaultColor); //$NON-NLS-1$
        DcsPresentationParser.LanguageContext russian =
            new DcsPresentationParser.LanguageContext(Arrays.asList("en", "ru"), "ru"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        DcsSettingsWriter.AppearanceResult result = DcsParameterFixtures.buildAppearanceForTest(
            json("{\"TextColor\":{\"use\":false,\"color\":{" //$NON-NLS-1$
                + "\"red\":12,\"green\":34,\"blue\":56}}}"), null, russian, available); //$NON-NLS-1$

        assertTrue(result.error, result.value != null);
        DataCompositionAppearance appearance = result.value;
        assertEquals(1, appearance.getItems().size());
        DataCompositionParameterValue item = appearance.getItems().get(0);
        assertFalse("the appearance parameter's own DataCompositionParameterValue.use must survive", //$NON-NLS-1$
            item.isUse());
        assertEquals(russianTextColor, item.getParameter().getValue());
        assertTrue(item.getValues().get(0) instanceof ColorValue);

        DcsPresentationParser.LanguageContext english =
            new DcsPresentationParser.LanguageContext(Arrays.asList("en", "ru"), "en"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        JsonObject englishPatch = new JsonObject();
        englishPatch.add(russianTextColor, json("{\"use\":true,\"color\":{" //$NON-NLS-1$
            + "\"red\":65,\"green\":43,\"blue\":21}}")); //$NON-NLS-1$
        DcsSettingsWriter.AppearanceResult patched = DcsParameterFixtures.buildAppearanceForTest(
            englishPatch, appearance, english, available);
        assertTrue(patched.error, patched.value != null);
        assertEquals("a bilingual patch must replace the same parameter, not append an alias", //$NON-NLS-1$
            1, patched.value.getItems().size());
        assertEquals("TextColor", patched.value.getItems().get(0).getParameter().getValue()); //$NON-NLS-1$
        assertTrue(patched.value.getItems().get(0).isUse());

        DcsSettingsWriter.AppearanceResult invalid = DcsParameterFixtures.buildAppearanceForTest(
            json("{\"TextColor\":{\"use\":\"false\",\"color\":\"auto\"}}"), //$NON-NLS-1$
            null, english, available);
        assertNull(invalid.value);
        assertTrue(invalid.error, invalid.error.contains("appearance.TextColor.use")); //$NON-NLS-1$
    }

    @Test
    public void testOutputParameterLookupIsBilingualButStorageFollowsConfigurationLanguageCode()
    {
        String englishName = "VerticalOverallPlacement"; //$NON-NLS-1$
        String russianName = "ВертикальноеРасположениеОбщихИтогов"; //$NON-NLS-1$
        DcsAvailableParameterCollection available = new DcsAvailableParameterCollection();
        EnumValue placement = McoreFactory.eINSTANCE.createEnumValue();
        placement.setValue(DataCompositionTotalPlacement.AUTO);
        addAvailableParameter(available, englishName, russianName, placement);
        DcsPresentationParser.LanguageContext englishConfigurationRussianValue =
            new DcsPresentationParser.LanguageContext(Arrays.asList("en", "ru"), "ru", "en", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                true);
        DcsPresentationParser.LanguageContext russianConfigurationEnglishValue =
            new DcsPresentationParser.LanguageContext(Arrays.asList("en", "ru"), "en", "ru", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                true);

        assertOutputParameterName(available, englishConfigurationRussianValue,
            englishName, englishName);
        assertOutputParameterName(available, englishConfigurationRussianValue,
            russianName, englishName);
        assertOutputParameterName(available, russianConfigurationEnglishValue,
            englishName, russianName);
        assertOutputParameterName(available, russianConfigurationEnglishValue,
            russianName, russianName);
    }

    @Test
    public void testPlatformOutputParameterCataloguePublishesStableEnglishAndRussianAliases()
        throws DcsPathException
    {
        try (DcsCatalogueTestRuntime.Scope ignored =
            DcsCatalogueTestRuntime.prepareCatalogues(Version.V8_3_27))
        {
            DcsOutputParameters russianCatalogue =
                new DcsOutputParameters(Version.V8_3_27, "ru"); //$NON-NLS-1$
            DcsOutputParameters englishCatalogue =
                new DcsOutputParameters(Version.V8_3_27, "en"); //$NON-NLS-1$

            assertPlatformOutputAliases(russianCatalogue, "ru"); //$NON-NLS-1$
            assertPlatformOutputAliases(englishCatalogue, "en"); //$NON-NLS-1$
        }
    }

    @Test
    public void testOnlyRussianConfigurationCodeSelectsTheRussianParameterAlias()
    {
        DcsAvailableParameterCollection available = new DcsAvailableParameterCollection();
        addAvailableParameter(available, "Title", "Заголовок", //$NON-NLS-1$ //$NON-NLS-2$
            McoreFactory.eINSTANCE.createStringValue());
        DcsAvailableParameter title = available.findItem("Title"); //$NON-NLS-1$

        DcsPresentationParser.LanguageContext ukrainian =
            new DcsPresentationParser.LanguageContext(Arrays.asList("en", "ru", "uk"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                "ru", "uk", true); //$NON-NLS-1$ //$NON-NLS-2$
        DcsPresentationParser.LanguageContext russian =
            new DcsPresentationParser.LanguageContext(Arrays.asList("en", "ru", "uk"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                "uk", "ru", true); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("Title", DcsPlatformParameters.parameterName(title, ukrainian)); //$NON-NLS-1$
        assertEquals("Заголовок", DcsPlatformParameters.parameterName(title, russian)); //$NON-NLS-1$
    }

    @Test
    public void testUnknownOutputParameterNamesAreRefusedWithValidTypedKeys()
    {
        SettingsParameterValue item = com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createSettingsParameterValue();
        String error = DcsParameterFixtures.applyOutputParameterItemForTest(item,
            json("{\"parameter\":{\"kind\":\"parameter\"," //$NON-NLS-1$
                + "\"value\":\"ThisParameterDoesNotExist\"},\"value\":\"x\"}"), //$NON-NLS-1$
            LANGUAGES, outputParameters());

        assertNotNull(error);
        assertTrue(error, error.contains("Unknown output parameter 'ThisParameterDoesNotExist'")); //$NON-NLS-1$
        assertTrue(error, error.contains("VerticalOverallPlacement")); //$NON-NLS-1$
        assertTrue(error, error.contains("Title")); //$NON-NLS-1$
    }

    @Test
    public void testOutputEnumUsesDeclaredTypeAndRejectsUnknownLiteral()
    {
        SettingsParameterValue item = com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createSettingsParameterValue();
        String error = DcsParameterFixtures.applyOutputParameterItemForTest(item,
            json("{\"parameter\":{\"kind\":\"parameter\"," //$NON-NLS-1$
                + "\"value\":\"VerticalOverallPlacement\"},\"value\":\"None\"}"), //$NON-NLS-1$
            LANGUAGES, outputParameters());
        assertNull(error);
        assertTrue(item.getValues().get(0) instanceof EnumValue);
        assertEquals("None", ((EnumValue)item.getValues().get(0)).getValue().getLiteral()); //$NON-NLS-1$

        SettingsParameterValue invalid = com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createSettingsParameterValue();
        error = DcsParameterFixtures.applyOutputParameterItemForTest(invalid,
            json("{\"parameter\":{\"kind\":\"parameter\"," //$NON-NLS-1$
                + "\"value\":\"VerticalOverallPlacement\"},\"value\":\"Sideways\"}"), //$NON-NLS-1$
            LANGUAGES, outputParameters());
        assertNotNull(error);
        assertTrue(error, error.contains("Sideways")); //$NON-NLS-1$
        assertTrue(error, error.contains("None")); //$NON-NLS-1$
        assertTrue(error, error.contains("Auto")); //$NON-NLS-1$
    }

    @Test
    public void testOutputEnumAcceptsStringValueSpecAndExplainsMalformedShape()
    {
        SettingsParameterValue item = com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createSettingsParameterValue();
        String error = DcsParameterFixtures.applyOutputParameterItemForTest(item,
            json("{\"parameter\":{\"kind\":\"parameter\","
                + "\"value\":\"VerticalOverallPlacement\"},"
                + "\"value\":{\"kind\":\"string\",\"value\":\"None\"}}"),
            LANGUAGES, outputParameters());

        assertNull(error);
        assertTrue(item.getValues().get(0) instanceof EnumValue);
        assertEquals("None", ((EnumValue)item.getValues().get(0)).getValue().getLiteral()); //$NON-NLS-1$

        SettingsParameterValue malformed = com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createSettingsParameterValue();
        error = DcsParameterFixtures.applyOutputParameterItemForTest(malformed,
            json("{\"parameter\":{\"kind\":\"parameter\","
                + "\"value\":\"VerticalOverallPlacement\"},"
                + "\"value\":{\"kind\":\"number\",\"value\":1}}"),
            LANGUAGES, outputParameters());

        assertNotNull(error);
        assertTrue(error, error.contains("{\"kind\":\"string\",\"value\":\"<literal>\"}")); //$NON-NLS-1$
        assertTrue(error, error.contains("None")); //$NON-NLS-1$
        assertTrue(error, error.contains("Auto")); //$NON-NLS-1$
    }

    @Test
    public void testLocalizedOutputParameterAcceptsMapAndBareDefaultLanguageString()
    {
        DcsPresentationParser.LanguageContext languages =
            new DcsPresentationParser.LanguageContext(Arrays.asList("ru", "en"), "ru"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        SettingsParameterValue localized = com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createSettingsParameterValue();
        String error = DcsParameterFixtures.applyOutputParameterItemForTest(localized,
            json("{\"parameter\":{\"kind\":\"parameter\",\"value\":\"Title\"}," //$NON-NLS-1$
                + "\"value\":{\"ru\":\"Russian report\",\"en\":\"English report\"}}"), //$NON-NLS-1$
            languages, outputParameters());
        assertNull(error);
        LocalString localizedValue = (LocalString)localized.getValues().get(0);
        assertEquals("Russian report", localizedValue.getContent().get("ru")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("English report", localizedValue.getContent().get("en")); //$NON-NLS-1$ //$NON-NLS-2$

        SettingsParameterValue bare = com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createSettingsParameterValue();
        error = DcsParameterFixtures.applyOutputParameterItemForTest(bare,
            json("{\"parameter\":{\"kind\":\"parameter\",\"value\":\"Title\"}," //$NON-NLS-1$
                + "\"value\":\"Default-language report\"}"), languages, outputParameters()); //$NON-NLS-1$
        assertNull(error);
        LocalString bareValue = (LocalString)bare.getValues().get(0);
        assertEquals("Default-language report", bareValue.getContent().get("ru")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, bareValue.getContent().size());
    }

    @Test
    public void testOutputParameterTypeMismatchIsRefused()
    {
        SettingsParameterValue item = com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createSettingsParameterValue();
        String error = DcsParameterFixtures.applyOutputParameterItemForTest(item,
            json("{\"parameter\":{\"kind\":\"parameter\",\"value\":\"Title\"}," //$NON-NLS-1$
                + "\"value\":{\"kind\":\"boolean\",\"value\":true}}"), //$NON-NLS-1$
            LANGUAGES, outputParameters());
        assertNotNull(error);
        assertTrue(error, error.contains("LocalString")); //$NON-NLS-1$
        assertTrue(error, error.contains("BooleanValue")); //$NON-NLS-1$
    }

    @Test
    public void testDynamicListUpdateCannotCreateItemsAndQueryTextCanBeCleared()
    {
        DynamicListExtInfo current = FormFactory.eINSTANCE.createDynamicListExtInfo();
        DcsDynamicListWriter.Result missing = DcsDynamicListWriter.plan(current, "update", //$NON-NLS-1$
            "dynamicList", address("Catalog.Products.Form.ListForm.Attribute.List"), //$NON-NLS-1$ //$NON-NLS-2$
            json("{\"fields\":[{\"dataPath\":\"NewField\"}]}"), LANGUAGES, Version.LATEST); //$NON-NLS-1$
        assertFalse(missing.isSuccess());
        assertTrue(missing.error().contains("NewField")); //$NON-NLS-1$
        assertTrue(missing.error().contains("action='upsert'")); //$NON-NLS-1$

        DcsDynamicListWriter.Result clear = DcsDynamicListWriter.plan(current, "update", //$NON-NLS-1$
            "dynamicList", address("Catalog.Products.Form.ListForm.Attribute.List"), //$NON-NLS-1$ //$NON-NLS-2$
            json("{\"queryText\":\"\"}"), LANGUAGES, Version.LATEST); //$NON-NLS-1$
        assertTrue(clear.error(), clear.isSuccess());
        assertEquals("", clear.plan().queryText()); //$NON-NLS-1$
    }

    @Test
    public void testPlainAttributeUpdateRefusesConversionButUpsertCanPlanIt()
    {
        DcsAddress attribute = address("Catalog.Products.Form.ListForm.Attribute.List"); //$NON-NLS-1$
        JsonObject query = json("{\"queryText\":\"SELECT Ref FROM Catalog.Products\"}"); //$NON-NLS-1$

        DcsDynamicListWriter.Result update = DcsDynamicListWriter.plan(null, "update", //$NON-NLS-1$
            "dynamicList", attribute, query, LANGUAGES, Version.LATEST); //$NON-NLS-1$
        assertFalse(update.isSuccess());
        assertTrue(update.error(), update.error().contains(attribute.rootFqn()));
        assertTrue(update.error(), update.error().contains("plain")); //$NON-NLS-1$
        assertTrue(update.error(), update.error().contains("action='upsert'")); //$NON-NLS-1$

        DcsDynamicListWriter.Result upsert = DcsDynamicListWriter.plan(null, "upsert", //$NON-NLS-1$
            "dynamicList", attribute, query, LANGUAGES, Version.LATEST); //$NON-NLS-1$
        assertTrue(upsert.error(), upsert.isSuccess());
        assertEquals("SELECT Ref FROM Catalog.Products", upsert.plan().queryText()); //$NON-NLS-1$
    }

    @Test
    public void testValidatedCommitPreservesExistingDynamicListSettingsIdentity()
    {
        DynamicListExtInfo extInfo = FormFactory.eINSTANCE.createDynamicListExtInfo();
        DataCompositionSettings existing = plan(settingsBody());
        extInfo.setListSettings(existing);
        DcsSettingsWriter.SettingsResult changed = DcsSettingsWriter.planSettings(existing,
            Arrays.asList("selection"), "upsert", "selection", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            json("{\"userSettingID\":\"changed\"}"), LANGUAGES); //$NON-NLS-1$
        assertTrue(changed.error(), changed.isSuccess());

        DcsSettingsCommit.commitSettings(existing, changed.settings());

        assertSame(existing, extInfo.getListSettings());
        assertEquals("changed", existing.getSelection().getUserSettingID()); //$NON-NLS-1$
        assertEquals(DcsHash.compute(changed.settings()), DcsHash.compute(existing));
    }

    @Test
    public void testFirstDynamicListSettingsCommitMaterializesCarrierThenCopiesEveryHolder()
    {
        JsonObject[] bodies = {
            json("{\"listSettings\":{\"userFields\":{\"items\":[{" //$NON-NLS-1$
                + "\"kind\":\"expression\",\"dataPath\":\"FirstField\"}]}}}"), //$NON-NLS-1$
            json("{\"listSettings\":{\"selection\":{\"items\":[{" //$NON-NLS-1$
                + "\"kind\":\"field\",\"field\":{\"kind\":\"field\"," //$NON-NLS-1$
                + "\"value\":\"FirstSelection\"}}]}}}") //$NON-NLS-1$
        };
        for (JsonObject body : bodies)
        {
            DynamicListExtInfo extInfo = FormFactory.eINSTANCE.createDynamicListExtInfo();
            DcsDynamicListWriter.Result planned = DcsDynamicListWriter.plan(extInfo, "upsert", //$NON-NLS-1$
                "dynamicList", address("Catalog.Products.Form.ListForm.Attribute.List"), //$NON-NLS-1$ //$NON-NLS-2$
                body, LANGUAGES, Version.LATEST);
            assertTrue(planned.error(), planned.isSuccess());
            assertNull(extInfo.getListSettings());

            DataCompositionSettings detachedPlan = planned.plan().settings();
            String attachedFqn = DcsDynamicListWriter.commitSettingsCarrierWithAttachment(extInfo,
                detachedPlan, current ->
                {
                    assertNotSame("attachment must receive an empty carrier, not the populated plan", //$NON-NLS-1$
                        detachedPlan, current.getListSettings());
                    // Real BM may replace the just-attached external-property instance. Reproduce
                    // that shape so the test fails if content is copied before attachment/refetch.
                    current.setListSettings(com._1c.g5.v8.dt.dcs.model.settings.DcsFactory
                        .eINSTANCE.createDataCompositionSettings());
                    return "Form.Attribute.List.ListSettings"; //$NON-NLS-1$
                });

            DataCompositionSettings committed = extInfo.getListSettings();
            assertEquals("Form.Attribute.List.ListSettings", attachedFqn); //$NON-NLS-1$
            assertNotNull(committed);
            assertNotSame("the populated plan must not be assigned as the external carrier", //$NON-NLS-1$
                detachedPlan, committed);
            assertNull(DcsModelComparison.firstDifference(detachedPlan, committed));
        }
        DynamicListExtInfo userFields = FormFactory.eINSTANCE.createDynamicListExtInfo();
        DcsDynamicListWriter.Result fieldPlan = DcsDynamicListWriter.plan(userFields, "upsert", //$NON-NLS-1$
            "dynamicList", address("Catalog.Products.Form.ListForm.Attribute.List"), //$NON-NLS-1$ //$NON-NLS-2$
            bodies[0], LANGUAGES, Version.LATEST);
        DcsDynamicListWriter.commitSettingsCarrier(userFields, fieldPlan.plan().settings(), null);
        assertEquals("FirstField", userFields.getListSettings().getUserFields().getItems().get(0) //$NON-NLS-1$
            .getDataPath());

        DynamicListExtInfo selection = FormFactory.eINSTANCE.createDynamicListExtInfo();
        DcsDynamicListWriter.Result selectionPlan = DcsDynamicListWriter.plan(selection, "upsert", //$NON-NLS-1$
            "dynamicList", address("Catalog.Products.Form.ListForm.Attribute.List"), //$NON-NLS-1$ //$NON-NLS-2$
            bodies[1], LANGUAGES, Version.LATEST);
        DcsDynamicListWriter.commitSettingsCarrier(selection, selectionPlan.plan().settings(), null);
        DataCompositionSelectedField item = (DataCompositionSelectedField)selection.getListSettings()
            .getSelection().getItems().get(0);
        assertEquals("FirstSelection", item.getField().getValue()); //$NON-NLS-1$
    }

    @Test
    public void testEffectiveSettingsComparisonNamesTheFirstMissingAuthoredFeature()
    {
        DataCompositionSettings expected = plan(json("{\"selection\":{\"items\":[]}}")); //$NON-NLS-1$
        DataCompositionSettings actual = com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createDataCompositionSettings();
        actual.setSelection(com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createDataCompositionSelectedFields());

        // These are effective defaults on both sides. Whether BM records the assignments is a
        // storage detail and must not turn a successful attachment into an integrity refusal.
        actual.setItemsViewMode(expected.getItemsViewMode());
        actual.setItemsUserSettingID(expected.getItemsUserSettingID());
        assertNull(DcsModelComparison.firstDifference(expected, actual));

        actual.setSelection(null);
        String difference = DcsModelComparison.firstDifference(expected, actual);
        assertNotNull(difference);
        assertTrue(difference, difference.contains("root/selection")); //$NON-NLS-1$
    }

    @Test
    public void testDynamicListComparisonAllowsMaterializedDefaultListSettings()
    {
        DynamicListExtInfo expected = FormFactory.eINSTANCE.createDynamicListExtInfo();
        DynamicListExtInfo actual = FormFactory.eINSTANCE.createDynamicListExtInfo();
        actual.setListSettings(com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createDataCompositionSettings());

        assertNull(expected.getListSettings());
        assertNotNull(actual.getListSettings());
        assertNull(DcsModelComparison.firstDifference(expected, actual));
    }

    @Test
    public void testDynamicListComparisonRejectsMissingAuthoredListSettings()
    {
        DynamicListExtInfo expected = FormFactory.eINSTANCE.createDynamicListExtInfo();
        expected.setListSettings(com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createDataCompositionSettings());
        DynamicListExtInfo actual = FormFactory.eINSTANCE.createDynamicListExtInfo();

        String difference = DcsModelComparison.firstDifference(expected, actual);

        assertNotNull(difference);
        assertTrue(difference, difference.contains("root/listSettings")); //$NON-NLS-1$
    }

    @Test
    public void testDynamicListComparisonStillDescendsIntoAuthoredListSettings()
    {
        DynamicListExtInfo expected = FormFactory.eINSTANCE.createDynamicListExtInfo();
        DataCompositionSettings expectedSettings =
            com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
                .createDataCompositionSettings();
        expectedSettings.setItemsUserSettingID("expected"); //$NON-NLS-1$
        expected.setListSettings(expectedSettings);
        DynamicListExtInfo actual = FormFactory.eINSTANCE.createDynamicListExtInfo();
        DataCompositionSettings actualSettings =
            com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
                .createDataCompositionSettings();
        actualSettings.setItemsUserSettingID("actual"); //$NON-NLS-1$
        actual.setListSettings(actualSettings);

        String difference = DcsModelComparison.firstDifference(expected, actual);

        assertNotNull(difference);
        assertTrue(difference, difference.contains(
            "root/listSettings/itemsUserSettingID")); //$NON-NLS-1$
    }

    @Test
    public void testComparisonRejectsUnexpectedValueOnOtherFeature()
    {
        DataCompositionSettings expected =
            com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
                .createDataCompositionSettings();
        DataCompositionSettings actual =
            com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
                .createDataCompositionSettings();
        actual.setSelection(com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createDataCompositionSelectedFields());

        assertNull(expected.getSelection());
        assertNotNull(actual.getSelection());
        String difference = DcsModelComparison.firstDifference(expected, actual);

        assertNotNull(difference);
        assertTrue(difference, difference.contains("root/selection")); //$NON-NLS-1$
    }

    private static DataCompositionSchema schemaWithVariant()
    {
        DataCompositionSchema schema = DcsFactory.eINSTANCE.createDataCompositionSchema();
        JsonObject variant = json("{\"name\":\"Operational\",\"presentation\":\"Operational view\"}"); //$NON-NLS-1$
        variant.add("settings", settingsBody()); //$NON-NLS-1$
        DcsSettingsWriter.SchemaResult result = DcsSettingsWriter.planSchema(schema, "upsert", //$NON-NLS-1$
            "variant", address("Report.Sales"), variant, LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(result.error(), result.isSuccess());
        result.plan().commit(schema);
        return schema;
    }

    @Test
    public void testDynamicListReplaceReachesTheSettingsLayerButNotTheListsOwnTypes()
    {
        // The tool guide advertises replace/remove for dynamic lists, and the SHARED settings
        // writer implements them - but the dynamic-list planner used to refuse every action except
        // upsert/update, so the guide promised what the tool rejected and no test noticed. Settings
        // types below '#/listSettings' now go through; the list's OWN types stay on upsert/update,
        // because they have no authoritative-replacement semantics and accepting 'replace' there
        // would just be an update wearing the wrong label.
        DynamicListExtInfo current = FormFactory.eINSTANCE.createDynamicListExtInfo();
        current.setListSettings(plan(settingsBody()));

        DcsDynamicListWriter.Result settings = DcsDynamicListWriter.plan(current, "replace", //$NON-NLS-1$
            "selection", //$NON-NLS-1$
            address("Catalog.Products.Form.ListForm.Attribute.List#/listSettings/selection"), //$NON-NLS-1$
            json("{\"items\":[]}"), LANGUAGES, Version.LATEST); //$NON-NLS-1$
        assertTrue(settings.error(), settings.isSuccess());

        DcsDynamicListWriter.Result own = DcsDynamicListWriter.plan(current, "replace", //$NON-NLS-1$
            "dynamicList", address("Catalog.Products.Form.ListForm.Attribute.List"), //$NON-NLS-1$ //$NON-NLS-2$
            json("{\"queryText\":\"SELECT 1\"}"), LANGUAGES, Version.LATEST); //$NON-NLS-1$
        assertFalse(own.isSuccess());
        assertTrue(own.error(), own.error().contains("#/listSettings")); //$NON-NLS-1$
    }

    @Test
    public void testReplaceOnAnIndexedSelectionItemResetsOmittedProperties()
    {
        // replace is documented as authoritative - omitted values reset, omitted collections clear.
        // The indexed path applied the body OVER the existing item instead of rebuilding it, so a
        // title the replace never mentioned survived it. That is an update, not a replacement.
        DataCompositionSettings settings = plan(json("{\"selection\":{\"items\":[" //$NON-NLS-1$
            + "{\"kind\":\"field\",\"field\":{\"kind\":\"field\",\"value\":\"Customer\"}," //$NON-NLS-1$
            + "\"title\":{\"EN\":\"Buyer\"},\"use\":true}]}}")); //$NON-NLS-1$
        DataCompositionSelectedField before =
            (DataCompositionSelectedField)settings.getSelection().getItems().get(0);
        assertTrue("the fixture must start with a title to lose", //$NON-NLS-1$
            before.getTitle() != null && before.getTitle().getLocalValue() != null
                && !before.getTitle().getLocalValue().getContent().isEmpty());

        DcsSettingsWriter.SettingsResult replaced = DcsSettingsWriter.planDynamicList(settings,
            "replace", "selection", //$NON-NLS-1$ //$NON-NLS-2$
            address("Catalog.Products.Form.ListForm.Attribute.List" //$NON-NLS-1$
                + "#/listSettings/selection/items/0"), //$NON-NLS-1$
            json("{\"kind\":\"field\",\"field\":{\"kind\":\"field\",\"value\":\"Customer\"}}"), //$NON-NLS-1$
            LANGUAGES, Version.LATEST);
        assertTrue(replaced.error(), replaced.isSuccess());

        DataCompositionSelectedField after =
            (DataCompositionSelectedField)replaced.settings().getSelection().getItems().get(0);
        assertTrue("a replace that omitted title must not keep the old one", //$NON-NLS-1$
            after.getTitle() == null || after.getTitle().getLocalValue() == null
                || after.getTitle().getLocalValue().getContent().isEmpty());
    }

    @Test
    public void testTypedReplaceAtTheBareRootKeepsSiblingSettings()
    {
        // The bare root plus a CONCRETE type is a documented convenience: the type's default path
        // is filled in for you. But the blank-settings decision was made while the path was still
        // empty, so action='replace' with type='selection' read as "replace the WHOLE settings" and
        // took filter, order, conditional appearance and data parameters with it. Only a type whose
        // default path is itself empty addresses the root.
        DataCompositionSettings current = plan(json("{" //$NON-NLS-1$
            + "\"selection\":{\"items\":[]}," //$NON-NLS-1$
            + "\"filter\":{\"items\":[],\"userSettingID\":\"keepme\"}," //$NON-NLS-1$
            + "\"order\":{\"items\":[]}}")); //$NON-NLS-1$
        assertNotNull("the fixture must carry a sibling to lose", current.getFilter()); //$NON-NLS-1$

        DcsSettingsWriter.SettingsResult replaced = DcsSettingsWriter.planSettings(current,
            java.util.Collections.emptyList(), "replace", "selection", //$NON-NLS-1$ //$NON-NLS-2$
            json("{\"items\":[]}"), LANGUAGES); //$NON-NLS-1$
        assertTrue(replaced.error(), replaced.isSuccess());
        assertNotNull("a typed replace at the bare root must not discard sibling settings", //$NON-NLS-1$
            replaced.settings().getFilter());
        assertEquals("keepme", replaced.settings().getFilter().getUserSettingID()); //$NON-NLS-1$
        assertNotNull("order must survive a selection-only replace", //$NON-NLS-1$
            replaced.settings().getOrder());
    }

    @Test
    public void testReplaceOnAnIndexedUserFieldResetsOmittedProperties()
    {
        // Same defect as the indexed selection item, one collection over: the body was applied
        // OVER the existing user field, so a title the replace never mentioned survived it.
        DataCompositionSettings settings = plan(json("{\"userFields\":{\"items\":[" //$NON-NLS-1$
            + "{\"kind\":\"expression\",\"dataPath\":\"Margin\"," //$NON-NLS-1$
            + "\"title\":{\"EN\":\"Gross margin\"},\"use\":true}]}}")); //$NON-NLS-1$
        UserField before = settings.getUserFields().getItems().get(0);
        assertNotNull("the fixture must start with a title to lose", before.getTitle()); //$NON-NLS-1$

        DcsSettingsWriter.SettingsResult replaced = DcsSettingsWriter.planSettings(settings,
            java.util.Arrays.asList("userFields", "items", "0"), "replace", "userField", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            json("{\"kind\":\"expression\",\"dataPath\":\"Margin\"}"), LANGUAGES); //$NON-NLS-1$
        assertTrue(replaced.error(), replaced.isSuccess());

        UserField after = replaced.settings().getUserFields().getItems().get(0);
        assertTrue("a replace that omitted title must not keep the old one", //$NON-NLS-1$
            after.getTitle() == null || after.getTitle().getLocalValue() == null
                || after.getTitle().getLocalValue().getContent().isEmpty());
    }

    @Test
    public void testReplaceAtACollectionAddressClearsItInsteadOfAppending()
    {
        // Resolving defaultPath before the blank-settings decision fixed sibling loss, but it also
        // meant a collection-addressed replace now starts from a COPY - and the structure applier
        // appended without clearing, so replacing the groupings added a second copy of each. The
        // address ends AT the collection, so replacing it must replace it.
        DataCompositionSettings current = plan(json("{\"items\":[" //$NON-NLS-1$
            + "{\"name\":\"Old\",\"use\":true}]}")); //$NON-NLS-1$
        assertEquals(1, current.getItems().size());

        DcsSettingsWriter.SettingsResult replaced = DcsSettingsWriter.planSettings(current,
            java.util.Collections.emptyList(), "replace", "grouping", //$NON-NLS-1$ //$NON-NLS-2$
            json("{\"items\":[{\"name\":\"New\",\"use\":true}]}"), LANGUAGES); //$NON-NLS-1$
        assertTrue(replaced.error(), replaced.isSuccess());
        assertEquals("a replace at the collection address must swap, not append", //$NON-NLS-1$
            1, replaced.settings().getItems().size());
    }

    @Test
    public void testExactStructureReplaceCanChangeBetweenGroupingAndTable()
    {
        DataCompositionSettings settings = plan(json("{\"items\":[{\"kind\":\"grouping\"," //$NON-NLS-1$
            + "\"name\":\"OldGroup\",\"groupFields\":{\"items\":[]}}]}")); //$NON-NLS-1$

        DcsSettingsWriter.SettingsResult table = DcsSettingsWriter.planSettings(settings,
            java.util.Arrays.asList("items", "0"), "replace", "table", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            json("{\"kind\":\"table\",\"name\":\"NewTable\"}"), LANGUAGES); //$NON-NLS-1$
        assertTrue(table.error(), table.isSuccess());
        assertTrue(table.settings().getItems().get(0) instanceof DataCompositionTable);

        DcsSettingsWriter.SettingsResult group = DcsSettingsWriter.planSettings(table.settings(),
            java.util.Arrays.asList("items", "0"), "replace", "grouping", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            json("{\"kind\":\"grouping\",\"name\":\"NewGroup\"}"), LANGUAGES); //$NON-NLS-1$
        assertTrue(group.error(), group.isSuccess());
        assertTrue(group.settings().getItems().get(0) instanceof DataCompositionGroup);

        DcsSettingsWriter.SettingsResult unknown = DcsSettingsWriter.planSettings(settings,
            java.util.Arrays.asList("items", "0"), "replace", "grouping", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            json("{\"kind\":\"pivot\"}"), LANGUAGES); //$NON-NLS-1$
        assertFalse(unknown.isSuccess());
        assertTrue(unknown.error(), unknown.error().contains("kind='chart'")); //$NON-NLS-1$
    }

    @Test
    public void testExactStructureReplaceCanChangeToAndFromAChart()
    {
        DataCompositionSettings settings = plan(json("{\"items\":[{\"kind\":\"table\"," //$NON-NLS-1$
            + "\"name\":\"OldTable\"}]}")); //$NON-NLS-1$

        DcsSettingsWriter.SettingsResult chart = DcsSettingsWriter.planSettings(settings,
            java.util.Arrays.asList("items", "0"), "replace", "chart", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            json("{\"kind\":\"chart\",\"name\":\"NewChart\"}"), LANGUAGES); //$NON-NLS-1$
        assertTrue(chart.error(), chart.isSuccess());
        assertTrue(chart.settings().getItems().get(0) instanceof DataCompositionChart);
        assertEquals("NewChart", ((DataCompositionChart)chart.settings().getItems().get(0)).getName()); //$NON-NLS-1$

        DcsSettingsWriter.SettingsResult group = DcsSettingsWriter.planSettings(chart.settings(),
            java.util.Arrays.asList("items", "0"), "replace", "grouping", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            json("{\"kind\":\"grouping\",\"name\":\"NewGroup\"}"), LANGUAGES); //$NON-NLS-1$
        assertTrue(group.error(), group.isSuccess());
        assertTrue(group.settings().getItems().get(0) instanceof DataCompositionGroup);
    }

    @Test
    public void testChartIsATypedStructureItemAtNodeParentBodyAndRemove()
    {
        DataCompositionSettings settings = com._1c.g5.v8.dt.dcs.model.settings.DcsFactory
            .eINSTANCE.createDataCompositionSettings();
        settings.getItems().add(com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createDataCompositionChart());

        DcsSettingsWriter.SettingsResult wrongType = DcsSettingsWriter.planSettings(settings,
            java.util.Arrays.asList("items", "0"), "update", "grouping", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            json("{\"name\":\"NeverApplied\"}"), LANGUAGES); //$NON-NLS-1$
        assertFalse(wrongType.isSuccess());
        assertTrue(wrongType.error(), wrongType.error().contains("type='chart'")); //$NON-NLS-1$

        DcsSettingsWriter.SettingsResult renamed = DcsSettingsWriter.planSettings(settings,
            java.util.Arrays.asList("items", "0"), "update", "chart", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            json("{\"name\":\"Renamed\",\"use\":false}"), LANGUAGES); //$NON-NLS-1$
        assertTrue(renamed.error(), renamed.isSuccess());
        DataCompositionChart chart = (DataCompositionChart)renamed.settings().getItems().get(0);
        assertEquals("Renamed", chart.getName()); //$NON-NLS-1$
        assertFalse(chart.isUse());

        DcsSettingsWriter.SettingsResult remove = DcsSettingsWriter.planSettings(settings,
            java.util.Arrays.asList("items", "0"), "remove", "chart", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            new JsonObject(), LANGUAGES);
        assertTrue(remove.error(), remove.isSuccess());
        assertTrue(remove.settings().getItems().isEmpty());

        DcsSettingsWriter.SettingsResult parentBody = DcsSettingsWriter.planSettings(null,
            java.util.Collections.emptyList(), "upsert", "grouping", //$NON-NLS-1$ //$NON-NLS-2$
            json("{\"items\":[{\"kind\":\"chart\",\"name\":\"C\"}]}"), LANGUAGES); //$NON-NLS-1$
        assertTrue(parentBody.error(), parentBody.isSuccess());
        assertTrue(parentBody.settings().getItems().get(0) instanceof DataCompositionChart);
    }

    @Test
    public void testChartAuthorsPointsSeriesMeasuresAndAxisScaffolding()
    {
        DataCompositionSettings settings = plan(json("{\"items\":[{\"kind\":\"chart\"," //$NON-NLS-1$
            + "\"name\":\"Sales\",\"id\":\"chart-id\",\"viewMode\":\"Normal\"," //$NON-NLS-1$
            + "\"pointsViewMode\":\"Normal\",\"pointsUserSettingID\":\"points\"," //$NON-NLS-1$
            + "\"seriesViewMode\":\"Inaccessible\",\"seriesUserSettingPresentation\":{\"EN\":\"Series\"}," //$NON-NLS-1$
            + "\"points\":[{\"name\":\"ByCustomer\",\"itemsViewMode\":\"Normal\",\"groupFields\":{\"items\":[" //$NON-NLS-1$
            + "{\"field\":{\"kind\":\"field\",\"value\":\"Customer\"},\"groupType\":\"Items\"}]}," //$NON-NLS-1$
            + "\"order\":{\"items\":[{\"kind\":\"auto\"}]},\"selection\":{\"items\":[{\"kind\":\"auto\"}]}}]," //$NON-NLS-1$
            + "\"series\":[{\"groupFields\":{\"items\":[" //$NON-NLS-1$
            + "{\"field\":{\"kind\":\"field\",\"value\":\"Period\"}}]}}]," //$NON-NLS-1$
            + "\"selection\":{\"items\":[{\"kind\":\"field\",\"field\":{\"kind\":\"field\",\"value\":\"Amount\"}}]}}]}")); //$NON-NLS-1$

        DataCompositionChart chart = (DataCompositionChart)settings.getItems().get(0);
        assertEquals("Sales", chart.getName()); //$NON-NLS-1$
        assertEquals("chart-id", chart.getId()); //$NON-NLS-1$
        assertEquals("Normal", chart.getPointsViewMode().getName()); //$NON-NLS-1$
        assertEquals("points", chart.getPointsUserSettingID()); //$NON-NLS-1$
        assertEquals("Inaccessible", chart.getSeriesViewMode().getName()); //$NON-NLS-1$
        assertEquals("Series", presentationText(chart.getSeriesUserSettingPresentation())); //$NON-NLS-1$
        assertEquals(1, chart.getPoints().size());
        DataCompositionChartGroup point = chart.getPoints().get(0);
        assertEquals("ByCustomer", point.getName()); //$NON-NLS-1$
        assertEquals("Normal", point.getItemsViewMode().getName()); //$NON-NLS-1$
        assertEquals("Customer", ((DataCompositionGroupField)point.getGroupFields().getItems().get(0)) //$NON-NLS-1$
            .getField().getValue());
        assertEquals(1, point.getOrder().getItems().size());
        assertEquals("Period", ((DataCompositionGroupField)chart.getSeries().get(0).getGroupFields() //$NON-NLS-1$
            .getItems().get(0)).getField().getValue());
        assertEquals("Amount", ((DataCompositionSelectedField)chart.getSelection().getItems().get(0)) //$NON-NLS-1$
            .getField().getValue());
    }

    @Test
    public void testChartAxisGroupTakesTheGroupState()
    {
        DataCompositionSettings settings = plan(json("{\"items\":[{\"kind\":\"chart\"," //$NON-NLS-1$
            + "\"points\":[{\"groupState\":\"Disabled\",\"groupFields\":{\"items\":[" //$NON-NLS-1$
            + "{\"field\":{\"kind\":\"field\",\"value\":\"Customer\"}}]}}]}]}")); //$NON-NLS-1$
        DataCompositionChart chart = (DataCompositionChart)settings.getItems().get(0);
        assertEquals("Disabled", chart.getPoints().get(0).getGroupState().getName()); //$NON-NLS-1$
    }

    @Test
    public void testEveryIndexedHolderDescendantUnderChartCanBeUpdatedAndRemoved()
    {
        DataCompositionSettings settings = plan(json("{\"items\":[{\"kind\":\"chart\",\"name\":\"C\"," //$NON-NLS-1$
            + "\"selection\":{\"items\":[{\"field\":{\"kind\":\"field\",\"value\":\"Amount\"}}]}," //$NON-NLS-1$
            + "\"conditionalAppearance\":{\"items\":[{\"use\":true}]}," //$NON-NLS-1$
            + "\"points\":[" + tableAxisJson("Point") + "]," //$NON-NLS-1$ //$NON-NLS-2$
            + "\"series\":[" + tableAxisJson("Series") + "]}]}")); //$NON-NLS-1$ //$NON-NLS-2$
        seedChartOutputParameters((DataCompositionChart)settings.getItems().get(0));

        assertIndexedUpdateAndRemove(settings,
            Arrays.asList("items", "0", "selection", "items", "0"), "selection"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        assertIndexedUpdateAndRemove(settings,
            Arrays.asList("items", "0", "conditionalAppearance", "items", "0"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "conditionalAppearance"); //$NON-NLS-1$
        assertIndexedUpdateAndRemove(settings,
            Arrays.asList("items", "0", "outputParameters", "items", "0"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "outputParameter"); //$NON-NLS-1$
        for (String axis : Arrays.asList("points", "series")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            assertIndexedUpdateAndRemove(settings,
                Arrays.asList("items", "0", axis, "0", "groupFields", "items", "0"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                "grouping"); //$NON-NLS-1$
            assertIndexedUpdateAndRemove(settings,
                Arrays.asList("items", "0", axis, "0", "selection", "items", "0"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                "selection"); //$NON-NLS-1$
            assertIndexedUpdateAndRemove(settings,
                Arrays.asList("items", "0", axis, "0", "filter", "items", "0"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                "filter"); //$NON-NLS-1$
            assertIndexedUpdateAndRemove(settings,
                Arrays.asList("items", "0", axis, "0", "order", "items", "0"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                "order"); //$NON-NLS-1$
            assertIndexedUpdateAndRemove(settings,
                Arrays.asList("items", "0", axis, "0", "conditionalAppearance", "items", "0"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                "conditionalAppearance"); //$NON-NLS-1$
            assertIndexedUpdateAndRemove(settings,
                Arrays.asList("items", "0", axis, "0", "outputParameters", "items", "0"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                "outputParameter"); //$NON-NLS-1$
            assertIndexedUpdateAndRemove(settings,
                Arrays.asList("items", "0", axis, "0"), "chart"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }

        DcsSettingsWriter.SettingsResult axisHolder = DcsSettingsWriter.planSettings(settings,
            Arrays.asList("items", "0", "points"), "upsert", "chart", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            json("{\"items\":[{\"name\":\"Second\"}]}"), LANGUAGES); //$NON-NLS-1$
        assertTrue(axisHolder.error(), axisHolder.isSuccess());
        assertEquals("Second", ((DataCompositionChart)axisHolder.settings().getItems().get(0)) //$NON-NLS-1$
            .getPoints().get(1).getName());
    }

    @Test
    public void testChartUpdateKeepsNestedOutputParameterValuesItCannotModel()
    {
        com._1c.g5.v8.dt.dcs.model.settings.DcsFactory factory =
            com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE;
        DataCompositionSettings settings = plan(json("{\"items\":[{\"kind\":\"chart\",\"name\":\"C\"}]}")); //$NON-NLS-1$
        DataCompositionChart seeded = (DataCompositionChart)settings.getItems().get(0);
        com._1c.g5.v8.dt.dcs.model.settings.DataCompositionChartOutputParameterValues output =
            factory.createDataCompositionChartOutputParameterValues();
        SettingsParameterValue chartType = settingsParameter("ChartType"); //$NON-NLS-1$
        chartType.getNestedParameterValues().add(settingsParameter("ChartType.LabelType")); //$NON-NLS-1$
        output.getItems().add(chartType);
        seeded.setOutputParameters(output);

        DcsSettingsWriter.SettingsResult renamed = DcsSettingsWriter.planSettings(settings,
            Arrays.asList("items", "0"), "update", "chart", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            json("{\"name\":\"Renamed\",\"points\":[{\"name\":\"P\"}]}"), LANGUAGES); //$NON-NLS-1$
        assertFalse("update cannot append an axis group without an index", renamed.isSuccess()); //$NON-NLS-1$

        renamed = DcsSettingsWriter.planSettings(settings, Arrays.asList("items", "0"), "update", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "chart", json("{\"name\":\"Renamed\"}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(renamed.error(), renamed.isSuccess());
        DataCompositionChart chart = (DataCompositionChart)renamed.settings().getItems().get(0);
        assertEquals("Renamed", chart.getName()); //$NON-NLS-1$
        assertEquals("a targeted update must keep what V1 cannot author", 1, //$NON-NLS-1$
            chart.getOutputParameters().getItems().get(0).getNestedParameterValues().size());

        DcsSettingsWriter.SettingsResult typeValue = DcsSettingsWriter.planSettings(settings,
            Arrays.asList("items", "0", "outputParameters", "items", "0"), "update", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            "outputParameter", json("{\"use\":false}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(typeValue.error(), typeValue.isSuccess());
        DataCompositionParameterValue updated = ((DataCompositionChart)typeValue.settings().getItems()
            .get(0)).getOutputParameters().getItems().get(0);
        assertFalse(updated.isUse());
        assertEquals(1, updated.getNestedParameterValues().size());
    }

    @Test
    public void testChartOutputParametersUseThePlatformChartCatalogue()
    {
        DcsSettingsWriter.SettingsResult pie;
        DcsSettingsWriter.SettingsResult unknown;
        try (DcsCatalogueTestRuntime.Scope ignored =
            DcsCatalogueTestRuntime.prepareCatalogues(Version.V8_3_27))
        {
            pie = DcsSettingsWriter.planSettings(null, java.util.Collections.emptyList(), "upsert", //$NON-NLS-1$
                "userSettings", json("{\"items\":[{\"kind\":\"chart\",\"outputParameters\":{\"items\":[" //$NON-NLS-1$ //$NON-NLS-2$
                    + "{\"parameter\":{\"kind\":\"parameter\",\"value\":\"ChartType\"},\"value\":\"Pie\"}]}}]}"), //$NON-NLS-1$
                LANGUAGES, Version.V8_3_27);
            unknown = DcsSettingsWriter.planSettings(null, java.util.Collections.emptyList(), "upsert", //$NON-NLS-1$
                "userSettings", json("{\"items\":[{\"kind\":\"chart\",\"outputParameters\":{\"items\":[" //$NON-NLS-1$ //$NON-NLS-2$
                    + "{\"parameter\":{\"kind\":\"parameter\",\"value\":\"VerticalOverallPlacement\"}," //$NON-NLS-1$
                    + "\"value\":\"None\"}]}}]}"), //$NON-NLS-1$
                LANGUAGES, Version.V8_3_27);
        }
        assertTrue(pie.error(), pie.isSuccess());
        DataCompositionParameterValue chartType = ((DataCompositionChart)pie.settings().getItems().get(0))
            .getOutputParameters().getItems().get(0);
        assertTrue(chartType.getValues().get(0) instanceof EnumValue);
        assertEquals("Pie", ((EnumValue)chartType.getValues().get(0)).getValue().getLiteral()); //$NON-NLS-1$

        assertFalse("a report-level parameter is not a chart parameter", unknown.isSuccess()); //$NON-NLS-1$
        assertTrue(unknown.error(), unknown.error().contains("ChartType")); //$NON-NLS-1$
    }

    @Test
    public void testChartBodyWithoutKindAndChartNameCollisionAreNamed()
    {
        DcsSettingsWriter.SettingsResult noKind = DcsSettingsWriter.planSettings(null,
            java.util.Collections.emptyList(), "upsert", "chart", //$NON-NLS-1$ //$NON-NLS-2$
            json("{\"points\":[{\"name\":\"P\"}]}"), LANGUAGES); //$NON-NLS-1$
        assertFalse(noKind.isSuccess());
        assertTrue(noKind.error(), noKind.error().contains("kind='chart'")); //$NON-NLS-1$

        DataCompositionSettings settings = plan(json("{\"items\":[{\"kind\":\"chart\",\"name\":\"C\"}," //$NON-NLS-1$
            + "{\"kind\":\"table\",\"name\":\"C\"}]}")); //$NON-NLS-1$
        DcsSettingsWriter.SettingsResult duplicate = DcsSettingsWriter.planSettings(settings,
            java.util.Collections.emptyList(), "upsert", "chart", //$NON-NLS-1$ //$NON-NLS-2$
            json("{\"kind\":\"chart\",\"name\":\"C\"}"), LANGUAGES); //$NON-NLS-1$
        assertFalse("a chart name must be unique among sibling charts", duplicate.isSuccess()); //$NON-NLS-1$
        assertTrue(duplicate.error(), duplicate.error().contains("Chart name 'C'")); //$NON-NLS-1$
    }

    @Test
    public void testDynamicListSettingsRefuseANewChartButKeepAnUnchangedOne()
    {
        String root = "Catalog.Products.Form.ListForm.Attribute.List"; //$NON-NLS-1$
        DcsSettingsWriter.SettingsResult added = DcsSettingsWriter.planDynamicList(null, "upsert", //$NON-NLS-1$
            "chart", address(root + "#/listSettings/items"), //$NON-NLS-1$ //$NON-NLS-2$
            json("{\"kind\":\"chart\",\"selection\":{\"items\":[{\"kind\":\"auto\"}]}}"), LANGUAGES); //$NON-NLS-1$
        assertFalse(added.isSuccess());
        assertTrue(added.error(), added.error().contains("cannot gain or change a chart")); //$NON-NLS-1$
        assertTrue(added.error(), added.error().contains(root + "#/listSettings")); //$NON-NLS-1$

        DataCompositionSettings withChart = plan(json("{\"items\":[{\"kind\":\"chart\"}]}")); //$NON-NLS-1$
        DcsSettingsWriter.SettingsResult unrelated = DcsSettingsWriter.planDynamicList(withChart,
            "upsert", "selection", address(root + "#/listSettings/selection"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            json("{\"items\":[{\"kind\":\"auto\"}]}"), LANGUAGES); //$NON-NLS-1$
        assertTrue("an edit that leaves an existing chart alone must pass", unrelated.isSuccess()); //$NON-NLS-1$

        DcsSettingsWriter.SettingsResult removed = DcsSettingsWriter.planDynamicList(withChart,
            "remove", "chart", address(root + "#/listSettings/items/0"), null, LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue("removing a chart adds nothing to check", removed.isSuccess()); //$NON-NLS-1$
    }

    @Test
    public void testReplaceOnAnIndexedFilterItemResetsOmittedProperties()
    {
        DataCompositionSettings settings = plan(json("{\"filter\":{\"items\":[" //$NON-NLS-1$
            + "{\"kind\":\"item\",\"left\":{\"kind\":\"field\",\"value\":\"Amount\"}," //$NON-NLS-1$
            + "\"comparisonType\":\"Greater\"," //$NON-NLS-1$
            + "\"right\":[{\"kind\":\"number\",\"value\":10}],\"use\":true}]}}")); //$NON-NLS-1$
        DataCompositionFilterItem before =
            (DataCompositionFilterItem)settings.getFilter().getItems().get(0);
        assertFalse("the fixture must start with a right operand to lose", //$NON-NLS-1$
            before.getRight().isEmpty());

        DcsSettingsWriter.SettingsResult replaced = DcsSettingsWriter.planSettings(settings,
            java.util.Arrays.asList("filter", "items", "0"), "replace", "filter", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            json("{\"kind\":\"item\",\"left\":{\"kind\":\"field\",\"value\":\"Amount\"}}"), //$NON-NLS-1$
            LANGUAGES);
        assertTrue(replaced.error(), replaced.isSuccess());
        DataCompositionFilterItem after =
            (DataCompositionFilterItem)replaced.settings().getFilter().getItems().get(0);
        assertTrue("a replace that omitted the right operand must not keep the old one", //$NON-NLS-1$
            after.getRight().isEmpty());
    }

    @Test
    public void testReplaceOnAnIndexedUserFieldMustRestateItsDataPath()
    {
        // A rebuilt field starts empty, so an omitted dataPath would clear the identity rather
        // than keep it. Refused by name instead.
        DataCompositionSettings settings = plan(json("{\"userFields\":{\"items\":[" //$NON-NLS-1$
            + "{\"kind\":\"expression\",\"dataPath\":\"Margin\"}]}}")); //$NON-NLS-1$
        DcsSettingsWriter.SettingsResult refused = DcsSettingsWriter.planSettings(settings,
            java.util.Arrays.asList("userFields", "items", "0"), "replace", "userField", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            json("{\"kind\":\"expression\"}"), LANGUAGES); //$NON-NLS-1$
        assertFalse(refused.isSuccess());
        assertTrue(refused.error(), refused.error().contains("dataPath")); //$NON-NLS-1$
        assertTrue(refused.error(), refused.error().contains("action='update'")); //$NON-NLS-1$
    }

    @Test
    public void testReplaceOnATableChildHolderResetsTheHoldersOwnScalars()
    {
        // A holder is not a collection - it carries viewMode, userSettingID and a presentation of
        // its own alongside its items. Addressing it and replacing it must reset those too, or
        // clearing the items leaves a half-replaced holder behind. The settings-level paths always
        // did this; the table CHILD path copied instead.
        DataCompositionSettings settings = plan(json("{\"items\":[{\"kind\":\"table\"," //$NON-NLS-1$
            + "\"name\":\"T\",\"selection\":{\"items\":[]," //$NON-NLS-1$
            + "\"viewMode\":\"Normal\",\"userSettingID\":\"keepnot\"}}]}")); //$NON-NLS-1$

        DcsSettingsWriter.SettingsResult replaced = DcsSettingsWriter.planSettings(settings,
            java.util.Arrays.asList("items", "0", "selection"), "replace", "selection", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            json("{\"items\":[]}"), LANGUAGES); //$NON-NLS-1$
        assertTrue(replaced.error(), replaced.isSuccess());

        DataCompositionTable table = (DataCompositionTable)replaced.settings().getItems().get(0);
        assertTrue("a replaced holder must not keep the userSettingID it was never given", //$NON-NLS-1$
            table.getSelection() == null || table.getSelection().getUserSettingID() == null
                || table.getSelection().getUserSettingID().isEmpty());
    }

    @Test
    public void testTableAxisHolderAddressesReplaceAuthoritatively()
    {
        DataCompositionSettings settings = plan(json("{\"items\":[{\"kind\":\"table\",\"name\":\"T\"," //$NON-NLS-1$
            + "\"rows\":[{\"name\":\"Axis\"," //$NON-NLS-1$
            + "\"groupFields\":{\"items\":[{\"field\":{\"kind\":\"field\",\"value\":\"Customer\"}}]}," //$NON-NLS-1$
            + "\"selection\":{\"userSettingID\":\"oldSelection\",\"items\":[]}," //$NON-NLS-1$
            + "\"filter\":{\"userSettingID\":\"oldFilter\",\"items\":[]}," //$NON-NLS-1$
            + "\"order\":{\"userSettingID\":\"oldOrder\",\"items\":[]}}]}]}")); //$NON-NLS-1$

        DcsSettingsWriter.SettingsResult selection = DcsSettingsWriter.planSettings(settings,
            java.util.Arrays.asList("items", "0", "rows", "0", "selection"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "replace", "selection", json("{\"items\":[]}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(selection.error(), selection.isSuccess());

        DcsSettingsWriter.SettingsResult filter = DcsSettingsWriter.planSettings(selection.settings(),
            java.util.Arrays.asList("items", "0", "rows", "0", "filter"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "replace", "filter", json("{\"items\":[]}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(filter.error(), filter.isSuccess());

        DcsSettingsWriter.SettingsResult order = DcsSettingsWriter.planSettings(filter.settings(),
            java.util.Arrays.asList("items", "0", "rows", "0", "order"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "replace", "order", json("{\"items\":[]}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(order.error(), order.isSuccess());

        DcsSettingsWriter.SettingsResult groupFields = DcsSettingsWriter.planSettings(order.settings(),
            java.util.Arrays.asList("items", "0", "rows", "0", "groupFields"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "replace", "grouping", json("{\"items\":[]}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(groupFields.error(), groupFields.isSuccess());

        DataCompositionTable table = (DataCompositionTable)groupFields.settings().getItems().get(0);
        DataCompositionTableGroup axis = table.getRows().get(0);
        com._1c.g5.v8.dt.dcs.model.settings.DcsFactory factory =
            com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE;
        assertEquals(factory.createDataCompositionSelectedFields().getUserSettingID(),
            axis.getSelection().getUserSettingID());
        assertEquals(factory.createDataCompositionFilter().getUserSettingID(),
            axis.getFilter().getUserSettingID());
        assertEquals(factory.createDataCompositionOrder().getUserSettingID(),
            axis.getOrder().getUserSettingID());
        assertTrue(axis.getGroupFields().getItems().isEmpty());
    }

    @Test
    public void testRemoveCanReachTableAxisHoldersAndTheirItems()
    {
        DataCompositionSettings settings = plan(json("{\"items\":[{\"kind\":\"table\",\"name\":\"T\"," //$NON-NLS-1$
            + "\"rows\":[{\"name\":\"Axis\"," //$NON-NLS-1$
            + "\"groupFields\":{\"items\":[{\"field\":{\"kind\":\"field\",\"value\":\"Customer\"}}]}," //$NON-NLS-1$
            + "\"selection\":{\"items\":[{\"field\":{\"kind\":\"field\",\"value\":\"Customer\"}}]}}]}]}")); //$NON-NLS-1$

        DcsSettingsWriter.SettingsResult selection = DcsSettingsWriter.planSettings(settings,
            java.util.Arrays.asList("items", "0", "rows", "0", "selection"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "remove", "selection", json("{}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(selection.error(), selection.isSuccess());
        DataCompositionTable selectedTable =
            (DataCompositionTable)selection.settings().getItems().get(0);
        assertNull(selectedTable.getRows().get(0).getSelection());

        DcsSettingsWriter.SettingsResult groupField = DcsSettingsWriter.planSettings(selection.settings(),
            java.util.Arrays.asList("items", "0", "rows", "0", "groupFields", "items", "0"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
            "remove", "grouping", json("{}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(groupField.error(), groupField.isSuccess());
        DataCompositionTable result = (DataCompositionTable)groupField.settings().getItems().get(0);
        assertTrue(result.getRows().get(0).getGroupFields().getItems().isEmpty());
    }

    @Test
    public void testEveryIndexedHolderDescendantUnderTableCanBeUpdatedAndRemoved()
    {
        DataCompositionSettings settings = plan(json("{\"items\":[{\"kind\":\"table\",\"name\":\"T\"," //$NON-NLS-1$
            + "\"selection\":{\"items\":[{\"field\":{\"kind\":\"field\",\"value\":\"Direct\"}}]}," //$NON-NLS-1$
            + "\"conditionalAppearance\":{\"items\":[{\"use\":true," //$NON-NLS-1$
            + "\"selection\":{\"items\":[{\"use\":true,\"field\":{\"kind\":\"field\",\"value\":\"Direct\"}}]}," //$NON-NLS-1$
            + "\"filter\":{\"items\":[{\"left\":{\"kind\":\"field\",\"value\":\"Direct\"}," //$NON-NLS-1$
            + "\"comparisonType\":\"Equal\",\"use\":true}]}}]}," //$NON-NLS-1$
            + "\"rows\":[" + tableAxisJson("Row") + "]," //$NON-NLS-1$ //$NON-NLS-2$
            + "\"columns\":[" + tableAxisJson("Column") + "]}]}")); //$NON-NLS-1$ //$NON-NLS-2$
        seedTableOutputParameters((DataCompositionTable)settings.getItems().get(0));

        assertIndexedUpdateAndRemove(settings,
            Arrays.asList("items", "0", "selection", "items", "0"), "selection"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        assertIndexedUpdateAndRemove(settings,
            Arrays.asList("items", "0", "conditionalAppearance", "items", "0"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "conditionalAppearance"); //$NON-NLS-1$
        assertIndexedUpdateAndRemove(settings,
            Arrays.asList("items", "0", "conditionalAppearance", "items", "0", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
                "selection", "items", "0"), "conditionalAppearance"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertIndexedUpdateAndRemove(settings,
            Arrays.asList("items", "0", "conditionalAppearance", "items", "0", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
                "filter", "items", "0"), "filter"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertIndexedUpdateAndRemove(settings,
            Arrays.asList("items", "0", "outputParameters", "items", "0"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "outputParameter"); //$NON-NLS-1$

        for (String axis : Arrays.asList("rows", "columns")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            assertIndexedUpdateAndRemove(settings,
                Arrays.asList("items", "0", axis, "0", "groupFields", "items", "0"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                "grouping"); //$NON-NLS-1$
            assertIndexedUpdateAndRemove(settings,
                Arrays.asList("items", "0", axis, "0", "selection", "items", "0"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                "selection"); //$NON-NLS-1$
            assertIndexedUpdateAndRemove(settings,
                Arrays.asList("items", "0", axis, "0", "filter", "items", "0"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                "filter"); //$NON-NLS-1$
            assertIndexedUpdateAndRemove(settings,
                Arrays.asList("items", "0", axis, "0", "order", "items", "0"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                "order"); //$NON-NLS-1$
            assertIndexedUpdateAndRemove(settings,
                Arrays.asList("items", "0", axis, "0", "conditionalAppearance", "items", "0"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                "conditionalAppearance"); //$NON-NLS-1$
            assertIndexedUpdateAndRemove(settings,
                Arrays.asList("items", "0", axis, "0", "outputParameters", "items", "0"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                "outputParameter"); //$NON-NLS-1$
        }
    }

    @Test
    public void testGroupingConditionalAppearanceIsAddressableWithSharedMergeSemantics()
    {
        DataCompositionSettings settings = plan(json(
            "{\"items\":[{\"name\":\"G\",\"items\":[{\"name\":\"Nested\"}]}]}")); //$NON-NLS-1$
        DcsSettingsWriter.SettingsResult created = DcsSettingsWriter.planSettings(settings,
            Arrays.asList("items", "0", "conditionalAppearance"), "upsert", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "conditionalAppearance", json("{\"items\":[{\"use\":true}]}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(created.error(), created.isSuccess());
        DataCompositionGroup group = (DataCompositionGroup)created.settings().getItems().get(0);
        assertEquals(1, group.getConditionalAppearance().getItems().size());

        DcsSettingsWriter.SettingsResult patched = DcsSettingsWriter.planSettings(created.settings(),
            Arrays.asList("items", "0", "conditionalAppearance", "items", "0"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "update", "conditionalAppearance", json("{\"presentation\":\"Rule\"}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(patched.error(), patched.isSuccess());
        DataCompositionConditionalAppearance holder = ((DataCompositionGroup)patched.settings()
            .getItems().get(0)).getConditionalAppearance();
        assertTrue(holder.getItems().get(0).isUse());
        assertEquals("Rule", presentationText(holder.getItems().get(0).getPresentation())); //$NON-NLS-1$

        DcsSettingsWriter.SettingsResult nested = DcsSettingsWriter.planSettings(patched.settings(),
            Arrays.asList("items", "0", "items", "0", "conditionalAppearance"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "upsert", "conditionalAppearance", json("{\"items\":[{}]}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(nested.error(), nested.isSuccess());
        DataCompositionGroup outer = (DataCompositionGroup)nested.settings().getItems().get(0);
        assertEquals(1, ((DataCompositionGroup)outer.getItems().get(0))
            .getConditionalAppearance().getItems().size());
    }

    @Test
    public void testFormConditionalAppearancePlannerCreatesAndRemovesHolder()
    {
        DcsAddress root = address("Catalog.Products.Form.ListForm"); //$NON-NLS-1$
        DcsSettingsWriter.SettingsResult planned =
            DcsSettingsWriter.planFormConditionalAppearance(null, "upsert", //$NON-NLS-1$
                "conditionalAppearance", root, json("{\"items\":[{\"use\":true}]}"), //$NON-NLS-1$ //$NON-NLS-2$
                new DcsWriter.Vocabulary(null, LANGUAGES, Version.LATEST, null));

        assertTrue(planned.error(), planned.isSuccess());
        DataCompositionConditionalAppearance holder = planned.settings().getConditionalAppearance();
        assertTrue(holder.getItems().get(0).isUse());

        DcsSettingsWriter.SettingsResult removed =
            DcsSettingsWriter.planFormConditionalAppearance(holder, "remove", //$NON-NLS-1$
                "conditionalAppearance", root, null, new DcsWriter.Vocabulary(null, LANGUAGES, Version.LATEST, null)); //$NON-NLS-1$
        assertTrue(removed.error(), removed.isSuccess());
        assertNull(removed.settings().getConditionalAppearance());
    }

    @Test
    public void testEveryIndexedHolderDescendantUnderCaseUserFieldCanBeUpdatedAndRemoved()
    {
        DataCompositionSettings settings = plan(json("{\"userFields\":{\"items\":[" //$NON-NLS-1$
            + "{\"kind\":\"case\",\"dataPath\":\"Choice\",\"use\":true,\"variants\":{\"items\":[" //$NON-NLS-1$
            + "{\"use\":true,\"value\":{\"kind\":\"string\",\"value\":\"A\"}," //$NON-NLS-1$
            + "\"filter\":{\"items\":[{\"kind\":\"group\",\"use\":true,\"items\":[" //$NON-NLS-1$
            + "{\"left\":{\"kind\":\"field\",\"value\":\"Amount\"}," //$NON-NLS-1$
            + "\"comparisonType\":\"Equal\",\"use\":true}]}]}}]}}]}}")); //$NON-NLS-1$

        assertIndexedUpdateAndRemove(settings,
            Arrays.asList("userFields", "items", "0"), "userField"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertIndexedUpdateAndRemove(settings,
            Arrays.asList("userFields", "items", "0", "variants", "items", "0"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            "userField"); //$NON-NLS-1$
        assertIndexedUpdateAndRemove(settings,
            Arrays.asList("userFields", "items", "0", "variants", "items", "0", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                "filter", "items", "0"), "filter"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertIndexedUpdateAndRemove(settings,
            Arrays.asList("userFields", "items", "0", "variants", "items", "0", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                "filter", "items", "0", "items", "0"), "filter"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$

        DcsSettingsWriter.SettingsResult parentUpdate = DcsSettingsWriter.planSettings(settings,
            Arrays.asList("userFields", "items", "0"), "update", "userField", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            json("{\"variants\":{\"items\":[{\"use\":false}]}}"), LANGUAGES); //$NON-NLS-1$
        assertFalse(parentUpdate.isSuccess());
        assertTrue(parentUpdate.error(), parentUpdate.error().contains("variants/items/<index>")); //$NON-NLS-1$
    }

    @Test
    public void testReplaceOnUserFieldsHolderClearsItemsWhenBodyOmitsThem()
    {
        DataCompositionSettings settings = plan(json("{\"userFields\":{\"items\":[" //$NON-NLS-1$
            + "{\"kind\":\"expression\",\"dataPath\":\"OldMargin\"," //$NON-NLS-1$
            + "\"detailExpression\":\"Amount - Cost\"}]}}")); //$NON-NLS-1$
        assertEquals(1, settings.getUserFields().getItems().size());

        DcsSettingsWriter.SettingsResult replaced = DcsSettingsWriter.planSettings(settings,
            java.util.Collections.singletonList("userFields"), "replace", "userField", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            json("{}"), LANGUAGES); //$NON-NLS-1$

        assertTrue(replaced.error(), replaced.isSuccess());
        assertNotNull(replaced.settings().getUserFields());
        assertTrue("a holder-addressed replace with {} must clear every old user field", //$NON-NLS-1$
            replaced.settings().getUserFields().getItems().isEmpty());
    }

    @Test
    public void testReplaceOnTableConditionalAppearanceStartsWithFreshHolder()
    {
        DataCompositionSettings settings = plan(json("{\"items\":[{\"kind\":\"table\"," //$NON-NLS-1$
            + "\"name\":\"T\",\"conditionalAppearance\":{\"items\":[]," //$NON-NLS-1$
            + "\"viewMode\":\"Normal\",\"userSettingID\":\"keepnot\"}}]}")); //$NON-NLS-1$

        DcsSettingsWriter.SettingsResult replaced = DcsSettingsWriter.planSettings(settings,
            java.util.Arrays.asList("items", "0", "conditionalAppearance"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "replace", "conditionalAppearance", json("{}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertTrue(replaced.error(), replaced.isSuccess());
        DataCompositionTable table = (DataCompositionTable)replaced.settings().getItems().get(0);
        assertTrue("a table-child replacement must not keep holder scalars it omitted", //$NON-NLS-1$
            table.getConditionalAppearance() == null
                || table.getConditionalAppearance().getUserSettingID() == null
                || table.getConditionalAppearance().getUserSettingID().isEmpty());
    }

    @Test
    public void testTableChildUpdateRefusesAbsentHoldersWhileUpsertAndReplaceCreateThem()
    {
        DataCompositionSettings settings = plan(json(
            "{\"items\":[{\"kind\":\"table\",\"name\":\"T\"}]}")); //$NON-NLS-1$
        String beforeHash = DcsHash.compute(settings);

        DcsSettingsWriter.SettingsResult selection = DcsSettingsWriter.planSettings(settings,
            java.util.Arrays.asList("items", "0", "selection"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "update", "selection", json("{}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        DcsSettingsWriter.SettingsResult appearance = DcsSettingsWriter.planSettings(settings,
            java.util.Arrays.asList("items", "0", "conditionalAppearance"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "update", "conditionalAppearance", json("{}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertFalse(selection.isSuccess());
        assertTrue(selection.error(), selection.error().contains("items/0/selection")); //$NON-NLS-1$
        assertTrue(selection.error(), selection.error().contains("action='upsert'")); //$NON-NLS-1$
        assertFalse(appearance.isSuccess());
        assertTrue(appearance.error(),
            appearance.error().contains("items/0/conditionalAppearance")); //$NON-NLS-1$
        assertTrue(appearance.error(), appearance.error().contains("action='upsert'")); //$NON-NLS-1$
        assertEquals(beforeHash, DcsHash.compute(settings));

        DcsSettingsWriter.SettingsResult upserted = DcsSettingsWriter.planSettings(settings,
            java.util.Arrays.asList("items", "0", "selection"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "upsert", "selection", json("{}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(upserted.error(), upserted.isSuccess());
        assertNotNull(((DataCompositionTable)upserted.settings().getItems().get(0)).getSelection());

        DcsSettingsWriter.SettingsResult replaced = DcsSettingsWriter.planSettings(settings,
            java.util.Arrays.asList("items", "0", "conditionalAppearance"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "replace", "conditionalAppearance", json("{}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(replaced.error(), replaced.isSuccess());
        assertNotNull(((DataCompositionTable)replaced.settings().getItems().get(0))
            .getConditionalAppearance());
    }

    @Test
    public void testReplaceAtAnItemsCollectionAddressClearsItFirst()
    {
        // '#/.../selection/items' is a collection address: the replacement replaces the list, it
        // does not queue up behind what is already there. The same was true of filter/items and
        // order/items, which dispatched straight to their append helpers.
        DataCompositionSettings settings = plan(json("{\"selection\":{\"items\":[" //$NON-NLS-1$
            + "{\"kind\":\"field\",\"field\":{\"kind\":\"field\",\"value\":\"Old\"}}]}}")); //$NON-NLS-1$
        assertEquals(1, settings.getSelection().getItems().size());

        DcsSettingsWriter.SettingsResult replaced = DcsSettingsWriter.planSettings(settings,
            java.util.Arrays.asList("selection", "items"), "replace", "selection", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            json("{\"kind\":\"field\",\"field\":{\"kind\":\"field\",\"value\":\"New\"}}"), //$NON-NLS-1$
            LANGUAGES);
        assertTrue(replaced.error(), replaced.isSuccess());
        assertEquals("a collection-addressed replace must swap the list, not append to it", //$NON-NLS-1$
            1, replaced.settings().getSelection().getItems().size());
    }

    @Test
    public void testReplaceOnAGroupFieldsHolderStartsItEmpty()
    {
        DataCompositionSettings settings = plan(json("{\"items\":[{\"name\":\"G\"," //$NON-NLS-1$
            + "\"groupFields\":{\"items\":[{\"field\":{\"kind\":\"field\"," //$NON-NLS-1$
            + "\"value\":\"Old\"}}]}}]}")); //$NON-NLS-1$
        DataCompositionGroup group = (DataCompositionGroup)settings.getItems().get(0);
        assertEquals(1, group.getGroupFields().getItems().size());

        DcsSettingsWriter.SettingsResult replaced = DcsSettingsWriter.planSettings(settings,
            java.util.Arrays.asList("items", "0", "groupFields"), "replace", "grouping", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            json("{\"items\":[{\"field\":{\"kind\":\"field\",\"value\":\"New\"}}]}"), LANGUAGES); //$NON-NLS-1$
        assertTrue(replaced.error(), replaced.isSuccess());
        DataCompositionGroup after = (DataCompositionGroup)replaced.settings().getItems().get(0);
        assertEquals("a replaced groupFields holder must not keep the old fields", //$NON-NLS-1$
            1, after.getGroupFields().getItems().size());
    }

    @Test
    public void testReplaceOnIndexedGroupFieldResetsEveryOmittedMember()
    {
        DataCompositionSettings settings = plan(json("{\"items\":[{\"name\":\"G\"," //$NON-NLS-1$
            + "\"groupFields\":{\"items\":[{\"field\":{\"kind\":\"field\",\"value\":\"Old\"}," //$NON-NLS-1$
            + "\"use\":false,\"groupType\":\"Items\",\"periodAdditionType\":\"None\"," //$NON-NLS-1$
            + "\"periodAdditionBegin\":{\"kind\":\"number\",\"value\":31337}," //$NON-NLS-1$
            + "\"periodAdditionEnd\":{\"kind\":\"number\",\"value\":31338}}]}}]}")); //$NON-NLS-1$
        DataCompositionGroup beforeGroup = (DataCompositionGroup)settings.getItems().get(0);
        DataCompositionGroupField before = (DataCompositionGroupField)beforeGroup.getGroupFields()
            .getItems().get(0);
        assertFalse(before.isUse());
        assertNotNull(before.getPeriodAdditionBegin());
        assertNotNull(before.getPeriodAdditionEnd());

        DcsSettingsWriter.SettingsResult replaced = DcsSettingsWriter.planSettings(settings,
            java.util.Arrays.asList("items", "0", "groupFields", "items", "0"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "replace", "grouping", //$NON-NLS-1$ //$NON-NLS-2$
            json("{\"field\":{\"kind\":\"field\",\"value\":\"New\"}}"), LANGUAGES); //$NON-NLS-1$
        assertTrue(replaced.error(), replaced.isSuccess());

        DataCompositionGroup afterGroup = (DataCompositionGroup)replaced.settings().getItems().get(0);
        DataCompositionGroupField after = (DataCompositionGroupField)afterGroup.getGroupFields()
            .getItems().get(0);
        DataCompositionGroupField defaults = com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createDataCompositionGroupField();
        assertEquals("New", after.getField().getValue()); //$NON-NLS-1$
        assertEquals(defaults.isUse(), after.isUse());
        assertEquals(defaults.getGroupType(), after.getGroupType());
        assertEquals(defaults.getPeriodAdditionType(), after.getPeriodAdditionType());
        assertNull(after.getPeriodAdditionBegin());
        assertNull(after.getPeriodAdditionEnd());
    }

    // ---- #672: a null period bound of a grouping field means the bound is not set ----------------
    // EDT's DCS serializer has no form for a NullValue: a bound stored as one made the Template.dcs
    // export fail. EDT reads a grouping field whose file has no such element as a field whose bound was
    // never set, and writes no element for it, so that is the state a null bound has to produce.

    @Test
    public void testNullKindPeriodAdditionBeginLeavesTheBoundUnset()
    {
        DataCompositionGroupField field = firstGroupField(plan(groupFieldSettings(
            "\"periodAdditionBegin\":{\"kind\":\"null\"}," //$NON-NLS-1$
                + "\"periodAdditionEnd\":{\"kind\":\"number\",\"value\":31338}"))); //$NON-NLS-1$

        assertNull("a null bound must not be stored as a value", field.getPeriodAdditionBegin()); //$NON-NLS-1$
        assertFalse("a null bound must leave the feature unset", field.eIsSet(PERIOD_BEGIN)); //$NON-NLS-1$
        assertEquals("31338", ((NumberValue)field.getPeriodAdditionEnd()).getValue().toPlainString()); //$NON-NLS-1$
    }

    @Test
    public void testNullKindWithNullValuePeriodAdditionEndLeavesTheBoundUnset()
    {
        DataCompositionGroupField field = firstGroupField(plan(groupFieldSettings(
            "\"periodAdditionBegin\":{\"kind\":\"number\",\"value\":31337}," //$NON-NLS-1$
                + "\"periodAdditionEnd\":{\"kind\":\"null\",\"value\":null}"))); //$NON-NLS-1$

        assertNull("a null bound must not be stored as a value", field.getPeriodAdditionEnd()); //$NON-NLS-1$
        assertFalse("a null bound must leave the feature unset", field.eIsSet(PERIOD_END)); //$NON-NLS-1$
        assertEquals("31337", ((NumberValue)field.getPeriodAdditionBegin()).getValue().toPlainString()); //$NON-NLS-1$
    }

    @Test
    public void testJsonNullPeriodBoundsLeaveBothBoundsUnset()
    {
        // The old writer refused a bare JSON null ("must be an object").
        DataCompositionGroupField field = firstGroupField(plan(groupFieldSettings(
            "\"periodAdditionBegin\":null,\"periodAdditionEnd\":null"))); //$NON-NLS-1$

        assertNull(field.getPeriodAdditionBegin());
        assertFalse(field.eIsSet(PERIOD_BEGIN));
        assertNull(field.getPeriodAdditionEnd());
        assertFalse(field.eIsSet(PERIOD_END));
        assertEquals("Period", field.getField().getValue()); //$NON-NLS-1$
    }

    @Test
    public void testJsonNullClearsAnExistingPeriodAdditionBeginAndKeepsTheField()
    {
        DataCompositionSettings settings = plan(boundedGroupFieldSettings());

        DcsSettingsWriter.SettingsResult cleared = DcsSettingsWriter.planSettings(settings,
            GROUP_FIELD_ADDRESS, "update", "grouping", //$NON-NLS-1$ //$NON-NLS-2$
            json("{\"periodAdditionBegin\":null}"), LANGUAGES); //$NON-NLS-1$
        assertTrue(cleared.error(), cleared.isSuccess());

        DataCompositionGroupField field = firstGroupField(cleared.settings());
        assertNull("the cleared bound must be gone", field.getPeriodAdditionBegin()); //$NON-NLS-1$
        assertFalse(field.eIsSet(PERIOD_BEGIN));
        assertEquals("the other bound must stay", "31338", //$NON-NLS-1$ //$NON-NLS-2$
            ((NumberValue)field.getPeriodAdditionEnd()).getValue().toPlainString());
        assertBoundedGroupFieldMembersKept(field);
    }

    @Test
    public void testNullKindClearsAnExistingPeriodAdditionEndAndKeepsTheField()
    {
        DataCompositionSettings settings = plan(boundedGroupFieldSettings());

        DcsSettingsWriter.SettingsResult cleared = DcsSettingsWriter.planSettings(settings,
            GROUP_FIELD_ADDRESS, "update", "grouping", //$NON-NLS-1$ //$NON-NLS-2$
            json("{\"periodAdditionEnd\":{\"kind\":\"null\"}}"), LANGUAGES); //$NON-NLS-1$
        assertTrue(cleared.error(), cleared.isSuccess());

        DataCompositionGroupField field = firstGroupField(cleared.settings());
        assertNull("the cleared bound must be gone", field.getPeriodAdditionEnd()); //$NON-NLS-1$
        assertFalse(field.eIsSet(PERIOD_END));
        assertEquals("the other bound must stay", "31337", //$NON-NLS-1$ //$NON-NLS-2$
            ((NumberValue)field.getPeriodAdditionBegin()).getValue().toPlainString());
        assertBoundedGroupFieldMembersKept(field);
    }

    @Test
    public void testNonNullPeriodBoundsAreStillStored()
    {
        DataCompositionGroupField field = firstGroupField(plan(groupFieldSettings(
            "\"periodAdditionBegin\":{\"kind\":\"date\",\"value\":\"2026-08-24T00:00:00\"}," //$NON-NLS-1$
                + "\"periodAdditionEnd\":{\"kind\":\"field\",\"value\":\"EndOfPeriod\"}"))); //$NON-NLS-1$

        assertTrue(field.eIsSet(PERIOD_BEGIN));
        assertTrue(String.valueOf(field.getPeriodAdditionBegin()),
            field.getPeriodAdditionBegin() instanceof DateValue);
        assertTrue(field.eIsSet(PERIOD_END));
        assertEquals("EndOfPeriod", ((DataCompositionField)field.getPeriodAdditionEnd()).getValue()); //$NON-NLS-1$
    }

    @Test
    public void testNullKindWithAValueOrAnUnknownMemberIsStillRefusedForAPeriodBound()
    {
        DcsSettingsWriter.SettingsResult withValue = DcsSettingsWriter.planSettings(null,
            java.util.Collections.<String>emptyList(), "upsert", "userSettings", //$NON-NLS-1$ //$NON-NLS-2$
            groupFieldSettings("\"periodAdditionBegin\":{\"kind\":\"null\",\"value\":1}"), LANGUAGES); //$NON-NLS-1$
        assertFalse(withValue.isSuccess());
        assertTrue(withValue.error(), withValue.error().contains("must omit 'value' or set it to null")); //$NON-NLS-1$
        assertTrue(withValue.error(), withValue.error().contains("periodAdditionBegin")); //$NON-NLS-1$

        DcsSettingsWriter.SettingsResult misspelt = DcsSettingsWriter.planSettings(null,
            java.util.Collections.<String>emptyList(), "upsert", "userSettings", //$NON-NLS-1$ //$NON-NLS-2$
            groupFieldSettings("\"periodAdditionEnd\":{\"kind\":\"null\",\"valeu\":null}"), LANGUAGES); //$NON-NLS-1$
        assertFalse("a null bound must still pass the ValueSpec member check", misspelt.isSuccess()); //$NON-NLS-1$
        assertTrue(misspelt.error(), misspelt.error().contains("valeu")); //$NON-NLS-1$
    }

    @Test
    public void testNullKindOutsideAPeriodBoundStillBuildsANullValue()
    {
        // Scope guard: only a grouping field's period bounds read null as "not set". A null in a filter,
        // a parameter value or additionalProperties is the question left to the maintainer in #672, so
        // the shared ValueSpec parser keeps building a NullValue until that is decided.
        DataCompositionSettings settings = plan(json("{\"filter\":{\"items\":[{\"left\":{" //$NON-NLS-1$
            + "\"kind\":\"field\",\"value\":\"Quantity\"},\"comparisonType\":\"Equal\"," //$NON-NLS-1$
            + "\"right\":[{\"kind\":\"null\"}]}]}}")); //$NON-NLS-1$

        DataCompositionFilterItem item = (DataCompositionFilterItem)settings.getFilter().getItems().get(0);
        assertEquals(1, item.getRight().size());
        assertTrue(String.valueOf(item.getRight().get(0)), item.getRight().get(0) instanceof NullValue);
    }

    @Test
    public void testAnUnsetPeriodBoundIsAbsentFromTheSettingsOutline()
    {
        DataCompositionSettings settings = plan(groupFieldSettings(
            "\"periodAdditionType\":\"Month\",\"periodAdditionBegin\":{\"kind\":\"null\"}," //$NON-NLS-1$
                + "\"periodAdditionEnd\":{\"kind\":\"null\"}")); //$NON-NLS-1$

        String outline = DcsReadProjection.renderSettingsOutline("Report.Sales#/defaultSettings", //$NON-NLS-1$
            settings, "en"); //$NON-NLS-1$

        assertTrue(outline, outline.contains("groupFields/items/0`")); //$NON-NLS-1$
        assertTrue(outline, outline.contains("value: Period")); //$NON-NLS-1$
        assertTrue(outline, outline.contains("periodAdditionType: Month")); //$NON-NLS-1$
        assertFalse(outline, outline.contains("periodAdditionBegin")); //$NON-NLS-1$
        assertFalse(outline, outline.contains("periodAdditionEnd")); //$NON-NLS-1$
        assertFalse(outline, outline.contains("NullValue")); //$NON-NLS-1$
    }

    @Test
    public void testNullPeriodBoundsLeaveASchemaEdtCanSerialize() throws Exception
    {
        // The defect itself: EDT's serializer threw "Value '...NullValueImpl' serialization is not
        // implemented" for a NullValue bound, so the report's Template.dcs could not be exported.
        DataCompositionSchema schema = DcsFactory.eINSTANCE.createDataCompositionSchema();
        JsonObject body = new JsonObject();
        body.add("defaultSettings", groupFieldSettings( //$NON-NLS-1$
            "\"periodAdditionType\":\"Month\",\"periodAdditionBegin\":{\"kind\":\"null\"}," //$NON-NLS-1$
                + "\"periodAdditionEnd\":{\"kind\":\"null\"}")); //$NON-NLS-1$
        DcsSettingsWriter.SchemaResult planned = DcsSettingsWriter.planSchema(schema, "upsert", "schema", //$NON-NLS-1$ //$NON-NLS-2$
            address("Report.Sales"), body, LANGUAGES); //$NON-NLS-1$
        assertTrue(planned.error(), planned.isSuccess());
        planned.plan().commit(schema);

        String xml = edtXml(schema);

        assertTrue(xml, xml.contains(">Period<")); //$NON-NLS-1$
        assertTrue(xml, xml.contains("periodAdditionType>Month<")); //$NON-NLS-1$
        assertFalse(xml, xml.contains("periodAdditionBegin")); //$NON-NLS-1$
        assertFalse(xml, xml.contains("periodAdditionEnd")); //$NON-NLS-1$
        DataCompositionGroupField committed = firstGroupField(schema.getDefaultSettings());
        assertFalse(committed.eIsSet(PERIOD_BEGIN));
        assertFalse(committed.eIsSet(PERIOD_END));
    }

    // #672 also asked how an xsi:nil bound behaves. EDT reads <periodAdditionBegin xsi:nil="true"/> as an
    // UndefinedValue and writes that value back as the same element, so it is a SET bound, not an absent
    // one. These two tests start from what EDT's own reader builds out of such a file.

    @Test
    public void testAnXsiNilPeriodBoundSurvivesAnUpdateThatDoesNotNameItAndBlocksReplace() throws Exception
    {
        DataCompositionSchema read = xsiNilBoundSchema();

        DcsSettingsWriter.SettingsResult updated = DcsSettingsWriter.planSettings(read.getDefaultSettings(),
            GROUP_FIELD_ADDRESS, "update", "grouping", //$NON-NLS-1$ //$NON-NLS-2$
            json("{\"periodAdditionType\":\"Quarter\"}"), LANGUAGES); //$NON-NLS-1$
        assertTrue(updated.error(), updated.isSuccess());

        DataCompositionGroupField field = firstGroupField(updated.settings());
        assertEquals(DataCompositionPeriodAdditionType.QUARTER, field.getPeriodAdditionType());
        assertTrue("an update that does not name the bound must keep it", //$NON-NLS-1$
            field.getPeriodAdditionBegin() instanceof UndefinedValue);
        String xml = edtXml(schemaWith(updated.settings()));
        assertTrue(xml, XSI_NIL_BEGIN.matcher(xml).find());
        assertTrue(xml, xml.contains("periodAdditionType>Quarter<")); //$NON-NLS-1$

        // The writer has no ValueSpec for an UndefinedValue, so an authoritative replace would drop the
        // bound; the shared replace guard lists it as unmodellable and refuses (unchanged by #672).
        String refusal = DcsMutationGuard.replaceError(read,
            address("Report.Sales#/defaultSettings/items/0/groupFields/items/0"), DcsReplaceTestCatalogues.schema()); //$NON-NLS-1$
        assertNotNull("replace must not silently drop an xsi:nil bound", refusal); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("UndefinedValue at Report.Sales#/defaultSettings/items/0" //$NON-NLS-1$
            + "/groupFields/items/0/periodAdditionBegin")); //$NON-NLS-1$
    }

    @Test
    public void testNullKindClearsAnXsiNilPeriodBoundAndEdtThenWritesNoElement() throws Exception
    {
        DataCompositionSchema read = xsiNilBoundSchema();

        DcsSettingsWriter.SettingsResult cleared = DcsSettingsWriter.planSettings(read.getDefaultSettings(),
            GROUP_FIELD_ADDRESS, "update", "grouping", //$NON-NLS-1$ //$NON-NLS-2$
            json("{\"periodAdditionBegin\":{\"kind\":\"null\"}}"), LANGUAGES); //$NON-NLS-1$
        assertTrue(cleared.error(), cleared.isSuccess());

        DataCompositionGroupField field = firstGroupField(cleared.settings());
        assertNull("{kind:'null'} must clear the xsi:nil bound", field.getPeriodAdditionBegin()); //$NON-NLS-1$
        assertFalse(field.eIsSet(PERIOD_BEGIN));
        assertEquals(DataCompositionPeriodAdditionType.MONTH, field.getPeriodAdditionType());
        DataCompositionSchema clearedSchema = schemaWith(cleared.settings());
        String xml = edtXml(clearedSchema);
        assertFalse(xml, xml.contains("periodAdditionBegin")); //$NON-NLS-1$
        assertTrue(xml, xml.contains("periodAdditionType>Month<")); //$NON-NLS-1$
        assertNull("a cleared field is fully modelled again", DcsMutationGuard.replaceError(clearedSchema, //$NON-NLS-1$
            address("Report.Sales#/defaultSettings/items/0/groupFields/items/0"), DcsReplaceTestCatalogues.schema())); //$NON-NLS-1$
    }

    @Test
    public void testRemoveChecksResolvedNodeTypeAndKeepsNestedLegitimateTargets()
    {
        DataCompositionSettings settings = plan(json("{\"selection\":{\"items\":[]},\"items\":[" //$NON-NLS-1$
            + "{\"name\":\"G\",\"groupFields\":{\"items\":[{\"field\":{\"kind\":\"field\"," //$NON-NLS-1$
            + "\"value\":\"Customer\"}}]},\"selection\":{\"items\":[]}}," //$NON-NLS-1$
            + "{\"kind\":\"table\",\"name\":\"T\",\"selection\":{\"items\":[]}}]}")); //$NON-NLS-1$
        String beforeHash = DcsHash.compute(settings);

        DcsSettingsWriter.SettingsResult refused = DcsSettingsWriter.planSettings(settings,
            java.util.Arrays.asList("items", "0", "selection"), "remove", "grouping", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            json("{}"), LANGUAGES); //$NON-NLS-1$
        assertFalse(refused.isSuccess());
        assertTrue(refused.error(), refused.error().contains("type='grouping'")); //$NON-NLS-1$
        assertTrue(refused.error(), refused.error().contains("type='selection'")); //$NON-NLS-1$
        assertEquals(beforeHash, DcsHash.compute(settings));

        DcsSettingsWriter.SettingsResult tableSelection = DcsSettingsWriter.planSettings(settings,
            java.util.Arrays.asList("items", "1", "selection"), "remove", "selection", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            json("{}"), LANGUAGES); //$NON-NLS-1$
        assertTrue(tableSelection.error(), tableSelection.isSuccess());
        assertNull(((DataCompositionTable)tableSelection.settings().getItems().get(1)).getSelection());

        DcsSettingsWriter.SettingsResult groupFields = DcsSettingsWriter.planSettings(settings,
            java.util.Arrays.asList("items", "0", "groupFields"), "remove", "grouping", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            json("{}"), LANGUAGES); //$NON-NLS-1$
        assertTrue(groupFields.error(), groupFields.isSuccess());
        assertNull(((DataCompositionGroup)groupFields.settings().getItems().get(0)).getGroupFields());

        DcsSettingsWriter.SettingsResult bareSelection = DcsSettingsWriter.planSettings(settings,
            java.util.Collections.singletonList("selection"), "remove", "selection", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            json("{}"), LANGUAGES); //$NON-NLS-1$
        assertTrue(bareSelection.error(), bareSelection.isSuccess());
        assertNull(bareSelection.settings().getSelection());
    }

    @Test
    public void testMutationsCheckResolvedNodeTypeButUnresolvedUpsertStillCreates()
    {
        DataCompositionSettings settings = plan(json("{\"filter\":{\"items\":[" //$NON-NLS-1$
            + "{\"left\":{\"kind\":\"field\",\"value\":\"Amount\"}," //$NON-NLS-1$
            + "\"comparisonType\":\"Greater\",\"right\":[{\"kind\":\"number\"," //$NON-NLS-1$
            + "\"value\":10}],\"use\":true}]}}")); //$NON-NLS-1$
        String beforeHash = DcsHash.compute(settings);

        for (String action : java.util.Arrays.asList("upsert", "update", "replace")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            DcsSettingsWriter.SettingsResult refused = DcsSettingsWriter.planSettings(settings,
                java.util.Arrays.asList("filter", "items", "0"), action, "selection", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                json("{\"use\":false}"), LANGUAGES); //$NON-NLS-1$

            assertFalse(refused.isSuccess());
            assertTrue(refused.error(), refused.error().contains("action='" + action + "'")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(refused.error(), refused.error().contains("type='selection'")); //$NON-NLS-1$
            assertTrue(refused.error(), refused.error().contains("type='filter'")); //$NON-NLS-1$
        }
        assertEquals(beforeHash, DcsHash.compute(settings));

        DataCompositionSettings structureSettings = plan(json("{\"items\":[{\"kind\":\"grouping\"," //$NON-NLS-1$
            + "\"name\":\"G\",\"groupFields\":{\"items\":[]}}]}")); //$NON-NLS-1$
        String structureHash = DcsHash.compute(structureSettings);
        DcsSettingsWriter.SettingsResult replacedAsTable = DcsSettingsWriter.planSettings(structureSettings,
            java.util.Arrays.asList("items", "0"), "replace", "table", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            json("{\"kind\":\"table\",\"name\":\"T\"}"), LANGUAGES); //$NON-NLS-1$
        assertTrue(replacedAsTable.error(), replacedAsTable.isSuccess());
        assertTrue(replacedAsTable.settings().getItems().get(0) instanceof DataCompositionTable);

        DcsSettingsWriter.SettingsResult updateAsTable = DcsSettingsWriter.planSettings(structureSettings,
            java.util.Arrays.asList("items", "0"), "update", "table", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            json("{\"kind\":\"table\",\"name\":\"T\"}"), LANGUAGES); //$NON-NLS-1$
        assertFalse(updateAsTable.isSuccess());
        assertTrue(updateAsTable.error(), updateAsTable.error().contains("action='update'")); //$NON-NLS-1$
        assertTrue(updateAsTable.error(), updateAsTable.error().contains("type='table'")); //$NON-NLS-1$
        assertTrue(updateAsTable.error(), updateAsTable.error().contains("type='grouping'")); //$NON-NLS-1$
        assertEquals(structureHash, DcsHash.compute(structureSettings));

        DcsSettingsWriter.SettingsResult created = DcsSettingsWriter.planSettings(settings,
            java.util.Collections.singletonList("selection"), "upsert", "selection", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            json("{\"items\":[{\"field\":{\"kind\":\"field\",\"value\":\"Amount\"}}]}"), //$NON-NLS-1$
            LANGUAGES);
        assertTrue(created.error(), created.isSuccess());
        assertNotNull(created.settings().getSelection());
        assertEquals(1, created.settings().getSelection().getItems().size());
    }

    @Test
    public void testSettingsRootReplaceModelsSupportedAdditionalPropertiesAndRefusesUnknownValueKinds()
    {
        DataCompositionSchema schema = DcsFactory.eINSTANCE.createDataCompositionSchema();
        DataCompositionSettings settings = plan(settingsBody());
        Structure additionalProperties = McoreFactory.eINSTANCE.createStructure();
        settings.setAdditionalProperties(additionalProperties);
        schema.setDefaultSettings(settings);
        DcsAddress target = address("Report.Sales#/defaultSettings"); //$NON-NLS-1$
        assertNull("an empty/supported Structure is fully modelled", //$NON-NLS-1$
            DcsMutationGuard.replaceError(schema, target, DcsReplaceTestCatalogues.schema()));

        StructureProperty unsupported = McoreFactory.eINSTANCE.createStructureProperty();
        unsupported.setName("DesignerColor"); //$NON-NLS-1$
        unsupported.setValue(McoreFactory.eINSTANCE.createColorValue());
        additionalProperties.getProperty().add(unsupported);
        String refusal = DcsMutationGuard.replaceError(schema, target, DcsReplaceTestCatalogues.schema());
        assertNotNull(refusal);
        assertTrue(refusal, refusal.contains("ColorValue")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("additionalProperties")); //$NON-NLS-1$

        DataCompositionSchema supported = DcsFactory.eINSTANCE.createDataCompositionSchema();
        supported.setDefaultSettings(plan(settingsBody()));
        assertNull(DcsMutationGuard.replaceError(supported, target, DcsReplaceTestCatalogues.schema()));
        DcsSettingsWriter.SchemaResult replaced = DcsSettingsWriter.planSchema(supported,
            "replace", "userSettings", target, //$NON-NLS-1$ //$NON-NLS-2$
            json("{\"selection\":{\"items\":[]}}"), LANGUAGES); //$NON-NLS-1$
        assertTrue(replaced.error(), replaced.isSuccess());
        replaced.plan().commit(supported);
        assertNotNull(supported.getDefaultSettings().getSelection());
        assertNull(supported.getDefaultSettings().getFilter());
        assertNull(supported.getDefaultSettings().getOrder());
    }

    @Test
    public void testGroupFieldsHolderUpdateRefusesAppendingNestedFields()
    {
        DataCompositionSettings settings = plan(json("{\"items\":[{\"kind\":\"grouping\"," //$NON-NLS-1$
            + "\"name\":\"G\",\"groupFields\":{\"items\":[{\"field\":{" //$NON-NLS-1$
            + "\"kind\":\"field\",\"value\":\"Existing\"}}]}}]}")); //$NON-NLS-1$
        String beforeHash = DcsHash.compute(settings);

        DcsSettingsWriter.SettingsResult result = DcsSettingsWriter.planSettings(settings,
            Arrays.asList("items", "0", "groupFields"), "update", "grouping", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            json("{\"items\":[{\"field\":{\"kind\":\"field\",\"value\":\"Created\"}}]}"), //$NON-NLS-1$
            LANGUAGES);

        assertFalse(result.isSuccess());
        assertTrue(result.error(), result.error().contains("exact group-field item index")); //$NON-NLS-1$
        assertTrue(result.error(), result.error().contains("upsert")); //$NON-NLS-1$
        assertEquals(beforeHash, DcsHash.compute(settings));
        DataCompositionGroup group = (DataCompositionGroup)settings.getItems().get(0);
        assertEquals(1, group.getGroupFields().getItems().size());
    }

    @Test
    public void testSelectionGroupUpdateRefusesAppendingNestedSelectionItems()
    {
        DataCompositionSettings settings = plan(json("{\"selection\":{\"items\":[" //$NON-NLS-1$
            + "{\"kind\":\"group\",\"items\":[{\"kind\":\"field\",\"field\":{" //$NON-NLS-1$
            + "\"kind\":\"field\",\"value\":\"Existing\"}}]}]}}")); //$NON-NLS-1$
        String beforeHash = DcsHash.compute(settings);

        DcsSettingsWriter.SettingsResult result = DcsSettingsWriter.planSettings(settings,
            Arrays.asList("selection", "items", "0"), "update", "selection", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            json("{\"kind\":\"group\",\"items\":[{\"kind\":\"field\",\"field\":{" //$NON-NLS-1$
                + "\"kind\":\"field\",\"value\":\"Created\"}}]}"), LANGUAGES); //$NON-NLS-1$

        assertFalse(result.isSuccess());
        assertTrue(result.error(), result.error().contains("exact selection item index")); //$NON-NLS-1$
        assertTrue(result.error(), result.error().contains("upsert")); //$NON-NLS-1$
        assertEquals(beforeHash, DcsHash.compute(settings));
    }

    @Test
    public void testFilterGroupUpdateRefusesAppendingNestedFilterItems()
    {
        DataCompositionSettings settings = plan(json("{\"filter\":{\"items\":[" //$NON-NLS-1$
            + "{\"kind\":\"group\",\"items\":[{\"kind\":\"item\",\"left\":{" //$NON-NLS-1$
            + "\"kind\":\"field\",\"value\":\"Existing\"},\"comparisonType\":\"Equal\"}]}]}}")); //$NON-NLS-1$
        String beforeHash = DcsHash.compute(settings);

        DcsSettingsWriter.SettingsResult result = DcsSettingsWriter.planSettings(settings,
            Arrays.asList("filter", "items", "0"), "update", "filter", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            json("{\"kind\":\"group\",\"items\":[{\"kind\":\"item\",\"left\":{" //$NON-NLS-1$
                + "\"kind\":\"field\",\"value\":\"Created\"},\"comparisonType\":\"Equal\"}]}"), //$NON-NLS-1$
            LANGUAGES);

        assertFalse(result.isSuccess());
        assertTrue(result.error(), result.error().contains("exact filter item index")); //$NON-NLS-1$
        assertTrue(result.error(), result.error().contains("upsert")); //$NON-NLS-1$
        assertEquals(beforeHash, DcsHash.compute(settings));
    }

    @Test
    public void testDefaultSettingsRemoveChecksResolvedRootTypeBeforeClearingTree()
    {
        DataCompositionSchema schema = DcsFactory.eINSTANCE.createDataCompositionSchema();
        schema.setDefaultSettings(plan(json("{\"filter\":{\"items\":[]}}"))); //$NON-NLS-1$
        String beforeHash = DcsHash.compute(schema);

        DcsSettingsWriter.SchemaResult refused = DcsSettingsWriter.planSchema(schema, "remove", //$NON-NLS-1$
            "selection", address("Report.Sales#/defaultSettings"), json("{}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertFalse(refused.isSuccess());
        assertTrue(refused.error(), refused.error().contains("type='selection'")); //$NON-NLS-1$
        assertTrue(refused.error(), refused.error().contains("type='userSettings'")); //$NON-NLS-1$
        assertEquals(beforeHash, DcsHash.compute(schema));
        assertNotNull(schema.getDefaultSettings());

        DcsSettingsWriter.SchemaResult removed = DcsSettingsWriter.planSchema(schema, "remove", //$NON-NLS-1$
            "userSettings", address("Report.Sales#/defaultSettings"), json("{}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(removed.error(), removed.isSuccess());
        removed.plan().commit(schema);
        assertNull(schema.getDefaultSettings());
    }

    @Test
    public void testVariantMutationsRefuseAmbiguousNaturalKeyAndUniqueRemoveStillWorks()
    {
        DataCompositionSchema schema = DcsFactory.eINSTANCE.createDataCompositionSchema();
        for (int i = 0; i < 2; i++)
        {
            SettingsVariant variant = com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
                .createSettingsVariant();
            variant.setName("Duplicate"); //$NON-NLS-1$
            variant.setSettings(plan(json("{}"))); //$NON-NLS-1$
            schema.getSettingsVariants().add(variant);
        }
        String beforeHash = DcsHash.compute(schema);

        for (String action : Arrays.asList("update", "remove")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            DcsSettingsWriter.SchemaResult refused = DcsSettingsWriter.planSchema(schema, action,
                "variant", address("Report.Sales#/variants/Duplicate"), //$NON-NLS-1$ //$NON-NLS-2$
                json("{\"presentation\":{\"EN\":\"Changed\"}}"), LANGUAGES); //$NON-NLS-1$
            assertFalse(refused.isSuccess());
            assertTrue(refused.error(), refused.error().contains("Cannot " + action + " variant")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(refused.error(), refused.error().contains("matches 2 existing nodes")); //$NON-NLS-1$
            assertTrue(refused.error(), refused.error().contains("disambiguate")); //$NON-NLS-1$
        }
        DcsSettingsWriter.SchemaResult nested = DcsSettingsWriter.planSchema(schema, "update", //$NON-NLS-1$
            "selection", address("Report.Sales#/variants/Duplicate/settings/selection"), //$NON-NLS-1$ //$NON-NLS-2$
            json("{\"items\":[]}"), LANGUAGES); //$NON-NLS-1$
        assertFalse(nested.isSuccess());
        assertTrue(nested.error(), nested.error().contains("matches 2 existing nodes")); //$NON-NLS-1$
        assertEquals(beforeHash, DcsHash.compute(schema));

        DataCompositionSchema unique = schemaWithVariant();
        DcsSettingsWriter.SchemaResult removed = DcsSettingsWriter.planSchema(unique, "remove", //$NON-NLS-1$
            "variant", address("Report.Sales#/variants/Operational"), json("{}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(removed.error(), removed.isSuccess());
        removed.plan().commit(unique);
        assertTrue(unique.getSettingsVariants().isEmpty());
    }

    @Test
    public void testVariantNumericSelectorUsesNaturalKeyBeforeIndexFallback()
    {
        DataCompositionSchema unnamed = DcsFactory.eINSTANCE.createDataCompositionSchema();
        unnamed.getSettingsVariants().add(com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createSettingsVariant());
        DcsSettingsWriter.SchemaResult unnamedRemoved = DcsSettingsWriter.planSchema(unnamed,
            "remove", "variant", address("Report.Sales#/variants/0"), json("{}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(unnamedRemoved.error(), unnamedRemoved.isSuccess());
        unnamedRemoved.plan().commit(unnamed);
        assertTrue(unnamed.getSettingsVariants().isEmpty());

        DataCompositionSchema named = DcsFactory.eINSTANCE.createDataCompositionSchema();
        SettingsVariant zero = com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createSettingsVariant();
        zero.setName("0"); //$NON-NLS-1$
        named.getSettingsVariants().add(zero);
        DcsSettingsWriter.SchemaResult namedRemoved = DcsSettingsWriter.planSchema(named,
            "remove", "variant", address("Report.Sales#/variants/0"), json("{}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(namedRemoved.error(), namedRemoved.isSuccess());
        namedRemoved.plan().commit(named);
        assertTrue(named.getSettingsVariants().isEmpty());

        DataCompositionSchema conflicting = DcsFactory.eINSTANCE.createDataCompositionSchema();
        conflicting.getSettingsVariants().add(
            com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE.createSettingsVariant());
        SettingsVariant namedZero = com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createSettingsVariant();
        namedZero.setName("0"); //$NON-NLS-1$
        conflicting.getSettingsVariants().add(namedZero);
        String beforeHash = DcsHash.compute(conflicting);
        DcsSettingsWriter.SchemaResult refused = DcsSettingsWriter.planSchema(conflicting,
            "remove", "variant", address("Report.Sales#/variants/0"), json("{}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertFalse(refused.isSuccess());
        assertTrue(refused.error(), refused.error().contains("selector '0' identifies 2")); //$NON-NLS-1$
        assertEquals(beforeHash, DcsHash.compute(conflicting));
    }

    @Test
    public void testWholeSettingsUpdateRefusesCreatingEveryMissingHolder()
    {
        DataCompositionSettings settings = plan(json("{}")); //$NON-NLS-1$
        String beforeHash = DcsHash.compute(settings);
        String[] holders = {"selection", "filter", "order", "conditionalAppearance", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "dataParameters", "outputParameters", "userFields"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        for (String holder : holders)
        {
            DcsSettingsWriter.SettingsResult result = DcsSettingsWriter.planSettings(settings,
                java.util.Collections.emptyList(), "update", "userSettings", //$NON-NLS-1$ //$NON-NLS-2$
                json("{\"" + holder + "\":{}}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(holder, result.isSuccess());
            assertTrue(result.error(), result.error().contains("body." + holder)); //$NON-NLS-1$
            assertTrue(result.error(), result.error().contains("action='upsert'")); //$NON-NLS-1$
            assertEquals(beforeHash, DcsHash.compute(settings));
        }

        DataCompositionSchema reportSchema = DcsFactory.eINSTANCE.createDataCompositionSchema();
        reportSchema.setDefaultSettings(settings);
        DcsSettingsWriter.SchemaResult report = DcsSettingsWriter.planSchema(
            reportSchema, "update", "userSettings", //$NON-NLS-1$ //$NON-NLS-2$
            address("Report.Sales#/defaultSettings"), json("{\"selection\":{}}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(report.isSuccess());
        assertTrue(report.error(), report.error().contains("body.selection")); //$NON-NLS-1$

        DcsSettingsWriter.SettingsResult dynamic = DcsSettingsWriter.planDynamicList(settings,
            "update", "userSettings", //$NON-NLS-1$ //$NON-NLS-2$
            address("Catalog.Products.Form.List.Attribute.List#/listSettings"), //$NON-NLS-1$
            json("{\"filter\":{}}"), LANGUAGES); //$NON-NLS-1$
        assertFalse(dynamic.isSuccess());
        assertTrue(dynamic.error(), dynamic.error().contains("body.filter")); //$NON-NLS-1$
    }

    @Test
    public void testGroupingUpdateRefusesCreatingEveryMissingHolder()
    {
        DataCompositionSettings settings = plan(json("{\"items\":[{\"name\":\"G\"}]}")); //$NON-NLS-1$
        String beforeHash = DcsHash.compute(settings);
        String[] holders = {"groupFields", "selection", "filter", "order", "outputParameters"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        for (String holder : holders)
        {
            DcsSettingsWriter.SettingsResult result = DcsSettingsWriter.planSettings(settings,
                java.util.Arrays.asList("items", "0"), "update", "grouping", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                json("{\"" + holder + "\":{}}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$

            assertFalse(holder, result.isSuccess());
            assertTrue(result.error(), result.error().contains(holder));
            assertTrue(result.error(), result.error().contains("action='upsert'")); //$NON-NLS-1$
            assertEquals(beforeHash, DcsHash.compute(settings));
        }

        DcsSettingsWriter.SettingsResult upserted = DcsSettingsWriter.planSettings(settings,
            java.util.Arrays.asList("items", "0"), "upsert", "grouping", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            json("{\"selection\":{}}"), LANGUAGES); //$NON-NLS-1$
        assertTrue(upserted.error(), upserted.isSuccess());
        assertNotNull(((DataCompositionGroup)upserted.settings().getItems().get(0)).getSelection());
    }

    @Test
    public void testEveryOtherCompositeUpdateRefusesCreatingMissingHolders()
    {
        DataCompositionSettings table = plan(json("{\"items\":[{\"kind\":\"table\"}]}")); //$NON-NLS-1$
        String tableHash = DcsHash.compute(table);
        for (String holder : Arrays.asList("selection", "conditionalAppearance", //$NON-NLS-1$ //$NON-NLS-2$
            "outputParameters")) //$NON-NLS-1$
        {
            DcsSettingsWriter.SettingsResult result = DcsSettingsWriter.planSettings(table,
                Arrays.asList("items", "0"), "update", "table", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                json("{\"" + holder + "\":{}}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(holder, result.isSuccess());
            assertTrue(result.error(), result.error().contains(holder));
            assertEquals(tableHash, DcsHash.compute(table));
        }

        DataCompositionSettings axis = plan(json(
            "{\"items\":[{\"kind\":\"table\",\"rows\":[{}]}]}")); //$NON-NLS-1$
        String axisHash = DcsHash.compute(axis);
        for (String holder : Arrays.asList("groupFields", "selection", "filter", "order", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "conditionalAppearance", "outputParameters")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            DcsSettingsWriter.SettingsResult result = DcsSettingsWriter.planSettings(axis,
                Arrays.asList("items", "0", "rows", "0"), "update", "table", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                json("{\"" + holder + "\":{}}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(holder, result.isSuccess());
            assertTrue(result.error(), result.error().contains(holder));
            assertEquals(axisHash, DcsHash.compute(axis));
        }

        DataCompositionSettings appearance = plan(json(
            "{\"conditionalAppearance\":{\"items\":[{}]}}")); //$NON-NLS-1$
        String appearanceHash = DcsHash.compute(appearance);
        for (String holder : Arrays.asList("selection", "filter")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            DcsSettingsWriter.SettingsResult result = DcsSettingsWriter.planSettings(appearance,
                Arrays.asList("conditionalAppearance", "items", "0"), "update", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                "conditionalAppearance", json("{\"" + holder + "\":{}}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertFalse(holder, result.isSuccess());
            assertTrue(result.error(), result.error().contains(holder));
            assertEquals(appearanceHash, DcsHash.compute(appearance));
        }

        DataCompositionSettings userField = plan(json(
            "{\"userFields\":{\"items\":[{\"kind\":\"case\",\"dataPath\":\"Choice\"}]}}")); //$NON-NLS-1$
        String userFieldHash = DcsHash.compute(userField);
        DcsSettingsWriter.SettingsResult variants = DcsSettingsWriter.planSettings(userField,
            Arrays.asList("userFields", "items", "0"), "update", "userField", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            json("{\"variants\":{}}"), LANGUAGES); //$NON-NLS-1$
        assertFalse(variants.isSuccess());
        assertTrue(variants.error(), variants.error().contains("variants")); //$NON-NLS-1$
        assertEquals(userFieldHash, DcsHash.compute(userField));
    }

    @Test
    public void testExactConditionalAppearanceSelectionFieldCanBeUpdatedAndReplaced()
    {
        DataCompositionSettings settings = plan(json("{\"conditionalAppearance\":{\"items\":[" //$NON-NLS-1$
            + "{\"selection\":{\"items\":[{\"use\":false,\"field\":{" //$NON-NLS-1$
            + "\"kind\":\"field\",\"value\":\"Old\"}}]}}]}}")); //$NON-NLS-1$
        java.util.List<String> path = Arrays.asList("conditionalAppearance", "items", "0", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "selection", "items", "0"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        DcsSettingsWriter.SettingsResult updated = DcsSettingsWriter.planSettings(settings, path,
            "update", "conditionalAppearance", //$NON-NLS-1$ //$NON-NLS-2$
            json("{\"field\":{\"kind\":\"field\",\"value\":\"Updated\"}}"), LANGUAGES); //$NON-NLS-1$
        assertTrue(updated.error(), updated.isSuccess());
        DataCompositionConditionalAppearanceItem rule = updated.settings()
            .getConditionalAppearance().getItems().get(0);
        DataCompositionAppearanceField updatedField = (DataCompositionAppearanceField)
            rule.getSelection().getItems().get(0);
        assertEquals("Updated", updatedField.getField().getValue()); //$NON-NLS-1$
        assertFalse(updatedField.isUse());

        DcsSettingsWriter.SettingsResult replaced = DcsSettingsWriter.planSettings(updated.settings(),
            path, "replace", "conditionalAppearance", //$NON-NLS-1$ //$NON-NLS-2$
            json("{\"field\":{\"kind\":\"field\",\"value\":\"Replaced\"}}"), LANGUAGES); //$NON-NLS-1$
        assertTrue(replaced.error(), replaced.isSuccess());
        DataCompositionAppearanceField replacedField = (DataCompositionAppearanceField)replaced
            .settings().getConditionalAppearance().getItems().get(0).getSelection().getItems().get(0);
        DataCompositionAppearanceField defaults = com._1c.g5.v8.dt.dcs.model.settings.DcsFactory
            .eINSTANCE.createDataCompositionAppearanceField();
        assertEquals("Replaced", replacedField.getField().getValue()); //$NON-NLS-1$
        assertEquals(defaults.isUse(), replacedField.isUse());
    }

    @Test
    public void testExactConditionalAppearanceSelectionHolderReplaceClearsOmittedItems()
    {
        DataCompositionSettings settings = plan(json("{\"conditionalAppearance\":{\"items\":[" //$NON-NLS-1$
            + "{\"selection\":{\"items\":[{\"field\":{\"kind\":\"field\",\"value\":\"Old\"}}]}," //$NON-NLS-1$
            + "\"filter\":{\"items\":[{\"kind\":\"group\",\"items\":[{" //$NON-NLS-1$
            + "\"left\":{\"kind\":\"field\",\"value\":\"Amount\"}," //$NON-NLS-1$
            + "\"comparisonType\":\"Greater\"}]}]}}]}}")); //$NON-NLS-1$
        java.util.List<String> selectionPath = Arrays.asList("conditionalAppearance", "items", //$NON-NLS-1$ //$NON-NLS-2$
            "0", "selection"); //$NON-NLS-1$ //$NON-NLS-2$

        DcsSettingsWriter.SettingsResult replaced = DcsSettingsWriter.planSettings(settings,
            selectionPath, "replace", "conditionalAppearance", json("{}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertTrue(replaced.error(), replaced.isSuccess());
        DataCompositionConditionalAppearanceItem rule = replaced.settings()
            .getConditionalAppearance().getItems().get(0);
        assertNotNull(rule.getSelection());
        assertTrue("omitting items from an exact holder replace must clear the old fields", //$NON-NLS-1$
            rule.getSelection().getItems().isEmpty());
        assertEquals("the selection replacement must not disturb its sibling filter", //$NON-NLS-1$
            1, rule.getFilter().getItems().size());

        DcsSettingsWriter.SettingsResult nestedAppearanceFilter = DcsSettingsWriter.planSettings(
            settings, Arrays.asList("conditionalAppearance", "items", "0", "filter", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                "items", "0", "items", "0"), "remove", "filter", json("{}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertTrue(nestedAppearanceFilter.error(), nestedAppearanceFilter.isSuccess());
        DataCompositionFilterItemGroup appearanceFilterGroup = (DataCompositionFilterItemGroup)
            nestedAppearanceFilter.settings().getConditionalAppearance().getItems().get(0)
                .getFilter().getItems().get(0);
        assertTrue("conditional-appearance filter groups use the recursive filter remover", //$NON-NLS-1$
            appearanceFilterGroup.getItems().isEmpty());

        DcsSettingsWriter.SettingsResult ruleReplace = DcsSettingsWriter.planSettings(settings,
            Arrays.asList("conditionalAppearance", "items", "0"), "replace", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "conditionalAppearance", json("{\"use\":false}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(ruleReplace.error(), ruleReplace.isSuccess());
        DataCompositionConditionalAppearanceItem freshRule = ruleReplace.settings()
            .getConditionalAppearance().getItems().get(0);
        assertNull("rule replace already starts fresh for the selection sibling", //$NON-NLS-1$
            freshRule.getSelection());
        assertNull("rule replace already starts fresh for the filter sibling", freshRule.getFilter()); //$NON-NLS-1$
        assertNull("rule replace already starts fresh for the appearance sibling", //$NON-NLS-1$
            freshRule.getAppearance());
    }

    @Test
    public void testRemoveRecursesThroughSelectionGroupsAndNestedTableAxes()
    {
        DataCompositionSettings selectionSettings = plan(json("{\"selection\":{\"items\":[" //$NON-NLS-1$
            + "{\"kind\":\"group\",\"items\":[{\"kind\":\"group\",\"items\":[" //$NON-NLS-1$
            + "{\"kind\":\"field\",\"field\":{\"kind\":\"field\",\"value\":\"Remove\"}}," //$NON-NLS-1$
            + "{\"kind\":\"field\",\"field\":{\"kind\":\"field\",\"value\":\"Keep\"}}]}]}]}}")); //$NON-NLS-1$
        DcsSettingsWriter.SettingsResult nestedSelection = DcsSettingsWriter.planSettings(
            selectionSettings, Arrays.asList("selection", "items", "0", "items", "0", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
                "items", "0"), "remove", "selection", json("{}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(nestedSelection.error(), nestedSelection.isSuccess());
        DataCompositionSelectedFieldGroup outer = (DataCompositionSelectedFieldGroup)
            nestedSelection.settings().getSelection().getItems().get(0);
        DataCompositionSelectedFieldGroup inner = (DataCompositionSelectedFieldGroup)
            outer.getItems().get(0);
        assertEquals(1, inner.getItems().size());
        assertEquals("Keep", ((DataCompositionSelectedField)inner.getItems().get(0)) //$NON-NLS-1$
            .getField().getValue());

        DataCompositionSettings tableSettings = plan(json("{\"items\":[{\"kind\":\"table\"," //$NON-NLS-1$
            + "\"rows\":[{\"name\":\"OuterAxis\",\"items\":[{\"name\":\"InnerAxis\"}," //$NON-NLS-1$
            + "{\"name\":\"KeepAxis\"}],\"selection\":{\"items\":[{\"kind\":\"group\"," //$NON-NLS-1$
            + "\"items\":[{\"kind\":\"field\",\"field\":{\"kind\":\"field\"," //$NON-NLS-1$
            + "\"value\":\"RemoveAxisField\"}},{\"kind\":\"field\",\"field\":{" //$NON-NLS-1$
            + "\"kind\":\"field\",\"value\":\"KeepAxisField\"}}] }]}}]}]}")); //$NON-NLS-1$
        DcsSettingsWriter.SettingsResult axisSelection = DcsSettingsWriter.planSettings(tableSettings,
            Arrays.asList("items", "0", "rows", "0", "selection", "items", "0", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
                "items", "0"), "remove", "selection", json("{}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(axisSelection.error(), axisSelection.isSuccess());
        DataCompositionTable axisTable = (DataCompositionTable)axisSelection.settings().getItems().get(0);
        DataCompositionSelectedFieldGroup axisSelectionGroup = (DataCompositionSelectedFieldGroup)
            axisTable.getRows().get(0).getSelection().getItems().get(0);
        assertEquals(1, axisSelectionGroup.getItems().size());
        assertEquals("KeepAxisField", ((DataCompositionSelectedField) //$NON-NLS-1$
            axisSelectionGroup.getItems().get(0)).getField().getValue());

        DcsSettingsWriter.SettingsResult nestedAxis = DcsSettingsWriter.planSettings(
            axisSelection.settings(),
            Arrays.asList("items", "0", "rows", "0", "items", "0"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            "remove", "table", json("{}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(nestedAxis.error(), nestedAxis.isSuccess());
        DataCompositionTable table = (DataCompositionTable)nestedAxis.settings().getItems().get(0);
        assertEquals(1, table.getRows().get(0).getItems().size());
        assertEquals("KeepAxis", table.getRows().get(0).getItems().get(0).getName()); //$NON-NLS-1$
    }

    @Test
    public void testReferencedUserFieldRemoveAndRenameAreGuardedInVariantAndDynamicList()
    {
        String reportRoot = "Report.UserFieldReferences"; //$NON-NLS-1$
        String reportTarget = reportRoot
            + "#/variants/Protected/settings/userFields/items/0"; //$NON-NLS-1$
        String reportReference = reportRoot
            + "#/variants/Protected/settings/selection/items/0"; //$NON-NLS-1$
        DataCompositionSchema schema = DcsFactory.eINSTANCE.createDataCompositionSchema();
        SettingsVariant variant = com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createSettingsVariant();
        variant.setName("Protected"); //$NON-NLS-1$
        variant.setSettings(settingsWithUserFields());
        schema.getSettingsVariants().add(variant);
        String schemaHash = DcsHash.compute(schema);

        DcsSettingsWriter.SchemaResult reportRemove = DcsSettingsWriter.planSchema(schema,
            "remove", "userField", address(reportTarget), null, LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(reportRemove.isSuccess());
        assertTrue(reportRemove.error(), reportRemove.error().contains("userField 'ProtectedField'")); //$NON-NLS-1$
        assertTrue(reportRemove.error(), reportRemove.error().contains(reportReference));
        assertEquals(schemaHash, DcsHash.compute(schema));

        DcsSettingsWriter.SchemaResult reportRename = DcsSettingsWriter.planSchema(schema,
            "update", "userField", address(reportTarget), //$NON-NLS-1$ //$NON-NLS-2$
            json("{\"dataPath\":\"RenamedField\"}"), LANGUAGES); //$NON-NLS-1$
        assertFalse(reportRename.isSuccess());
        assertTrue(reportRename.error(), reportRename.error().contains(reportReference));
        assertEquals(schemaHash, DcsHash.compute(schema));

        String listRoot = "Catalog.Products.Form.ListForm.Attribute.List"; //$NON-NLS-1$
        String listTarget = listRoot + "#/listSettings/userFields/items/0"; //$NON-NLS-1$
        String listReference = listRoot + "#/listSettings/selection/items/0"; //$NON-NLS-1$
        DataCompositionSettings listSettings = settingsWithUserFields();
        String settingsHash = DcsHash.compute(listSettings);

        DcsSettingsWriter.SettingsResult listRemove = DcsSettingsWriter.planDynamicList(
            listSettings, "remove", "userField", address(listTarget), null, LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(listRemove.isSuccess());
        assertTrue(listRemove.error(), listRemove.error().contains(listReference));
        assertEquals(settingsHash, DcsHash.compute(listSettings));

        DcsSettingsWriter.SettingsResult listRename = DcsSettingsWriter.planDynamicList(
            listSettings, "update", "userField", address(listTarget), //$NON-NLS-1$ //$NON-NLS-2$
            json("{\"dataPath\":\"RenamedField\"}"), LANGUAGES); //$NON-NLS-1$
        assertFalse(listRename.isSuccess());
        assertTrue(listRename.error(), listRename.error().contains(listReference));
        assertEquals(settingsHash, DcsHash.compute(listSettings));
    }

    @Test
    public void testUserFieldHolderReplacementRemovalAndExactRenameVerbsAreGuarded()
    {
        String reportRoot = "Report.UserFieldOmission"; //$NON-NLS-1$
        String settingsAddress = reportRoot + "#/variants/Protected/settings"; //$NON-NLS-1$
        String holderAddress = settingsAddress + "/userFields"; //$NON-NLS-1$
        String itemAddress = holderAddress + "/items/0"; //$NON-NLS-1$
        String referenceAddress = settingsAddress + "/selection/items/0"; //$NON-NLS-1$
        DataCompositionSchema schema = DcsFactory.eINSTANCE.createDataCompositionSchema();
        SettingsVariant variant = com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createSettingsVariant();
        variant.setName("Protected"); //$NON-NLS-1$
        variant.setSettings(settingsWithUserFields());
        schema.getSettingsVariants().add(variant);
        String beforeHash = DcsHash.compute(schema);

        JsonObject retainedOnly = json("{\"items\":[{\"kind\":\"expression\"," //$NON-NLS-1$
            + "\"dataPath\":\"FreeField\"}]}"); //$NON-NLS-1$
        DcsSettingsWriter.SchemaResult holderReplace = DcsSettingsWriter.planSchema(schema,
            "replace", "userField", address(holderAddress), retainedOnly, LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(holderReplace.isSuccess());
        assertTrue(holderReplace.error(), holderReplace.error().contains(referenceAddress));

        DcsSettingsWriter.SchemaResult holderRemove = DcsSettingsWriter.planSchema(schema,
            "remove", "userField", address(holderAddress), null, LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(holderRemove.isSuccess());
        assertTrue(holderRemove.error(), holderRemove.error().contains(referenceAddress));

        for (String action : new String[] {"upsert", "replace"}) //$NON-NLS-1$ //$NON-NLS-2$
        {
            JsonObject rename = "replace".equals(action) //$NON-NLS-1$
                ? json("{\"kind\":\"expression\",\"dataPath\":\"RenamedField\"}") //$NON-NLS-1$
                : json("{\"dataPath\":\"RenamedField\"}"); //$NON-NLS-1$
            DcsSettingsWriter.SchemaResult refused = DcsSettingsWriter.planSchema(schema,
                action, "userField", address(itemAddress), rename, LANGUAGES); //$NON-NLS-1$
            assertFalse(action, refused.isSuccess());
            assertTrue(refused.error(), refused.error().contains(referenceAddress));
        }
        assertEquals(beforeHash, DcsHash.compute(schema));

        String listRoot = "Catalog.Products.Form.ListForm.Attribute.List"; //$NON-NLS-1$
        String listHolder = listRoot + "#/listSettings/userFields"; //$NON-NLS-1$
        String listReference = listRoot + "#/listSettings/selection/items/0"; //$NON-NLS-1$
        DataCompositionSettings listSettings = settingsWithUserFields();
        DcsSettingsWriter.SettingsResult listReplace = DcsSettingsWriter.planDynamicList(
            listSettings, "replace", "userField", address(listHolder), retainedOnly, LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(listReplace.isSuccess());
        assertTrue(listReplace.error(), listReplace.error().contains(listReference));
    }

    @Test
    public void testWholeSettingsVariantAndSchemaReplaceGuardRetainedDanglingReferences()
    {
        String root = "Report.AuthoritativeSettings"; //$NON-NLS-1$
        String settingsAddress = root + "#/variants/Protected/settings"; //$NON-NLS-1$
        String referenceAddress = settingsAddress + "/selection/items/0"; //$NON-NLS-1$
        JsonObject replacement = settingsReplacementKeepingProtectedReference();
        DataCompositionSchema schema = DcsFactory.eINSTANCE.createDataCompositionSchema();
        SettingsVariant variant = com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createSettingsVariant();
        variant.setName("Protected"); //$NON-NLS-1$
        variant.setSettings(settingsWithUserFields());
        schema.getSettingsVariants().add(variant);

        DcsSettingsWriter.SchemaResult settingsReplace = DcsSettingsWriter.planSchema(schema,
            "replace", "userSettings", address(settingsAddress), replacement, LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(settingsReplace.isSuccess());
        assertTrue(settingsReplace.error(), settingsReplace.error().contains(referenceAddress));

        JsonObject variantBody = new JsonObject();
        variantBody.addProperty("name", "Protected"); //$NON-NLS-1$ //$NON-NLS-2$
        variantBody.addProperty("presentation", "Protected settings"); //$NON-NLS-1$ //$NON-NLS-2$
        variantBody.add("settings", replacement.deepCopy()); //$NON-NLS-1$
        DcsSettingsWriter.SchemaResult variantReplace = DcsSettingsWriter.planSchema(schema,
            "replace", "variant", address(root + "#/variants/Protected"), variantBody, LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(variantReplace.isSuccess());
        assertTrue(variantReplace.error(), variantReplace.error().contains(referenceAddress));

        DataCompositionSchema defaultSchema = DcsFactory.eINSTANCE.createDataCompositionSchema();
        defaultSchema.setDefaultSettings(settingsWithUserFields());
        JsonObject schemaBody = new JsonObject();
        schemaBody.add("defaultSettings", replacement.deepCopy()); //$NON-NLS-1$
        DcsSettingsWriter.SchemaResult schemaReplace = DcsSettingsWriter.planSchema(defaultSchema,
            "replace", "schema", address(root), schemaBody, LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(schemaReplace.isSuccess());
        assertTrue(schemaReplace.error(), schemaReplace.error().contains(
            root + "#/defaultSettings/selection/items/0")); //$NON-NLS-1$

        String listRoot = "Catalog.Products.Form.ListForm.Attribute.List"; //$NON-NLS-1$
        DcsSettingsWriter.SettingsResult listReplace = DcsSettingsWriter.planDynamicList(
            settingsWithUserFields(), "replace", "userSettings", //$NON-NLS-1$ //$NON-NLS-2$
            address(listRoot + "#/listSettings"), replacement, LANGUAGES); //$NON-NLS-1$
        assertFalse(listReplace.isSuccess());
        assertTrue(listReplace.error(), listReplace.error().contains(
            listRoot + "#/listSettings/selection/items/0")); //$NON-NLS-1$

        DcsSettingsWriter.SchemaResult removeWholeSubtree = DcsSettingsWriter.planSchema(schema,
            "replace", "userSettings", address(settingsAddress), new JsonObject(), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(removeWholeSubtree.error(), removeWholeSubtree.isSuccess());
    }

    @Test
    public void testUnreferencedUserFieldStillRemovesInVariantAndDynamicList()
    {
        String reportRoot = "Report.UnreferencedUserField"; //$NON-NLS-1$
        DataCompositionSchema schema = DcsFactory.eINSTANCE.createDataCompositionSchema();
        SettingsVariant variant = com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createSettingsVariant();
        variant.setName("Free"); //$NON-NLS-1$
        variant.setSettings(settingsWithUserFields());
        schema.getSettingsVariants().add(variant);
        String reportTarget = reportRoot + "#/variants/Free/settings/userFields/items/1"; //$NON-NLS-1$

        DcsSettingsWriter.SchemaResult reportRemove = DcsSettingsWriter.planSchema(schema,
            "remove", "userField", address(reportTarget), null, LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(reportRemove.error(), reportRemove.isSuccess());
        reportRemove.plan().commit(schema);
        assertEquals(1, schema.getSettingsVariants().get(0).getSettings().getUserFields()
            .getItems().size());

        String listRoot = "Catalog.Products.Form.ListForm.Attribute.List"; //$NON-NLS-1$
        DataCompositionSettings listSettings = settingsWithUserFields();
        DcsSettingsWriter.SettingsResult listRemove = DcsSettingsWriter.planDynamicList(
            listSettings, "remove", "userField", //$NON-NLS-1$ //$NON-NLS-2$
            address(listRoot + "#/listSettings/userFields/items/1"), null, LANGUAGES); //$NON-NLS-1$
        assertTrue(listRemove.error(), listRemove.isSuccess());
        assertEquals(1, listRemove.settings().getUserFields().getItems().size());
        assertEquals("ProtectedField", listRemove.settings().getUserFields().getItems().get(0) //$NON-NLS-1$
            .getDataPath());
    }

    private static DataCompositionSettings plan(JsonObject body)
    {
        DcsSettingsWriter.SettingsResult result = DcsSettingsWriter.planSettings(null,
            java.util.Collections.emptyList(), "upsert", "userSettings", body, LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(result.error(), result.isSuccess());
        assertNotNull(result.settings());
        return result.settings();
    }

    /** Settings with one grouping holding one group field on 'Period' plus the given members. */
    private static JsonObject groupFieldSettings(String members)
    {
        return json("{\"items\":[{\"name\":\"G\",\"groupFields\":{\"items\":[{" //$NON-NLS-1$
            + "\"field\":{\"kind\":\"field\",\"value\":\"Period\"}," + members + "}]}}]}"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A group field carrying both period bounds next to non-default members. */
    private static JsonObject boundedGroupFieldSettings()
    {
        return groupFieldSettings("\"use\":false,\"groupType\":\"Hierarchy\",\"periodAdditionType\":\"Month\"," //$NON-NLS-1$
            + "\"periodAdditionBegin\":{\"kind\":\"number\",\"value\":31337}," //$NON-NLS-1$
            + "\"periodAdditionEnd\":{\"kind\":\"number\",\"value\":31338}"); //$NON-NLS-1$
    }

    private static void assertBoundedGroupFieldMembersKept(DataCompositionGroupField field)
    {
        assertEquals("Period", field.getField().getValue()); //$NON-NLS-1$
        assertFalse(field.isUse());
        assertEquals(DataCompositionGroupType.HIERARCHY, field.getGroupType());
        assertEquals(DataCompositionPeriodAdditionType.MONTH, field.getPeriodAdditionType());
    }

    private static DataCompositionGroupField firstGroupField(DataCompositionSettings settings)
    {
        DataCompositionGroup group = (DataCompositionGroup)settings.getItems().get(0);
        return (DataCompositionGroupField)group.getGroupFields().getItems().get(0);
    }

    private static DataCompositionSchema schemaWith(DataCompositionSettings settings)
    {
        DataCompositionSchema schema = DcsFactory.eINSTANCE.createDataCompositionSchema();
        schema.setDefaultSettings(settings);
        return schema;
    }

    /** The schema's Template.dcs text as EDT's own serializer writes it on export. */
    private static String edtXml(DataCompositionSchema schema) throws Exception
    {
        DcsV8Serializer serializer = new DcsV8Serializer((IResourceLookup)null);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        serializer.serializeXML(schema, output, serializer.createExportContext((IProject)null, Version.LATEST),
            new HashMap<String, UUID>(), "\n"); //$NON-NLS-1$
        return output.toString(StandardCharsets.UTF_8);
    }

    /**
     * A schema as EDT's own reader builds it from a Template.dcs whose first group field carries
     * {@code <periodAdditionBegin xsi:nil="true"/>}. The file comes from EDT's serializer writing an
     * UndefinedValue bound, so both directions of the xsi:nil mapping are EDT's, not assumed here.
     */
    private static DataCompositionSchema xsiNilBoundSchema() throws Exception
    {
        DataCompositionSettings settings = plan(groupFieldSettings("\"periodAdditionType\":\"Month\"")); //$NON-NLS-1$
        firstGroupField(settings).setPeriodAdditionBegin(McoreFactory.eINSTANCE.createUndefinedValue());
        String xml = edtXml(schemaWith(settings));
        assertTrue(xml, XSI_NIL_BEGIN.matcher(xml).find());

        DcsV8Serializer reader = new DcsV8Serializer((IDtProject)null, Version.LATEST, (IResourceLookup)null);
        DataCompositionSchema read = reader.deserializeXML(
            new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        assertNotNull(xml, read);
        Value bound = firstGroupField(read.getDefaultSettings()).getPeriodAdditionBegin();
        assertTrue("EDT reads an xsi:nil bound as an UndefinedValue: " + bound, //$NON-NLS-1$
            bound instanceof UndefinedValue);
        return read;
    }

    private static DataCompositionSettings settingsWithUserFields()
    {
        return plan(json("{\"selection\":{\"items\":[{\"kind\":\"field\",\"field\":{" //$NON-NLS-1$
            + "\"kind\":\"field\",\"value\":\"ProtectedField\"}}]},\"userFields\":{" //$NON-NLS-1$
            + "\"items\":[{\"kind\":\"expression\",\"dataPath\":\"ProtectedField\"}," //$NON-NLS-1$
            + "{\"kind\":\"expression\",\"dataPath\":\"FreeField\"}]}}")); //$NON-NLS-1$
    }

    private static JsonObject settingsReplacementKeepingProtectedReference()
    {
        return json("{\"selection\":{\"items\":[{\"kind\":\"field\",\"field\":{" //$NON-NLS-1$
            + "\"kind\":\"field\",\"value\":\"ProtectedField\"}}]},\"userFields\":{" //$NON-NLS-1$
            + "\"items\":[{\"kind\":\"expression\",\"dataPath\":\"FreeField\"}]}}"); //$NON-NLS-1$
    }

    private static void assertIndexedUpdateAndRemove(DataCompositionSettings settings,
        java.util.List<String> path, String type)
    {
        DcsSettingsWriter.SettingsResult updated = DcsSettingsWriter.planSettings(settings, path,
            "update", type, json("{\"use\":false}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(path + ": " + updated.error(), updated.isSuccess()); //$NON-NLS-1$
        assertFalse(path.toString(), DcsHash.compute(settings).equals(DcsHash.compute(updated.settings())));

        DcsSettingsWriter.SettingsResult removed = DcsSettingsWriter.planSettings(settings, path,
            "remove", type, json("{}"), LANGUAGES); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(path + ": " + removed.error(), removed.isSuccess()); //$NON-NLS-1$
        assertFalse(path.toString(), DcsHash.compute(settings).equals(DcsHash.compute(removed.settings())));
    }

    private static String tableAxisJson(String name)
    {
        return "{\"name\":\"" + name + "\"," //$NON-NLS-1$ //$NON-NLS-2$
            + "\"groupFields\":{\"items\":[{\"field\":{\"kind\":\"field\",\"value\":\"" //$NON-NLS-1$
            + name + "\"},\"use\":true}]}," //$NON-NLS-1$
            + "\"selection\":{\"items\":[{\"field\":{\"kind\":\"field\",\"value\":\"" //$NON-NLS-1$
            + name + "\"},\"use\":true}]}," //$NON-NLS-1$
            + "\"filter\":{\"items\":[{\"left\":{\"kind\":\"field\",\"value\":\"" //$NON-NLS-1$
            + name + "\"},\"comparisonType\":\"Equal\",\"use\":true}]}," //$NON-NLS-1$
            + "\"order\":{\"items\":[{\"field\":{\"kind\":\"field\",\"value\":\"" //$NON-NLS-1$
            + name + "\"},\"use\":true}]}," //$NON-NLS-1$
            + "\"conditionalAppearance\":{\"items\":[{\"use\":true}]}}"; //$NON-NLS-1$
    }

    private static void seedTableOutputParameters(DataCompositionTable table)
    {
        com._1c.g5.v8.dt.dcs.model.settings.DcsFactory factory =
            com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE;
        com._1c.g5.v8.dt.dcs.model.settings.DataCompositionTableOutputParameterValues tableValues =
            factory.createDataCompositionTableOutputParameterValues();
        tableValues.getItems().add(settingsParameter("Title")); //$NON-NLS-1$
        table.setOutputParameters(tableValues);
        for (DataCompositionTableGroup group : Arrays.asList(table.getRows().get(0),
            table.getColumns().get(0)))
        {
            com._1c.g5.v8.dt.dcs.model.settings.DataCompositionTableGroupOutputParameterValues values =
                factory.createDataCompositionTableGroupOutputParameterValues();
            values.getItems().add(settingsParameter("Title")); //$NON-NLS-1$
            group.setOutputParameters(values);
        }
    }

    private static void seedChartOutputParameters(DataCompositionChart chart)
    {
        com._1c.g5.v8.dt.dcs.model.settings.DcsFactory factory =
            com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE;
        com._1c.g5.v8.dt.dcs.model.settings.DataCompositionChartOutputParameterValues chartValues =
            factory.createDataCompositionChartOutputParameterValues();
        chartValues.getItems().add(settingsParameter("Title")); //$NON-NLS-1$
        chart.setOutputParameters(chartValues);
        for (DataCompositionChartGroup group : Arrays.asList(chart.getPoints().get(0),
            chart.getSeries().get(0)))
        {
            com._1c.g5.v8.dt.dcs.model.settings.DataCompositionChartGroupOutputParameterValues values =
                factory.createDataCompositionChartGroupOutputParameterValues();
            values.getItems().add(settingsParameter("Title")); //$NON-NLS-1$
            group.setOutputParameters(values);
        }
    }

    private static SettingsParameterValue settingsParameter(String name)
    {
        SettingsParameterValue result = com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createSettingsParameterValue();
        com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameter parameter =
            com._1c.g5.v8.dt.dcs.model.core.DcsFactory.eINSTANCE.createDataCompositionParameter();
        parameter.setValue(name);
        result.setParameter(parameter);
        result.setUse(true);
        return result;
    }

    private static JsonObject settingsBody()
    {
        return json("{" //$NON-NLS-1$
            + "\"itemsViewMode\":\"Normal\",\"itemsUserSettingID\":\"structure\"," //$NON-NLS-1$
            + "\"itemsUserSettingPresentation\":{\"EN\":\"Structure\"}," //$NON-NLS-1$
            + "\"items\":[{\"name\":\"Outer\",\"use\":true," //$NON-NLS-1$
            + "\"viewMode\":\"Normal\",\"userSettingID\":\"outer\"," //$NON-NLS-1$
            + "\"userSettingPresentation\":{\"EN\":\"Outer\"}," //$NON-NLS-1$
            + "\"groupFields\":{\"items\":[{\"field\":{\"kind\":\"field\",\"value\":\"Customer\"}," //$NON-NLS-1$
            + "\"use\":true,\"groupType\":\"Items\",\"periodAdditionType\":\"None\"}]}," //$NON-NLS-1$
            + "\"items\":[{\"name\":\"Inner\",\"groupFields\":{\"items\":[" //$NON-NLS-1$
            + "{\"field\":{\"kind\":\"field\",\"value\":\"Period\"},\"groupType\":\"Items\"}]}}]}]," //$NON-NLS-1$
            + "\"selection\":{\"viewMode\":\"Normal\",\"userSettingID\":\"selection\"," //$NON-NLS-1$
            + "\"userSettingPresentation\":{\"EN\":\"Selection\"},\"items\":[" //$NON-NLS-1$
            + "{\"kind\":\"field\",\"field\":{\"kind\":\"field\",\"value\":\"Customer\"},\"use\":true}," //$NON-NLS-1$
            + "{\"kind\":\"group\",\"field\":{\"kind\":\"field\",\"value\":\"Amounts\"}," //$NON-NLS-1$
            + "\"placement\":\"Horizontally\",\"items\":[{\"field\":{\"kind\":\"field\",\"value\":\"Amount\"}}]}," //$NON-NLS-1$
            + "{\"kind\":\"auto\",\"use\":true}]}," //$NON-NLS-1$
            + "\"filter\":{\"viewMode\":\"Normal\",\"userSettingID\":\"filter\",\"items\":[" //$NON-NLS-1$
            + "{\"kind\":\"group\",\"groupType\":\"AndGroup\",\"items\":[" //$NON-NLS-1$
            + "{\"left\":{\"kind\":\"field\",\"value\":\"Quantity\"},\"comparisonType\":\"Greater\"," //$NON-NLS-1$
            + "\"right\":[{\"kind\":\"number\",\"value\":10}],\"use\":true}," //$NON-NLS-1$
            + "{\"kind\":\"group\",\"groupType\":\"OrGroup\",\"items\":[" //$NON-NLS-1$
            + "{\"left\":{\"kind\":\"field\",\"value\":\"Amount\"},\"comparisonType\":\"Equal\"," //$NON-NLS-1$
            + "\"right\":[{\"kind\":\"number\",\"value\":20}],\"use\":true}]}]}]}," //$NON-NLS-1$
            + "\"order\":{\"viewMode\":\"Normal\",\"userSettingID\":\"order\",\"items\":[" //$NON-NLS-1$
            + "{\"field\":{\"kind\":\"field\",\"value\":\"Customer\"},\"orderType\":\"Asc\",\"use\":true}," //$NON-NLS-1$
            + "{\"kind\":\"auto\",\"use\":true}]}," //$NON-NLS-1$
            + "\"conditionalAppearance\":{\"viewMode\":\"Normal\"," //$NON-NLS-1$
            + "\"userSettingID\":\"appearance\",\"items\":[]}," //$NON-NLS-1$
            + "\"dataParameters\":{\"items\":[{\"parameter\":{\"kind\":\"parameter\",\"value\":\"StartDate\"}," //$NON-NLS-1$
            + "\"value\":{\"kind\":\"string\",\"value\":\"2026-01-01\"},\"use\":true," //$NON-NLS-1$
            + "\"viewMode\":\"Normal\",\"userSettingID\":\"start\"}]}}" //$NON-NLS-1$
        );
    }

    private static JsonObject json(String source)
    {
        return JsonParser.parseString(source).getAsJsonObject();
    }

    private static DcsAvailableParameterCollection outputParameters()
    {
        DcsAvailableParameterCollection result = new DcsAvailableParameterCollection();
        EnumValue placement = McoreFactory.eINSTANCE.createEnumValue();
        placement.setValue(DataCompositionTotalPlacement.AUTO);
        addOutputParameter(result, "VerticalOverallPlacement", placement); //$NON-NLS-1$
        addOutputParameter(result, "Title", //$NON-NLS-1$
            com._1c.g5.v8.dt.dcs.model.core.DcsFactory.eINSTANCE.createLocalString());
        return result;
    }

    private static void addOutputParameter(DcsAvailableParameterCollection parameters,
        String name, Value defaultValue)
    {
        addAvailableParameter(parameters, name, "", defaultValue); //$NON-NLS-1$
    }

    private static void addAvailableParameter(DcsAvailableParameterCollection parameters,
        String englishName, String russianName, Value defaultValue)
    {
        DcsAvailableParameter parameter = parameters.addItem();
        try
        {
            parameter.init(new String[] {englishName, russianName}, null, null, englishName,
                defaultValue, false, null,
                true, false, null, Version.LATEST, null);
        }
        catch (DcsPathException e)
        {
            throw new AssertionError("Could not create the synthetic output parameter '" //$NON-NLS-1$
                + englishName + "'", e); //$NON-NLS-1$
        }
    }

    private static void assertOutputParameterName(DcsAvailableParameterCollection available,
        DcsPresentationParser.LanguageContext languages, String suppliedName, String storedName)
    {
        SettingsParameterValue item = com._1c.g5.v8.dt.dcs.model.settings.DcsFactory.eINSTANCE
            .createSettingsParameterValue();
        JsonObject body = new JsonObject();
        JsonObject parameter = new JsonObject();
        parameter.addProperty("kind", "parameter"); //$NON-NLS-1$ //$NON-NLS-2$
        parameter.addProperty("value", suppliedName); //$NON-NLS-1$
        body.add("parameter", parameter); //$NON-NLS-1$
        body.addProperty("value", "None"); //$NON-NLS-1$ //$NON-NLS-2$

        String error = DcsParameterFixtures.applyOutputParameterItemForTest(item, body, languages,
            available);

        assertNull(error, error);
        assertEquals(storedName, item.getParameter().getValue());
    }

    private static void assertPlatformOutputAliases(DcsOutputParameters catalogue, String language)
    {
        DcsAvailableParameter parameter = catalogue.getAvailableParameters().getParameters()
            .findItem("VerticalOverallPlacement"); //$NON-NLS-1$
        assertNotNull("VerticalOverallPlacement must exist for catalogue language " + language, //$NON-NLS-1$
            parameter);
        assertEquals("alias 0 for catalogue language " + language, //$NON-NLS-1$
            "VerticalOverallPlacement", parameter.key(0)); //$NON-NLS-1$
        assertEquals("alias 1 for catalogue language " + language, //$NON-NLS-1$
            "ВертикальноеРасположениеОбщихИтогов", parameter.key(1)); //$NON-NLS-1$
    }

    private static DcsAddress address(String source)
    {
        DcsAddress.ParseResult parsed = DcsAddress.parse(source);
        assertTrue(parsed.failure() == null ? source : parsed.failure().message(), parsed.isSuccess());
        return parsed.address();
    }

    /**
     * A presentation's text now always lives in its LocalString, keyed by the project's default
     * language: EDT never writes the neutral Presentation.value form, and shipped consumers
     * dereference getLocalValue() without a guard.
     */
    private static String presentationText(com._1c.g5.v8.dt.dcs.model.core.Presentation presentation)
    {
        if (presentation == null || presentation.getLocalValue() == null) return null;
        java.util.Iterator<String> values =
            presentation.getLocalValue().getContent().values().iterator();
        return values.hasNext() ? values.next() : null;
    }

}
