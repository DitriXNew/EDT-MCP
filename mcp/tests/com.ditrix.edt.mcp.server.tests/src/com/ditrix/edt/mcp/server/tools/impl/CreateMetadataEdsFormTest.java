/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import static com.ditrix.edt.mcp.server.utils.ExternalDataSourceFixtures.*;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.Collections;
import java.util.Map;

import org.junit.After;
import org.junit.Test;

import com._1c.g5.v8.dt.form.generator.FormType;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.ditrix.edt.mcp.server.utils.ExternalDataSourceFixtures;
import com.ditrix.edt.mcp.server.utils.FormMemberAddress;
import com.ditrix.edt.mcp.server.utils.FormObjectWriter;
import com.ditrix.edt.mcp.server.utils.FormElementWriter.FormObjectRef;
import com.ditrix.edt.mcp.server.utils.FormGenerationSupport;
import com.ditrix.edt.mcp.server.utils.FormValidationException;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;

/** Forms owned by a nested external data source object: address parsing, owner resolution, kind rules (#1130). */
public class CreateMetadataEdsFormTest
{
    private static final String RU_FORM = "\u0424\u043e\u0440\u043c\u0430"; //$NON-NLS-1$

    @After
    public void clearRegistry()
    {
        McpToolRegistry.getInstance().clear();
    }

    @Test
    public void parsesTableCubeAndDimensionTableFormAddresses()
    {
        FormObjectRef table = FormMemberAddress.parseNestedFormObjectCreate(TABLE + ".Form.ItemForm"); //$NON-NLS-1$
        assertNotNull(table);
        assertEquals(TABLE, table.ownerFqn());
        assertEquals("ItemForm", table.formName); //$NON-NLS-1$
        assertTrue(table.isNested());
        FormObjectRef cube = FormMemberAddress.parseNestedFormObjectCreate(CUBE + ".Forms.RecordForm"); //$NON-NLS-1$
        assertEquals(CUBE, cube.ownerFqn());
        assertEquals("RecordForm", cube.formName); //$NON-NLS-1$
        FormObjectRef dimension = FormMemberAddress.parseNestedFormObjectCreate(DIMENSION_TABLE + ".Form.ListForm"); //$NON-NLS-1$
        assertEquals(DIMENSION_TABLE, dimension.ownerFqn());
        assertEquals("ListForm", dimension.formName); //$NON-NLS-1$
    }

    @Test
    public void parsesRussianTokensAfterNormalization()
    {
        String fqn = RU_EDS + ".Eds." + RU_TABLE + ".T." + RU_FORM + ".F"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        FormObjectRef ref = FormMemberAddress.parseNestedFormObjectCreate(MetadataTypeUtils.normalizeFqn(fqn));
        assertNotNull(ref);
        assertEquals("F", ref.formName); //$NON-NLS-1$
        ExternalDataSourceFixtures f = new ExternalDataSourceFixtures();
        assertSame(f.table, MetadataNodeResolver.resolveUniqueAddress(f.scope(), ref.ownerFqn(), false));
        String ruDimension = RU_EDS + ".Eds." + RU_CUBE + ".C." + RU_DIMENSION_TABLE + ".DT." + RU_FORM + ".F"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        FormObjectRef dimension = FormMemberAddress.parseNestedFormObjectCreate(
            MetadataTypeUtils.normalizeFqn(ruDimension));
        assertNotNull(dimension);
        assertSame(f.dimensionTable, MetadataNodeResolver.resolveUniqueAddress(f.scope(), dimension.ownerFqn(), false));
    }

