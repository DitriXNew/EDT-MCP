/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.junit.Test;

import com._1c.g5.v8.dt.form.model.FormFactory;
import com._1c.g5.v8.dt.metadata.mdclass.CompatibilityMode;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.ScriptVariant;

public class MetadataCloneNamesTest
{
    private static final PrefixRename RENAME = new PrefixRename("Old_", "New_");

    private static EObject named(EClass type, String name)
    {
        EObject object = EcoreUtil.create(type);
        object.eSet(type.getEStructuralFeature("name"), name);
        return object;
    }

    @SuppressWarnings("unchecked")
    private static List<EObject> list(EObject owner, String feature)
    {
        return (List<EObject>)owner.eGet(owner.eClass().getEStructuralFeature(feature));
    }

    private static void add(EObject owner, String feature, String name)
    {
        EReference ref = (EReference)owner.eClass().getEStructuralFeature(feature);
        list(owner, feature).add(named(ref.getEReferenceType(), name));
    }

    private static void refused(EObject root)
    {
        var failure = assertThrows(MetadataClonePlan.Refusal.class,
            () -> MetadataCloneNames.check("Source", root, RENAME));
        assertTrue(failure.getMessage(), failure.getMessage().contains("Old_"));
        assertTrue(failure.getMessage(), failure.getMessage().contains("toPrefix"));
    }

    /** Every persisted named collection on every supported root, including forms/commands/templates/enum values. */
    @Test
    public void everyKindUsesCaseInsensitiveCollectionScopes()
    {
        Set<String> tested = new TreeSet<>();
        for (String kind : MetadataClonePlan.SUPPORTED)
        {
            EClass type = (EClass)MdClassPackage.eINSTANCE.getEClassifier(kind);
            for (EReference ref : type.getEAllContainments())
            {
                EClass child = ref.getEReferenceType();
                if (!ref.isMany() || ref.isDerived() || ref.isTransient() || child.isAbstract()
                    || child.getEStructuralFeature("name") == null) continue;
                EObject owner = named(type, "Old_Root");
                add(owner, ref.getName(), "Old_Value");
                add(owner, ref.getName(), "NEW_value");
                refused(owner);
                tested.add(kind + "." + ref.getName());
            }
        }
        assertTrue(tested.toString(), tested.containsAll(Set.of("Catalog.attributes", "Document.tabularSections",
            "ExchangePlan.forms", "Report.commands", "DataProcessor.templates", "Enum.enumValues",
            "InformationRegister.dimensions", "InformationRegister.resources")));
        assertEquals("The supported-kind audit must be revisited if a kind is added", 16, MetadataClonePlan.SUPPORTED.size());
    }

    @Test
    public void catalogDocumentExchangePlanReportAndDataProcessorMergeAttributesAndTabularSections()
    {
        for (String kind : List.of("Catalog", "Document", "ExchangePlan", "Report", "DataProcessor"))
        {
            EObject owner = named((EClass)MdClassPackage.eINSTANCE.getEClassifier(kind), "Old_Root");
            add(owner, "attributes", "Old_Value");
            add(owner, "tabularSections", "NEW_value");
            refused(owner);
        }
    }

    @Test
    public void everyRegisterFieldPairSharesOneScope()
    {
        List<String> collections = List.of("dimensions", "resources", "attributes");
        for (int i = 0; i < collections.size(); i++)
            for (int j = i + 1; j < collections.size(); j++)
            {
                EObject register = named(MdClassPackage.Literals.INFORMATION_REGISTER, "Old_Register");
                add(register, collections.get(i), "Old_Value");
                add(register, collections.get(j), "NEW_value");
                refused(register);
            }
    }

    @Test
    public void uniquenessUsesNativeIgnoreCaseRatherThanLowercaseNormalization()
    {
        EObject owner = named(MdClassPackage.Literals.CATALOG, "Old_Root");
        add(owner, "attributes", "Old_I");
        add(owner, "tabularSections", "New_\u0131");
        refused(owner);
    }

