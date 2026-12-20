/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com._1c.g5.v8.dt.core.platform.IExternalObjectProject;
import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogForm;
import com._1c.g5.v8.dt.metadata.mdclass.CommonModule;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.ExternalDataProcessor;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com.ditrix.edt.mcp.server.utils.BslModuleAddress.Kind;
import com.ditrix.edt.mcp.server.utils.ModuleAddressArguments.Module;
import com.ditrix.edt.mcp.server.utils.ModuleAddressArguments.Need;
import com.ditrix.edt.mcp.server.utils.ModuleAddressArguments.Parsed;
import com.ditrix.edt.mcp.server.utils.ModuleAddressArguments.Request;
import com.google.gson.JsonParser;

/**
 * The module-address reader: arguments, resolution against a project's scope, the module file with the containment
 * rule of a path, and the read / write difference for a module never written. Real workspace project, model built
 * in memory.
 */
public class ModuleAddressArgumentsTest
{
    private static final MdClassFactory MD = MdClassFactory.eINSTANCE;
    private static final String GOODS = "Товары"; //$NON-NLS-1$
    private static final String ITEM_FORM = "ФормаЭлемента"; //$NON-NLS-1$
    private static final String CALC = "Расчет"; //$NON-NLS-1$

    private SearchFixtureProject fixture;
    private MetadataScope scope;
    private Path outside;