    @Test
    public void otherAddressesAreNotNestedFormCreates()
    {
        // The exact 4-part grammar and the form-member grammar stay with their own parsers.
        assertNull(FormMemberAddress.parseNestedFormObjectCreate("Catalog.Products.Form.ItemForm")); //$NON-NLS-1$
        assertNull(FormMemberAddress.parseNestedFormObjectCreate(EDS + ".Form.F")); //$NON-NLS-1$
        assertNull(FormMemberAddress.parseNestedFormObjectCreate("Catalog.Products.Attribute.A.Form.F")); //$NON-NLS-1$
        assertNull(FormMemberAddress.parseNestedFormObjectCreate(TABLE + ".Field.F")); //$NON-NLS-1$
        assertNull(FormMemberAddress.parseNestedFormObjectCreate(TABLE + ".Form.F.Attribute.A")); //$NON-NLS-1$
        assertNull(FormMemberAddress.parseNestedFormObjectCreate(TABLE));
        assertNull(FormMemberAddress.parseNestedFormObjectCreate(null));
        assertNull(FormMemberAddress.parseFormObjectCreate(TABLE + ".Form.F")); //$NON-NLS-1$
        assertNull(FormMemberAddress.parseFormObjectCreate(DIMENSION_TABLE + ".Form.F")); //$NON-NLS-1$
        assertNotNull(FormMemberAddress.parseFormObjectCreate(EDS + ".Form.F")); //$NON-NLS-1$
    }

    @Test
    public void ownersResolveByNameAndOtherOwnersAreNotFormOwners()
    {
        ExternalDataSourceFixtures f = new ExternalDataSourceFixtures();
        assertSame(f.table, MetadataNodeResolver.resolveUniqueAddress(f.scope(), TABLE, false));
        assertSame(f.cube, MetadataNodeResolver.resolveUniqueAddress(f.scope(), CUBE, false));
        assertSame(f.dimensionTable, MetadataNodeResolver.resolveUniqueAddress(f.scope(), DIMENSION_TABLE, false));
        assertEquals("Table", FormGenerationSupport.nestedOwnerKind(f.table)); //$NON-NLS-1$
        assertEquals("Cube", FormGenerationSupport.nestedOwnerKind(f.cube)); //$NON-NLS-1$
        assertEquals("DimensionTable", FormGenerationSupport.nestedOwnerKind(f.dimensionTable)); //$NON-NLS-1$
        assertNull(FormGenerationSupport.nestedOwnerKind(f.field));
        assertNull(FormGenerationSupport.nestedOwnerKind(f.eds));
        assertNull(FormGenerationSupport.nestedOwnerKind(MdClassFactory.eINSTANCE.createCatalog()));
        // An unknown owner resolves to nothing, which the tool reports before any write.
        assertNull(MetadataNodeResolver.resolveUniqueAddress(f.scope(), EDS + ".Table.Missing", false)); //$NON-NLS-1$
        assertNull(MetadataNodeResolver.resolveUniqueAddress(f.scope(), CUBE + ".DimensionTable.Missing", false)); //$NON-NLS-1$
    }

    /** Gives the table {@code keys} fresh key fields and the data / table type under test. */
    private static com._1c.g5.v8.dt.metadata.mdclass.Table table(int keys,
        com._1c.g5.v8.dt.metadata.mdclass.ExternalDataSourceTableDataType dataType,
        com._1c.g5.v8.dt.metadata.mdclass.ExternalDataSourceTableType tableType)
    {
        com._1c.g5.v8.dt.metadata.mdclass.Table table = ExternalDataSourceFixtures.named(
            MdClassFactory.eINSTANCE.createTable(), "T"); //$NON-NLS-1$
        for (int i = 0; i < keys; i++)
        {
            com._1c.g5.v8.dt.mcore.Field key = com._1c.g5.v8.dt.mcore.McoreFactory.eINSTANCE.createField();
            key.setName("K" + i); //$NON-NLS-1$
            table.getKeyFields().add(key);
        }
        table.setTableDataType(dataType);
        table.setTableType(tableType);
        return table;
    }