    @Test
    public void tabularSectionAttributesAreUniqueWithinTheirSectionForEveryOwnerKind()
    {
        for (String kind : List.of("Catalog", "Document", "ExchangePlan", "Report", "DataProcessor"))
        {
            EObject owner = named((EClass)MdClassPackage.eINSTANCE.getEClassifier(kind), "Old_Root");
            add(owner, "tabularSections", "Rows");
            EObject section = list(owner, "tabularSections").get(0);
            add(section, "attributes", "Old_Value");
            add(section, "attributes", "NEW_value");
            refused(owner);
        }
    }

    @Test
    public void differentSectionsAndDifferentMetadataCollectionsKeepSeparateScopes()
    {
        EObject owner = named(MdClassPackage.Literals.CATALOG, "Old_Root");
        add(owner, "tabularSections", "First");
        add(owner, "tabularSections", "Second");
        add(list(owner, "tabularSections").get(0), "attributes", "Old_Value");
        add(list(owner, "tabularSections").get(1), "attributes", "NEW_value");
        for (String collection : List.of("attributes", "forms", "commands", "templates"))
            add(owner, collection, "Old_Same");
        MetadataCloneNames.check("Source", owner, RENAME);
    }

    @Test
    public void predefinedNamesShareTheWholeTree()
    {
        var catalog = MdClassFactory.eINSTANCE.createCatalog();
        catalog.setName("Old_Catalog");
        var predefined = MdClassFactory.eINSTANCE.createCatalogPredefined();
        catalog.setPredefined(predefined);
        var group = MdClassFactory.eINSTANCE.createCatalogPredefinedItem();
        group.setName("Group");
        var first = MdClassFactory.eINSTANCE.createCatalogPredefinedItem();
        first.setName("Old_Value");
        group.getContent().add(first);
        predefined.getItems().add(group);
        var second = MdClassFactory.eINSTANCE.createCatalogPredefinedItem();
        second.setName("NEW_value");
        predefined.getItems().add(second);
        refused(catalog);
    }

    @Test
    public void formParametersAndColumnsHaveTheirOwnCaseInsensitiveScopes()
    {
        var form = FormFactory.eINSTANCE.createForm();
        for (String collection : List.of("attributes", "formCommands", "parameters"))
        {
            add(form, collection, "Old_Value");
            add(form, collection, "NEW_value");
            refused(form);
            list(form, collection).clear();
        }
        var attribute = FormFactory.eINSTANCE.createFormAttribute();
        attribute.setName("Data");
        form.getAttributes().add(attribute);
        add(attribute, "columns", "Old_Column");
        add(attribute, "columns", "NEW_column");
        refused(form);
    }

    @Test
    public void columnsOfDifferentAttributesAreIndependent()
    {
        var form = FormFactory.eINSTANCE.createForm();
        for (String name : List.of("First", "Second"))
        {
            var attribute = FormFactory.eINSTANCE.createFormAttribute();
            attribute.setName(name);
            add(attribute, "columns", name.equals("First") ? "Old_Column" : "NEW_column");
            form.getAttributes().add(attribute);
        }
        MetadataCloneNames.check("Source", form, RENAME);
    }

    @Test
    public void additionalColumnTablePathsAlsoMustRemainUnique()
    {
        var form = FormFactory.eINSTANCE.createForm();
        var attribute = FormFactory.eINSTANCE.createFormAttribute();
        attribute.setName("Data");
        form.getAttributes().add(attribute);
        for (String segment : List.of("Old_Rows", "NEW_rows"))
        {
            var additional = FormFactory.eINSTANCE.createFormAttributeAdditionalColumns();
            var path = FormFactory.eINSTANCE.createDataPath();
            path.getSegments().addAll(List.of("Data", segment));
            additional.setTablePath(path);
            attribute.getAdditionalColumns().add(additional);
        }
        refused(form);
    }

    @Test
    public void prefixedFixedFieldNamesUseOnlyTheDestinationScriptSpelling()
    {
        for (String name : List.of("Old_de", "Old_д"))
        {
            EObject catalog = named(MdClassPackage.Literals.CATALOG, "Source");
            add(catalog, "attributes", name);
            PrefixRename rename = name.equals("Old_de") ? new PrefixRename("Old_", "Co")
                : new PrefixRename("Old_", "Ко");
            ScriptVariant script = name.equals("Old_de") ? ScriptVariant.ENGLISH : ScriptVariant.RUSSIAN;
            assertThrows(MetadataClonePlan.Refusal.class, () -> MetadataCloneNames.check("Source", catalog, rename,
                CompatibilityMode.VERSION8_33, script));
            MetadataCloneNames.check("Source", catalog, rename, CompatibilityMode.VERSION8_33,
                script == ScriptVariant.ENGLISH ? ScriptVariant.RUSSIAN : ScriptVariant.ENGLISH);
        }
    }

