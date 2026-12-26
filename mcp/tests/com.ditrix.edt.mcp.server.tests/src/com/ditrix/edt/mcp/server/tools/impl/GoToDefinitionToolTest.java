/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.Path;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.impl.ResourceImpl;
import org.eclipse.xtext.parser.IParser;
import org.junit.Test;

import com._1c.g5.v8.dt.bsl.BslStandaloneSetup;
import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.utils.HeadlessReadFixture;
import com.ditrix.edt.mcp.server.utils.MockLocations;

/**
 * Tests for {@link GoToDefinitionTool}.
 * <p>
 * Covers tool metadata, the input schema, and the argument-validation
 * sentinels that return before any Eclipse/EDT access. The actual definition
 * resolution runs on the UI thread via {@code PlatformUI.getWorkbench()} and
 * needs a live workbench, so it is covered by the E2E suite, not here.
 * <p>
 * Bilingual note: the Russian-to-English FQN normalization these navigation
 * tools rely on lives in the shared {@code MetadataTypeUtils.normalizeFqn} and
 * is exhaustively tested in {@code MetadataTypeUtilsTest} (e.g. Документ.Встреча,
 * Справочник.УслугиSLA). This test only asserts that a non-canonical-dialect
 * symbol passes argument validation (i.e. is not rejected as missing/blank).
 */
public class GoToDefinitionToolTest
{
    @Test
    public void adoptedModuleUsesBaseIdentityAndPrivateMethodsInBothDialects() throws Exception
    {
        String localPath = "CommonModules/Calc/Module.bsl";
        String basePath = "CommonModules/Калькулятор/Module.bsl";
        String localText = "Procedure LocalOnly()\nEndProcedure\n";
        String baseText = "// Base-only documentation\nProcedure InternalCheck()\nEndProcedure\n"
            + "\nФункция Закрытая()\n    Возврат 42;\nКонецФункции\n";
        var parser = new BslStandaloneSetup().createInjectorAndDoEMFRegistration().getInstance(IParser.class);
        Module localModule = parseModule(parser, "Extension", localPath, localText);
        Module baseModule = parseModule(parser, "Base", basePath, baseText);
        // EDT's source module may still hold the base before an edit made InternalCheck private.
        Module staleBase = parseModule(parser, "Base", basePath,
            baseText.replace("Procedure InternalCheck()", "Procedure InternalCheck() Export"));
        IProject extension = projectWithSource("Extension", localPath, localText);
        IProject base = projectWithSource("Base", basePath, baseText);
        int[] baseReads = {0};
        var tool = new GoToDefinitionTool((project, path) -> project == base ? baseModule : localModule,
            (project, module, lookup) -> {
                assertEquals(extension, project);
                assertEquals(localModule, module);
                baseReads[0]++;
                return lookup.apply(base, staleBase);
            });

        String local = tool.resolveMethodInModule(extension, "Extension", moduleFile(extension, localPath), "localonly", true, null);
        assertTrue(local, local.contains("projectName: Extension\n"));
        assertFalse(local, local.contains("base configuration"));
        assertEquals(0, baseReads[0]);

        String english = tool.resolveMethodInModule(extension, "Extension", moduleFile(extension, localPath), "INTERNALCHECK", true, null);
        assertTrue(english, english.contains("projectName: Base\nfqn: CommonModule.Калькулятор\nmoduleType: Module\nmethod: InternalCheck\n"
            + "type: Procedure\nexport: false\nstartLine: 1\nendLine: 3\n"));
        assertTrue(english, english.contains("Declared in the base configuration."));
        assertTrue(english, english.contains("// Base-only documentation\nProcedure InternalCheck()\nEndProcedure"));
        String russian = tool.resolveMethodInModule(extension, "Extension", moduleFile(extension, localPath), "зАКРЫТАЯ", false, "Calc");
        assertTrue(russian, russian.contains("projectName: Base"));
        assertTrue(russian, russian.contains("method: Закрытая\ntype: Function\nexport: false\nstartLine: 5\nendLine: 7"));
        assertTrue(russian, russian.contains("qualifiedName: Calc.Закрытая"));
        assertFalse(russian, russian.contains("Возврат 42;"));
        assertTrue(russian, russian.contains("Declared in the base configuration."));

        String missing = tool.resolveMethodInModule(extension, "Extension", moduleFile(extension, localPath), "Missing", true, null);
        var error = com.google.gson.JsonParser.parseString(missing).getAsJsonObject();
        assertFalse(error.get("success").getAsBoolean());
        String message = error.get("error").getAsString();
        assertTrue(message, message.contains("Method 'Missing'"));
        assertTrue(message, message.contains("**Available methods** (1):\n\n- LocalOnly\n\nBase configuration"));
        assertTrue(message, message.contains("**Available methods** (2):\n\n- InternalCheck\n- Закрытая\n"));
        assertEquals(3, baseReads[0]);
    }

