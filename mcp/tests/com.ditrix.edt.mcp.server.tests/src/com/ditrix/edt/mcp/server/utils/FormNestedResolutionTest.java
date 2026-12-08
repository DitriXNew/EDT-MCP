/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.ExternalDataSourceFixtures.*;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.fail;

import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Table;

/** Resolving and locating forms of external data source Table / Cube / DimensionTable (#1149). */
public class FormNestedResolutionTest
{
    private static final String RU_FORM = "Форма"; //$NON-NLS-1$

    private static MdObject tableForm(ExternalDataSourceFixtures f, String name)
    {
        MdObject form = ExternalDataSourceFixtures.named(MdClassFactory.eINSTANCE.createTableForm(), name);
        f.table.getForms().add((com._1c.g5.v8.dt.metadata.mdclass.TableForm)form);
        return form;
    }

    @Test
    public void resolvesAFormOfEveryNestedOwner()
    {
        ExternalDataSourceFixtures f = new ExternalDataSourceFixtures();
        MdObject tf = tableForm(f, "TF"); //$NON-NLS-1$
        com._1c.g5.v8.dt.metadata.mdclass.CubeForm cf = ExternalDataSourceFixtures.named(
            MdClassFactory.eINSTANCE.createCubeForm(), "CF"); //$NON-NLS-1$
        f.cube.getForms().add(cf);
        com._1c.g5.v8.dt.metadata.mdclass.DimensionTableForm df = ExternalDataSourceFixtures.named(
            MdClassFactory.eINSTANCE.createDimensionTableForm(), "DF"); //$NON-NLS-1$
        f.dimensionTable.getForms().add(df);
        assertSame(tf, FormStructureReader.resolveMdForm(f.scope(), TABLE + ".forms.TF")); //$NON-NLS-1$
        assertSame(cf, FormStructureReader.resolveMdForm(f.scope(), CUBE + ".forms.cf")); //$NON-NLS-1$
        assertSame(df, FormStructureReader.resolveMdForm(f.scope(), DIMENSION_TABLE + ".forms.DF")); //$NON-NLS-1$
        // The same forms through the unique write address (the form hook of the node resolver).
        assertSame(tf, MetadataNodeResolver.resolveUniqueAddress(f.scope(), TABLE + ".Form.TF", false)); //$NON-NLS-1$
        assertSame(df, MetadataNodeResolver.resolveUniqueAddress(f.scope(), DIMENSION_TABLE + ".Forms.DF", false)); //$NON-NLS-1$
        // resolveAddress keeps its form branch top-level-only: its other callers are not reviewed for these.
        assertNull(MetadataNodeResolver.resolveAddress(f.scope(), TABLE + ".Form.TF", false)); //$NON-NLS-1$
        // Russian tokens, once normalized, address the same form.
        String ru = MetadataTypeUtils.normalizeFqn(RU_EDS + ".Eds." + RU_TABLE + ".T." + RU_FORM + ".TF"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertSame(tf, FormStructureReader.resolveMdForm(f.scope(), FormElementWriter.parseFormPath(ru)));
    }

    @Test
    public void unknownOwnersFormsAndOwnerKindsGiveNull()
    {
        ExternalDataSourceFixtures f = new ExternalDataSourceFixtures();
        tableForm(f, "TF"); //$NON-NLS-1$
        assertNull(FormStructureReader.resolveMdForm(f.scope(), TABLE + ".forms.Nope")); //$NON-NLS-1$
        assertNull(FormStructureReader.resolveMdForm(f.scope(), EDS + ".Table.Missing.forms.TF")); //$NON-NLS-1$
        assertNull(FormStructureReader.resolveMdForm(f.scope(), CUBE + ".DimensionTable.Missing.forms.TF")); //$NON-NLS-1$
        // A Field owner is not a form owner.
        assertNull(FormStructureReader.resolveMdForm(f.scope(), FIELD + ".forms.TF")); //$NON-NLS-1$
        assertNull(FormStructureReader.resolveMdForm(f.scope(), TABLE + ".Form.TF")); // not the forms path shape
    }

    @Test
    public void anAmbiguousOwnerThrowsAnIllegalArgumentExceptionTheToolsCatch()
    {
        ExternalDataSourceFixtures f = new ExternalDataSourceFixtures();
        Table second = ExternalDataSourceFixtures.named(MdClassFactory.eINSTANCE.createTable(), "t"); //$NON-NLS-1$
        f.eds.getTables().add(second);
        second.setParentDataSource(f.eds);
        try
        {
            FormStructureReader.resolveMdForm(f.scope(), TABLE + ".forms.TF"); //$NON-NLS-1$
            fail("two tables differing only in case must be ambiguous"); //$NON-NLS-1$
        }
        catch (IllegalArgumentException expected)
        {
            assertNotNull(expected.getMessage());
        }
    }

    @Test
    public void nestedFormFilePathsUseEnglishPluralDirectories()
    {
        String base = "src/ExternalDataSources/Eds/"; //$NON-NLS-1$
        assertEquals(base + "Tables/T/Forms/F/Form.form", //$NON-NLS-1$
            MetadataPathResolver.resolveFormFilePath(TABLE + ".forms.F")); //$NON-NLS-1$
        assertEquals(base + "Tables/T/Forms/F/Form.form", //$NON-NLS-1$
            MetadataPathResolver.resolveFormFilePath(TABLE + ".Form.F")); //$NON-NLS-1$
        assertEquals(base + "Cubes/C/Forms/F", MetadataPathResolver.resolveFormFolderPath(CUBE + ".forms.F")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(base + "Cubes/C/DimensionTables/DT/Forms/F/Module.bsl", //$NON-NLS-1$
            MetadataPathResolver.resolveFormModulePath(DIMENSION_TABLE + ".forms.F")); //$NON-NLS-1$
        String ru = MetadataTypeUtils.normalizeFqn(RU_EDS + ".Eds." + RU_CUBE + ".C." + RU_DIMENSION_TABLE //$NON-NLS-1$ //$NON-NLS-2$
            + ".DT." + RU_FORM + ".F"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(base + "Cubes/C/DimensionTables/DT/Forms/F/Form.form", //$NON-NLS-1$
            MetadataPathResolver.resolveFormFilePath(ru));
        assertNull(MetadataPathResolver.resolveFormFilePath(TABLE + ".Field.X")); //$NON-NLS-1$
        assertNull(MetadataPathResolver.resolveFormFilePath(TABLE + ".Form.F.Attribute.A")); //$NON-NLS-1$
        // Top-level paths are unchanged.
        assertEquals("src/Catalogs/Products/Forms/ItemForm/Form.form", //$NON-NLS-1$
            MetadataPathResolver.resolveFormFilePath("Catalog.Products.Forms.ItemForm")); //$NON-NLS-1$
        assertEquals("src/CommonForms/F/Form.form", MetadataPathResolver.resolveFormFilePath("CommonForm.F")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void ownerAddressesAreCanonicalFromTheModel()
    {
        ExternalDataSourceFixtures f = new ExternalDataSourceFixtures();
        assertEquals(TABLE, MetadataNodeResolver.addressOf(f.table));
        assertEquals(CUBE, MetadataNodeResolver.addressOf(f.cube));
        assertEquals(DIMENSION_TABLE, MetadataNodeResolver.addressOf(f.dimensionTable));
    }
}