    @Test
    public void unchangedFieldsUseTheDestinationCompatibilityModeInBothLanguages()
    {
        for (String kind : List.of("Catalog", "Document", "ExchangePlan"))
            for (ScriptVariant script : ScriptVariant.VALUES)
            {
                String name = script == ScriptVariant.ENGLISH ? "rEf" : "сСыЛкА";
                EObject root = named((EClass)MdClassPackage.eINSTANCE.getEClassifier(kind), "Old_Root");
                add(root, "tabularSections", "Rows");
                add(list(root, "tabularSections").get(0), "attributes", name);
                for (PrefixRename rename : List.of(PrefixRename.NONE, RENAME))
                {
                    MetadataCloneNames.check("Source", root, rename, CompatibilityMode.VERSION8_32, script);
                    var failure = assertThrows(MetadataClonePlan.Refusal.class, () ->
                        MetadataCloneNames.check("Source", root, rename, CompatibilityMode.VERSION8_33, script));
                    assertTrue(failure.getMessage(), failure.getMessage().contains(name));
                    assertTrue(failure.getMessage(), failure.getMessage().contains("EDT fixed field"));
                    MetadataCloneNames.check("Source", root, rename, CompatibilityMode.VERSION8_33,
                        script == ScriptVariant.ENGLISH ? ScriptVariant.RUSSIAN : ScriptVariant.ENGLISH);
                }
                // A reserved source spelling renamed to a free destination spelling is valid.
                MetadataCloneNames.check("Source", root, new PrefixRename(name, "New_"),
                    CompatibilityMode.VERSION8_33, script);
            }
    }

    @Test
    public void unchangedExchangePlanFieldsUseTheDestinationCompatibilityMode()
    {
        for (ScriptVariant script : ScriptVariant.VALUES)
        {
            String name = script == ScriptVariant.ENGLISH ? "tHiSnOdE" : "эТоТуЗеЛ";
            var plan = MdClassFactory.eINSTANCE.createExchangePlan();
            plan.setName("Old_Plan");
            add(plan, "attributes", name);
            MetadataCloneNames.check("ExchangePlan.Old_Plan", plan, RENAME, CompatibilityMode.VERSION8_34, script);
            for (PrefixRename rename : List.of(PrefixRename.NONE, RENAME))
                assertThrows(MetadataClonePlan.Refusal.class, () -> MetadataCloneNames.check(
                    "ExchangePlan.Old_Plan", plan, rename, CompatibilityMode.VERSION8_35, script));
            MetadataCloneNames.check("ExchangePlan.Old_Plan", plan, PrefixRename.NONE, CompatibilityMode.VERSION8_35,
                script == ScriptVariant.ENGLISH ? ScriptVariant.RUSSIAN : ScriptVariant.ENGLISH);
        }
    }

    @Test
    public void customFieldCollectionsReserveOnlyTheDestinationScriptSpelling()
    {
        for (String kind : List.of("Catalog", "Document", "ExchangePlan", "InformationRegister"))
            for (String collection : List.of("attributes", "tabularSections", "dimensions", "resources"))
                for (ScriptVariant script : ScriptVariant.VALUES)
                {
                    EObject root = named((EClass)MdClassPackage.eINSTANCE.getEClassifier(kind), "Root");
                    if (root.eClass().getEStructuralFeature(collection) == null) continue;
                    // Registers have their own fixed fields, including Recorder/Регистратор.
                    String free = script == ScriptVariant.RUSSIAN ? "Ref" : "Ссылка";
                    String reserved = script == ScriptVariant.RUSSIAN ? "сСыЛкА" : "rEf";
                    if (kind.equals("InformationRegister"))
                    {
                        free = script == ScriptVariant.RUSSIAN ? "Recorder" : "Регистратор";
                        reserved = script == ScriptVariant.RUSSIAN ? "рЕгИсТрАтОр" : "rEcOrDeR";
                    }
                    add(root, collection, free);
                    for (PrefixRename rename : List.of(PrefixRename.NONE, RENAME))
                        MetadataCloneNames.check("Source", root, rename, CompatibilityMode.VERSION8_35, script);
                    list(root, collection).get(0).eSet(MdClassPackage.Literals.MD_OBJECT__NAME, reserved);
                    for (PrefixRename rename : List.of(PrefixRename.NONE, RENAME))
                        assertThrows(kind + "." + collection + " " + script, MetadataClonePlan.Refusal.class,
                            () -> MetadataCloneNames.check("Source", root, rename, CompatibilityMode.VERSION8_35, script));
                }
    }

