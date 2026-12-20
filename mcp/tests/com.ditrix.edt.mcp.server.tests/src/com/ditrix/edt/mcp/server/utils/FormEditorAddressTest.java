/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogForm;
import com._1c.g5.v8.dt.metadata.mdclass.CommonForm;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.DataProcessorForm;
import com._1c.g5.v8.dt.metadata.mdclass.ExternalDataProcessor;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;

/**
 * How the form tools address a form ({@link FormEditorAddress}): the FQN is parsed with bilingual type and
 * kind tokens, resolved by programmatic Name in the project's own scope, and answered as the canonical
 * English FQN built from the model.
 */
public class FormEditorAddressTest
{
    private static final MdClassFactory FACTORY = MdClassFactory.eINSTANCE;

    /** Справочник */
    private static final String RU_CATALOG = "\u0421\u043f\u0440\u0430\u0432\u043e\u0447\u043d\u0438\u043a"; //$NON-NLS-1$
    /** Форма */
    private static final String RU_FORM = "\u0424\u043e\u0440\u043c\u0430"; //$NON-NLS-1$
    /** ОбщаяФорма */
    private static final String RU_COMMON_FORM = "\u041e\u0431\u0449\u0430\u044f\u0424\u043e\u0440\u043c\u0430"; //$NON-NLS-1$
    /** ВнешняяОбработка */
    private static final String RU_EXTERNAL_PROCESSOR =
        "\u0412\u043d\u0435\u0448\u043d\u044f\u044f\u041e\u0431\u0440\u0430\u0431\u043e\u0442\u043a\u0430"; //$NON-NLS-1$
    /** Товары */
    private static final String GOODS = "\u0422\u043e\u0432\u0430\u0440\u044b"; //$NON-NLS-1$
    /** ФормаЭлемента */
    private static final String ITEM_FORM = "\u0424\u043e\u0440\u043c\u0430\u042d\u043b\u0435\u043c\u0435\u043d\u0442\u0430"; //$NON-NLS-1$

    private static Catalog catalog(Configuration config, String name, String formName)
    {
        Catalog catalog = FACTORY.createCatalog();
        catalog.setName(name);
        CatalogForm form = FACTORY.createCatalogForm();
        form.setName(formName);
        catalog.getForms().add(form);
        config.getCatalogs().add(catalog);
        return catalog;
    }

    private static MdObject resolve(MetadataScope scope, String fqn)
    {
        String formPath = FormEditorAddress.formPathOf(fqn);
        return formPath == null ? null : FormStructureReader.resolveMdForm(scope, formPath);
    }