    @Test
    public void anInterceptedMethodEndsWithTheInterceptionFooterFromTheBaseAndTheExtension() throws Exception
    {
        String path = "CommonModules/Calc/Module.bsl";
        String baseText = "Procedure Target() Export\nEndProcedure\n\nФункция Цель() Экспорт\nКонецФункции\n"
            + "\nProcedure Plain() Export\nEndProcedure\n";
        String extText = "&Around(\"Target\")\nProcedure tests_Target()\nEndProcedure\n";
        var parser = new BslStandaloneSetup().createInjectorAndDoEMFRegistration().getInstance(IParser.class);
        Module baseModule = parseModule(parser, "Base", path, baseText);
        Module extModule = parseModule(parser, "Extension", path, extText);
        IProject base = projectWithSource("Base", path, baseText);
        IProject extension = projectWithSource("Extension", path, extText);
        String around = "\n> **Intercepted by extension** `Extension`: `tests_Target` via `&Around`\n";
        String russian = "\n> **Intercepted by extension** `Extension`: `tests_Цель` via `&Вместо`\n"
            + "\n> **Intercepted by extension** `Extension`: `tests_ЦельПосле` via `&После`\n";
        java.util.List<String> seen = new java.util.ArrayList<>();
        java.util.function.BiFunction<Module, com._1c.g5.v8.dt.bsl.model.Method, String> footer = (module, method) -> {
            seen.add(module.eResource().getURI().segment(1) + ":" + method.getName()); //$NON-NLS-1$
            if (module != baseModule)
            {
                return null;
            }
            return "Target".equals(method.getName()) ? around : "Цель".equals(method.getName()) ? russian : null; //$NON-NLS-1$ //$NON-NLS-2$
        };
        var tool = new GoToDefinitionTool((project, modulePath) -> project == base ? baseModule : extModule,
            (project, module, lookup) -> lookup.apply(base, baseModule), footer);

        String fromBase = tool.resolveMethodInModule(base, "Base", moduleFile(base, path), "Target", true, "Calc");
        assertTrue(fromBase, fromBase.endsWith("```bsl\nProcedure Target() Export\nEndProcedure\n```\n" + around));
        assertFalse(fromBase, fromBase.contains("Declared in the base configuration."));

        String fromExtension = tool.resolveMethodInModule(extension, "Extension", moduleFile(extension, path), "target", false, "Calc");
        assertTrue(fromExtension, fromExtension.contains("projectName: Base\n"));
        assertTrue(fromExtension, fromExtension.contains("> Declared in the base configuration.\n"));
        assertTrue(fromExtension, fromExtension.endsWith(around));

        String cyrillic = tool.resolveMethodInModule(base, "Base", moduleFile(base, path), "цЕЛЬ", true, "Calc");
        assertTrue(cyrillic, cyrillic.endsWith("```bsl\nФункция Цель() Экспорт\nКонецФункции\n```\n" + russian));

        String plain = tool.resolveMethodInModule(base, "Base", moduleFile(base, path), "Plain", true, "Calc");
        String unwired = new GoToDefinitionTool((project, modulePath) -> baseModule,
            (project, module, lookup) -> null).resolveMethodInModule(base, "Base", moduleFile(base, path), "Plain", true, "Calc");
        assertEquals(unwired, plain);
        assertEquals(java.util.List.of("Base:Target", "Base:Target", "Base:Цель", "Base:Plain"), seen);
    }