    @Test
    public void unchangedMemberNamesStillUseEverySupportedCollectionScope()
    {
        for (String kind : MetadataClonePlan.SUPPORTED)
        {
            EClass type = (EClass)MdClassPackage.eINSTANCE.getEClassifier(kind);
            for (EReference ref : type.getEAllContainments())
            {
                EClass child = ref.getEReferenceType();
                if (!ref.isMany() || ref.isDerived() || ref.isTransient() || child.isAbstract()
                    || child.getEStructuralFeature("name") == null) continue;
                EObject owner = named(type, "Root");
                add(owner, ref.getName(), "Value");
                add(owner, ref.getName(), "VALUE");
                for (PrefixRename rename : List.of(PrefixRename.NONE, RENAME))
                    assertThrows(kind + "." + ref.getName(), MetadataClonePlan.Refusal.class,
                        () -> MetadataCloneNames.check("Source", owner, rename));
            }
        }
    }

    @Test
    public void unchangedFormItemsCannotUseEitherReservedFormName()
    {
        for (String name : List.of("fOrM", "фОрМа"))
        {
            var form = FormFactory.eINSTANCE.createForm();
            var group = FormFactory.eINSTANCE.createFormGroup();
            group.setName("Group");
            form.getItems().add(group);
            var item = FormFactory.eINSTANCE.createFormField();
            item.setName(name);
            group.getItems().add(item);
            for (PrefixRename rename : List.of(PrefixRename.NONE, RENAME,
                new PrefixRename(name, name.toUpperCase(java.util.Locale.ROOT))))
                assertThrows(MetadataClonePlan.Refusal.class,
                    () -> MetadataCloneNames.check("Source", form, rename));
        }
    }

    @Test
    public void unchangedFormNamesStillUseTheirCaseInsensitiveScopes()
    {
        for (String collection : List.of("attributes", "formCommands", "parameters", "items"))
        {
            var form = FormFactory.eINSTANCE.createForm();
            if (collection.equals("items"))
            {
                var group = FormFactory.eINSTANCE.createFormGroup();
                group.setName("Group");
                form.getItems().add(group);
                for (String name : List.of("Value", "VALUE"))
                {
                    var field = FormFactory.eINSTANCE.createFormField();
                    field.setName(name);
                    if (name.equals("Value")) form.getItems().add(field);
                    else group.getItems().add(field);
                }
            }
            else
            {
                add(form, collection, "Value");
                add(form, collection, "VALUE");
            }
            for (PrefixRename rename : List.of(PrefixRename.NONE, RENAME))
                assertThrows(collection, MetadataClonePlan.Refusal.class,
                    () -> MetadataCloneNames.check("Source", form, rename));
        }
    }

    @Test
    public void formItemsCannotAcquireEitherReservedFormName()
    {
        for (String name : List.of("Old_rm", "Old_рма"))
        {
            var form = FormFactory.eINSTANCE.createForm();
            var item = FormFactory.eINSTANCE.createFormField();
            item.setName(name);
            form.getItems().add(item);
            PrefixRename rename = name.equals("Old_rm") ? new PrefixRename("Old_", "Fo")
                : new PrefixRename("Old_", "Фо");
            assertThrows(MetadataClonePlan.Refusal.class, () -> MetadataCloneNames.check("Source", form, rename));
        }
    }
}