    @Before
    public void setUp() throws Exception
    {
        fixture = SearchFixtureProject.create();
        fixture.file("src/Catalogs/" + GOODS + "/ObjectModule.bsl", "// object\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        fixture.file("src/Catalogs/" + GOODS + "/Forms/" + ITEM_FORM + "/Module.bsl", "// form\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        fixture.file("src/CommonModules/" + CALC + "/Module.bsl", "// calc\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        Configuration config = MD.createConfiguration();
        config.setName("Cfg"); //$NON-NLS-1$
        Catalog goods = named(MD.createCatalog(), GOODS);
        CatalogForm form = named(MD.createCatalogForm(), ITEM_FORM);
        goods.getForms().add(form);
        config.getCatalogs().add(goods);
        CommonModule calc = named(MD.createCommonModule(), CALC);
        config.getCommonModules().add(calc);
        config.getCommonModules().add(named(MD.createCommonModule(), "Linked")); //$NON-NLS-1$
        scope = MetadataScope.ofConfiguration(config);
    }

    @After
    public void tearDown() throws Exception
    {
        if (fixture != null)
        {
            fixture.project().refreshLocal(IResource.DEPTH_INFINITE, new NullProgressMonitor());
            fixture.close();
        }
        if (outside != null)
        {
            try (Stream<Path> entries = Files.walk(outside))
            {
                entries.sorted((a, b) -> b.compareTo(a)).forEach(p -> p.toFile().delete());
            }
        }
    }

    // ==================== both languages ====================

    @Test
    public void englishAndRussianTokensResolveToTheSameFile()
    {
        Module english = one("Catalog." + GOODS, "ObjectModule", Need.EXISTING_FILE); //$NON-NLS-1$ //$NON-NLS-2$
        Module russian = one("Справочник." + GOODS.toLowerCase(java.util.Locale.ROOT), "МодульОбъекта", Need.EXISTING_FILE); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(english.address(), russian.address());
        assertEquals("Catalog." + GOODS, russian.address().fqn()); //$NON-NLS-1$
        assertEquals(Kind.OBJECT_MODULE, russian.address().kind());
        assertEquals(english.file(), russian.file());
        assertTrue(russian.fileExists());
        assertEquals(fixture.project(), russian.project());
        assertEquals("src/Catalogs/" + GOODS + "/ObjectModule.bsl", //$NON-NLS-1$ //$NON-NLS-2$
            russian.file().getProjectRelativePath().toString());

        Module form = one("Справочник." + GOODS + ".Форма." + ITEM_FORM, null, Need.EXISTING_FILE); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Catalog." + GOODS + ".Form." + ITEM_FORM, form.address().fqn()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(form.fileExists());
    }

    // ==================== the kind ====================

    @Test
    public void theKindMayBeOmittedOnlyForAnOwnerWithOne()
    {
        assertEquals(Kind.MODULE, one("ОбщийМодуль." + CALC, "", Need.EXISTING_FILE).address().kind()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("'Catalog." + GOODS + "' has several modules: ObjectModule, ManagerModule. Pass moduleType.", //$NON-NLS-1$ //$NON-NLS-2$
            refusal("Catalog." + GOODS, null, Need.EXISTING_FILE)); //$NON-NLS-1$
    }

    @Test
    public void aKindTheOwnerLacksIsRefusedWithItsKinds()
    {
        assertEquals("'Catalog." + GOODS + "' has no RecordSetModule; its modules: ObjectModule, ManagerModule.", //$NON-NLS-1$ //$NON-NLS-2$
            refusal("Catalog." + GOODS, "RecordSetModule", Need.FILE_MAY_BE_MISSING)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Unknown moduleType 'FormModule'. 'CommonModule." + CALC + "' has: Module.", //$NON-NLS-1$ //$NON-NLS-2$
            refusal("CommonModule." + CALC, "FormModule", Need.FILE_MAY_BE_MISSING)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void anUnknownOwnerPointsAtTheListingTool()
    {
        String message = refusal("Catalog.Missing", "ObjectModule", Need.FILE_MAY_BE_MISSING); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(message, message.startsWith("No metadata object 'Catalog.Missing' in this project")); //$NON-NLS-1$
        assertTrue(message, message.contains("get_metadata_objects")); //$NON-NLS-1$
    }

    // ==================== the file ====================

    @Test
    public void aModuleNeverWrittenIsRefusedForAReadAndAcceptedForAWrite()
    {
        String message = refusal("Catalog." + GOODS, "ManagerModule", Need.EXISTING_FILE); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Module 'Catalog." + GOODS + " ManagerModule' has no source file yet: its object exists, " //$NON-NLS-1$ //$NON-NLS-2$
            + "the module was never written. Create it with write_module_source mode=replace.", message); //$NON-NLS-1$
        assertFalse("no path in the answer", message.contains(".bsl")); //$NON-NLS-1$ //$NON-NLS-2$

        Module write = one("Catalog." + GOODS, "ManagerModule", Need.FILE_MAY_BE_MISSING); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(write.fileExists());
        assertFalse(write.file().exists());
        assertEquals("src/Catalogs/" + GOODS + "/ManagerModule.bsl", //$NON-NLS-1$ //$NON-NLS-2$
            write.file().getProjectRelativePath().toString());
    }

    @Test
    public void aModuleUnderALinkedFolderIsRefusedWithoutAPath() throws Exception
    {
        outside = Files.createTempDirectory("module-address-outside").toRealPath(); //$NON-NLS-1$
        Files.writeString(outside.resolve("Module.bsl"), "// outside\n"); //$NON-NLS-1$ //$NON-NLS-2$
        IFolder linked = fixture.project().getFolder("src/CommonModules/Linked"); //$NON-NLS-1$
        linked.createLink(outside.toUri(), IResource.NONE, new NullProgressMonitor());
        for (Need need : Need.values())
        {
            String message = refusal("CommonModule.Linked", null, need); //$NON-NLS-1$
            assertEquals("Module 'CommonModule.Linked Module' of project '" + fixture.name() //$NON-NLS-1$
                + "' lies outside the project (through a linked folder, a symbolic link or a junction). " //$NON-NLS-1$
                + "Nothing was read or written.", message); //$NON-NLS-1$
            assertFalse(message, message.contains(outside.toString()));
        }
    }

    // ==================== project kinds ====================

    @Test
    public void anExtensionResolvesItsAdoptedObjectInItsOwnScope() throws Exception
    {
        Configuration extension = MD.createConfiguration();
        Catalog adopted = named(MD.createCatalog(), GOODS);
        adopted.setObjectBelonging(ObjectBelonging.ADOPTED);
        extension.getCatalogs().add(adopted);
        List<Module> modules = ModuleAddressArguments.resolveIn(MetadataScope.ofConfiguration(extension),
            fixture.project(), List.of(new Request("Catalog." + GOODS, "ObjectModule", "")), Need.EXISTING_FILE); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("Catalog." + GOODS + " ObjectModule", modules.get(0).address().describe()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(modules.get(0).fileExists());
    }

    @Test
    public void anExternalObjectsProjectResolvesItsOwnRoot() throws Exception
    {
        fixture.file("src/ExternalDataProcessors/ExtProc/ObjectModule.bsl", "// ext\n"); //$NON-NLS-1$ //$NON-NLS-2$
        ExternalDataProcessor processor = named(MD.createExternalDataProcessor(), "ExtProc"); //$NON-NLS-1$
        IExternalObjectProject project = mock(IExternalObjectProject.class);
        when(project.getExternalObjects()).thenReturn(new ArrayList<>(List.of(processor)));
        MetadataScope external = MetadataScope.ofExternalObjectProject(null, MD.createConfiguration(), project);
        Module module = ModuleAddressArguments.resolveIn(external, fixture.project(),
            List.of(new Request("ВнешняяОбработка.extproc", null, "")), Need.EXISTING_FILE).get(0); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("ExternalDataProcessor.ExtProc", module.address().fqn()); //$NON-NLS-1$
        assertEquals(Kind.OBJECT_MODULE, module.address().kind());
        assertTrue(module.fileExists());
    }

    // ==================== the list ====================

    @Test
    public void aListResolvesInOrderWithoutDuplicates()
    {
        Parsed parsed = ModuleAddressArguments.listRequestsOf(Map.of("modules", "[{\"fqn\": \"ОбщийМодуль." + CALC //$NON-NLS-1$ //$NON-NLS-2$
            + "\"}, {\"fqn\": \"Catalog." + GOODS + "\", \"moduleType\": \"ObjectModule\"}, {\"fqn\": \"CommonModule." //$NON-NLS-1$ //$NON-NLS-2$
            + CALC + "\", \"moduleType\": null}]")); //$NON-NLS-1$
        assertNull(parsed.error());
        List<Module> modules = ModuleAddressArguments.resolveIn(scope, fixture.project(), parsed.requests(),
            Need.EXISTING_FILE);
        assertEquals(2, modules.size());
        assertEquals("CommonModule." + CALC + " Module", modules.get(0).address().describe()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Catalog." + GOODS + " ObjectModule", modules.get(1).address().describe()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void oneBadEntryRefusesTheWholeListNamingIt()
    {
        Parsed parsed = ModuleAddressArguments.listRequestsOf(Map.of("modules", "[{\"fqn\": \"CommonModule." + CALC //$NON-NLS-1$ //$NON-NLS-2$
            + "\"}, {\"fqn\": \"Catalog.Missing\", \"moduleType\": \"ObjectModule\"}]")); //$NON-NLS-1$
        try
        {
            ModuleAddressArguments.resolveIn(scope, fixture.project(), parsed.requests(), Need.FILE_MAY_BE_MISSING);
            fail("the second item must refuse the list"); //$NON-NLS-1$
        }
        catch (IllegalArgumentException e)
        {
            assertTrue(e.getMessage(), e.getMessage().startsWith(
                "modules item 2 (fqn 'Catalog.Missing'): No metadata object 'Catalog.Missing'")); //$NON-NLS-1$
        }
        Parsed early = ModuleAddressArguments.listRequestsOf(Map.of("modules", //$NON-NLS-1$
            "[{\"fqn\": \"CommonModule.A\"}, {\"fqn\": \"Catalog.X\"}]")); //$NON-NLS-1$
        assertEquals("modules item 2 (fqn 'Catalog.X'): 'Catalog.X' has several modules: ObjectModule, " //$NON-NLS-1$
            + "ManagerModule. Pass moduleType.", ModuleAddressArguments.validateWithoutModel(early.requests())); //$NON-NLS-1$
    }

    @Test
    public void aListOfAnotherShapeIsRefused()
    {
        assertShapeRefused("{\"fqn\": \"CommonModule.A\"}", "it is not a JSON array"); //$NON-NLS-1$ //$NON-NLS-2$
        assertShapeRefused("CommonModule.A", "it is not a JSON array"); //$NON-NLS-1$ //$NON-NLS-2$
        assertShapeRefused("[\"CommonModule.A\"]", "modules item 1 is not an object"); //$NON-NLS-1$ //$NON-NLS-2$
        assertShapeRefused("[{\"moduleType\": \"Module\"}]", "modules item 1 needs a string fqn"); //$NON-NLS-1$ //$NON-NLS-2$
        assertShapeRefused("[{\"fqn\": \"CommonModule.A\", \"moduleType\": 1}]", "modules item 1 needs a string fqn"); //$NON-NLS-1$ //$NON-NLS-2$
        Parsed unknown = ModuleAddressArguments.listRequestsOf(Map.of("modules", //$NON-NLS-1$
            "[{\"fqn\": \"CommonModule.A\", \"modulePath\": \"x\"}]")); //$NON-NLS-1$
        assertTrue(unknown.error(), unknown.error().startsWith("Unknown member 'modulePath' in modules item 1.")); //$NON-NLS-1$
        for (String absent : new String[] { "", " ", "null", "[]" }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {
            Parsed none = ModuleAddressArguments.listRequestsOf(Map.of("modules", absent)); //$NON-NLS-1$
            assertNull(none.error());
            assertTrue(none.requests().isEmpty());
        }
        assertTrue(ModuleAddressArguments.listRequestsOf(Map.of()).requests().isEmpty());
    }

    // ==================== the copy source ====================

    @Test
    public void theCopySourceIsOptionalAndNamedInItsRefusals()
    {
        Parsed none = ModuleAddressArguments.copyRequestOf(Map.of());
        assertNull(none.error());
        assertTrue(none.requests().isEmpty());
        assertEquals("fromModuleType applies only with fromFqn: pass fromFqn, the object that owns the module to " //$NON-NLS-1$
            + "copy from.", ModuleAddressArguments.copyRequestOf(Map.of("fromModuleType", "Module")).error()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        Parsed copy = ModuleAddressArguments.copyRequestOf(Map.of("fromFqn", "Справочник." + GOODS, //$NON-NLS-1$ //$NON-NLS-2$
            "fromModuleType", "МодульМенеджера")); //$NON-NLS-1$ //$NON-NLS-2$
        try
        {
            ModuleAddressArguments.resolveIn(scope, fixture.project(), copy.requests(), Need.EXISTING_FILE);
            fail("a copy source must exist"); //$NON-NLS-1$
        }
        catch (IllegalArgumentException e)
        {
            assertTrue(e.getMessage(), e.getMessage().startsWith("Copy source: Module 'Catalog." //$NON-NLS-1$
                + GOODS + " ManagerModule' has no source file yet")); //$NON-NLS-1$
        }
    }

    @Test
    public void copySourceRefusalsNameTheCopySourceArguments()
    {
        assertEquals("Copy source: 'Catalog.Goods' has several modules: ObjectModule, ManagerModule. Pass " //$NON-NLS-1$
            + "fromModuleType.", ModuleAddressArguments.validateWithoutModel(ModuleAddressArguments.copyRequestOf( //$NON-NLS-1$
                Map.of("fromFqn", "Catalog.Goods")).requests())); //$NON-NLS-1$ //$NON-NLS-2$
        String kindInFqn = ModuleAddressArguments.validateWithoutModel(ModuleAddressArguments.copyRequestOf(
            Map.of("fromFqn", "CommonModule.Calc.Module")).requests()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Copy source: 'CommonModule.Calc.Module' ends with a module kind. The kind is a separate " //$NON-NLS-1$
            + "value: pass fromFqn 'CommonModule.Calc' and fromModuleType 'Module'.", kindInFqn); //$NON-NLS-1$
        String unknown = ModuleAddressArguments.validateWithoutModel(ModuleAddressArguments.copyRequestOf(
            Map.of("fromFqn", "Catalog.Goods", "fromModuleType", "Bogus")).requests()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(unknown, unknown.startsWith("Copy source: Unknown fromModuleType 'Bogus'.")); //$NON-NLS-1$
        // The target's own refusals keep naming fqn and moduleType.
        assertEquals("'Catalog.Goods' has several modules: ObjectModule, ManagerModule. Pass moduleType.", //$NON-NLS-1$
            ModuleAddressArguments.validateWithoutModel(ModuleAddressArguments.requestOf(
                Map.of("fqn", "Catalog.Goods")).requests())); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // ==================== the public entry, before any model access ====================

    @Test
    public void theEntryRefusesBadArgumentsAndAMissingProjectAsErrorJson()
    {
        ModuleAddressArguments.Outcome missingFqn = ModuleAddressArguments.read(Map.of("moduleType", "Module"), //$NON-NLS-1$ //$NON-NLS-2$
            ProjectContext.of(fixture.name()), Need.EXISTING_FILE);
        assertFalse(missingFqn.ok());
        assertTrue(missingFqn.errorJson(), errorOf(missingFqn).startsWith("fqn is required: the metadata object that owns")); //$NON-NLS-1$

        ModuleAddressArguments.Outcome kindInFqn = ModuleAddressArguments.read(Map.of("fqn", "CommonModule.Calc.Module"), //$NON-NLS-1$ //$NON-NLS-2$
            ProjectContext.of(fixture.name()), Need.EXISTING_FILE);
        assertEquals("'CommonModule.Calc.Module' ends with a module kind. The kind is a separate value: pass fqn " //$NON-NLS-1$
            + "'CommonModule.Calc' and moduleType 'Module'.", errorOf(kindInFqn)); //$NON-NLS-1$

        ModuleAddressArguments.Outcome noProject = ModuleAddressArguments.read(Map.of("fqn", "CommonModule.Calc"), //$NON-NLS-1$ //$NON-NLS-2$
            ProjectContext.of("ZzNoSuchProject"), Need.EXISTING_FILE); //$NON-NLS-1$
        assertEquals(ProjectContext.notFoundMessage("ZzNoSuchProject"), errorOf(noProject)); //$NON-NLS-1$

        ModuleAddressArguments.Outcome noCopy = ModuleAddressArguments.readCopySource(Map.of(),
            ProjectContext.of("ZzNoSuchProject")); //$NON-NLS-1$
        assertTrue(noCopy.ok());
        assertNull(noCopy.module());
        assertTrue(ModuleAddressArguments.readList(Map.of(), ProjectContext.of(fixture.name()), Need.EXISTING_FILE)
            .modules().isEmpty());
    }

    // ==================== helpers ====================

    private Module one(String fqn, String moduleType, Need need)
    {
        List<Module> modules = ModuleAddressArguments.resolveIn(scope, fixture.project(),
            List.of(new Request(fqn, moduleType, "")), need); //$NON-NLS-1$
        assertEquals(1, modules.size());
        return modules.get(0);
    }

    private String refusal(String fqn, String moduleType, Need need)
    {
        try
        {
            one(fqn, moduleType, need);
        }
        catch (IllegalArgumentException e)
        {
            assertNotNull("a refusal, not a crash", Refusals.messageOf(e)); //$NON-NLS-1$
            return e.getMessage();
        }
        fail("expected a refusal for " + fqn + " / " + moduleType); //$NON-NLS-1$ //$NON-NLS-2$
        return null;
    }

    private static void assertShapeRefused(String value, String detail)
    {
        Parsed parsed = ModuleAddressArguments.listRequestsOf(Map.of("modules", value)); //$NON-NLS-1$
        assertNotNull(value, parsed.error());
        assertTrue(parsed.error(), parsed.error().startsWith("'modules' must be an array of {fqn, moduleType} objects")); //$NON-NLS-1$
        assertTrue(parsed.error(), parsed.error().contains(detail));
    }

    private static String errorOf(ModuleAddressArguments.Outcome outcome)
    {
        assertFalse(outcome.ok());
        return JsonParser.parseString(outcome.errorJson()).getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$
    }

    private static <T extends MdObject> T named(T object, String name)
    {
        object.setName(name);
        return object;
    }
}