    @Test
    public void cubeAndDimensionTableOfferTheirDesignerFormKinds()
    {
        ExternalDataSourceFixtures f = new ExternalDataSourceFixtures();
        assertEquals(java.util.EnumSet.of(FormType.RECORD, FormType.RECORD_SET, FormType.LIST),
            FormGenerationSupport.nestedFormTypes(f.cube));
        assertEquals(java.util.EnumSet.of(FormType.OBJECT, FormType.LIST, FormType.CHOICE),
            FormGenerationSupport.nestedFormTypes(f.dimensionTable));
        assertTrue(FormGenerationSupport.nestedFormTypes(f.field).isEmpty());
    }

    @Test
    public void tableFormKindsFollowTheDesignerConditions()
    {
        var object = com._1c.g5.v8.dt.metadata.mdclass.ExternalDataSourceTableDataType.OBJECT_DATA;
        var nonObject = com._1c.g5.v8.dt.metadata.mdclass.ExternalDataSourceTableDataType.NONOBJECT_DATA;
        var plain = com._1c.g5.v8.dt.metadata.mdclass.ExternalDataSourceTableType.TABLE;
        var expression = com._1c.g5.v8.dt.metadata.mdclass.ExternalDataSourceTableType.EXPRESSION;
        // No key field: no object / choice; record and list.
        assertEquals(java.util.EnumSet.of(FormType.RECORD, FormType.LIST),
            FormGenerationSupport.nestedFormTypes(table(0, object, plain)));
        assertEquals(java.util.EnumSet.of(FormType.RECORD, FormType.LIST),
            FormGenerationSupport.nestedFormTypes(table(0, nonObject, plain)));
        // One key, ObjectData: object, choice and list, but no record.
        assertEquals(java.util.EnumSet.of(FormType.OBJECT, FormType.CHOICE, FormType.LIST),
            FormGenerationSupport.nestedFormTypes(table(1, object, plain)));
        // One key, NonobjectData: no object / choice; record is allowed again.
        assertEquals(java.util.EnumSet.of(FormType.RECORD, FormType.LIST),
            FormGenerationSupport.nestedFormTypes(table(1, nonObject, plain)));
        // Composite key: no object / choice; record and list whatever the data type.
        assertEquals(java.util.EnumSet.of(FormType.RECORD, FormType.LIST),
            FormGenerationSupport.nestedFormTypes(table(2, object, plain)));
        assertEquals(java.util.EnumSet.of(FormType.RECORD, FormType.LIST),
            FormGenerationSupport.nestedFormTypes(table(2, nonObject, plain)));
        // An Expression table never gets a record form; the object / choice condition ignores the table type.
        assertEquals(java.util.EnumSet.of(FormType.LIST),
            FormGenerationSupport.nestedFormTypes(table(0, nonObject, expression)));
        assertEquals(java.util.EnumSet.of(FormType.LIST),
            FormGenerationSupport.nestedFormTypes(table(2, object, expression)));
        assertEquals(java.util.EnumSet.of(FormType.OBJECT, FormType.CHOICE, FormType.LIST),
            FormGenerationSupport.nestedFormTypes(table(1, object, expression)));
    }

