/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EReference;
import org.junit.Test;

import com._1c.g5.v8.bm.core.BmUriUtil;
import com._1c.g5.v8.dt.mcore.DerivedField;
import com._1c.g5.v8.dt.mcore.Field;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.SourceType;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.Table;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector.PropertyInfo;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * The three field lists of an external data source Table - {@code keyFields}, {@code inputByString},
 * {@code dataLockFields} (issue #1131) - through {@link FieldListSupport}: eligibility, resolution of
 * addresses (bilingual tokens, Name never synonym), the own-table rule, duplicates, clearing, and that a
 * refused value queues nothing.
 *
 * <p>Detached objects: the derived fields are put into the Table by hand, with what EDT's MdFieldInferrer
 * gives a Table field - a {@link DerivedField} whose source is the table's field, prefix {@code Field},
 * name and nameRu both the field's Name - and the fixed {@code Ref} (prefix {@code StandardAttribute}) of an
 * object-data table.</p>
 */
public class FieldListSupportExternalTableTest
{
    private static final EReference KEY = MdClassPackage.Literals.TABLE__KEY_FIELDS;

    private static final EReference INPUT = MdClassPackage.Literals.TABLE__INPUT_BY_STRING;

    private static final EReference LOCK = MdClassPackage.Literals.TABLE__DATA_LOCK_FIELDS;

    private static final String ID = "ExternalDataSource.Eds.Table.T.Field.Id"; //$NON-NLS-1$

    private static final String NAME = "ExternalDataSource.Eds.Table.T.Field.Name"; //$NON-NLS-1$

    private final ExternalDataSourceFixtures f = new ExternalDataSourceFixtures();

    /** Table T with fields Id (offered for locking and input), Name (input only), Blob (no list) and the Ref. */
    private Table table()
    {
        Table table = f.table;
        table.getTableFields().clear();
        derived(table, "Id", SourceType.INPUT_BY_STRING, SourceType.FIELDS_FOR_LOCKING); //$NON-NLS-1$
        derived(table, "Name", SourceType.INPUT_BY_STRING); //$NON-NLS-1$
        derived(table, "Blob"); //$NON-NLS-1$
        Field ref = McoreFactory.eINSTANCE.createField();
        ref.setName("Ref"); //$NON-NLS-1$
        ref.setNameRu("Ссылка"); //$NON-NLS-1$
        ref.setFieldIdPrefix("StandardAttribute"); //$NON-NLS-1$
        ref.getSourceTypes().add(SourceType.STANDARD_FIELDS);
        table.getFields().add(ref);
        return table;
    }

    private static DerivedField derived(Table table, String name, SourceType... sources)
    {
        com._1c.g5.v8.dt.metadata.mdclass.Field tableField = ExternalDataSourceFixtures.named(
            MdClassFactory.eINSTANCE.createField(), name);
        table.getTableFields().add(tableField);
        DerivedField field = McoreFactory.eINSTANCE.createDerivedField();
        field.setName(name);
        field.setNameRu(name);
        field.setSource(tableField);
        field.setFieldIdPrefix("Field"); //$NON-NLS-1$
        field.getSourceTypes().addAll(Arrays.asList(sources));
        table.getFields().add(field);
        return field;
    }

    private static JsonArray array(String... entries)
    {
        JsonArray array = new JsonArray();
        for (String entry : entries)
        {
            array.add(entry);
        }
        return array;
    }

    private static List<String> resolved(Table table, EReference list, JsonArray value)
    {
        List<String> ids = new ArrayList<>();
        String refusal = FieldListSupport.resolve(table, list, list.getName(), value, ids);
        assertNull("expected " + value + " to resolve, got: " + refusal, refusal); //$NON-NLS-1$ //$NON-NLS-2$
        return ids;
    }

    private static String refused(Table table, EReference list, JsonArray value)
    {
        List<String> ids = new ArrayList<>();
        String refusal = FieldListSupport.resolve(table, list, list.getName(), value, ids);
        assertNotNull("expected a refusal for " + value, refusal); //$NON-NLS-1$
        assertTrue("a refused value prepares nothing: " + ids, ids.isEmpty()); //$NON-NLS-1$
        return refusal;
    }

    private static void assertContains(String text, String expected)
    {
        assertTrue("expected <" + expected + "> in: " + text, text.contains(expected)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // ==================== eligibility ====================

    @Test
    public void testTheThreeTableListsAreEligibleWithTheirSourceTypes()
    {
        assertEquals(SourceType.EDB_TABLE_KEY_FIELDS, FieldListSupport.ELIGIBILITY.get(KEY));
        assertEquals(SourceType.INPUT_BY_STRING, FieldListSupport.ELIGIBILITY.get(INPUT));
        assertEquals(SourceType.FIELDS_FOR_LOCKING, FieldListSupport.ELIGIBILITY.get(LOCK));
    }

    @Test
    public void testKeyFieldsOffersEveryFieldButTheFixedRef()
    {
        Table table = table();
        assertEquals(Arrays.asList(ID, NAME, "ExternalDataSource.Eds.Table.T.Field.Blob"), //$NON-NLS-1$
            FieldListSupport.eligibleAddresses(table, KEY));
    }

    @Test
    public void testInputByStringAndDataLockFollowTheFieldsSourceTypes()
    {
        Table table = table();
        assertEquals(Arrays.asList(ID, NAME), FieldListSupport.eligibleAddresses(table, INPUT));
        assertEquals(Arrays.asList(ID), FieldListSupport.eligibleAddresses(table, LOCK));
        assertEquals(FieldListSupport.eligibleAddresses(table, LOCK), FieldListSupport.allowedValues(table, LOCK));
    }

    @Test
    public void testATablesDerivedFieldIsNotRejectedByTheAttributeValidatorRule()
    {
        // BasicDbObject: an input-by-string derived field must come from an attribute; a Table's comes from its
        // own table field and is offered whatever its origin
        Table table = table();
        assertEquals(Arrays.asList("Field:Id", "Field:Name"), resolved(table, INPUT, array(ID, NAME))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    // ==================== resolution ====================

    @Test
    public void testAnOwnFieldAddressResolvesToItsFieldIdInEveryList()
    {
        Table table = table();
        assertEquals(Arrays.asList("Field:Id"), resolved(table, KEY, array(ID))); //$NON-NLS-1$
        assertEquals(Arrays.asList("Field:Id"), resolved(table, INPUT, array(ID))); //$NON-NLS-1$
        assertEquals(Arrays.asList("Field:Id"), resolved(table, LOCK, array(ID))); //$NON-NLS-1$
    }

    @Test
    public void testTheOrderIsKeptABareStringIsOneElementAndAnEmptyArrayClears()
    {
        Table table = table();
        assertEquals(Arrays.asList("Field:Name", "Field:Id"), resolved(table, KEY, array(NAME, ID))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        List<String> ids = new ArrayList<>();
        assertNull(FieldListSupport.resolve(table, KEY, "keyFields", new com.google.gson.JsonPrimitive(ID), ids)); //$NON-NLS-1$
        assertEquals(Arrays.asList("Field:Id"), ids); //$NON-NLS-1$
        assertEquals(new ArrayList<String>(), resolved(table, KEY, new JsonArray()));
    }

    @Test
    public void testRussianTypeAndKindTokensResolveToTheSameFieldId()
    {
        Table table = table();
        String ru = ExternalDataSourceFixtures.RU_EDS + ".Eds." + ExternalDataSourceFixtures.RU_TABLE + ".T." + ExternalDataSourceFixtures.RU_FIELD + ".Id"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals(resolved(table, KEY, array(ID)), resolved(table, KEY, array(ru)));
        assertEquals(resolved(table, KEY, array(ID)),
            resolved(table, KEY, array(ID.toLowerCase(java.util.Locale.ROOT)))); // names compare case-insensitively
    }

    @Test
    public void testASynonymIsNotAFieldName()
    {
        Table table = table();
        table.getTableFields().get(0).getSynonym().put("en", "Identifier"); //$NON-NLS-1$ //$NON-NLS-2$
        String refusal = refused(table, KEY, array("ExternalDataSource.Eds.Table.T.Field.Identifier")); //$NON-NLS-1$
        assertContains(refusal, "never by its synonym"); //$NON-NLS-1$
        assertContains(refusal, ID);
    }

    @Test
    public void testTheFixedRefIsNotAKeyFieldAndNamesTheRule()
    {
        Table table = table();
        String refusal = refused(table, KEY, array("ExternalDataSource.Eds.Table.T.StandardAttribute.Ref")); //$NON-NLS-1$
        assertContains(refusal, "except its fixed Ref field"); //$NON-NLS-1$
    }

    @Test
    public void testAFieldWithoutTheListsSourceTypeIsRefusedWithTheOfferedFields()
    {
        Table table = table();
        String lock = refused(table, LOCK, array(NAME));
        assertContains(lock, "EDT does not offer it for 'dataLockFields'"); //$NON-NLS-1$
        assertContains(lock, "Offered for 'dataLockFields': " + ID); //$NON-NLS-1$
        String input = refused(table, INPUT, array("ExternalDataSource.Eds.Table.T.Field.Blob")); //$NON-NLS-1$
        assertContains(input, "EDT does not offer it for 'inputByString'"); //$NON-NLS-1$
    }

    // ==================== own table only ====================

    @Test
    public void testAFieldOfAnotherTableIsRefusedNamingBoth()
    {
        Table table = table();
        Table other = ExternalDataSourceFixtures.named(MdClassFactory.eINSTANCE.createTable(), "U"); //$NON-NLS-1$
        f.eds.getTables().add(other);
        derived(other, "Id"); //$NON-NLS-1$
        for (EReference list : new EReference[] {KEY, INPUT, LOCK})
        {
            String refusal = refused(table, list, array("ExternalDataSource.Eds.Table.U.Field.Id")); //$NON-NLS-1$
            assertContains(refusal, "names a field of ExternalDataSource.Eds.Table.U"); //$NON-NLS-1$
            assertContains(refusal, "holds fields of ExternalDataSource.Eds.Table.T itself only"); //$NON-NLS-1$
        }
    }

    @Test
    public void testAFieldOfAnotherDataSourceOrObjectIsRefused()
    {
        Table table = table();
        assertContains(refused(table, KEY, array("ExternalDataSource.Other.Table.T.Field.Id")), //$NON-NLS-1$
            "names a field of ExternalDataSource.Other.Table.T"); //$NON-NLS-1$
        assertContains(refused(table, KEY, array("Catalog.Goods.Attribute.Weight")), //$NON-NLS-1$
            "names a field of Catalog.Goods"); //$NON-NLS-1$
        assertContains(refused(table, KEY, array("CommonAttribute.Org")), "is not a field address"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testAnUnknownFieldAndAWrongKindAreRefused()
    {
        Table table = table();
        assertContains(refused(table, KEY, array("ExternalDataSource.Eds.Table.T.Field.Nope")), //$NON-NLS-1$
            "has no field 'Field.Nope'"); //$NON-NLS-1$
        assertContains(refused(table, KEY, array("ExternalDataSource.Eds.Table.T.Attribute.Id")), //$NON-NLS-1$
            "is not a field kind of a table"); //$NON-NLS-1$
        assertContains(refused(table, KEY, array("ExternalDataSource.Eds.Table.T")), "is not a field address"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // ==================== all-or-nothing, duplicates, shape ====================

    @Test
    public void testOneBadEntryRefusesTheWholeValueWithNothingResolved()
    {
        Table table = table();
        refused(table, KEY, array(ID, "ExternalDataSource.Eds.Table.U.Field.Id")); //$NON-NLS-1$
    }

    @Test
    public void testTheSameFieldTwiceIsRefusedWhateverTheSpelling()
    {
        Table table = table();
        String ru = ExternalDataSourceFixtures.RU_EDS + ".Eds." + ExternalDataSourceFixtures.RU_TABLE + ".T." + ExternalDataSourceFixtures.RU_FIELD + ".Id"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertContains(refused(table, KEY, array(ID, ru)), "twice"); //$NON-NLS-1$
    }

    @Test
    public void testAValueOfTheWrongShapeIsRefused()
    {
        Table table = table();
        List<String> ids = new ArrayList<>();
        JsonObject object = new JsonObject();
        assertNotNull(FieldListSupport.resolve(table, KEY, "keyFields", object, ids)); //$NON-NLS-1$
        assertNotNull(FieldListSupport.resolve(table, KEY, "keyFields", null, ids)); //$NON-NLS-1$
        assertTrue(ids.isEmpty());
    }

    @Test
    public void testFieldsNotComputedYetAreReportedAsNotComputed()
    {
        Table table = f.table; // no derived fields yet
        String refusal = refused(table, KEY, array(ID));
        assertContains(refusal, "EDT has not computed the fields"); //$NON-NLS-1$
        assertEquals(new ArrayList<String>(), resolved(table, KEY, new JsonArray())); // clearing needs no fields
    }

    // ==================== addresses back, proxies ====================

    @Test
    public void testAResolvedFieldReadsBackAsItsEnglishAddress()
    {
        Table table = table();
        Field id = table.getFields().get(0);
        assertEquals(ID, FieldListSupport.addressOf(id));
        table.getKeyFields().add(id);
        assertEquals(Arrays.asList(ID), FieldListSupport.eligibleAddresses(table, KEY).subList(0, 1));
    }

    @Test
    public void testATablesProxyIsTheFieldsPathOfTheTablesOwnTopObject()
    {
        URI uri = FieldReferences.proxyUri("engine-1", "ExternalDataSource.Eds.Table.T", "Field:Id"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("ExternalDataSource.Eds.Table.T", BmUriUtil.extractTopObjectFqn(uri)); //$NON-NLS-1$
        assertEquals("/fields:" + BmUriUtil.encodeCollectionItemId("Field:Id"), //$NON-NLS-1$ //$NON-NLS-2$
            BmUriUtil.extractContainmentPath(uri));
        assertEquals(ID, FieldReferences.addressOfUri(uri));
    }

    @Test
    public void testApplyRefusesATableOutsideBm()
    {
        Table table = table();
        try
        {
            FieldListSupport.apply(table, KEY, Arrays.asList("Field:Id")); //$NON-NLS-1$
            org.junit.Assert.fail("a detached table has no BM engine"); //$NON-NLS-1$
        }
        catch (IllegalStateException expected)
        {
            assertContains(expected.getMessage(), "attached to a BM engine"); //$NON-NLS-1$
        }
        assertTrue(table.getKeyFields().isEmpty());
    }

    // ==================== modify_metadata preparation ====================

    @Test
    public void testThePreparationQueuesOneListChangeAndARefusalQueuesNothing()
    {
        Table table = table();
        PropertyInfo info = MetadataPropertyIntrospector.find(table, "keyFields"); //$NON-NLS-1$
        assertNotNull(info);
        assertEquals(MetadataPropertyIntrospector.ValueKind.FIELD_LIST, info.valueKind);

        List<MetadataPropertyApplier.PreparedChange> out = new ArrayList<>();
        JsonObject good = new JsonObject();
        good.addProperty("name", "keyFields"); //$NON-NLS-1$ //$NON-NLS-2$
        good.add("value", array(ID)); //$NON-NLS-1$
        assertNull(MetadataScalarPreparation.prepareFieldList(table, "keyFields", good, info, out)); //$NON-NLS-1$
        assertEquals(1, out.size());

        List<MetadataPropertyApplier.PreparedChange> refusedOut = new ArrayList<>();
        JsonObject bad = new JsonObject();
        bad.addProperty("name", "keyFields"); //$NON-NLS-1$ //$NON-NLS-2$
        bad.add("value", array("ExternalDataSource.Eds.Table.U.Field.Id")); //$NON-NLS-1$ //$NON-NLS-2$
        String error = MetadataScalarPreparation.prepareFieldList(table, "keyFields", bad, info, refusedOut); //$NON-NLS-1$
        assertNotNull(error);
        assertTrue(refusedOut.isEmpty());
        assertTrue("nothing written to the model by preparation", table.getKeyFields().isEmpty()); //$NON-NLS-1$
    }
}
