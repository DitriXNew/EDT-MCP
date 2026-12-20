/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.Template;

/**
 * The source lookup of an owned-template clone. The Configuration REFERENCES its top objects (no containment), so an
 * owner's {@code eContainer()} is null; these fixtures keep that shape by adding through the real collections.
 */
public class CloneTemplateSetTest
{
    private static final MdClassFactory FACTORY = MdClassFactory.eINSTANCE;

    /** An own template of a native owner (the base configuration's case). */
    @Test
    public void aTemplateOfANativeOwnerIsFound()
    {
        Configuration config = FACTORY.createConfiguration();
        Template template = template(config, "E2EBaseTpl", ObjectBelonging.NATIVE); //$NON-NLS-1$

        assertSame(template, CloneTemplateSet.sourceTemplate(config, "Catalog.Catalog.Template.E2EBaseTpl")); //$NON-NLS-1$
    }

    /** An own template added to an adopted owner of an extension, addressed with Russian tokens too. */
    @Test
    public void aTemplateOfAnAdoptedOwnerIsFoundInEitherLanguage()
    {
        Configuration config = FACTORY.createConfiguration();
        Template template = template(config, "tests_Probe", ObjectBelonging.ADOPTED); //$NON-NLS-1$

        assertSame(template, CloneTemplateSet.sourceTemplate(config, "Catalog.Catalog.Template.tests_Probe")); //$NON-NLS-1$
        assertSame(template, CloneTemplateSet.sourceTemplate(config,
            "\u0421\u043f\u0440\u0430\u0432\u043e\u0447\u043d\u0438\u043a.Catalog.\u041c\u0430\u043a\u0435\u0442.tests_Probe")); //$NON-NLS-1$
    }

    /** An adopted template is found by either language and is routed to the adoption, not refused. */
    @Test
    public void anAdoptedTemplateIsFoundInEitherLanguage()
    {
        Configuration config = FACTORY.createConfiguration();
        Template template = template(config, "Invoice", ObjectBelonging.ADOPTED); //$NON-NLS-1$
        template.setObjectBelonging(ObjectBelonging.ADOPTED);

        assertSame(template, CloneTemplateSet.sourceTemplate(config,
            "\u0421\u043f\u0440\u0430\u0432\u043e\u0447\u043d\u0438\u043a.Catalog.\u041c\u0430\u043a\u0435\u0442.Invoice")); //$NON-NLS-1$
        assertSame(template, CloneTemplateSet.sourceTemplate(config, "Catalog.Catalog.Template.Invoice")); //$NON-NLS-1$
        assertTrue(com.ditrix.edt.mcp.server.utils.ExtensionServices.isAdopted(template));
    }

    /** A missing template names the call that lists its owner's templates. */
    @Test
    public void aMissingTemplateNamesTheOwnerToList()
    {
        Configuration config = FACTORY.createConfiguration();
        template(config, "Other", ObjectBelonging.NATIVE); //$NON-NLS-1$

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
            () -> CloneTemplateSet.sourceTemplate(config, "Catalog.Catalog.Template.Missing")); //$NON-NLS-1$
        assertTrue(error.getMessage(),
            error.getMessage().contains("get_metadata_details on 'Catalog.Catalog'")); //$NON-NLS-1$
    }

    private static Template template(Configuration config, String name, ObjectBelonging belonging)
    {
        Catalog catalog = FACTORY.createCatalog();
        catalog.setName("Catalog"); //$NON-NLS-1$
        catalog.setObjectBelonging(belonging);
        config.getCatalogs().add(catalog);
        Template template = FACTORY.createTemplate();
        template.setName(name);
        catalog.getTemplates().add(template);
        return template;
    }
}