    @Test
    public void omittedFormTypeDefaultsPerOwner()
    {
        ExternalDataSourceFixtures f = new ExternalDataSourceFixtures();
        var object = com._1c.g5.v8.dt.metadata.mdclass.ExternalDataSourceTableDataType.OBJECT_DATA;
        var nonObject = com._1c.g5.v8.dt.metadata.mdclass.ExternalDataSourceTableDataType.NONOBJECT_DATA;
        var plain = com._1c.g5.v8.dt.metadata.mdclass.ExternalDataSourceTableType.TABLE;
        var expression = com._1c.g5.v8.dt.metadata.mdclass.ExternalDataSourceTableType.EXPRESSION;
        assertEquals(FormType.OBJECT, FormGenerationSupport.resolveNestedType(null, f.dimensionTable));
        assertEquals(FormType.RECORD, FormGenerationSupport.resolveNestedType(null, f.cube));
        // A Table: OBJECT if allowed, else RECORD, else LIST.
        assertEquals(FormType.OBJECT, FormGenerationSupport.resolveNestedType(null, table(1, object, plain)));
        assertEquals(FormType.RECORD, FormGenerationSupport.resolveNestedType(null, table(0, nonObject, plain)));
        assertEquals(FormType.RECORD, FormGenerationSupport.resolveNestedType(null, table(2, object, plain)));
        assertEquals(FormType.LIST, FormGenerationSupport.resolveNestedType(null, table(0, nonObject, expression)));
        assertEquals(FormType.RECORD_SET, FormGenerationSupport.resolveNestedType("record_set", f.cube)); //$NON-NLS-1$
        rejected(() -> FormGenerationSupport.resolveNestedType("nonsense", f.table), "nonsense", "Use OBJECT"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void everyOfferedKindValidates()
    {
        ExternalDataSourceFixtures f = new ExternalDataSourceFixtures();
        var object = com._1c.g5.v8.dt.metadata.mdclass.ExternalDataSourceTableDataType.OBJECT_DATA;
        var plain = com._1c.g5.v8.dt.metadata.mdclass.ExternalDataSourceTableType.TABLE;
        for (MdObject owner : new MdObject[] {f.table, f.cube, f.dimensionTable, table(1, object, plain)})
        {
            for (FormType type : FormGenerationSupport.nestedFormTypes(owner))
            {
                FormGenerationSupport.validateNested(owner, type, false, null);
            }
        }
        // setAsDefault is fine for the kinds that have a slot.
        FormGenerationSupport.validateNested(table(1, object, plain), FormType.OBJECT, true, null);
        FormGenerationSupport.validateNested(f.table, FormType.RECORD, true, null);
        FormGenerationSupport.validateNested(f.cube, FormType.LIST, true, null);
        FormGenerationSupport.validateNested(f.dimensionTable, FormType.CHOICE, true, null);
    }

    @Test
    public void tableKindsTheDesignerDoesNotOfferAreRefusedNamingTheCondition()
    {
        var object = com._1c.g5.v8.dt.metadata.mdclass.ExternalDataSourceTableDataType.OBJECT_DATA;
        var nonObject = com._1c.g5.v8.dt.metadata.mdclass.ExternalDataSourceTableDataType.NONOBJECT_DATA;
        var plain = com._1c.g5.v8.dt.metadata.mdclass.ExternalDataSourceTableType.TABLE;
        var expression = com._1c.g5.v8.dt.metadata.mdclass.ExternalDataSourceTableType.EXPRESSION;
        // No key field, composite key, NonobjectData: OBJECT and CHOICE name the condition and list RECORD, LIST.
        for (FormType type : new FormType[] {FormType.OBJECT, FormType.CHOICE})
        {
            rejected(() -> FormGenerationSupport.validateNested(table(0, object, plain), type, false, null),
                "exactly one key field (keyFields)", "RECORD, LIST"); //$NON-NLS-1$ //$NON-NLS-2$
            rejected(() -> FormGenerationSupport.validateNested(table(2, object, plain), type, false, null),
                "2 key field(s)", "RECORD, LIST"); //$NON-NLS-1$ //$NON-NLS-2$
            rejected(() -> FormGenerationSupport.validateNested(table(1, nonObject, plain), type, false, null),
                "NONOBJECT_DATA", "RECORD, LIST"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        // RECORD on a single-key object table names the object kinds that table takes instead.
        rejected(() -> FormGenerationSupport.validateNested(table(1, object, plain), FormType.RECORD, false, null),
            "not a single-key", "OBJECT, LIST, CHOICE"); //$NON-NLS-1$ //$NON-NLS-2$
        // RECORD on an Expression table names tableType.
        rejected(() -> FormGenerationSupport.validateNested(table(0, nonObject, expression), FormType.RECORD, false,
            null), "tableType Expression", "offers for this Table: LIST"); //$NON-NLS-1$ //$NON-NLS-2$
        // RECORD_SET never belongs to a Table.
        rejected(() -> FormGenerationSupport.validateNested(table(1, object, plain), FormType.RECORD_SET, false, null),
            "RECORD_SET", "OBJECT, LIST, CHOICE"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void kindsTheDesignerDoesNotOfferForCubeAndDimensionTableAreRefused()
    {
        ExternalDataSourceFixtures f = new ExternalDataSourceFixtures();
        rejected(() -> FormGenerationSupport.validateNested(f.cube, FormType.OBJECT, false, null),
            "OBJECT", "RECORD, RECORD_SET, LIST"); //$NON-NLS-1$ //$NON-NLS-2$
        rejected(() -> FormGenerationSupport.validateNested(f.cube, FormType.CHOICE, false, null),
            "CHOICE", "Cube"); //$NON-NLS-1$ //$NON-NLS-2$
        rejected(() -> FormGenerationSupport.validateNested(f.dimensionTable, FormType.RECORD, false, null),
            "RECORD", "OBJECT, LIST, CHOICE"); //$NON-NLS-1$ //$NON-NLS-2$
        rejected(() -> FormGenerationSupport.validateNested(f.dimensionTable, FormType.RECORD_SET, false, null),
            "RECORD_SET", "DimensionTable"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void defaultSlotAndObjectFieldsRules()
    {
        ExternalDataSourceFixtures f = new ExternalDataSourceFixtures();
        rejected(() -> FormGenerationSupport.validateNested(f.cube, FormType.RECORD_SET, true, null),
            "RECORD_SET", "setAsDefault=false"); //$NON-NLS-1$ //$NON-NLS-2$
        rejected(() -> FormGenerationSupport.validateNested(f.table, FormType.RECORD, false,
            Collections.emptyList()), "objectFields", "Omit objectFields"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void duplicateFormNameIsFoundOnTheNestedOwner()
    {
        ExternalDataSourceFixtures f = new ExternalDataSourceFixtures();
        f.table.getForms().add(ExternalDataSourceFixtures.named(MdClassFactory.eINSTANCE.createTableForm(), "Dup")); //$NON-NLS-1$
        f.cube.getForms().add(ExternalDataSourceFixtures.named(MdClassFactory.eINSTANCE.createCubeForm(), "Dup")); //$NON-NLS-1$
        f.dimensionTable.getForms().add(
            ExternalDataSourceFixtures.named(MdClassFactory.eINSTANCE.createDimensionTableForm(), "Dup")); //$NON-NLS-1$
        for (MdObject owner : new MdObject[] {f.table, f.cube, f.dimensionTable})
        {
            assertNotNull(FormObjectWriter.findOwnedForm(owner, "dup")); //$NON-NLS-1$
            assertNull(FormObjectWriter.findOwnedForm(owner, "Other")); //$NON-NLS-1$
        }
    }

    @Test
    public void guideDescribesTheNestedFormAddresses()
    {
        McpToolRegistry.getInstance().register(new CreateMetadataTool());
        String rendered = new GetToolGuideTool().execute(Map.of("toolName", "create_metadata")); //$NON-NLS-1$ //$NON-NLS-2$
        for (String text : new String[] {"ExternalDataSource.E.Table.T.Form.F", "Cube.C.Form.F", //$NON-NLS-1$ //$NON-NLS-2$
            "Cube.C.DimensionTable.DT.Form.F", "RECORD_SET"}) //$NON-NLS-1$ //$NON-NLS-2$
        {
            assertTrue(text, rendered.contains(text));
        }
        assertFalse(rendered.contains("no EDS Table/Cube/DimensionTable forms")); //$NON-NLS-1$
    }

    private static void rejected(Runnable action, String value, String remedy)
    {
        try
        {
            action.run();
            fail("Expected an actionable refusal"); //$NON-NLS-1$
        }
        catch (FormValidationException e)
        {
            assertTrue(e.json(), e.json().contains("\"success\":false")); //$NON-NLS-1$
            assertTrue(e.json(), e.json().contains(value));
            assertTrue(e.json(), e.json().contains(remedy));
        }
    }
}