    @Test
    public void anUnloadableBaseModuleIsReadFromItsSavedTextNotFromEdtsSourceModule() throws Exception
    {
        String localPath = "CommonModules/Calc/Module.bsl";
        String basePath = "CommonModules/Calc/Module.bsl";
        String baseText = "Procedure InternalCheck()\nEndProcedure\n";
        var parser = new BslStandaloneSetup().createInjectorAndDoEMFRegistration().getInstance(IParser.class);
        Module localModule = parseModule(parser, "Extension", localPath, "Procedure LocalOnly()\nEndProcedure\n");
        // EDT's source module still says Export; the saved base text no longer does.
        Module staleBase = parseModule(parser, "Base", basePath, "Procedure InternalCheck() Export\nEndProcedure\n");
        IProject extension = projectWithSource("Extension", localPath, "Procedure LocalOnly()\nEndProcedure\n");
        IProject base = projectWithSource("Base", basePath, baseText);
        var tool = new GoToDefinitionTool((project, path) -> project == base ? null : localModule,
            (project, module, lookup) -> lookup.apply(base, staleBase));

        String result = tool.resolveMethodInModule(extension, "Extension", moduleFile(extension, localPath), "InternalCheck", true, null);
        assertTrue(result, result.contains("projectName: Base\n"));
        assertTrue(result, result.contains("export: false"));
        assertTrue(result, result.contains("EDT could not load the base module now"));
        assertTrue(result, result.contains("Declared in the base configuration."));
    }

    @Test
    public void aDroppedMethodTheTextCannotDelimitIsRefusedWithoutBorrowedBoundsInBothDialects() throws Exception
    {
        String path = "CommonModules/Calc/Module.bsl";
        var english = com.ditrix.edt.mcp.server.utils.BslMethodRecoveryTest.DROPPED_UNDELIMITED;
        for (var lines : java.util.List.of(english, com.ditrix.edt.mcp.server.utils.BslMethodRecoveryTest.russian(english)))
        {
            Module module = com.ditrix.edt.mcp.server.utils.BslTestModules.parse(lines);
            com.ditrix.edt.mcp.server.utils.BslMethodRecoveryTest.assertDroppedAndBorrowed(lines, module);
            IProject project = projectWithSource("Extension", path, String.join("\n", lines) + "\n");
            var recovering = new GoToDefinitionTool((p, modulePath) -> module, (p, m, lookup) -> {
                throw new AssertionError("Target is declared locally");
            });
            var textOnly = new GoToDefinitionTool((p, modulePath) -> null);
            for (GoToDefinitionTool tool : java.util.List.of(recovering, textOnly))
            {
                String result = tool.resolveMethodInModule(project, "Extension", moduleFile(project, path), "target", true, null);
                var error = com.google.gson.JsonParser.parseString(result).getAsJsonObject();
                assertFalse(result, error.get("success").getAsBoolean());
                String message = error.get("error").getAsString();
                assertTrue(message, message.startsWith("Method 'Target' in CommonModule.Calc Module"
                    + " is declared in saved source at line 5, but its bounds cannot be read"));
                com.ditrix.edt.mcp.server.utils.BslMethodRecoveryTest.assertQuotesNoSource(message);
                assertFalse(message, message.contains("endLine"));
            }
        }
    }

    @Test
    public void findsDefinitionInSavedTextBeforeLookingInBase()
        throws Exception
    {
        String path = "CommonModules/Calc/Module.bsl";
        String source = "#Region Internal\nFunction Recovered() Export\n    Return 42;\nEndFunction\n#EndRegion\n";
        IProject project = projectWithSource("Extension", path, source);
        Module partial = com._1c.g5.v8.dt.bsl.model.BslFactory.eINSTANCE.createModule();
        var tool = new GoToDefinitionTool((p, modulePath) -> partial, (p, m, lookup) -> {
            throw new AssertionError("Found the local declaration in saved text");
        });
        String result = tool.resolveMethodInModule(project, "Extension", moduleFile(project, path), "recovered", true, null);
        assertTrue(result, result.contains("method: Recovered\ntype: Function\nexport: true\nstartLine: 2\nendLine: 4"));
        assertTrue(result, result.contains("region: Internal"));
        assertTrue(result, result.contains("Span recovered from saved source text because EDT's parse of the module is incomplete."));
        assertTrue(result, result.contains("Return 42;"));
    }

