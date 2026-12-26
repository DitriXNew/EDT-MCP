/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.runtime.IStatus;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.validation.marker.IMarkerManager;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.PluginLog;
import com.ditrix.edt.mcp.server.utils.AdoptedModuleStateTestFixtures;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.LanguageToolJobs;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.e1c.g5.v8.dt.check.ICheckScheduler;
import com.e1c.g5.v8.dt.check.qfix.IFixManager;
import com.e1c.g5.v8.dt.check.settings.ICheckRepository;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Drives each sibling's actual refusal branch with a resolved project and mocked EDT services. */
public class SiblingContextReasonTest
{
    private static final String CONFIGURATION_NATURE = "com._1c.g5.v8.dt.core.V8ConfigurationNature";
    private Field plugin;
    private Object previousPlugin;
    private Activator activator;
    private IProject project;
    private IProjectDescription description;
    private ProjectContext context;

    @Before
    public void setUp() throws Exception
    {
        plugin = Activator.class.getDeclaredField("plugin");
        plugin.setAccessible(true);
        previousPlugin = plugin.get(null);
        activator = mock(Activator.class);
        plugin.set(null, activator);
        project = mock(IProject.class);
        description = mock(IProjectDescription.class);
        when(project.getName()).thenReturn("Demo");
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getDescription()).thenReturn(description);
        when(description.getNatureIds()).thenReturn(new String[] { CONFIGURATION_NATURE });
        when(project.hasNature(CONFIGURATION_NATURE)).thenReturn(true);
        when(activator.getDtProjectManager()).thenReturn(mock(IDtProjectManager.class));
        when(activator.getBmModelManager()).thenReturn(mock(IBmModelManager.class));
        when(activator.getCheckScheduler()).thenReturn(mock(ICheckScheduler.class));
        when(activator.getMarkerManager()).thenReturn(mock(IMarkerManager.class));
        when(activator.getFixManager()).thenReturn(mock(IFixManager.class));
        when(activator.getCheckRepository()).thenReturn(mock(ICheckRepository.class));
        Constructor<ProjectContext> constructor =
            ProjectContext.class.getDeclaredConstructor(String.class, IProject.class);
        constructor.setAccessible(true);
        context = constructor.newInstance("Demo", project);
    }

    @After
    public void tearDown() throws Exception
    {
        plugin.set(null, previousPlugin);
    }

    @Test
    public void getTranslationProjectInfoWiresTheSharedContextReason() throws Exception
    {
        assertContextReason(new GetTranslationProjectInfoTool().execute(projectParams(), ignored -> context),
            "Not an EDT project: Demo.");
        makePlain();
        assertEquals("Not an EDT project: Demo",
            error(new GetTranslationProjectInfoTool().execute(projectParams(), ignored -> context)));
    }

    @Test
    public void translateConfigurationWiresTheSharedContextReason() throws Exception
    {
        assertContextReason(new TranslateConfigurationTool().execute(translationParams(), ignored -> context),
            "Not an EDT project: Demo.");
        makePlain();
        assertEquals("Not an EDT project: Demo",
            error(new TranslateConfigurationTool().execute(translationParams(), ignored -> context)));
    }

    @Test
    public void revalidateObjectsWiresTheSharedContextReason() throws Exception
    {
        assertContextReason(revalidationError(), "Not an EDT project: Demo.");
        makePlain();
        assertEquals("Not an EDT project: Demo", error(revalidationError()));
    }

    @Test
    public void generateTranslationStringsWiresTheReasonWithoutContradictoryRetryAdvice()
    {
        String json = new GenerateTranslationStringsTool().execute(translationParams(), ignored -> context);
        assertContextReason(json, "EDT has not yet resolved an IDtProject for: Demo.");
        assertFalse(error(json), error(json).toLowerCase().contains("please retry"));
        assertFalse(error(json), error(json).contains("may still be indexing"));
    }

    @Test
    public void generateTranslationStringsKeepsItsOriginalTextWithoutAContextReason()
    {
        when(activator.getDtProjectManager()).thenReturn(null);
        assertEquals("EDT has not yet resolved an IDtProject for: Demo. "
            + "The project may still be indexing \u2014 please retry.",
            error(new GenerateTranslationStringsTool().execute(translationParams(), ignored -> context)));
    }

    @Test
    public void generateTranslationStringsAnswersAMissingLanguageToolInlineEvenWithoutAWait()
    {
        // The job mode (#1080) starts only after every refusal: waitSeconds=0 still gets the refusal, not a jobId.
        when(activator.getDtProjectManager().getDtProject(project)).thenReturn(mock(IDtProject.class));
        Map<String, String> params = Map.of("projectName", "Demo", "targetLanguages", "[\"en\"]", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "waitSeconds", "0"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("LanguageTool IGenerateTranslationStringsApi is not available. Install LanguageTool in EDT.", //$NON-NLS-1$
            error(new GenerateTranslationStringsTool().execute(params, ignored -> context)));
    }

    @Test
    public void generateTranslationStringsKeepsItsPlainProjectRefusal() throws Exception
    {
        makePlain();
        when(project.hasNature(CONFIGURATION_NATURE)).thenReturn(false);
        assertEquals("Not a V8 configuration project: Demo. This action must be run on the configuration "
            + "project (V8ConfigurationNature), not on a dictionary storage project or extension.",
            error(new GenerateTranslationStringsTool().execute(translationParams(), ignored -> context)));
    }

    @Test
    public void applyQuickFixWiresTheSharedContextReason() throws Exception
    {
        QuickFixProbe tool = new QuickFixProbe(project);
        String prefix = "Project 'Demo' is not an EDT project (no IDtProject); "
            + "quick-fixes apply to configuration/extension projects.";
        assertContextReason(tool.run(), prefix);
        makePlain();
        assertEquals(prefix, error(tool.run()));
    }

    public record Language(String getLanguageCode) { }
    public record Translation(List<?> getInterfaceLanguages, Language getDefaultLanguage) { }
    public record Manager(Translation translation)
    {
        public Translation getProject(IProject source)
        {
            assertEquals("Demo", source.getName());
            return translation;
        }
    }

    public static class Actions
    {
        public void synchronizeProject(IDtProject source, List<String> codes) { throw new AssertionError(); }
        public void generateTranslationStrings(IDtProject source, List<String> codes, String storage, String provider,
            java.nio.file.Path files, boolean model, boolean ui, String mode, boolean check, Map<String, String> filter)
        {
            throw new AssertionError();
        }
    }

    private void setUpTranslation(Translation translation)
    {
        when(activator.getDtProjectManager().getDtProject(project)).thenReturn(mock(IDtProject.class));
        var model = AdoptedModuleStateTestFixtures.model(mock(IBmTransaction.class), new boolean[1]);
        when(activator.getBmModelManager().getModel(project)).thenReturn(model);
        IConfigurationProvider provider = mock(IConfigurationProvider.class);
        when(activator.getConfigurationProvider()).thenReturn(provider);
        when(provider.getConfiguration(project)).thenReturn(MdClassFactory.eINSTANCE.createConfiguration());
        when(activator.getGenerateTranslationStringsApi()).thenReturn(new Actions());
        when(activator.getSynchronizeProjectApi()).thenReturn(new Actions());
        when(activator.getTranslatingProjectManager()).thenReturn(new Manager(translation));
    }

    @Test
    public void missingTranslationProjectRefusesBothActionsWithoutMutationMarkers() throws Exception
    {
        setUpTranslation(null);
        assertRegistryRefusal(new Manager(null));
    }

    private static JsonObject unavailable(String action)
    {
        JsonObject expected = new JsonObject();
        expected.addProperty("success", false);
        expected.addProperty("error", action + " failed: Cannot check targetLanguages [en] for project 'Demo' in LanguageTool. "
            + "Check the project's translation settings and target languages in EDT and use a compatible "
            + "LanguageTool version. Nothing was changed.");
        return expected;
    }

    private static BackgroundJobAdmission unexpectedAdmission()
    {
        throw new AssertionError("LanguageTool must not be called with an unchecked registry");
    }

    private void assertRegistryRefusal(Object manager) throws Exception
    {
        when(activator.getTranslatingProjectManager()).thenReturn(manager);
        assertBothRefuse();
        assertEquals(unavailable("Translate configuration"), JsonParser.parseString(
            LanguageToolJobs.targetError(project, List.of("en"), "Translate configuration")));
    }

    private void assertBothRefuse()
    {
        try (PluginLog log = PluginLog.of(status -> status.matches(IStatus.ERROR)))
        {
            String generated = new GenerateTranslationStringsTool().execute(translationParams(), ignored -> context,
                SiblingContextReasonTest::unexpectedAdmission);
            String translated = new TranslateConfigurationTool().execute(translationParams(), ignored -> context,
                SiblingContextReasonTest::unexpectedAdmission);
            assertEquals(unavailable("Generate translation strings"), JsonParser.parseString(generated));
            assertEquals(unavailable("Translate configuration"), JsonParser.parseString(translated));
            assertEquals(List.of(), log.records());
        }
    }

    @Test
    public void bothActionsAdmitKnownTargetsDespiteMissingEntriesOrDefault()
    {
        Language en = new Language("en");
        setUpTranslation(new Translation(Arrays.asList(en, null), en));
        try (PluginLog log = validationLog())
        {
            assertBothAdmitted();
            for (Translation translation : List.of(
                new Translation(List.of(en), null),
                new Translation(List.of(new Language(null)), en),
                new Translation(List.of(en), new Language(null)),
                new Translation(List.of(en), new Language(" ")),
                new Translation(Arrays.asList(null, new Language(" "), en, new Language(null)), null)))
            {
                when(activator.getTranslatingProjectManager()).thenReturn(new Manager(translation));
                assertBothAdmitted();
            }
            assertEquals(List.of(), log.records());
        }
    }

    @Test
    public void partialRegistryNamesOnlyUnknownTargets()
    {
        setUpTranslation(new Translation(Arrays.asList(null, new Language("en"), new Language("")), null));
        Map<String, String> params = Map.of("projectName", "Demo", "targetLanguages", "[\"en\",\"xx\"]");
        String reason = " failed: Unknown targetLanguages for Demo: xx. "
            + "Use exact language codes configured in LanguageTool. Nothing was changed.";
        try (PluginLog log = validationLog())
        {
            assertEquals("Generate translation strings" + reason,
                error(new GenerateTranslationStringsTool().execute(params, ignored -> context)));
            assertEquals("Translate configuration" + reason,
                error(new TranslateConfigurationTool().execute(params, ignored -> context)));
            assertEquals(List.of(), log.records());
        }
    }

    @Test
    public void unreadableOrEmptyRegistryRefusesBothActions() throws Exception
    {
        setUpTranslation(null);
        Language en = new Language("en");
        assertRegistryRefusal(new Manager(new Translation(null, en)));
        assertRegistryRefusal(new Manager(new Translation(List.of(), null)));
        assertRegistryRefusal(new Manager(new Translation(List.of("en"), en)));
        assertRegistryRefusal(new Manager(new Translation(Arrays.asList(null, new Language(null)), new Language(" "))));
    }

    public static class NoDefault
    {
        public NoDefault getProject(IProject source) { return this; }
        public List<Language> getInterfaceLanguages() { return List.of(new Language("en")); }
    }

    public static class NoInterfaces
    {
        public NoInterfaces getProject(IProject source) { return this; }
        public Language getDefaultLanguage() { return new Language("en"); }
    }

    public static class NoCode
    {
        public NoCode getProject(IProject source) { return this; }
        public List<NoCode> getInterfaceLanguages() { return List.of(this); }
        public NoCode getDefaultLanguage() { return this; }
        public String getName() { return "en"; }
    }

    public static class WrongCode extends NoCode
    {
        @Override public WrongCode getProject(IProject source) { return this; }
        @Override public WrongCode getDefaultLanguage() { return this; }
        public int getLanguageCode() { return 7; }
    }

    public static class WrongList extends NoInterfaces
    {
        @Override public WrongList getProject(IProject source) { return this; }
        public String getInterfaceLanguages() { return "en"; }
    }

    public static class StaticLookup
    {
        public static Translation getProject(IProject source)
        {
            return new Translation(List.of(), new Language("en"));
        }
    }

    public static class BrokenLookup
    {
        public Translation getProject(IProject source) { throw new NoClassDefFoundError("unavailable dependency"); }
    }

    public static class BrokenList extends NoDefault
    {
        @Override public BrokenList getProject(IProject source) { return this; }
        public Language getDefaultLanguage() { return new Language("en"); }
        @Override public List<Language> getInterfaceLanguages() { throw new IllegalStateException("private detail"); }
    }

    @Test
    public void missingRegistryMethodsRefuseBothActions() throws Exception
    {
        setUpTranslation(null);
        assertRegistryRefusal(new NoDefault());
        assertRegistryRefusal(new NoInterfaces());
        assertRegistryRefusal(new NoCode());
        assertRegistryRefusal(new Object());
    }

    @Test
    public void incompatibleOrThrowingAccessorsRefuseBothActions() throws Exception
    {
        setUpTranslation(null);
        assertRegistryRefusal(new WrongCode());
        assertRegistryRefusal(new WrongList());
        assertRegistryRefusal(new BrokenList());
        assertRegistryRefusal(new StaticLookup());
        assertRegistryRefusal(new BrokenLookup());
    }

    public static class WrongActions
    {
        public String synchronizeProject(IDtProject source, List<String> codes) { return "unexpected"; }
        public boolean generateTranslationStrings(IDtProject source, List<String> codes, String storage, String provider,
            java.nio.file.Path files, boolean model, boolean ui, String mode, boolean check, Map<String, String> filter)
        {
            return false;
        }
    }

    @Test
    public void incompatibleCliMethodsAreRefusedBeforeAdmission()
    {
        setUpTranslation(new Translation(List.of(), new Language("en")));
        when(activator.getGenerateTranslationStringsApi()).thenReturn(new Object());
        when(activator.getSynchronizeProjectApi()).thenReturn(new Object());
        assertBothRefuse();
        when(activator.getGenerateTranslationStringsApi()).thenReturn(new WrongActions());
        when(activator.getSynchronizeProjectApi()).thenReturn(new WrongActions());
        assertBothRefuse();
    }

    private static PluginLog validationLog()
    {
        return PluginLog.of(status -> status.matches(IStatus.WARNING | IStatus.ERROR));
    }

    @Test
    public void registryAndActionLookupsWarnOnceWithoutAReflectionStack()
    {
        setUpTranslation(new Translation(List.of(), new Language("en")));
        when(activator.getSynchronizeProjectApi()).thenReturn(new WrongActions());
        assertWarning(new Manager(new Translation(List.of(), new Language("en"))),
            NoSuchMethodException.class, "synchronizeProject", false);
        assertWarning(new StaticLookup(), NoSuchMethodException.class, "getProject", false);
    }

    @Test
    public void accessorFailuresWarnOnceWithTheUnderlyingUnexpectedFailure()
    {
        setUpTranslation(null);
        assertWarning(new BrokenList(), IllegalStateException.class, "private detail", true);
        assertWarning(new BrokenLookup(), NoClassDefFoundError.class, "unavailable dependency", true);
    }

    private void assertWarning(Object manager, Class<? extends Throwable> type, String message, boolean stack)
    {
        when(activator.getTranslatingProjectManager()).thenReturn(manager);
        try (PluginLog log = validationLog())
        {
            String result = new TranslateConfigurationTool().execute(translationParams(), ignored -> context,
                SiblingContextReasonTest::unexpectedAdmission);
            assertEquals(unavailable("Translate configuration"), JsonParser.parseString(result));
            assertEquals(log.records().toString(), 1, log.records().size());
            IStatus warning = log.records().get(0);
            assertEquals(IStatus.WARNING, warning.getSeverity());
            assertEquals("Translate configuration: LanguageTool validation failed: " + type.getName() + ": " + message,
                warning.getMessage());
            if (stack)
            {
                assertEquals(type, warning.getException().getClass());
                assertEquals(message, warning.getException().getMessage());
            }
            else
            {
                assertNull(warning.getException());
            }
        }
    }

    @Test
    public void validApiAndMatchingDefaultReachAdmission()
    {
        setUpTranslation(new Translation(List.of(), new Language("en")));
        assertBothAdmitted();
    }

    private void assertBothAdmitted()
    {
        AssertionError admitted = new AssertionError("admission reached");
        assertEquals(admitted, org.junit.Assert.assertThrows(AssertionError.class, () ->
            new GenerateTranslationStringsTool().execute(translationParams(), ignored -> context,
                () -> { throw admitted; })));
        assertEquals(admitted, org.junit.Assert.assertThrows(AssertionError.class, () ->
            new TranslateConfigurationTool().execute(translationParams(), ignored -> context,
                () -> { throw admitted; })));
    }

    @Test
    public void bothTranslationActionsRefuseOnlyTheUnknownCodesBeforeAdmission() throws Exception
    {
        setUpTranslation(new Translation(List.of(new Language("de")), new Language("en")));
        Map<String, String> params = Map.of("projectName", "Demo", "targetLanguages",
            "[\"de\",\"xx\",\"en\",\"DE\",\"xx\"]");
        String reason = " failed: Unknown targetLanguages for Demo: xx, DE. "
            + "Use exact language codes configured in LanguageTool. Nothing was changed.";
        assertEquals("Generate translation strings" + reason,
            error(new GenerateTranslationStringsTool().execute(params, ignored -> context)));
        assertEquals("Translate configuration" + reason,
            error(new TranslateConfigurationTool().execute(params, ignored -> context)));
        assertNull(LanguageToolJobs.targetError(project, List.of("de", "en"), "Translate configuration"));
    }

    @Test
    public void missingTranslationRegistryDoesNotAllowUncheckedTargets() throws Exception
    {
        setUpTranslation(null);
        assertRegistryRefusal(null);
    }

    private void makePlain() throws Exception
    {
        when(description.getNatureIds()).thenReturn(new String[0]);
    }

    private String revalidationError() throws Exception
    {
        Method resolver = RevalidateObjectsTool.class.getDeclaredMethod("resolveServices", IProject.class,
            String.class);
        resolver.setAccessible(true);
        Object services = resolver.invoke(null, project, "Demo");
        Field failure = services.getClass().getDeclaredField("error");
        failure.setAccessible(true);
        return (String)failure.get(services);
    }

    private static Map<String, String> projectParams()
    {
        return Map.of("projectName", "Demo");
    }

    private static Map<String, String> translationParams()
    {
        return Map.of("projectName", "Demo", "targetLanguages", "[\"en\"]");
    }

    private static String error(String json)
    {
        JsonObject result = JsonParser.parseString(json).getAsJsonObject();
        assertFalse(json, result.get("success").getAsBoolean());
        return result.get("error").getAsString();
    }

    private static void assertContextReason(String json, String prefix)
    {
        String message = error(json);
        assertTrue(message, message.startsWith(prefix + " EDT"));
        assertTrue(message, message.toLowerCase().contains("context"));
        assertTrue(message, message.contains("close and reopen") || message.contains("poll list_projects"));
    }

    /** Uses the inherited resolver seam so the quick-fix refusal itself runs unchanged, without UI work. */
    private static final class QuickFixProbe extends ApplyQuickFixTool
    {
        private final ProjectContext resolved;

        QuickFixProbe(IProject project) throws Exception
        {
            Constructor<ProjectContext> constructor = ProjectContext.class.getDeclaredConstructor();
            constructor.setAccessible(true);
            resolved = constructor.newInstance();
            resolved.project = project;
        }

        @Override
        protected ProjectContext resolveProjectAndConfig(String projectName)
        {
            return resolved;
        }

        String run()
        {
            return executeOnUiThread(Map.of("projectName", "Demo", "checkId", "test-check"));
        }
    }
}
