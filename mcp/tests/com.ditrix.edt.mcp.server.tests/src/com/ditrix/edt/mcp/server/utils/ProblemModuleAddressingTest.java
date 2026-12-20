/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CommonModule;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.UnknownArguments;
import com.ditrix.edt.mcp.server.tools.impl.ApplyQuickFixTool;
import com.ditrix.edt.mcp.server.tools.impl.GetMarkersTool;
import com.ditrix.edt.mcp.server.tools.impl.GetProblemSummaryTool;
import com.ditrix.edt.mcp.server.tools.impl.GetProjectErrorsTool;
import com.ditrix.edt.mcp.server.tools.problems.ProblemModules;
import com.ditrix.edt.mcp.server.utils.ModuleAddressArguments.Module;
import com.ditrix.edt.mcp.server.utils.ModuleAddressArguments.Need;
import com.ditrix.edt.mcp.server.utils.ModuleAddressArguments.Parsed;
import com.google.gson.Gson;
import com.google.gson.JsonParser;

/**
 * The problems tools address modules by {@code fqn} + {@code moduleType}: the {@code modules} filter, the quick-fix
 * locator, and the pair every marker row answers. Real workspace project, model built in memory.
 */
public class ProblemModuleAddressingTest
{
    private static final String GOODS = "\u0422\u043e\u0432\u0430\u0440\u044b"; //$NON-NLS-1$
    private static final String CALC = "\u0420\u0430\u0441\u0447\u0435\u0442"; //$NON-NLS-1$
    private static final String CALC_PATH = "CommonModules/" + CALC + "/Module.bsl"; //$NON-NLS-1$ //$NON-NLS-2$
    private static final String GOODS_OBJECT_PATH = "Catalogs/" + GOODS + "/ObjectModule.bsl"; //$NON-NLS-1$ //$NON-NLS-2$

    private SearchFixtureProject fixture;
    private MetadataScope scope;

    @Before
    public void setUp() throws Exception
    {
        fixture = SearchFixtureProject.create();
        fixture.file("src/" + GOODS_OBJECT_PATH, "// object\n"); //$NON-NLS-1$ //$NON-NLS-2$
        fixture.file("src/" + CALC_PATH, "// calc\n"); //$NON-NLS-1$ //$NON-NLS-2$
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        config.setName("Cfg"); //$NON-NLS-1$
        Catalog goods = MdClassFactory.eINSTANCE.createCatalog();
        goods.setName(GOODS);
        config.getCatalogs().add(goods);
        CommonModule calc = MdClassFactory.eINSTANCE.createCommonModule();
        calc.setName(CALC);
        config.getCommonModules().add(calc);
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
    }

    // ==================== the modules filter ====================