    @Test
    public void aMethodEdtEndsAtAnExtensionMarkerIsShownToItsTerminator() throws Exception
    {
        String path = "CommonModules/Calc/Module.bsl";
        var parser = new BslStandaloneSetup().createInjectorAndDoEMFRegistration().getInstance(IParser.class);
        for (var lines : java.util.List.of(com.ditrix.edt.mcp.server.utils.BslTestModules.RUSSIAN_MARKERS,
            com.ditrix.edt.mcp.server.utils.BslTestModules.ENGLISH_MARKERS))
        {
            String source = String.join("\n", lines) + "\n";
            Module module = parseModule(parser, "Extension", path, source);
            IProject project = projectWithSource("Extension", path, source);
            var tool = new GoToDefinitionTool((p, modulePath) -> module, (p, m, lookup) -> null);
            String name = com.ditrix.edt.mcp.server.utils.BslMethodRecovery.scan(lines).spans().get(0).name;

            String result = tool.resolveMethodInModule(project, "Extension", moduleFile(project, path), name, true, null);
            assertTrue(result, result.contains("endLine: 12\n"));
            assertTrue(result, result.contains(lines.get(11) + "\n```"));
            assertTrue(result, result.contains("EDT's parse of the module is incomplete"));
        }
    }

    private static Module parseModule(IParser parser, String project, String path, String source)
    {
        Module module = (Module)parser.parse(new StringReader(source)).getRootASTElement();
        var resource = new ResourceImpl(URI.createPlatformResourceURI("/" + project + "/src/" + path, true));
        resource.getContents().add(module);
        return module;
    }

    private static IProject projectWithSource(String name, String path, String source) throws Exception
    {
        IProject project = MockLocations.stub(mock(IProject.class), "/" + name);
        IFile file = MockLocations.stub(mock(IFile.class), "/" + name + "/src/" + path);
        when(project.getName()).thenReturn(name);
        when(project.getFile(new Path("src/" + path))).thenReturn(file);
        when(file.exists()).thenReturn(true);
        when(file.getContents()).thenAnswer(invocation -> new ByteArrayInputStream(source.getBytes(StandardCharsets.UTF_8)));
        when(file.getCharset()).thenReturn("UTF-8");
        when(file.getProject()).thenReturn(project);
        when(file.getProjectRelativePath()).thenReturn(new Path("src/" + path));
        when(file.getFullPath()).thenReturn(new Path("/" + name + "/src/" + path));
        return project;
    }

    private static IFile moduleFile(IProject project, String path)
    {
        return project.getFile(new Path("src/" + path));
    }

