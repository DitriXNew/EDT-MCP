// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.metadata.adopt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.eclipse.emf.ecore.util.EcoreUtil;
import org.junit.Before;
import org.junit.Test;

import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.FormFactory;
import com._1c.g5.v8.dt.form.model.FormField;
import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogForm;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogPredefined;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogPredefinedItem;
import com._1c.g5.v8.dt.metadata.mdclass.CommonTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.FormType;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.moxel.MoxelFactory;
import com._1c.g5.v8.dt.moxel.SpreadsheetDocument;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;

/** What an address names for an update, in both languages, and how the staleness of its copy is read. */
public class AdoptedUpdateTest
{
    /** "Справочник" (Catalog). */
    private static final String RU_CATALOG = "\u0421\u043f\u0440\u0430\u0432\u043e\u0447\u043d\u0438\u043a"; //$NON-NLS-1$
    /** "Форма" (Form). */
    private static final String RU_FORM = "\u0424\u043e\u0440\u043c\u0430"; //$NON-NLS-1$
    /** "Товары" - a catalog with a Russian Name. */
    private static final String RU_GOODS = "\u0422\u043e\u0432\u0430\u0440\u044b"; //$NON-NLS-1$
    /** "ФормаЭлемента" - a form with a Russian Name. */
    private static final String RU_ITEM_FORM = "\u0424\u043e\u0440\u043c\u0430\u042d\u043b\u0435\u043c\u0435\u043d\u0442\u0430"; //$NON-NLS-1$

    private Configuration config;
    private Catalog goods;
    private CatalogForm itemForm;
    private Form itemFormContent;
    private CatalogForm ordinaryForm;
    private Catalog russianGoods;
    private CatalogForm russianForm;
    private CatalogPredefinedItem main;
    private CommonTemplate template;

    @Before
    public void setUpModel()
    {
        MdClassFactory md = MdClassFactory.eINSTANCE;
        config = md.createConfiguration();
        config.setName("Cfg"); //$NON-NLS-1$
        goods = md.createCatalog();
        goods.setName("Goods"); //$NON-NLS-1$
        itemForm = managedForm("ItemForm"); //$NON-NLS-1$
        itemFormContent = (Form)itemForm.getForm();
        goods.getForms().add(itemForm);
        ordinaryForm = md.createCatalogForm();
        ordinaryForm.setName("OldForm"); //$NON-NLS-1$
        ordinaryForm.setFormType(FormType.ORDINARY);
        goods.getForms().add(ordinaryForm);
        CatalogPredefined predefined = md.createCatalogPredefined();
        main = md.createCatalogPredefinedItem();
        main.setName("Main"); //$NON-NLS-1$
        predefined.getItems().add(main);
        goods.setPredefined(predefined);
        config.getCatalogs().add(goods);

        russianGoods = md.createCatalog();
        russianGoods.setName(RU_GOODS);
        russianForm = managedForm(RU_ITEM_FORM);
        russianGoods.getForms().add(russianForm);
        config.getCatalogs().add(russianGoods);

        template = md.createCommonTemplate();
        template.setName("Layout"); //$NON-NLS-1$
        template.setTemplate(MoxelFactory.eINSTANCE.createSpreadsheetDocument());
        config.getCommonTemplates().add(template);
    }

    // ==================== the subject ====================

    @Test
    public void testAManagedFormIsUpdatedThroughItsContent()
    {
        AdoptedUpdate.Subject subject = subject("Catalog.Goods.Form.ItemForm"); //$NON-NLS-1$

        assertEquals("form", subject.kind()); //$NON-NLS-1$
        assertSame(itemForm, subject.adoptable());
        assertSame(itemFormContent, subject.updatable());
    }

    @Test
    public void testRussianTypeTokensAndNamesAddressTheSameForm()
    {
        assertSame(itemForm, subject(RU_CATALOG + ".Goods." + RU_FORM + ".ItemForm").adoptable()); //$NON-NLS-1$ //$NON-NLS-2$
        AdoptedUpdate.Subject russian = subject("Catalog." + RU_GOODS + ".Form." + RU_ITEM_FORM); //$NON-NLS-1$ //$NON-NLS-2$
        assertSame(russianForm, russian.adoptable());
        assertSame(russianForm.getForm(), russian.updatable());
        assertSame(russianForm, subject(RU_CATALOG + "." + RU_GOODS + "." + RU_FORM + "." + RU_ITEM_FORM) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .adoptable());
    }

    @Test
    public void testAnOrdinaryFormHasNothingToUpdate()
    {
        AdoptedUpdate.Subject subject = subject("Catalog.Goods.Form.OldForm"); //$NON-NLS-1$

        assertEquals("ordinary form", subject.kind()); //$NON-NLS-1$
        assertNull(subject.updatable());
        String text = AdoptedUpdate.notUpdatableText("Catalog.Goods.Form.OldForm", subject); //$NON-NLS-1$
        assertTrue(text, text.contains("it is an ordinary form")); //$NON-NLS-1$
        assertTrue(text, text.contains(AdoptedUpdate.UPDATABLE_KINDS));
    }

