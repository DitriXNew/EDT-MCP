/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.junit.Test;

import com._1c.g5.v8.dt.bsl.model.BslPackage;
import com._1c.g5.v8.dt.core.platform.IExternalObjectProject;
import com._1c.g5.v8.dt.form.model.FormPackage;
import com._1c.g5.v8.dt.metadata.mdclass.CalculationRegister;
import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogCommand;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogForm;
import com._1c.g5.v8.dt.metadata.mdclass.CommonModule;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.ExternalDataProcessor;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.Recalculation;
import com._1c.g5.v8.dt.metadata.mdclass.TableForm;
import com.ditrix.edt.mcp.server.utils.BslModuleAddress.Kind;

/** The one owner of module addresses: kinds, tokens, file names, parse, path reading and model resolution. */
public class BslModuleAddressTest
{
    private static final MdClassFactory MD = MdClassFactory.eINSTANCE;
    private static final MdClassPackage P = MdClassPackage.eINSTANCE;
    private static final String GOODS = "Товары"; //$NON-NLS-1$
    private static final List<Kind> OBJECT_MANAGER = List.of(Kind.OBJECT_MODULE, Kind.MANAGER_MODULE);
    private static final List<Kind> MANAGER_RECORD_SET = List.of(Kind.MANAGER_MODULE, Kind.RECORD_SET_MODULE);

    // ==================== kinds and tokens ====================

    @Test
    public void everyKindHasItsTokensFileNameAndFeature()
    {
        String[][] expected = {
            { "Module", "Модуль", "module" },
            { "ObjectModule", "МодульОбъекта", "objectModule" },
            { "ManagerModule", "МодульМенеджера", "managerModule" },
            { "RecordSetModule", "МодульНабораЗаписей", "recordSetModule" },
            { "ValueManagerModule", "МодульМенеджераЗначения", "valueManagerModule" },
            { "CommandModule", "МодульКоманды", "commandModule" },
            { "ManagedApplicationModule", "МодульУправляемогоПриложения", "managedApplicationModule" },
            { "OrdinaryApplicationModule", "МодульОбычногоПриложения", "ordinaryApplicationModule" },
            { "SessionModule", "МодульСеанса", "sessionModule" },
            { "ExternalConnectionModule", "МодульВнешнегоСоединения", "externalConnectionModule" } };
        assertEquals(expected.length, Kind.values().length);
        for (int i = 0; i < expected.length; i++)
        {
            Kind kind = Kind.values()[i];
            assertEquals(expected[i][0], kind.token());
            assertEquals(expected[i][1], kind.russianToken());
            assertEquals(expected[i][0] + ".bsl", kind.fileName()); //$NON-NLS-1$
            assertEquals(expected[i][2], kind.featureName());
            assertSame(kind, Kind.ofToken(expected[i][0]));
            assertSame(kind, Kind.ofToken(expected[i][1]));
            assertSame(kind, Kind.ofToken(expected[i][0].toUpperCase()));
            assertSame(kind, Kind.ofToken(expected[i][1].toLowerCase()));
            assertSame(kind, Kind.ofStem(expected[i][2]));
            assertNull("file stems are English only", Kind.ofStem(expected[i][1])); //$NON-NLS-1$
        }
        assertNull(Kind.ofToken("FormModule")); //$NON-NLS-1$
        assertNull(Kind.ofToken(null));
        assertNull(Kind.ofStem("Comment")); //$NON-NLS-1$
    }

    @Test
    public void sourcePathOfNamesNoFileWithoutAKindOrAFolder()
    {
        assertEquals("Catalogs/Goods/ObjectModule.bsl", //$NON-NLS-1$
            BslModuleAddress.sourcePathOf(List.of("Catalog", "Goods"), Kind.OBJECT_MODULE)); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(BslModuleAddress.sourcePathOf(List.of("Catalog", "Goods"), null)); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(BslModuleAddress.sourcePathOf(List.of("NoSuchType", "Goods"), Kind.OBJECT_MODULE)); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(BslModuleAddress.sourcePathOf(List.of("Catalog"), Kind.OBJECT_MODULE)); //$NON-NLS-1$
    }

