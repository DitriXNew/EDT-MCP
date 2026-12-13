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

import com.ditrix.edt.mcp.server.tools.metadata.details.FormDetails;
import java.util.List;

import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.metadata.write.FormModificationRoute;
import com.ditrix.edt.mcp.server.tools.metadata.write.FormModuleLocation;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Table;
import com._1c.g5.v8.dt.metadata.mdclass.TableForm;
import com.ditrix.edt.mcp.server.utils.ExternalDataSourceFixtures;
import com.ditrix.edt.mcp.server.utils.ReferencedTopObjects;

/** The tool entry points of forms of external data source Table / Cube / DimensionTable (#1149). */
public class EdsNestedFormToolsTest
{
    private static TableForm form(ExternalDataSourceFixtures f, String name)
    {
        TableForm form = ExternalDataSourceFixtures.named(MdClassFactory.eINSTANCE.createTableForm(), name);
        f.table.getForms().add(form);
        return form;
    }

    @Test
    public void notFoundReasonNamesTheNestedOwnerAndKeepsTheOldTexts()
    {
        String nested = FormDetails.formRootNotFoundReason(TABLE + ".forms.F"); //$NON-NLS-1$
        assertTrue(nested, nested.startsWith("Form 'F' not found on owner '" + TABLE + "'.")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(nested, FormModificationRoute.formRootNotFoundError(TABLE + ".forms.F") //$NON-NLS-1$
            .replaceAll("^\\{\"success\":false,\"error\":\"|\"\\}$", "")); //$NON-NLS-1$ //$NON-NLS-2$
        // Top-level and common texts are byte-identical to what they were.
        assertEquals("Form 'F' not found on owner 'Catalog.X'. Use get_metadata_details on 'Catalog.X' to list " //$NON-NLS-1$
            + "its forms, or get_metadata_objects to verify the owner FQN.", //$NON-NLS-1$
            FormDetails.formRootNotFoundReason("Catalog.X.forms.F")); //$NON-NLS-1$
        assertEquals("Common form 'F' not found. Use get_metadata_objects to list available CommonForm FQNs.", //$NON-NLS-1$
            FormDetails.formRootNotFoundReason("CommonForm.F")); //$NON-NLS-1$
    }

    @Test
    public void assignableViewResolvesTheNestedFormRoot()
    {
        ExternalDataSourceFixtures f = new ExternalDataSourceFixtures();
        TableForm tf = form(f, "TF"); //$NON-NLS-1$
        assertSame(tf, FormDetails.resolveFormRootForAssignable(f.scope(), TABLE + ".Form.TF")); //$NON-NLS-1$
        assertNull(FormDetails.resolveFormRootForAssignable(f.scope(), TABLE + ".Form.Nope")); //$NON-NLS-1$
    }

    @Test
    public void ambiguousOwnerIsAnIllegalArgumentExceptionTheToolsTurnIntoAnError()
    {
        ExternalDataSourceFixtures f = new ExternalDataSourceFixtures();
        Table second = ExternalDataSourceFixtures.named(MdClassFactory.eINSTANCE.createTable(), "t"); //$NON-NLS-1$
        f.eds.getTables().add(second);
        try
        {
            FormDetails.resolveFormRootForAssignable(f.scope(), TABLE + ".Form.TF"); //$NON-NLS-1$
            fail("ambiguous owner must not resolve silently"); //$NON-NLS-1$
        }
        catch (IllegalArgumentException expected)
        {
            assertNotNull(expected.getMessage());
        }
    }

    @Test
    public void nestedFormRootIsDispatchedToTheFormBranch()
    {
        assertTrue(FormModificationRoute.shouldDispatchFormRoot(TABLE + ".forms.F", null, List.of())); //$NON-NLS-1$
        assertTrue(FormModificationRoute.shouldDispatchFormRoot(DIMENSION_TABLE + ".forms.F", null, List.of())); //$NON-NLS-1$
        assertFalse(FormModificationRoute.shouldDispatchFormRoot(TABLE + ".Field.F", null, List.of())); //$NON-NLS-1$
    }

    @Test
    public void formModulePathAndOwnerAddressComeFromTheModel()
    {
        ExternalDataSourceFixtures f = new ExternalDataSourceFixtures();
        MdObject tf = form(f, "TF"); //$NON-NLS-1$
        // The caller typed another case: the path is built from the model's names.
        String typed = TABLE.toLowerCase() + ".forms.tf"; //$NON-NLS-1$
        assertEquals("src/ExternalDataSources/Eds/Tables/T/Forms/TF/Module.bsl", //$NON-NLS-1$
            FormModuleLocation.formModulePath(typed, tf));
        assertEquals("ExternalDataSource.Eds", FormModuleLocation.formOwnerAddress(typed, tf)); //$NON-NLS-1$
        com._1c.g5.v8.dt.metadata.mdclass.DimensionTableForm df = ExternalDataSourceFixtures.named(
            MdClassFactory.eINSTANCE.createDimensionTableForm(), "DF"); //$NON-NLS-1$
        f.dimensionTable.getForms().add(df);
        assertEquals("src/ExternalDataSources/Eds/Cubes/C/DimensionTables/DT/Forms/DF/Module.bsl", //$NON-NLS-1$
            FormModuleLocation.formModulePath(DIMENSION_TABLE + ".forms.DF", df)); //$NON-NLS-1$
        // Top-level forms keep their module path.
        assertEquals("src/CommonForms/F/Module.bsl", //$NON-NLS-1$
            FormModuleLocation.formModulePath("CommonForm.F", ExternalDataSourceFixtures.named( //$NON-NLS-1$
                MdClassFactory.eINSTANCE.createTableForm(), "F"))); //$NON-NLS-1$
    }

    @Test
    public void renameStillRefusesNestedFormsBeforeAnyRouting()
    {
        for (String fqn : new String[] {TABLE + ".Form.F", TABLE + ".Form.F.Attribute.A", //$NON-NLS-1$ //$NON-NLS-2$
            DIMENSION_TABLE + ".Form.F.Command.C"}) //$NON-NLS-1$
        {
            assertNotNull(fqn, ReferencedTopObjects.memberOperationRefusal("rename_metadata_object", fqn)); //$NON-NLS-1$
        }
    }
}
