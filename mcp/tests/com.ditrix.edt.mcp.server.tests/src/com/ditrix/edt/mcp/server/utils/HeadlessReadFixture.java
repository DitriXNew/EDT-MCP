// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;

import org.mockito.stubbing.Stubber;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.metadata.mdclass.*;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.tools.IMcpTool;

/** Real workspace files and metadata formatters, with a checked BM transaction executor. */
public final class HeadlessReadFixture implements AutoCloseable
{
    private final SearchFixtureProject files;
    private final Field plugin;
    private final Object savedPlugin;
    private final String application;
    public final IBmModel model = mock(IBmModel.class);
    public final Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
    public final IConfigurationProvider configurations = mock(IConfigurationProvider.class);
    public int depth;
    public int reads;
    /** The thread of every BM read, in order. */
    public final java.util.List<Thread> readThreads = new java.util.ArrayList<>();
    /** The BM read depth at every module parse of {@link #callWindowed}. */
    public final java.util.List<Integer> parseDepths = new java.util.ArrayList<>();
    /** Runs inside every module parse of {@link #callWindowed}, after it is recorded. */
    public volatile Runnable onParse = () -> { };
    /** The model every parse of {@link #callWindowed} answers; {@code null} for a module EDT could not load. */
    public com._1c.g5.v8.dt.bsl.model.Module parsedModule;
    /** UI-thread dispatches (syncExec and asyncExec) of the last {@link #callWindowed}. */
    public int uiDispatches;

    public HeadlessReadFixture() throws Exception
    {
        files = SearchFixtureProject.create();
        plugin = Activator.class.getDeclaredField("plugin"); plugin.setAccessible(true);
        savedPlugin = plugin.get(null);
        application = System.getProperty("eclipse.application");
        System.setProperty("eclipse.application", HostKind.APPLICATION_ID);
        Activator activator = mock(Activator.class);
        IBmModelManager models = mock(IBmModelManager.class);
        when(activator.getBmModelManager()).thenReturn(models);
        when(activator.getConfigurationProvider()).thenReturn(configurations);
        when(models.getModel(files.project())).thenReturn(model);
        when(configurations.getConfiguration(files.project())).thenAnswer(inv -> {
            assertTrue("Configuration lookup must be inside BmTransactions.read", depth > 0);
            return config;
        });
        when(model.executeReadonlyTask(any())).thenAnswer(inv -> {
            reads++; depth++;
            readThreads.add(Thread.currentThread());
            try
            {
                IBmTask<?> task = inv.getArgument(0);
                Object result = task.execute(null, null);
                ReadBoundaryAssertions.assertPreparationResult(task.getName(), result);
                return result;
            }
            finally { depth--; }
        });
        plugin.set(null, activator);
        Language language = spy(MdClassFactory.eINSTANCE.createLanguage());
        language.setName("English"); language.setLanguageCode("en");
        config.getLanguages().add(language); config.setDefaultLanguage(language);
        when(language.getLanguageCode()).thenAnswer(inv -> {
            assertTrue("Language code must be read inside BM", depth > 0); return "en";
        });
        for (String name : new String[] { "EnglishName", "Код" })
        {
            CommonModule module = spy(MdClassFactory.eINSTANCE.createCommonModule());
            module.setName(name); module.getSynonym().put("en", "Translated " + name);
            config.getCommonModules().add(module);
            when(module.getName()).thenAnswer(inv -> {
                assertTrue("Name must be read inside BM", depth > 0); return name;
            });
            files.file("src/CommonModules/" + name + "/Module.bsl",
                "Функция Маркер() Экспорт\n\tВозврат 1;\nКонецФункции\n");
        }
    }

    public String call(IMcpTool tool, Map<String, String> arguments)
    {
        Map<String, String> params = new HashMap<>(arguments);
        params.put("projectName", files.name());
        try { return tool.execute(params); }
        catch (RuntimeException failure) { throw new AssertionError("Core read failed without a workbench", failure); }
    }

    /** The NPE EDT raises while it restarts a project context (Xtext index delegate not wired). */
    public static NullPointerException restartNpe()
    {
        // Mockito's doThrow calls fillInStackTrace() when it throws, which would wipe the
        // synthetic Xtext frame; a no-op override keeps it.
        NullPointerException npe = new NullPointerException()
        {
            private static final long serialVersionUID = 1L;

            @Override
            public synchronized Throwable fillInStackTrace()
            {
                return this;
            }
        };
        npe.setStackTrace(new StackTraceElement[] { new StackTraceElement(
            "org.eclipse.xtext.builder.clustering.CurrentDescriptions$ResourceSetAware",
            "getExportedObjects", "CurrentDescriptions.java", 1) });
        return npe;
    }