    @Test
    public void testAnOwnedFormResolvesFromEnglishAndRussianTokensWithCyrillicNames()
    {
        Configuration config = FACTORY.createConfiguration();
        MdObject form = catalog(config, GOODS, ITEM_FORM).getForms().get(0);
        MetadataScope scope = MetadataScope.ofConfiguration(config);

        assertSame(form, resolve(scope, "Catalog." + GOODS + ".Form." + ITEM_FORM)); //$NON-NLS-1$ //$NON-NLS-2$
        assertSame(form, resolve(scope, RU_CATALOG + "." + GOODS + "." + RU_FORM + "." + ITEM_FORM)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertSame("the plural forms token is accepted too", form, //$NON-NLS-1$
            resolve(scope, "Catalog." + GOODS + ".Forms." + ITEM_FORM)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("the answer is canonical English with the model's Names", //$NON-NLS-1$
            "Catalog." + GOODS + ".Form." + ITEM_FORM, MetadataNodeResolver.addressOf(form)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testACommonFormResolvesInBothLanguages()
    {
        Configuration config = FACTORY.createConfiguration();
        CommonForm common = FACTORY.createCommonForm();
        common.setName(ITEM_FORM);
        config.getCommonForms().add(common);
        MetadataScope scope = MetadataScope.ofConfiguration(config);

        assertSame(common, resolve(scope, "CommonForm." + ITEM_FORM)); //$NON-NLS-1$
        assertSame(common, resolve(scope, RU_COMMON_FORM + "." + ITEM_FORM)); //$NON-NLS-1$
        assertEquals("CommonForm." + ITEM_FORM, MetadataNodeResolver.addressOf(common)); //$NON-NLS-1$
    }

    @Test
    public void testAFormIsMatchedByItsNameNotBySomethingElse()
    {
        Configuration config = FACTORY.createConfiguration();
        catalog(config, "Products", "ItemForm"); //$NON-NLS-1$ //$NON-NLS-2$
        MetadataScope scope = MetadataScope.ofConfiguration(config);

        assertNull(resolve(scope, "Catalog.Products.Form.ListForm")); //$NON-NLS-1$
        assertNull(resolve(scope, "Catalog.Goods.Form.ItemForm")); //$NON-NLS-1$
        assertNull(resolve(scope, "Document.Products.Form.ItemForm")); //$NON-NLS-1$
    }

    @Test
    public void testAnExtensionResolvesItsOwnAdoptedForm()
    {
        Configuration base = FACTORY.createConfiguration();
        MdObject baseForm = catalog(base, GOODS, ITEM_FORM).getForms().get(0);
        Configuration extension = FACTORY.createConfiguration();
        MdObject adoptedForm = catalog(extension, GOODS, ITEM_FORM).getForms().get(0);

        MdObject resolved = resolve(MetadataScope.ofConfiguration(extension),
            RU_CATALOG + "." + GOODS + "." + RU_FORM + "." + ITEM_FORM); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertSame(adoptedForm, resolved);
        assertNotSame(baseForm, resolved);
    }

    @Test
    public void testAnExternalProcessorFormResolvesInItsProject()
    {
        ExternalDataProcessor processor = FACTORY.createExternalDataProcessor();
        processor.setName("ExtProc"); //$NON-NLS-1$
        DataProcessorForm form = FACTORY.createDataProcessorForm();
        form.setName(ITEM_FORM);
        processor.getForms().add(form);
        MetadataScope scope = MetadataScopeTestFixtures.externalObjects(processor);

        assertSame(form, resolve(scope, "ExternalDataProcessor.ExtProc.Form." + ITEM_FORM)); //$NON-NLS-1$
        assertSame(form, resolve(scope, RU_EXTERNAL_PROCESSOR + ".ExtProc." + RU_FORM + "." + ITEM_FORM)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("ExternalDataProcessor.ExtProc.Form." + ITEM_FORM, MetadataNodeResolver.addressOf(form)); //$NON-NLS-1$
    }

    @Test
    public void testOnlyAFormShapeParses()
    {
        assertNull(FormEditorAddress.formPathOf(null));
        assertNull(FormEditorAddress.formPathOf("Catalog.Products")); //$NON-NLS-1$
        assertNull(FormEditorAddress.formPathOf("Catalog.Products.Attribute.Price")); //$NON-NLS-1$
        assertNull(FormEditorAddress.formPathOf("Catalog.Products.Form.ItemForm.Attribute.A")); //$NON-NLS-1$
        assertEquals("CommonForm.F", FormEditorAddress.formPathOf("  CommonForm.F ")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testRefusalsBeforeTheLookupNameTheFormAndNoFile()
    {
        FormEditorAddress notAForm = FormEditorAddress.resolve("P", "Catalog.Products", "screenshot"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse(notAForm.ok());
        assertTrue(notAForm.error(), notAForm.error().startsWith("'Catalog.Products' is not a form FQN")); //$NON-NLS-1$
        assertTrue(notAForm.errorJson(), notAForm.errorJson().contains("is not a form FQN")); //$NON-NLS-1$

        FormEditorAddress nested = FormEditorAddress.resolve("P", "ExternalDataSource.E.Table.T.Form.F", "screenshot"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse(nested.ok());
        assertTrue(nested.error(), nested.error().contains("not supported by the screenshot")); //$NON-NLS-1$
        for (String text : new String[] { notAForm.error(), nested.error() })
        {
            assertFalse("no answer names a file: " + text, text.contains(".form") || text.contains("src/")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
    }

    @Test
    public void testTheTextOfAReadyErrorIsKeptForNonJsonAnswers()
    {
        assertEquals("Project not found: X", //$NON-NLS-1$
            FormEditorAddress.errorTextOf("{\"success\":false,\"error\":\"Project not found: X\"}")); //$NON-NLS-1$
        assertEquals("not json", FormEditorAddress.errorTextOf("not json")); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