    /**
     * The kinds come from the model: every module reference of every class an owner can have - the metadata
     * classes, the form content and the BSL model itself - is one of the ten, under its exact feature name,
     * and is the owner's own feature for that kind. The metadata package declares them all; the one reference
     * declared elsewhere is the BSL scope spec's, which owns no module.
     */
    @Test
    public void everyModuleReferenceInTheMetamodelIsAKind()
    {
        int seen = 0;
        Set<String> declaredElsewhere = new TreeSet<>();
        for (EPackage ePackage : List.of(P, FormPackage.eINSTANCE, BslPackage.eINSTANCE))
        {
            for (EClassifier classifier : ePackage.getEClassifiers())
            {
                if (!(classifier instanceof EClass owner))
                {
                    continue;
                }
                Set<Kind> kinds = new TreeSet<>();
                for (EStructuralFeature feature : owner.getEAllStructuralFeatures())
                {
                    if (!BslModuleAddress.isModuleReference(feature))
                    {
                        continue;
                    }
                    String name = owner.getName() + '.' + feature.getName();
                    if (feature.getEContainingClass().getEPackage() != P)
                    {
                        declaredElsewhere.add(feature.getEContainingClass().getName() + '.' + feature.getName());
                        continue;
                    }
                    seen++;
                    Kind kind = Kind.ofStem(feature.getName());
                    assertNotNull(name, kind);
                    assertEquals(name, feature.getName(), kind.featureName());
                    assertSame(name, feature, BslModuleAddress.ownFeature(owner, kind));
                    kinds.add(kind);
                }
                if (ePackage != BslPackage.eINSTANCE && !MdClassPackage.Literals.BASIC_FORM.isSuperTypeOf(owner))
                {
                    assertEquals(owner.getName(), kinds, new TreeSet<>(BslModuleAddress.kindsOf(owner)));
                }
            }
        }
        assertTrue(seen > 50);
        assertEquals(Set.of("FeaturesScopeSpec.module"), declaredElsewhere); //$NON-NLS-1$
        assertEquals(List.of(Kind.MODULE), BslModuleAddress.kindsOf(FormPackage.Literals.FORM));
    }

