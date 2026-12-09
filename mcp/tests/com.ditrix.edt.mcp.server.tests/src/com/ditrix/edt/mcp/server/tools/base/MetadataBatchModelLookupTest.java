// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Before;
import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogAttribute;
import com._1c.g5.v8.dt.metadata.mdclass.CommonForm;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com.ditrix.edt.mcp.server.utils.MetadataScope;

/**
 * The batch's model lookup (#582): "absent" only when certain - the top object is missing, or every kind on the path
 * is in the containment grammar - otherwise "cannot tell" and the step decides. Russian and English tokens.
 */
public class MetadataBatchModelLookupTest
{
    private MetadataScope scope;

    @Before
    public void setUp()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        Catalog goods = MdClassFactory.eINSTANCE.createCatalog();
        goods.setName("Товары"); // Товары
        CatalogAttribute weight = MdClassFactory.eINSTANCE.createCatalogAttribute();
        weight.setName("Вес"); // Вес
        goods.getAttributes().add(weight);
        config.getCatalogs().add(goods);
        Catalog tree = MdClassFactory.eINSTANCE.createCatalog();
        tree.setName("Елка"); // Елка
        config.getCatalogs().add(tree);
        CommonForm form = MdClassFactory.eINSTANCE.createCommonForm();
        form.setName("F");
        config.getCommonForms().add(form);
        Subsystem subsystem = MdClassFactory.eINSTANCE.createSubsystem();
        subsystem.setName("S");
        config.getSubsystems().add(subsystem);
        scope = MetadataScope.ofConfiguration(config);
    }

    private Boolean has(String fqn)
    {
        return MetadataBatchRunner.modelHas(scope, fqn, false);
    }

    @Test
    public void presentObjectsAndMembersInEnglishAndRussian()
    {
        assertEquals(Boolean.TRUE, has("Catalog.Товары"));
        assertEquals(Boolean.TRUE, has("Catalog.Товары.Attribute.Вес"));
        assertEquals(Boolean.TRUE, has("Справочник."
            + "Товары.Реквизит.Вес"));
    }

    @Test
    public void absentOnlyWhenCertain()
    {
        assertEquals(Boolean.FALSE, has("Catalog.Missing"));
        assertEquals(Boolean.FALSE, has("Catalog.Missing.Attribute.X"));
        assertEquals(Boolean.FALSE, has("Catalog.Товары.Attribute.Missing"));
        assertEquals(Boolean.FALSE, has("Справочник."
            + "Товары.Реквизит.Missing"));
    }

    @Test
    public void addressesOutsideTheContainmentGrammarAreUnknown()
    {
        assertNull(has("Configuration"));
        assertNull(has("Configuration.MainSectionCommandInterface"));
        assertNull(has("Subsystem.S.CommandInterface"));
        assertNull(has("CommonForm.F.Attribute.X"));
        assertNull(has("Catalog.Товары.Form.ItemForm"));
        assertNull(has("Catalog.Товары.Predefined.Item"));
        assertNull(has("Catalog.Товары.Form.ItemForm.Attribute.X"));
    }

    @Test
    public void yoIsReadAsYeOnlyWhenTheStepNormalisesIt()
    {
        String yo = "Catalog.Ёлка"; // Ёлка
        assertEquals(Boolean.TRUE, MetadataBatchRunner.modelHas(scope, yo, true));
        assertEquals(Boolean.FALSE, MetadataBatchRunner.modelHas(scope, yo, false));
        assertEquals("the owner is found through yo, its missing member is certain",
            Boolean.FALSE, MetadataBatchRunner.modelHas(scope, yo + ".Attribute.X", true));
    }
}
