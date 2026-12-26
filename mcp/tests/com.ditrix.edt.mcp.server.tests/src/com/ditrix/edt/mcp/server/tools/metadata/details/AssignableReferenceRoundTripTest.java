// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.metadata.details;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.BasicForm;
import com._1c.g5.v8.dt.metadata.mdclass.BasicTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceLookupPreparation;
import com.ditrix.edt.mcp.server.utils.MetadataReferencePreparation;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataScopeTestFixtures;
import com.google.gson.JsonParser;

/** The Current value of a reference property names the same object when modify_metadata reads it back. */
public class AssignableReferenceRoundTripTest
{
    private final MdClassFactory factory = MdClassFactory.eINSTANCE;
    private final Configuration config = factory.createConfiguration();
    private final MetadataScope scope = MetadataScope.ofConfiguration(config);

    private static <T extends MdObject> T named(T object, String name)
    {
        object.setName(name);
        return object;
    }

    private Catalog catalogWithForm(String name)
    {
        var catalog = named(factory.createCatalog(), name);
        catalog.getForms().add(named(factory.createCatalogForm(), "ItemForm"));
        config.getCatalogs().add(catalog);
        return catalog;
    }

    private static String current(MdObject holder, String property)
    {
        String text = AssignableProperties.formatAssignable("Holder", holder);
        String row = text.lines().filter(line -> line.startsWith("| " + property + " |")).findFirst().orElseThrow();
        return row.split(" \\| ", -1)[2];
    }

    /** The printed value and its Russian spelling both lead the write path to {@code target}. */
    private static void assertRoundTrip(MetadataScope scope, MdObject holder, String property, MdObject target,
        String english, String russian)
    {
        String printed = current(holder, property);
        assertEquals(property, english, printed);
        assertResolves(scope, holder, property, target, printed);
        assertResolves(scope, holder, property, target, russian);
    }

    private static void assertResolves(MetadataScope scope, MdObject holder, String property, MdObject target,
        String address)
    {
        var info = MetadataPropertyIntrospector.findFeature(holder, property);
        assertSame(address, target,
            MetadataReferenceLookupPreparation.resolveReferenceTarget(scope, holder, address, info.feature));
        if (target instanceof BasicForm || target instanceof BasicTemplate)
        {
            var changes = new ArrayList<MetadataPropertyApplier.PreparedChange>();
            assertNull(address, MetadataReferencePreparation.prepareReferenceWith(null, scope, holder, property,
                address, info, changes));
            assertEquals(address, 1, changes.size());
        }
    }

    @Test
    public void ownedFormIsPrintedByItsOwnerAddress()
    {
        var catalog = catalogWithForm("Товары");
        catalog.setDefaultObjectForm(catalog.getForms().get(0));
        assertRoundTrip(scope, catalog, "defaultObjectForm", catalog.getForms().get(0),
            "Catalog.Товары.Form.ItemForm", "Справочник.Товары.Форма.ItemForm");
    }

    @Test
    public void formOfAnotherObjectIsNotMistakenForAnOwnNamesake()
    {
        var other = catalogWithForm("Partners");
        var catalog = catalogWithForm("Goods");
        var attribute = named(factory.createCatalogAttribute(), "Partner");
        catalog.getAttributes().add(attribute);
        attribute.setChoiceForm(other.getForms().get(0));
        assertRoundTrip(scope, attribute, "choiceForm", other.getForms().get(0),
            "Catalog.Partners.Form.ItemForm", "Справочник.Partners.Форма.ItemForm");

        var report = named(factory.createReport(), "Sales");
        report.getForms().add(named(factory.createReportForm(), "ItemForm"));
        config.getReports().add(report);
        report.setDefaultForm(other.getForms().get(0));
        assertRoundTrip(scope, report, "defaultForm", other.getForms().get(0),
            "Catalog.Partners.Form.ItemForm", "Справочник.Partners.Форма.ItemForm");
    }