    @Test
    public void everyOwnerFamilyHasItsKinds()
    {
        assertKinds(List.of(Kind.MODULE), "CommonModule", "WebService", "HTTPService", "IntegrationService", "Bot", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "WebSocketClient", "CommonForm"); //$NON-NLS-1$ //$NON-NLS-2$
        assertKinds(OBJECT_MANAGER, "Catalog", "Document", "ChartOfCharacteristicTypes", "ChartOfAccounts", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "ChartOfCalculationTypes", "ExchangePlan", "BusinessProcess", "Task", "DataProcessor", "Report"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        assertKinds(List.of(Kind.OBJECT_MODULE), "ExternalDataProcessor", "ExternalReport"); //$NON-NLS-1$ //$NON-NLS-2$
        assertKinds(List.of(Kind.MANAGER_MODULE), "Enum", "DocumentJournal", "FilterCriterion", "SettingsStorage"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertKinds(List.of(Kind.MANAGER_MODULE, Kind.VALUE_MANAGER_MODULE), "Constant"); //$NON-NLS-1$
        assertKinds(MANAGER_RECORD_SET, "InformationRegister", "AccumulationRegister", "AccountingRegister", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "CalculationRegister"); //$NON-NLS-1$
        assertKinds(List.of(Kind.RECORD_SET_MODULE), "Sequence"); //$NON-NLS-1$
        assertKinds(List.of(Kind.COMMAND_MODULE), "CommonCommand"); //$NON-NLS-1$
        assertKinds(List.of(), "Subsystem", "Role", "CommonTemplate", "Language"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals(List.of(Kind.MANAGED_APPLICATION_MODULE, Kind.ORDINARY_APPLICATION_MODULE, Kind.SESSION_MODULE,
            Kind.EXTERNAL_CONNECTION_MODULE), kindsOf("Configuration")); //$NON-NLS-1$
        assertEquals(List.of(Kind.MODULE), kindsOf("Catalog", "X", "Form", "F")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals(List.of(Kind.COMMAND_MODULE), kindsOf("Document", "X", "Command", "C")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals(List.of(Kind.RECORD_SET_MODULE), kindsOf("CalculationRegister", "R", "Recalculation", "Q")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals(List.of(Kind.OBJECT_MODULE, Kind.MANAGER_MODULE, Kind.RECORD_SET_MODULE),
            kindsOf("ExternalDataSource", "E", "Table", "T")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals(MANAGER_RECORD_SET, kindsOf("ExternalDataSource", "E", "Cube", "C")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals(OBJECT_MANAGER, kindsOf("ExternalDataSource", "E", "Cube", "C", "DimensionTable", "D")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        assertEquals(List.of(Kind.MODULE), kindsOf("ExternalDataSource", "E", "Table", "T", "Form", "F")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        assertEquals(List.of(Kind.COMMAND_MODULE), kindsOf("ExternalDataSource", "E", "Table", "T", "Command", "C")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        assertEquals(List.of(Kind.MODULE), kindsOf("ExternalDataProcessor", "X", "Form", "F")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals(List.of(), kindsOf("Catalog", "X", "Attribute", "A")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals(List.of(), kindsOf("Catalog", "X", "Template", "T")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    /** The defaults write_module_source applies by objectName: the single-Module types are exactly these. */
    @Test
    public void theTopTypesWithOneModuleAreTheServiceAndFormTypes()
    {
        Set<String> single = new TreeSet<>();
        for (MetadataTypeUtils.MetadataTypeInfo info : MetadataTypeUtils.MetadataTypeInfo.values())
        {
            List<Kind> kinds = kindsOf(info.getEnglishSingular(), "X"); //$NON-NLS-1$
            if (kinds.equals(List.of(Kind.MODULE)) || kinds.equals(List.of(Kind.COMMAND_MODULE)))
            {
                single.add(info.getEnglishSingular());
            }
        }
        assertEquals(new TreeSet<>(Arrays.asList("Bot", "CommonCommand", "CommonForm", "CommonModule", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "HTTPService", "IntegrationService", "WebService", "WebSocketClient")), single); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    @Test
    public void theOwnFeatureOfAFormIsNoneItsContentHoldsTheModule()
    {
        assertSame(MdClassPackage.Literals.BASIC_DB_OBJECT__OBJECT_MODULE,
            BslModuleAddress.ownFeature(MdClassPackage.Literals.CATALOG, Kind.OBJECT_MODULE));
        assertSame(MdClassPackage.Literals.CONSTANT__VALUE_MANAGER_MODULE,
            BslModuleAddress.ownFeature(MdClassPackage.Literals.CONSTANT, Kind.VALUE_MANAGER_MODULE));
        assertNull(BslModuleAddress.ownFeature(MdClassPackage.Literals.CATALOG_FORM, Kind.MODULE));
        assertNull(BslModuleAddress.ownFeature(MdClassPackage.Literals.CATALOG, Kind.MODULE));
        assertNull(BslModuleAddress.ownFeature(null, Kind.MODULE));
        assertNull(BslModuleAddress.ownFeature(MdClassPackage.Literals.CATALOG, null));
    }

    // ==================== parse ====================

    @Test
    public void englishAndRussianTokensGiveTheSameCanonicalAddress()
    {
        BslModuleAddress english = BslModuleAddress.parse("Catalog." + GOODS, "ObjectModule"); //$NON-NLS-1$ //$NON-NLS-2$
        BslModuleAddress russian = BslModuleAddress.parse("Справочник." + GOODS, "МодульОбъекта"); //$NON-NLS-1$ //$NON-NLS-2$
        BslModuleAddress plural = BslModuleAddress.parse("catalogs." + GOODS, "objectmodule"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Catalog." + GOODS, english.fqn()); //$NON-NLS-1$
        assertEquals(Kind.OBJECT_MODULE, english.kind());
        assertEquals(english, russian);
        assertEquals(english, plural);
        assertEquals("Catalogs/" + GOODS + "/ObjectModule.bsl", russian.sourcePath()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("src/Catalogs/" + GOODS + "/ObjectModule.bsl", russian.projectPath()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Catalog." + GOODS + " ObjectModule", russian.describe()); //$NON-NLS-1$ //$NON-NLS-2$

        BslModuleAddress form = BslModuleAddress.parse("Справочник." + GOODS + ".Форма.ФормаЭлемента", null); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Catalog." + GOODS + ".Form.ФормаЭлемента", form.fqn()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Kind.MODULE, form.kind());
        assertTrue(form.isFormModule());
        assertEquals("Catalogs/" + GOODS + "/Forms/ФормаЭлемента/Module.bsl", form.sourcePath()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void everyOwnerFamilyHasItsPath()
    {
        assertPath("CommonModules/Calc/Module.bsl", "CommonModule.Calc", null); //$NON-NLS-1$ //$NON-NLS-2$
        assertPath("CommonForms/F/Module.bsl", "CommonForm.F", null); //$NON-NLS-1$ //$NON-NLS-2$
        assertPath("CommonCommands/C/CommandModule.bsl", "CommonCommand.C", null); //$NON-NLS-1$ //$NON-NLS-2$
        assertPath("WebServices/W/Module.bsl", "WebService.W", null); //$NON-NLS-1$ //$NON-NLS-2$
        assertPath("HTTPServices/H/Module.bsl", "HTTPService.H", "Module"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertPath("Constants/K/ValueManagerModule.bsl", "Constant.K", "ValueManagerModule"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertPath("Enums/E/ManagerModule.bsl", "Enum.E", null); //$NON-NLS-1$ //$NON-NLS-2$
        assertPath("Sequences/S/RecordSetModule.bsl", "Sequence.S", null); //$NON-NLS-1$ //$NON-NLS-2$
        assertPath("InformationRegisters/R/RecordSetModule.bsl", "InformationRegister.R", "RecordSetModule"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertPath("Documents/D/Commands/Fill/CommandModule.bsl", "Document.D.Command.Fill", null); //$NON-NLS-1$ //$NON-NLS-2$
        assertPath("Documents/D/Forms/F/Module.bsl", "Document.D.Form.F", "Module"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertPath("CalculationRegisters/R/Recalculations/Q/RecordSetModule.bsl", //$NON-NLS-1$
            "CalculationRegister.R.Recalculation.Q", null); //$NON-NLS-1$
        assertPath("ExternalDataSources/E/Tables/T/ObjectModule.bsl", "ExternalDataSource.E.Table.T", "ObjectModule"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertPath("ExternalDataSources/E/Cubes/C/RecordSetModule.bsl", "ExternalDataSource.E.Cube.C", //$NON-NLS-1$ //$NON-NLS-2$
            "RecordSetModule"); //$NON-NLS-1$
        assertPath("ExternalDataSources/E/Cubes/C/DimensionTables/D/ManagerModule.bsl", //$NON-NLS-1$
            "ExternalDataSource.E.Cube.C.DimensionTable.D", "ManagerModule"); //$NON-NLS-1$ //$NON-NLS-2$
        assertPath("ExternalDataSources/E/Tables/T/Forms/F/Module.bsl", "ExternalDataSource.E.Table.T.Form.F", null); //$NON-NLS-1$ //$NON-NLS-2$
        assertPath("ExternalDataProcessors/X/ObjectModule.bsl", "ExternalDataProcessor.X", null); //$NON-NLS-1$ //$NON-NLS-2$
        assertPath("ExternalReports/X/Forms/F/Module.bsl", "ВнешнийОтчет.X.Форма.F", null); //$NON-NLS-1$ //$NON-NLS-2$
        assertPath("Configuration/SessionModule.bsl", "Configuration", "SessionModule"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertPath("Configuration/ManagedApplicationModule.bsl", "Конфигурация", "МодульУправляемогоПриложения"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** The kind is a separate value, so a Name that spells a token is just a Name. */
    @Test
    public void aNameThatSpellsATokenIsAName()
    {
        assertPath("Catalogs/Module/ObjectModule.bsl", "Catalog.Module", "ObjectModule"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertPath("Catalogs/Form/Forms/Module/Module.bsl", "Catalog.Form.Form.Module", null); //$NON-NLS-1$ //$NON-NLS-2$
        assertPath("CommonModules/Configuration/Module.bsl", "CommonModule.Configuration", null); //$NON-NLS-1$ //$NON-NLS-2$
        assertPath("Catalogs/Forms/ObjectModule.bsl", "Catalog.Forms", "ObjectModule"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void anOmittedKindIsTheOnlyOneOrARefusalListingTheOwnersKinds()
    {
        assertEquals(Kind.COMMAND_MODULE, BslModuleAddress.parse("CommonCommand.C", "").kind()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Kind.MODULE, BslModuleAddress.parse("CommonModule.Calc", "  ").kind()); //$NON-NLS-1$ //$NON-NLS-2$
        assertRefusal("'Catalog.X' has several modules: ObjectModule, ManagerModule. Pass moduleType.", //$NON-NLS-1$
            "Catalog.X", null); //$NON-NLS-1$
        assertRefusal("'Configuration' has several modules: ManagedApplicationModule, OrdinaryApplicationModule, " //$NON-NLS-1$
            + "SessionModule, ExternalConnectionModule. Pass moduleType.", "Configuration", null); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void anUnknownOrForeignKindIsRefusedWithTheOwnersKinds()
    {
        assertRefusal("Unknown moduleType 'FormModule'. 'Catalog.X' has: ObjectModule, ManagerModule.", //$NON-NLS-1$
            "Catalog.X", "FormModule"); //$NON-NLS-1$ //$NON-NLS-2$
        assertRefusal("'Catalog.X' has no RecordSetModule; its modules: ObjectModule, ManagerModule.", //$NON-NLS-1$
            "Справочник.X", "МодульНабораЗаписей"); //$NON-NLS-1$ //$NON-NLS-2$
        assertRefusal("'Catalog.X.Form.F' has no ObjectModule; its modules: Module.", //$NON-NLS-1$
            "Catalog.X.Form.F", "ObjectModule"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void malformedAddressesAreRefusedActionably()
    {
        assertRefusalStarts("fqn is required", null, null); //$NON-NLS-1$
        assertRefusalStarts("fqn is required", " ", null); //$NON-NLS-1$ //$NON-NLS-2$
        assertRefusal("'CommonModule.Calc.Module' ends with a module kind. The kind is a separate value: pass fqn " //$NON-NLS-1$
            + "'CommonModule.Calc' and moduleType 'Module'.", "CommonModule.Calc.Module", null); //$NON-NLS-1$ //$NON-NLS-2$
        assertRefusal("'Справочник.X.МодульОбъекта' ends with a module kind. The kind is a separate value: pass fqn " //$NON-NLS-1$
            + "'Справочник.X' and moduleType 'ObjectModule'.", "Справочник.X.МодульОбъекта", null); //$NON-NLS-1$ //$NON-NLS-2$
        // The owner lacks the kind appended: the refusal names the kinds it has, not one that fails again.
        assertRefusal("'Catalog.X.Module' ends with a module kind. The kind is a separate value: pass fqn " //$NON-NLS-1$
            + "'Catalog.X' and its moduleType: ObjectModule, ManagerModule.", "Catalog.X.Module", null); //$NON-NLS-1$ //$NON-NLS-2$
        assertRefusal("'Catalog.X.Form.F.ObjectModule' ends with a module kind. The kind is a separate value: pass " //$NON-NLS-1$
            + "fqn 'Catalog.X.Form.F' and its moduleType: Module.", "Catalog.X.Form.F.ObjectModule", null); //$NON-NLS-1$ //$NON-NLS-2$
        assertRefusalStarts("'Catalog.X.Attribute.A.Module' is not a metadata object address", //$NON-NLS-1$
            "Catalog.X.Attribute.A.Module", null); //$NON-NLS-1$
        assertRefusalStarts("Unknown metadata type 'Catalogue'", "Catalogue.X", null); //$NON-NLS-1$ //$NON-NLS-2$
        assertRefusalStarts("Unknown kind 'Shape'", "Catalog.X.Shape.Y", null); //$NON-NLS-1$ //$NON-NLS-2$
        assertRefusalStarts("'Catalog.X.Attribute.A' has no BSL modules", "Catalog.X.Attribute.A", null); //$NON-NLS-1$ //$NON-NLS-2$
        assertRefusalStarts("'Subsystem.S' has no BSL modules", "Subsystem.S", null); //$NON-NLS-1$ //$NON-NLS-2$
        for (String malformed : new String[] { "Catalog", "Catalog.", "Catalog..X", "Catalog.X.Form", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "Catalog. X", "Catalog.../x" }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            assertRefusalStarts("'", malformed, null); //$NON-NLS-1$
        }
    }

    // ==================== path to address ====================

    @Test
    public void everyKindRoundTripsThroughItsPath()
    {
        String[][] owners = {
            { "CommonModule.Calc" }, { "Catalog.X", "Catalog.X.Form.F", "Catalog.X.Command.C" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            { "Constant.K" }, { "InformationRegister.R" }, { "CalculationRegister.R.Recalculation.Q" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            { "ExternalDataSource.E.Table.T", "ExternalDataSource.E.Cube.C.DimensionTable.D" }, //$NON-NLS-1$ //$NON-NLS-2$
            { "ExternalDataSource.E.Cube.C.DimensionTable.D.Form.F", "ExternalDataProcessor.P" }, //$NON-NLS-1$ //$NON-NLS-2$
            { "Configuration", "CommonForm.F", "CommonCommand.C" } }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        Set<Kind> covered = new TreeSet<>();
        for (String[] group : owners)
        {
            for (String owner : group)
            {
                for (Kind kind : kindsOf(owner.split("\\."))) //$NON-NLS-1$
                {
                    BslModuleAddress address = BslModuleAddress.parse(owner, kind.russianToken());
                    assertEquals(address, BslModuleAddress.ofPath(address.projectPath()));
                    assertEquals(address, BslModuleAddress.ofPath(address.sourcePath()));
                    assertEquals(address, BslModuleAddress.ofPath(address.projectPath().replace('/', '\\')));
                    covered.add(kind);
                }
            }
        }
        assertEquals(Set.of(Kind.values()), covered);
    }

    @Test
    public void aStemInAnotherCaseIsTheModuleAsInEdt()
    {
        assertEquals(BslModuleAddress.parse("Catalog.X", "ObjectModule"), //$NON-NLS-1$ //$NON-NLS-2$
            BslModuleAddress.ofPath("src/Catalogs/X/objectmodule.bsl")); //$NON-NLS-1$
    }

    @Test
    public void filesThatAreNoModuleAddressNothing()
    {
        for (String path : new String[] {
            ".project", "DT-INF/PROJECT.PMF", "src/Catalogs/X/X.mdo", "src/Catalogs/X/Forms/F/Form.form", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "src/Catalogs/X/Comment.bsl", "src/Catalogs/X/Module.bsl", "src/CommonModules/X/ObjectModule.bsl", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "src/Catalogs/X/Commands/C/Module.bsl", "src/Catalogs/X/Templates/T/Module.bsl", //$NON-NLS-1$ //$NON-NLS-2$
            "src/Catalogs/X/Forms/F/Ext/Module.bsl", "src/Catalogs/X/forms/F/Module.bsl", //$NON-NLS-1$ //$NON-NLS-2$
            "src/catalogs/X/ObjectModule.bsl", "src/Unknown/X/Module.bsl", "src/CommonModules/X/Module.BSL", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "src/CommonModules/X/Module.txt", "src/CommonModules//Module.bsl", "/src/CommonModules/X/Module.bsl", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "src/CommonModules/X/Module.bsl/", "src/Configuration/Nested/SessionModule.bsl", //$NON-NLS-1$ //$NON-NLS-2$
            "src/Configuration/Module.bsl", "src/stray.bsl", "Module.bsl", "", "src/Справочники/X/ObjectModule.bsl" }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        {
            assertNull("'" + path + "' is no module address", BslModuleAddress.ofPath(path)); //$NON-NLS-1$ //$NON-NLS-2$
        }
        assertNull(BslModuleAddress.ofPath(null));
    }

    /** Answers built from a path are pasted back as input: a path never yields an address parse refuses. */
    @Test
    public void everyAddressReadFromAPathIsOneParseAccepts()
    {
        List<String> paths = new ArrayList<>();
        for (String owner : new String[] { "CommonModule.Calc", "Catalog.X", "Catalog.X.Form.F", "Catalog.X.Command.C", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "Constant.K", "CalculationRegister.R.Recalculation.Q", "ExternalDataSource.E.Cube.C.DimensionTable.D", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "ExternalDataSource.E.Table.T.Form.F", "ExternalReport.X.Form.F", "Configuration", "CommonForm.F", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "CommonModule.Configuration", "Catalog.Form.Form.Module", "CommonModule." + GOODS }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            for (Kind kind : kindsOf(owner.split("\\."))) //$NON-NLS-1$
            {
                paths.add(BslModuleAddress.parse(owner, kind.token()).projectPath());
            }
        }
        String[] invalidNames = { "..", ".", "...", "Calc.backup", ".Calc", "Calc.", " Calc", "Calc ", "a:b", "a\tb", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$ //$NON-NLS-10$
            "a\u0000b" }; //$NON-NLS-1$
        for (String name : invalidNames)
        {
            List<String> refused = List.of("src/CommonModules/" + name + "/Module.bsl", //$NON-NLS-1$ //$NON-NLS-2$
                "src/Catalogs/" + name + "/ObjectModule.bsl", "src/Catalogs/X/Forms/" + name + "/Module.bsl", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                "src/Catalogs/" + name + "/Commands/C/CommandModule.bsl", //$NON-NLS-1$ //$NON-NLS-2$
                "src/ExternalDataSources/E/Tables/" + name + "/ObjectModule.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
            for (String path : refused)
            {
                assertNull("'" + path + "' has no valid owner Name", BslModuleAddress.ofPath(path)); //$NON-NLS-1$ //$NON-NLS-2$
            }
            paths.addAll(refused);
        }
        int read = 0;
        for (String path : paths)
        {
            BslModuleAddress address = BslModuleAddress.ofPath(path);
            if (address != null)
            {
                read++;
                assertEquals(path, address, BslModuleAddress.parse(address.fqn(), address.kind().token()));
                assertEquals(path, address, BslModuleAddress.parse(address.fqn(), address.kind().russianToken()));
            }
        }
        assertEquals("every valid path reads back", 20, read); //$NON-NLS-1$
    }

    /** EDT keeps an adopted form's base form module beside the form; no fqn + moduleType pair addresses it. */
    @Test
    public void aBaseFormModuleIsAFormModuleWithoutAnAddress()
    {
        for (String path : new String[] { "src/Catalogs/X/Forms/F/BaseForm/Module.bsl", "CommonForms/F/BaseForm/Module.bsl", //$NON-NLS-1$ //$NON-NLS-2$
            "ExternalDataSources\\E\\Tables\\T\\Forms\\F\\BaseForm\\Module.bsl" }) //$NON-NLS-1$
        {
            assertTrue(path, BslModuleAddress.isBaseFormModule(path));
            assertNull(path, BslModuleAddress.ofPath(path));
        }
        for (String path : new String[] { "src/Catalogs/X/Forms/F/Module.bsl", "src/Catalogs/X/BaseForm/Module.bsl", //$NON-NLS-1$ //$NON-NLS-2$
            "src/Catalogs/X/Forms/F/BaseForm/ObjectModule.bsl", "src/Catalogs/X/Forms/F/BaseForm/Form.form", //$NON-NLS-1$ //$NON-NLS-2$
            "src/Catalogs/X/Forms/../BaseForm/Module.bsl", "BaseForm/Module.bsl", "Module.bsl", "" }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {
            assertTrue(path, !BslModuleAddress.isBaseFormModule(path));
        }
        assertTrue(!BslModuleAddress.isBaseFormModule(null));
    }

    @Test
    public void aCyrillicNameIsKeptFromThePath()
    {
        BslModuleAddress address = BslModuleAddress.ofPath("src/CommonModules/Вычисление/Module.bsl"); //$NON-NLS-1$
        assertNotNull(address);
        assertEquals("CommonModule.Вычисление", address.fqn()); //$NON-NLS-1$
        assertEquals(List.of("CommonModule", "Вычисление"), address.ownerSegments()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // ==================== resolve against the model ====================

    @Test
    public void resolveTakesTheNamesFromTheModelAndTheFileMayBeMissing()
    {
        Configuration config = MD.createConfiguration();
        config.setName("Cfg"); //$NON-NLS-1$
        Catalog goods = named(MD.createCatalog(), GOODS);
        config.getCatalogs().add(goods);
        CatalogForm form = named(MD.createCatalogForm(), "ФормаЭлемента"); //$NON-NLS-1$
        goods.getForms().add(form);
        CatalogCommand command = named(MD.createCatalogCommand(), "Fill"); //$NON-NLS-1$
        goods.getCommands().add(command);
        CommonModule calc = named(MD.createCommonModule(), "Calc"); //$NON-NLS-1$
        config.getCommonModules().add(calc);
        CalculationRegister register = named(MD.createCalculationRegister(), "R"); //$NON-NLS-1$
        Recalculation recalculation = named(MD.createRecalculation(), "Q"); //$NON-NLS-1$
        register.getRecalculations().add(recalculation);
        config.getCalculationRegisters().add(register);
        MetadataScope scope = MetadataScope.ofConfiguration(config);

        BslModuleAddress object = BslModuleAddress.resolve(scope, "Справочник." + GOODS.toLowerCase(), "МодульОбъекта"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Catalog." + GOODS, object.fqn()); //$NON-NLS-1$
        assertEquals("src/Catalogs/" + GOODS + "/ObjectModule.bsl", object.projectPath()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Catalog." + GOODS + ".Form.ФормаЭлемента", //$NON-NLS-1$ //$NON-NLS-2$
            BslModuleAddress.resolve(scope, "Catalog." + GOODS + ".Forms.формаэлемента", null).fqn()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Catalogs/" + GOODS + "/Commands/Fill/CommandModule.bsl", //$NON-NLS-1$ //$NON-NLS-2$
            BslModuleAddress.resolve(scope, "Catalog." + GOODS + ".Command.FILL", "").sourcePath()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("CalculationRegisters/R/Recalculations/Q/RecordSetModule.bsl", //$NON-NLS-1$
            BslModuleAddress.resolve(scope, "РегистрРасчета.R.Перерасчет.Q", null).sourcePath()); //$NON-NLS-1$
        assertEquals("Configuration/SessionModule.bsl", //$NON-NLS-1$
            BslModuleAddress.resolve(scope, "Configuration", "SessionModule").sourcePath()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Kind.MODULE, BslModuleAddress.resolve(scope, "ОбщийМодуль.calc", null).kind()); //$NON-NLS-1$

        assertResolveRefusalStarts("No metadata object 'Catalog.Missing' in this project", scope, "Catalog.Missing"); //$NON-NLS-1$ //$NON-NLS-2$
        assertResolveRefusalStarts("No metadata object 'Catalog." + GOODS + ".Form.Missing'", scope, //$NON-NLS-1$ //$NON-NLS-2$
            "Catalog." + GOODS + ".Form.Missing"); //$NON-NLS-1$ //$NON-NLS-2$
        assertResolveRefusalStarts("'Configuration.Other' names a configuration called 'Other'", scope, //$NON-NLS-1$
            "Configuration.Other"); //$NON-NLS-1$
    }

    @Test
    public void resolveCoversExternalDataSourceTablesCubesAndTheirForms()
    {
        ExternalDataSourceFixtures f = new ExternalDataSourceFixtures();
        TableForm tableForm = named(MD.createTableForm(), "ItemForm"); //$NON-NLS-1$
        f.table.getForms().add(tableForm);
        MetadataScope scope = f.scope();
        assertEquals("ExternalDataSources/Eds/Tables/T/ObjectModule.bsl", //$NON-NLS-1$
            BslModuleAddress.resolve(scope, ExternalDataSourceFixtures.TABLE, "ObjectModule").sourcePath()); //$NON-NLS-1$
        assertEquals("ExternalDataSources/Eds/Cubes/C/DimensionTables/DT/ManagerModule.bsl", //$NON-NLS-1$
            BslModuleAddress.resolve(scope, ExternalDataSourceFixtures.DIMENSION_TABLE, "ManagerModule").sourcePath()); //$NON-NLS-1$
        assertEquals("ExternalDataSource.Eds.Table.T.Form.ItemForm", BslModuleAddress.resolve(scope, //$NON-NLS-1$
            ExternalDataSourceFixtures.RU_EDS + ".Eds." + ExternalDataSourceFixtures.RU_TABLE + ".T.Form.ItemForm", //$NON-NLS-1$ //$NON-NLS-2$
            null).fqn());
    }

    @Test
    public void anExtensionResolvesItsAdoptedObjectInItsOwnScope()
    {
        Configuration extension = MD.createConfiguration();
        Catalog adopted = named(MD.createCatalog(), GOODS);
        adopted.setObjectBelonging(ObjectBelonging.ADOPTED);
        extension.getCatalogs().add(adopted);
        BslModuleAddress address = BslModuleAddress.resolve(MetadataScope.ofConfiguration(extension),
            "Catalog." + GOODS, "ManagerModule"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Catalogs/" + GOODS + "/ManagerModule.bsl", address.sourcePath()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void anExternalObjectsProjectResolvesItsOwnRoot()
    {
        ExternalDataProcessor processor = named(MD.createExternalDataProcessor(), "ExtProc"); //$NON-NLS-1$
        IExternalObjectProject project = mock(IExternalObjectProject.class);
        when(project.getExternalObjects()).thenReturn(new ArrayList<>(List.of(processor)));
        MetadataScope scope = MetadataScope.ofExternalObjectProject(null, MD.createConfiguration(), project);
        BslModuleAddress address = BslModuleAddress.resolve(scope, "ВнешняяОбработка.extproc", null); //$NON-NLS-1$
        assertEquals("ExternalDataProcessor.ExtProc", address.fqn()); //$NON-NLS-1$
        assertEquals("src/ExternalDataProcessors/ExtProc/ObjectModule.bsl", address.projectPath()); //$NON-NLS-1$
        assertResolveRefusalStarts("No metadata object 'Catalog.X' in this project", scope, "Catalog.X"); //$NON-NLS-1$ //$NON-NLS-2$
        try
        {
            BslModuleAddress.resolve(scope, "Configuration", "SessionModule"); //$NON-NLS-1$ //$NON-NLS-2$
            fail("an external-objects project has no configuration root of its own"); //$NON-NLS-1$
        }
        catch (IllegalArgumentException e)
        {
            assertNotNull(Refusals.messageOf(e));
        }
    }

    // ==================== helpers ====================

    private static List<Kind> kindsOf(String... segments)
    {
        return BslModuleAddress.kindsOf(BslModuleAddress.ownerClass(List.of(segments)));
    }

    private static void assertKinds(List<Kind> expected, String... types)
    {
        for (String type : types)
        {
            assertEquals(type, expected, kindsOf(type, "X")); //$NON-NLS-1$
        }
    }

    private static void assertPath(String sourcePath, String fqn, String moduleType)
    {
        BslModuleAddress address = BslModuleAddress.parse(fqn, moduleType);
        assertEquals(fqn, sourcePath, address.sourcePath());
        assertEquals(fqn, address, BslModuleAddress.ofPath("src/" + sourcePath)); //$NON-NLS-1$
    }

    private static void assertRefusal(String expected, String fqn, String moduleType)
    {
        assertEquals(expected, refusal(fqn, moduleType));
    }

    private static void assertRefusalStarts(String prefix, String fqn, String moduleType)
    {
        String message = refusal(fqn, moduleType);
        assertTrue(message, message.startsWith(prefix));
    }

    private static String refusal(String fqn, String moduleType)
    {
        try
        {
            BslModuleAddress.parse(fqn, moduleType);
        }
        catch (IllegalArgumentException e)
        {
            assertNotNull("a refusal, not a crash", Refusals.messageOf(e)); //$NON-NLS-1$
            return e.getMessage();
        }
        fail("expected a refusal for " + fqn + " / " + moduleType); //$NON-NLS-1$ //$NON-NLS-2$
        return null;
    }

    private static void assertResolveRefusalStarts(String prefix, MetadataScope scope, String fqn)
    {
        try
        {
            BslModuleAddress.resolve(scope, fqn, null);
            fail("expected a refusal for " + fqn); //$NON-NLS-1$
        }
        catch (IllegalArgumentException e)
        {
            assertTrue(e.getMessage(), e.getMessage().startsWith(prefix));
        }
    }

    private static <T extends com._1c.g5.v8.dt.metadata.mdclass.MdObject> T named(T object, String name)
    {
        object.setName(name);
        return object;
    }
}