    /** Makes the module resource load throw the given failures in order, then answer an empty resource. */
    public org.eclipse.emf.ecore.resource.ResourceSet failModuleLoads(Throwable... failures)
    {
        var provider = mock(com._1c.g5.v8.dt.bm.xtext.BmAwareResourceSetProvider.class);
        var set = mock(org.eclipse.emf.ecore.resource.ResourceSet.class);
        var resource = mock(org.eclipse.emf.ecore.resource.Resource.class);
        when(resource.getContents()).thenReturn(new org.eclipse.emf.common.util.BasicEList<>());
        Stubber stubber = null;
        for (Throwable failure : failures)
        {
            stubber = stubber == null ? doThrow(failure) : stubber.doThrow(failure);
        }
        stubber.doReturn(resource).when(set).getResource(any(org.eclipse.emf.common.util.URI.class), anyBoolean());
        when(provider.get(files.project())).thenReturn(set);
        when(Activator.getDefault().getResourceSetProvider()).thenReturn(provider);
        return set;
    }

    /**
     * The next configuration lookups throw the given failures in order, then answer
     * {@link #config}. Replaces the fixture's in-transaction check for this project.
     */
    public void failConfigurationLookups(Throwable... failures)
    {
        Stubber stubber = null;
        for (Throwable failure : failures)
        {
            stubber = stubber == null ? doThrow(failure) : stubber.doThrow(failure);
        }
        stubber.doReturn(config).when(configurations).getConfiguration(files.project());
    }

    /** Adds a project file, e.g. {@code src/CommonForms/F/Module.bsl}. */
    public void file(String projectRelativePath, String content) throws Exception
    {
        files.file(projectRelativePath, content);
    }

    public String name() { return files.name(); }
    public org.eclipse.core.resources.IProject project() { return files.project(); }

    public String callWindowed(IMcpTool tool, Map<String, String> arguments) throws Exception
    {
        var provider = mock(com._1c.g5.v8.dt.bm.xtext.BmAwareResourceSetProvider.class);
        var set = mock(org.eclipse.emf.ecore.resource.ResourceSet.class);
        var resource = mock(org.eclipse.emf.ecore.resource.Resource.class);
        var contents = new org.eclipse.emf.common.util.BasicEList<org.eclipse.emf.ecore.EObject>();
        if (parsedModule != null) { contents.add(parsedModule); }
        when(resource.getContents()).thenReturn(contents);
        when(set.getResource(any(org.eclipse.emf.common.util.URI.class), anyBoolean())).thenAnswer(inv -> {
            parseDepths.add(depth);
            onParse.run();
            return resource;
        });
        when(provider.get(files.project())).thenReturn(set);
        when(Activator.getDefault().getResourceSetProvider()).thenReturn(provider);
        String saved = System.getProperty("eclipse.application");
        try (var workbench = new ReadTestWorkbench())
        {
            System.setProperty("eclipse.application", "org.eclipse.ui.ide.workbench");
            try
            {
                return call(tool, arguments);
            }
            finally
            {
                uiDispatches = (int)mockingDetails(workbench.display).getInvocations().stream()
                    .filter(call -> call.getMethod().getName().endsWith("Exec")).count();
            }
        }
        finally
        {
            if (saved == null) { System.clearProperty("eclipse.application"); }
            else { System.setProperty("eclipse.application", saved); }
        }
    }

    /**
     * Asserts the windowed calls so far reached the model only on the calling thread, inside a BM
     * read, and never dispatched to the UI thread; with {@code parsed}, that a module parse ran
     * and every parse ran inside a BM read.
     */
    public void assertWindowedReadsStayedOnCaller(boolean parsed)
    {
        assertEquals("UI-thread dispatches", 0, uiDispatches);
        assertFalse("no BM read ran", readThreads.isEmpty());
        for (Thread thread : readThreads)
        {
            assertSame(Thread.currentThread(), thread);
        }
        if (parsed)
        {
            assertFalse("no module parse ran", parseDepths.isEmpty());
            assertFalse("a parse ran outside a BM read: " + parseDepths, parseDepths.contains(0));
        }
    }

    @Override public void close() throws Exception
    {
        plugin.set(null, savedPlugin);
        if (application == null) { System.clearProperty("eclipse.application"); }
        else { System.setProperty("eclipse.application", application); }
        files.close();
    }
}