    @Test
    public void englishAndRussianTokensNarrowToTheSameModuleKeys()
    {
        ProblemModules russian = filter("[{\"fqn\":\"\u041e\u0431\u0449\u0438\u0439\u041c\u043e\u0434\u0443\u043b\u044c." //$NON-NLS-1$
            + CALC + "\"},{\"fqn\":\"\u0421\u043f\u0440\u0430\u0432\u043e\u0447\u043d\u0438\u043a." + GOODS //$NON-NLS-1$
            + "\",\"moduleType\":\"\u041c\u043e\u0434\u0443\u043b\u044c\u041e\u0431\u044a\u0435\u043a\u0442\u0430\"}]"); //$NON-NLS-1$
        ProblemModules english = filter("[{\"fqn\":\"CommonModule." + CALC + "\",\"moduleType\":\"Module\"}," //$NON-NLS-1$ //$NON-NLS-2$
            + "{\"fqn\":\"Catalog." + GOODS + "\",\"moduleType\":\"ObjectModule\"}]"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Arrays.asList(CALC_PATH, GOODS_OBJECT_PATH), russian.paths());
        assertEquals(english.paths(), russian.paths());
        assertEquals(Arrays.asList("CommonModule." + CALC + " Module", "Catalog." + GOODS + " ObjectModule"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            russian.labels());
        assertEquals(2, russian.objectIds().size());

        // The keys the scan compares match the module path EDT's marker carries.
        String markerPath = MarkerRows.resolveBslModulePath("platform:/resource/" + fixture.project().getName() //$NON-NLS-1$
            + "/src/" + CALC_PATH); //$NON-NLS-1$
        assertTrue(MarkerRows.modulePathMatches(markerPath, MarkerRows.modulePathKeys(russian.paths())));
        assertFalse(MarkerRows.modulePathMatches("CommonModules/Other/Module.bsl", //$NON-NLS-1$
            MarkerRows.modulePathKeys(russian.paths())));
    }

    @Test
    public void theKindMayBeOmittedOnlyOnASingleModuleOwner()
    {
        assertEquals(List.of(CALC_PATH), filter("[{\"fqn\":\"CommonModule." + CALC + "\"}]").paths()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(refusal("[{\"fqn\":\"Catalog." + GOODS + "\"}]").contains("Pass moduleType")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void aForeignKindAndAnUnknownOwnerAreRefused()
    {
        assertTrue(refusal("[{\"fqn\":\"CommonModule." + CALC + "\",\"moduleType\":\"FormModule\"}]") //$NON-NLS-1$ //$NON-NLS-2$
            .contains("Unknown moduleType 'FormModule'")); //$NON-NLS-1$
        assertTrue(refusal("[{\"fqn\":\"Catalog.Missing\",\"moduleType\":\"ObjectModule\"}]") //$NON-NLS-1$
            .contains("No metadata object 'Catalog.Missing'")); //$NON-NLS-1$
    }

    @Test
    public void aModuleNeverWrittenMatchesNothingAndIsEchoed()
    {
        ProblemModules modules = filter("[{\"fqn\":\"Catalog." + GOODS + "\",\"moduleType\":\"ManagerModule\"}]"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(List.of("Catalogs/" + GOODS + "/ManagerModule.bsl"), modules.paths()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("no index narrowing to a file that does not exist", modules.objectIds().isEmpty()); //$NON-NLS-1$
        StringBuilder md = new StringBuilder();
        modules.appendWithoutFileNote(md);
        assertTrue(md.toString(), md.toString().contains("Catalog." + GOODS + " ManagerModule")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(md.toString(), md.toString().contains(".bsl")); //$NON-NLS-1$
    }

    @Test
    public void modulesNeedAProjectAndAnEmptyListIsNoFilter()
    {
        ProblemModules.Outcome noProject = ProblemModules.read(Map.of("modules", "[{\"fqn\":\"CommonModule.X\"}]"), null); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(noProject.errorJson(), noProject.errorJson().contains("'modules' needs projectName")); //$NON-NLS-1$
        assertEquals(ProblemModules.NONE, ProblemModules.read(Map.of("modules", "[]"), null).modules()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(ProblemModules.NONE, ProblemModules.read(Map.of(), "P").modules()); //$NON-NLS-1$
        assertFalse(ProblemModules.isNamed(Map.of("modules", " [ ] "))); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(ProblemModules.isNamed(Map.of("modules", "[{}]"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // ==================== the quick-fix locator ====================

    @Test
    public void theQuickFixLocatorJoinsTheMarkersModulePath()
    {
        // apply_quick_fix compares the named module's source-relative path with the marker's own.
        Module russian = one("\u041e\u0431\u0449\u0438\u0439\u041c\u043e\u0434\u0443\u043b\u044c." + CALC, null); //$NON-NLS-1$
        String markerPath = MarkerRows.resolveBslModulePath("platform:/resource/" + fixture.project().getName() //$NON-NLS-1$
            + "/src/" + CALC_PATH); //$NON-NLS-1$
        assertTrue(markerPath.equalsIgnoreCase(BslModuleFiles.sourceRelativePath(russian.file())));
    }

    // ==================== the answer ====================

    @Test
    public void aRowNamesItsModuleByThePairAndNeverByAPath()
    {
        MarkerRows.Row russianName = named("src/" + CALC_PATH); //$NON-NLS-1$
        assertEquals("CommonModule." + CALC, russianName.fqn); //$NON-NLS-1$
        assertEquals("Module", russianName.moduleType); //$NON-NLS-1$
        assertNull(russianName.outsideMetadata);

        MarkerRows.Row english = named("src/CommonModules/Calc/Module.bsl"); //$NON-NLS-1$
        assertEquals("CommonModule.Calc", english.fqn); //$NON-NLS-1$
        assertEquals("CommonModule.Calc.Module", MarkerRows.resourceLocation(english)); //$NON-NLS-1$

        MarkerRows.Row mdo = named("src/Catalogs/" + GOODS + "/" + GOODS + ".mdo"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("Catalog." + GOODS, mdo.fqn); //$NON-NLS-1$
        assertNull(mdo.moduleType);
        assertEquals(List.of("Catalog." + GOODS, ""), Arrays.asList(mdo.addressCells())); //$NON-NLS-1$ //$NON-NLS-2$

        for (MarkerRows.Row row : new MarkerRows.Row[] { russianName, english, mdo })
        {
            row.modulePath = "internal/only"; //$NON-NLS-1$
            String json = new Gson().toJson(row);
            assertFalse(json, json.contains("modulePath")); //$NON-NLS-1$
            assertFalse(json, json.contains("src/")); //$NON-NLS-1$
            assertFalse(json, json.contains(".bsl")); //$NON-NLS-1$
        }
    }

    /** A non-module file is named by its own owner, a nested one too, so an objectFqns filter on that owner keeps it. */
    @Test
    public void aNonModuleFileIsNamedByItsNestedOwner()
    {
        Map<String, String> owners = Map.of(
            "src/ExternalDataSources/E/Tables/T/Forms/F/Form.form", "ExternalDataSource.E.Table.T.Form.F", //$NON-NLS-1$ //$NON-NLS-2$
            "src/ExternalDataSources/E/Cubes/C/Forms/F/Form.form", "ExternalDataSource.E.Cube.C.Form.F", //$NON-NLS-1$ //$NON-NLS-2$
            "src/ExternalDataSources/E/Cubes/C/DimensionTables/D/Forms/F/Form.form", //$NON-NLS-1$
            "ExternalDataSource.E.Cube.C.DimensionTable.D.Form.F", //$NON-NLS-1$
            "src/Reports/R/Templates/Main/Template.dcs", "Report.R.Template.Main", //$NON-NLS-1$ //$NON-NLS-2$
            "src/Catalogs/" + GOODS + "/Forms/Item/Form.form", "Catalog." + GOODS + ".Form.Item", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "src/Catalogs/" + GOODS + "/Forms/Item/BaseForm/Form.form", "Catalog." + GOODS + ".Form.Item", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "src/Configuration/Configuration.mdo", "Configuration"); //$NON-NLS-1$ //$NON-NLS-2$
        for (Map.Entry<String, String> owner : owners.entrySet())
        {
            MarkerRows.Row row = named(owner.getKey());
            assertEquals(owner.getKey(), owner.getValue(), row.fqn);
            assertNull(row.moduleType);
            assertNull(row.outsideMetadata);
            assertTrue(owner.getKey(), ObjectScopeFilter.matches(ObjectScopeFilter.variants(Set.of(owner.getValue()), true),
                MarkerRows.resourceLocation(row), true));
        }
        MarkerRows.Row sibling = named("src/ExternalDataSources/E/Tables/T2/Forms/F/Form.form"); //$NON-NLS-1$
        assertFalse(ObjectScopeFilter.matches(ObjectScopeFilter.variants(Set.of("ExternalDataSource.E.Table.T.Form.F"), true), //$NON-NLS-1$
            MarkerRows.resourceLocation(sibling), true));
    }

    @Test
    public void aFileOutsideTheTreeIsNamedByItsFileWithTheFlag()
    {
        for (String path : new String[] { ".project", "DT-INF/PROJECT.PMF", //$NON-NLS-1$ //$NON-NLS-2$
            "src/Catalogs/" + GOODS + "/Forms/Item/BaseForm/Module.bsl" }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            MarkerRows.Row row = named(path);
            assertEquals(path, row.file);
            assertEquals(Boolean.TRUE, row.outsideMetadata);
            assertNull(path, row.fqn);
            assertNull(MarkerRows.resourceLocation(row));
            assertEquals(List.of(path, "outsideMetadata"), Arrays.asList(row.addressCells())); //$NON-NLS-1$
        }
    }

    // ==================== the old path parameters ====================

    @Test
    public void theOldPathParametersAreUnknown()
    {
        assertUnknown(new GetProjectErrorsTool(), "modulePaths", "modules"); //$NON-NLS-1$ //$NON-NLS-2$
        assertUnknown(new GetProblemSummaryTool(), "modulePaths", "modules"); //$NON-NLS-1$ //$NON-NLS-2$
        assertUnknown(new GetMarkersTool(), "filePath", "objectFqns"); //$NON-NLS-1$ //$NON-NLS-2$
        assertUnknown(new ApplyQuickFixTool(), "modulePath", "moduleType"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(JsonParser.parseString(new ApplyQuickFixTool().getInputSchema()).getAsJsonObject()
            .getAsJsonObject("properties").has("fqn")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // ==================== helpers ====================

    private static void assertUnknown(IMcpTool tool, String old, String replacement)
    {
        assertEquals(tool.getName(), List.of(old),
            UnknownArguments.find(tool.getName(), tool.getInputSchema(), Map.<String, Object> of(old, "x", replacement, "y"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static MarkerRows.Row named(String projectRelativePath)
    {
        MarkerRows.Row row = new MarkerRows.Row();
        MarkerRows.nameResource(projectRelativePath, row);
        return row;
    }

    private ProblemModules filter(String modules)
    {
        Parsed parsed = ModuleAddressArguments.listRequestsOf(Map.of("modules", modules)); //$NON-NLS-1$
        assertNull(parsed.error());
        return ProblemModules.of(ModuleAddressArguments.resolveIn(scope, fixture.project(), parsed.requests(),
            Need.FILE_MAY_BE_MISSING));
    }

    private String refusal(String modules)
    {
        try
        {
            filter(modules);
        }
        catch (IllegalArgumentException e)
        {
            return e.getMessage();
        }
        fail("expected a refusal for " + modules); //$NON-NLS-1$
        return null;
    }

    private Module one(String fqn, String moduleType)
    {
        return ModuleAddressArguments.resolveIn(scope, fixture.project(),
            List.of(new ModuleAddressArguments.Request(fqn, moduleType, "")), Need.EXISTING_FILE).get(0); //$NON-NLS-1$
    }
}