    @Test
    public void testPredefinedTemplateAndTopObjectSubjects()
    {
        assertSame(main, subject("Catalog.Goods.Predefined.Main").updatable()); //$NON-NLS-1$
        assertSame(main, subject(RU_CATALOG + ".Goods.Predefined.Main").updatable()); //$NON-NLS-1$
        assertEquals("predefined item", subject("Catalog.Goods.Predefined.Main").kind()); //$NON-NLS-1$ //$NON-NLS-2$
        assertSame(template, subject("CommonTemplate.Layout").updatable()); //$NON-NLS-1$
        assertEquals("template", subject("CommonTemplate.Layout").kind()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Catalog", subject("Catalog.Goods").kind()); //$NON-NLS-1$ //$NON-NLS-2$
        String text = AdoptedUpdate.notUpdatableText("Catalog.Goods", subject("Catalog.Goods")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(text, text.contains("EDT has no updater for an adopted Catalog")); //$NON-NLS-1$
    }

    @Test
    public void testAMissingAddressNamesNothing()
    {
        assertNull(subject("Catalog.Goods.Form.Missing")); //$NON-NLS-1$
        assertNull(subject("Catalog.Goods.Predefined.Missing")); //$NON-NLS-1$
        assertNull(subject("Catalog.Missing")); //$NON-NLS-1$
    }

    // ==================== the staleness ====================

    @Test
    public void testAFormWhoseBaseCopyMatchesItsSourceIsUpToDate()
    {
        CatalogForm adopted = adoptedCopy();

        AdoptedUpdate.Staleness staleness = AdoptedUpdate.staleness(subject("Catalog.Goods.Form.ItemForm"), adopted); //$NON-NLS-1$

        assertEquals(AdoptedUpdate.UP_TO_DATE, staleness.state());
        assertEquals(List.of(), staleness.differences());
    }

    @Test
    public void testAFormWhoseSourceChangedIsBehind()
    {
        CatalogForm adopted = adoptedCopy();
        FormField added = FormFactory.eINSTANCE.createFormField();
        added.setName("Comment"); //$NON-NLS-1$
        itemFormContent.getItems().add(added);

        AdoptedUpdate.Staleness staleness = AdoptedUpdate.staleness(subject("Catalog.Goods.Form.ItemForm"), adopted); //$NON-NLS-1$

        assertEquals(AdoptedUpdate.BEHIND, staleness.state());
        assertEquals(1, staleness.differences().size());
        assertEquals("items[Comment]", staleness.differences().get(0).path()); //$NON-NLS-1$
        assertEquals(SnapshotDiff.ADDED, staleness.differences().get(0).change());
    }

    @Test
    public void testAFormWithoutABaseCopyIsNotTracked()
    {
        CatalogForm adopted = adoptedCopy();
        ((Form)adopted.getForm()).setBaseForm(null);

        AdoptedUpdate.Staleness staleness = AdoptedUpdate.staleness(subject("Catalog.Goods.Form.ItemForm"), adopted); //$NON-NLS-1$

        assertEquals(AdoptedUpdate.NOT_TRACKED, staleness.state());
    }

    @Test
    public void testASpreadsheetTemplateComparesWithItsBaseSheet()
    {
        CommonTemplate adopted = EcoreUtil.copy(template);
        SpreadsheetDocument base = EcoreUtil.copy((SpreadsheetDocument)template.getTemplate());
        ((SpreadsheetDocument)adopted.getTemplate()).setBaseSheet(base);

        AdoptedUpdate.Subject subject = subject("CommonTemplate.Layout"); //$NON-NLS-1$
        assertEquals(AdoptedUpdate.UP_TO_DATE, AdoptedUpdate.staleness(subject, adopted).state());

        ((SpreadsheetDocument)adopted.getTemplate()).setBaseSheet(null);
        assertEquals(AdoptedUpdate.NOT_TRACKED, AdoptedUpdate.staleness(subject, adopted).state());
    }

    @Test
    public void testAPredefinedItemIsNotTracked()
    {
        AdoptedUpdate.Subject subject = subject("Catalog.Goods.Predefined.Main"); //$NON-NLS-1$

        assertEquals(AdoptedUpdate.NOT_TRACKED, AdoptedUpdate.staleness(subject, EcoreUtil.copy(main)).state());
    }

    // ==================== the action ====================

    @Test
    public void testTheActionDefaultsToAdoptAndRefusesAnUnknownValue()
    {
        assertEquals("adopt", AdoptedUpdate.action(null)); //$NON-NLS-1$
        assertEquals("adopt", AdoptedUpdate.action(" ")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(AdoptedUpdate.STATUS, AdoptedUpdate.action("Status")); //$NON-NLS-1$
        assertEquals(AdoptedUpdate.UPDATE, AdoptedUpdate.action("update")); //$NON-NLS-1$
        assertNull(AdoptedUpdate.action("refresh")); //$NON-NLS-1$
    }

    private AdoptedUpdate.Subject subject(String fqn)
    {
        return AdoptedUpdate.subject(MetadataScope.ofConfiguration(config), MetadataTypeUtils.normalizeFqn(fqn));
    }

    /** The extension's copy of ItemForm right after its adoption: its content and its base copy match the source. */
    private CatalogForm adoptedCopy()
    {
        CatalogForm adopted = MdClassFactory.eINSTANCE.createCatalogForm();
        adopted.setName("ItemForm"); //$NON-NLS-1$
        adopted.setFormType(FormType.MANAGED);
        Form content = EcoreUtil.copy(itemFormContent);
        content.setBaseForm(EcoreUtil.copy(itemFormContent));
        adopted.setForm(content);
        return adopted;
    }

    private static CatalogForm managedForm(String name)
    {
        CatalogForm form = MdClassFactory.eINSTANCE.createCatalogForm();
        form.setName(name);
        form.setFormType(FormType.MANAGED);
        Form content = FormFactory.eINSTANCE.createForm();
        FormField code = FormFactory.eINSTANCE.createFormField();
        code.setName("Code"); //$NON-NLS-1$
        content.getItems().add(code);
        form.setForm(content);
        return form;
    }
}