    @Test
    public void commonFormAndTemplateKeepTheirAddresses()
    {
        var form = named(factory.createCommonForm(), "Setup");
        config.getCommonForms().add(form);
        var constant = named(factory.createConstant(), "Mode");
        config.getConstants().add(constant);
        constant.setDefaultForm(form);
        assertRoundTrip(scope, constant, "defaultForm", form, "CommonForm.Setup", "ОбщаяФорма.Setup");

        var report = named(factory.createReport(), "Sales");
        config.getReports().add(report);
        var template = named(factory.createTemplate(), "Main");
        report.getTemplates().add(template);
        report.setMainDataCompositionSchema(template);
        assertRoundTrip(scope, report, "mainDataCompositionSchema", template,
            "Report.Sales.Template.Main", "Отчет.Sales.Макет.Main");
    }

    @Test
    public void formOfAnExternalReportCarriesItsRoot()
    {
        var report = named(factory.createExternalReport(), "Stock");
        var form = named(factory.createReportForm(), "ReportForm");
        report.getForms().add(form);
        report.setDefaultForm(form);
        assertRoundTrip(MetadataScopeTestFixtures.externalObjects(report), report, "defaultForm", form,
            "ExternalReport.Stock.Form.ReportForm", "ВнешнийОтчет.Stock.Форма.ReportForm");
    }

    @Test
    public void templateOfAnExternalReportCarriesItsRoot()
    {
        var report = named(factory.createExternalReport(), "Stock");
        var template = named(factory.createTemplate(), "Main");
        report.getTemplates().add(template);
        report.setMainDataCompositionSchema(template);
        assertRoundTrip(MetadataScopeTestFixtures.externalObjects(report), report,
            "mainDataCompositionSchema", template, "ExternalReport.Stock.Template.Main",
            "ВнешнийОтчет.Stock.Макет.Main");
    }

    @Test
    public void formOfAnExternalDataSourceCubeCarriesTheWholeChain()
    {
        var source = named(factory.createExternalDataSource(), "Olap");
        config.getExternalDataSources().add(source);
        var cube = named(factory.createCube(), "Sales");
        source.getCubes().add(cube);
        cube.setParentDataSource(source);
        var form = named(factory.createCubeForm(), "ListForm");
        cube.getForms().add(form);
        cube.setDefaultListForm(form);
        assertRoundTrip(scope, cube, "defaultListForm", form, "ExternalDataSource.Olap.Cube.Sales.Form.ListForm",
            "ВнешнийИсточникДанных.Olap.Куб.Sales.Форма.ListForm");
    }

    @Test
    public void listsOfMembersAndNestedSubsystemsResolveBack()
    {
        var catalog = catalogWithForm("Goods");
        var attribute = named(factory.createCatalogAttribute(), "Weight");
        catalog.getAttributes().add(attribute);
        var command = named(factory.createCatalogCommand(), "Print");
        catalog.getCommands().add(command);
        var parent = named(factory.createSubsystem(), "Sales");
        config.getSubsystems().add(parent);
        var child = named(factory.createSubsystem(), "Orders");
        parent.getSubsystems().add(child);
        child.setParentSubsystem(parent);
        var option = named(factory.createFunctionalOption(), "Extras");
        MdObject[] targets = { catalog, attribute, command, child };
        option.getContent().addAll(List.of(targets));

        String printed = current(option, "content");
        assertEquals("[\"Catalog.Goods\",\"Catalog.Goods.Attribute.Weight\",\"Catalog.Goods.Command.Print\","
            + "\"Subsystem.Sales.Subsystem.Orders\"]", printed);
        String[] russian = { "Справочник.Goods", "Справочник.Goods.Реквизит.Weight",
            "Справочник.Goods.Команда.Print", "Подсистема.Sales.Подсистема.Orders" };
        var addresses = JsonParser.parseString(printed).getAsJsonArray();
        for (int i = 0; i < targets.length; i++)
        {
            assertResolves(scope, option, "content", targets[i], addresses.get(i).getAsString());
            assertResolves(scope, option, "content", targets[i], russian[i]);
        }
    }

    @Test
    public void anUnnamedFormGetsNoInventedAddress()
    {
        var catalog = named(factory.createCatalog(), "Goods");
        var form = factory.createCatalogForm();
        catalog.getForms().add(form);
        catalog.setDefaultObjectForm(form);
        assertEquals("", current(catalog, "defaultObjectForm"));
    }
}