    @Test
    public void missingMethodIsAnErrorWithTheRealHintInBothResolutionPaths() throws Exception
    {
        var module = com._1c.g5.v8.dt.bsl.model.BslFactory.eINSTANCE.createModule();
        var sibling = com._1c.g5.v8.dt.bsl.model.BslFactory.eINSTANCE.createProcedure();
        sibling.setName("AvailableSibling"); module.getMethods().add(sibling);
        var project = MockLocations.stub(org.mockito.Mockito.mock(org.eclipse.core.resources.IProject.class), "/P");
        var file = MockLocations.stub(org.mockito.Mockito.mock(org.eclipse.core.resources.IFile.class),
            "/P/src/CommonModules/Calc/Module.bsl");
        org.mockito.Mockito.when(project.getFile(new org.eclipse.core.runtime.Path("src/CommonModules/Calc/Module.bsl")))
            .thenReturn(file);
        org.mockito.Mockito.when(file.exists()).thenReturn(true);
        org.mockito.Mockito.when(file.getContents()).thenAnswer(invocation -> new java.io.ByteArrayInputStream(
            "Procedure AvailableSibling()\nEndProcedure\n".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        org.mockito.Mockito.when(file.getCharset()).thenReturn("UTF-8");
        org.mockito.Mockito.when(file.getProject()).thenReturn(project);
        org.mockito.Mockito.when(file.getProjectRelativePath())
            .thenReturn(new org.eclipse.core.runtime.Path("src/CommonModules/Calc/Module.bsl"));
        var resolve = GoToDefinitionTool.class.getDeclaredMethod("resolveMethodInModule",
            org.eclipse.core.resources.IProject.class, String.class, IFile.class, String.class,
            boolean.class, String.class);
        resolve.setAccessible(true);
        for (boolean emf : new boolean[] {true, false})
        {
            var tool = new GoToDefinitionTool((p, path) -> emf ? module : null);
            String result = (String)resolve.invoke(tool, project, "P", file, "Missing", false, null);
            var error = com.google.gson.JsonParser.parseString(result).getAsJsonObject();
            assertFalse(error.get("success").getAsBoolean());
            String message = error.get("error").getAsString();
            assertTrue(message, message.contains("Missing"));
            assertTrue(message, message.contains("Available methods"));
            assertTrue(message, message.contains("- AvailableSibling"));
            assertTrue(message, message.contains("CommonModule.Calc Module"));
            assertFalse(message, message.contains("Module.bsl"));
            assertFalse("message must not contain nested error JSON", message.startsWith("{"));
        }
    }

    @Test
    public void unresolvedSymbolIsAnErrorWithTheExistingUsageHint() throws Exception
    {
        var scope = com.ditrix.edt.mcp.server.utils.MetadataScope.ofConfiguration(
            com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory.eINSTANCE.createConfiguration());
        var build = GoToDefinitionTool.class.getDeclaredMethod("buildNotFoundResponse",
            com.ditrix.edt.mcp.server.utils.MetadataScope.class, String.class, String.class);
        build.setAccessible(true);
        var error = com.google.gson.JsonParser.parseString((String)build.invoke(new GoToDefinitionTool(),
            scope, "MissingModule", "MissingMethod")).getAsJsonObject();
        assertFalse(error.get("success").getAsBoolean());
        String message = error.get("error").getAsString();
        assertTrue(message, message.contains("MissingModule.MissingMethod"));
        assertTrue(message, message.contains("fqn='Document.SalesOrder', moduleType='ObjectModule'"));
    }

    @Test
    public void testSettleProjectNameKeepsAnEmptyName()
    {
        // The extension -> base mapping needs a live workspace (e2e); the null/empty guard does not.
        assertEquals("", GoToDefinitionTool.settleProjectName("")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(null, GoToDefinitionTool.settleProjectName(null));
    }

    @Test
    public void testSettleProjectFallsBackToTheDeclaredBaseWhileTheParentIsUnwired()
    {
        // Wired runtime parent wins; while it is unwired (the context is restarting) the manifest's
        // Base-Project is used; a project that declares no base settles itself.
        assertEquals("Base", GoToDefinitionTool.chooseSettleProject("Ext", "Base", "Declared")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals("Declared", GoToDefinitionTool.chooseSettleProject("Ext", null, "Declared")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("Ext", GoToDefinitionTool.chooseSettleProject("Ext", null, null)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Ext", GoToDefinitionTool.chooseSettleProject("Ext", "", "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    // ==================== Tool metadata ====================

    @Test
    public void testName()
    {
        assertEquals("go_to_definition", new GoToDefinitionTool().getName()); //$NON-NLS-1$
    }

    @Test
    public void testNameConstant()
    {
        assertEquals(GoToDefinitionTool.NAME, new GoToDefinitionTool().getName());
    }

    @Test
    public void testResponseType()
    {
        assertEquals(ResponseType.MARKDOWN, new GoToDefinitionTool().getResponseType());
    }

    @Test
    public void testDescriptionNotEmpty()
    {
        String desc = new GoToDefinitionTool().getDescription();
        assertNotNull(desc);
        assertFalse(desc.isEmpty());
    }

    @Test
    public void testInputSchemaContainsParameters()
    {
        String schema = new GoToDefinitionTool().getInputSchema();
        assertNotNull(schema);
        assertTrue(schema.contains("\"projectName\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"symbol\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"fqn\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"moduleType\"")); //$NON-NLS-1$
        assertFalse(schema.contains("\"modulePath\"")); //$NON-NLS-1$
    }

    /**
     * The slimmed description points to the on-demand guide channel and still
     * names the inverse-of relationship used for tool selection.
     */
    @Test
    public void testDescriptionPointsToGuide()
    {
        String desc = new GoToDefinitionTool().getDescription();
        assertTrue(new GoToDefinitionTool().getGuide().contains("find_references")); //$NON-NLS-1$
        assertTrue(desc.contains("get_tool_guide('go_to_definition')")); //$NON-NLS-1$
    }

    /**
     * The exhaustive detail (modes, conditional fqn rule, bilingual
     * notes) moved out of the always-loaded description/schema into getGuide().
     * Assert it landed there rather than vanishing.
     */
    @Test
    public void testGuideNotEmptyAndContainsMigratedDetail()
    {
        String guide = new GoToDefinitionTool().getGuide();
        assertNotNull(guide);
        assertFalse(guide.isEmpty());
        // Conditional-parameter rule migrated from the schema/description.
        assertTrue(guide.contains("fqn")); //$NON-NLS-1$
        // The three symbol forms / modes section migrated into the guide.
        assertTrue(guide.contains("Modes")); //$NON-NLS-1$
        // Metadata-FQN form example migrated into the guide.
        assertTrue(guide.contains("Catalog.Products")); //$NON-NLS-1$
    }

    // ==================== Argument validation (no workbench needed) ====================

    @Test
    public void testMissingProjectName()
    {
        Map<String, String> params = new HashMap<>();
        params.put("symbol", "Catalog.Products"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new GoToDefinitionTool().execute(params);
        assertTrue(result.contains("projectName is required")); //$NON-NLS-1$
    }

    @Test
    public void testMissingSymbol()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new GoToDefinitionTool().execute(params);
        assertTrue(result.contains("symbol is required")); //$NON-NLS-1$
        assertTrue(result.contains("ModuleName.MethodName"));
        assertTrue(result.contains("Catalog.Products"));
    }

    @Test
    public void testBareMethodNeedsFqn()
    {
        // An unqualified method name (no dot) must be rejected without fqn.
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("symbol", "MyMethod"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new GoToDefinitionTool().execute(params);
        assertTrue(result.contains("fqn is required")); //$NON-NLS-1$
    }

    /**
     * A symbol written in the Russian dialect (Справочник.Товары) must pass
     * argument validation — it is a valid symbol, so the tool must NOT reject
     * it as missing. (Resolution itself is exercised by E2E / MetadataTypeUtilsTest.)
     */
    @Test
    public void testRussianSymbolPassesValidation()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", ""); // blank on purpose: projectName is checked first //$NON-NLS-1$ //$NON-NLS-2$
        params.put("symbol", //$NON-NLS-1$
            "\u0421\u043F\u0440\u0430\u0432\u043E\u0447\u043D\u0438\u043A.\u0422\u043E\u0432\u0430\u0440\u044B"); // Справочник.Товары //$NON-NLS-1$
        String result = new GoToDefinitionTool().execute(params);
        // projectName is blank → we get the projectName sentinel, proving the
        // Russian symbol was accepted (never reported as "symbol is required").
        assertTrue(result.contains("projectName is required")); //$NON-NLS-1$
        assertFalse(result.contains("symbol is required")); //$NON-NLS-1$
    }

    /**
     * Blank (empty-string) projectName is treated as missing by the required-argument
     * guard, exactly like an absent key.
     */
    @Test
    public void testBlankProjectNameIsMissing()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", ""); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("symbol", "Catalog.Products"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new GoToDefinitionTool().execute(params);
        assertTrue(result.contains("projectName is required")); //$NON-NLS-1$
    }

    /**
     * Blank symbol is treated as missing — projectName is present, so the symbol
     * sentinel fires (the symbol guard is the second one checked).
     */
    @Test
    public void testBlankSymbolIsMissing()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("symbol", ""); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new GoToDefinitionTool().execute(params);
        assertTrue(result.contains("symbol is required")); //$NON-NLS-1$
    }

    /**
     * A bare method name WITH a blank fqn is still rejected — an empty
     * fqn does not satisfy the "module context required" rule.
     */
    @Test
    public void testBareMethodWithBlankFqnIsRejected()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("symbol", "MyMethod"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("fqn", ""); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new GoToDefinitionTool().execute(params);
        assertTrue(result.contains("fqn is required")); //$NON-NLS-1$
    }

    // ==================== getResultFileName (pure, no workbench) ====================

    /**
     * A qualified two-part symbol is turned into a per-symbol result filename:
     * the dot becomes a dash and the whole name is lower-cased.
     */
    @Test
    public void testResultFileNameForQualifiedSymbol()
    {
        Map<String, String> params = new HashMap<>();
        params.put("symbol", "Catalog.Products"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("definition-catalog-products.md", //$NON-NLS-1$
            new GoToDefinitionTool().getResultFileName(params));
    }

    /**
     * A bare (single-part) symbol still produces a per-symbol filename — no dot,
     * so nothing to replace, just the lower-cased name.
     */
    @Test
    public void testResultFileNameForBareSymbol()
    {
        Map<String, String> params = new HashMap<>();
        params.put("symbol", "MyMethod"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("definition-mymethod.md", //$NON-NLS-1$
            new GoToDefinitionTool().getResultFileName(params));
    }

    /**
     * The result filename is lower-cased even for an already-mixed-case symbol,
     * and every dot is replaced (not just the first).
     */
    @Test
    public void testResultFileNameLowercasesAndReplacesEveryDot()
    {
        Map<String, String> params = new HashMap<>();
        params.put("symbol", "InformationRegister.Rates.RecordSet"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("definition-informationregister-rates-recordset.md", //$NON-NLS-1$
            new GoToDefinitionTool().getResultFileName(params));
    }

    /**
     * With no symbol argument the generic fallback filename is used (the per-symbol
     * branch is guarded by a non-empty check).
     */
    @Test
    public void testResultFileNameFallbackWhenSymbolMissing()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("definition.md", new GoToDefinitionTool().getResultFileName(params)); //$NON-NLS-1$
    }

    /**
     * An empty-string symbol also takes the fallback branch (the guard rejects both
     * null and empty), so it does not yield "definition-.md".
     */
    @Test
    public void testResultFileNameFallbackWhenSymbolBlank()
    {
        Map<String, String> params = new HashMap<>();
        params.put("symbol", ""); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("definition.md", new GoToDefinitionTool().getResultFileName(params)); //$NON-NLS-1$
    }

    /**
     * An empty params map (no symbol key) falls back to the generic filename
     * without throwing.
     */
    @Test
    public void testResultFileNameWithEmptyParams()
    {
        assertEquals("definition.md", //$NON-NLS-1$
            new GoToDefinitionTool().getResultFileName(new HashMap<>()));
    }
    @Test
    public void testNewModuleOwnersHaveTheirExportedCollectionFolder() throws Exception
    {
        var method = GoToDefinitionTool.class.getDeclaredMethod("getCollectionFolder", String.class);
        method.setAccessible(true);
        for (String type : new String[] {"Bot", "IntegrationService", "WebSocketClient"})
        {
            assertEquals(type + "s", method.invoke(new GoToDefinitionTool(), type));
        }
    }

    @Test
    public void testUnknownProjectStillReportsNotFoundThroughReadDispatch() throws Exception
    {
        try (HeadlessReadFixture fixture = new HeadlessReadFixture())
        {
            String result = new GoToDefinitionTool().execute(
                Map.of("projectName", "NoSuchProject_zz", "symbol", "Catalog.Goods"));
            assertTrue(result, result.contains("Project not found: NoSuchProject_zz"));
            assertTrue(result, result.contains("\"success\":false"));
        }
    }

    @Test
    public void testRestartFailureIsRetriedOnceAndSucceeds() throws Exception
    {
        try (HeadlessReadFixture fixture = new HeadlessReadFixture())
        {
            fixture.failConfigurationLookups(HeadlessReadFixture.restartNpe());
            String result = fixture.call(new GoToDefinitionTool(),
                Map.of("symbol", "Catalog.Goods"));
            assertFalse(result, result.contains("EDT was restarting"));
            verify(fixture.configurations, times(2)).getConfiguration(fixture.project());
        }
    }

    @Test
    public void testRepeatedRestartFailureAnswersRetryableError() throws Exception
    {
        try (HeadlessReadFixture fixture = new HeadlessReadFixture())
        {
            fixture.failConfigurationLookups(HeadlessReadFixture.restartNpe(),
                HeadlessReadFixture.restartNpe());
            String result = fixture.call(new GoToDefinitionTool(),
                Map.of("symbol", "Catalog.Goods"));
            assertTrue(result, result.contains(
                "EDT was restarting the context of project '" + fixture.name() + "'"));
            assertTrue(result, result.contains("\"success\":false"));
            verify(fixture.configurations, times(2)).getConfiguration(fixture.project());
        }
    }

    @Test
    public void testOrdinaryFailureIsNotRetried() throws Exception
    {
        try (HeadlessReadFixture fixture = new HeadlessReadFixture())
        {
            fixture.failConfigurationLookups(new IllegalStateException("boom"));
            String result = fixture.call(new GoToDefinitionTool(),
                Map.of("symbol", "Catalog.Goods"));
            assertEquals(ToolResult.error("boom").toJson(), result);
            verify(fixture.configurations, times(1)).getConfiguration(fixture.project());
        }
    }

    @Test
    public void testWindowedReadParsesOnTheCallingThreadInsideABmRead() throws Exception
    {
        try (HeadlessReadFixture fixture = new HeadlessReadFixture())
        {
            for (String name : new String[] { "EnglishName", "\u041a\u043e\u0434" }) //$NON-NLS-1$ //$NON-NLS-2$
            {
                String result = fixture.callWindowed(new GoToDefinitionTool(),
                    Map.of("symbol", name + ".\u041c\u0430\u0440\u043a\u0435\u0440")); //$NON-NLS-1$ //$NON-NLS-2$
                assertTrue(result, result.contains("\u041c\u0430\u0440\u043a\u0435\u0440")); //$NON-NLS-1$
                fixture.assertWindowedReadsStayedOnCaller(true);
            }
        }
    }

    @Test
    public void testWindowedRestartFailureIsRetriedOnTheCallingThread() throws Exception
    {
        try (HeadlessReadFixture fixture = new HeadlessReadFixture())
        {
            fixture.failConfigurationLookups(HeadlessReadFixture.restartNpe());
            String result = fixture.callWindowed(new GoToDefinitionTool(),
                Map.of("symbol", "Catalog.Goods")); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(result, result.contains("EDT was restarting")); //$NON-NLS-1$
            verify(fixture.configurations, times(2)).getConfiguration(fixture.project());
            fixture.assertWindowedReadsStayedOnCaller(false);
        }
    }

    @Test
    public void unreadableFormsAreNotAnEmptyModuleList() throws Exception
    {
        var project = org.mockito.Mockito.mock(org.eclipse.core.resources.IProject.class);
        var folder = org.mockito.Mockito.mock(org.eclipse.core.resources.IFolder.class);
        var forms = org.mockito.Mockito.mock(org.eclipse.core.resources.IFolder.class);
        org.mockito.Mockito.when(project.getFolder(org.mockito.ArgumentMatchers.any(org.eclipse.core.runtime.IPath.class)))
            .thenReturn(folder);
        org.mockito.Mockito.when(folder.exists()).thenReturn(true);
        org.mockito.Mockito.when(folder.members()).thenReturn(new org.eclipse.core.resources.IResource[] { forms });
        org.mockito.Mockito.when(forms.members()).thenThrow(new org.eclipse.core.runtime.CoreException(
            org.eclipse.core.runtime.Status.error("private detail")));
        var object = com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory.eINSTANCE.createDocument();
        object.setName("Продажа");
        for (String type : new String[] { "Document", "Документ" })
        {
            String answer = new GoToDefinitionTool().formatMetadataDefinition(project, "P", object, type);
            assertEquals(com.ditrix.edt.mcp.server.protocol.ToolResult.error("Could not list BSL modules for "
                + type + ".Продажа in P. Check that the project is open and retry.").toJson(), answer);
        }
    }
}
