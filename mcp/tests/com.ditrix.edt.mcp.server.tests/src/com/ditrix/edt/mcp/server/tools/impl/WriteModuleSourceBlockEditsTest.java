/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceRuleFactory;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.ICoreRunnable;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.swt.widgets.Display;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com._1c.g5.v8.dt.core.model.IModelEditingSupport;
import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.metadata.mdclass.CommonModule;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;
import com.ditrix.edt.mcp.server.utils.MockLocations;
import com.ditrix.edt.mcp.server.utils.MockWorkspace;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * #1430: block edits through {@code execute()} - a batch of edits of one module in one write, line modes, the
 * method-boundary rule, the oldSource cap, create, and the deprecated whole-module overwrite's switch - against the
 * in-memory resource tree of {@link WriteModuleSourceContentHashTest}, so every assertion reads the bytes written.
 */
public class WriteModuleSourceBlockEditsTest
{
    private static final String PROJECT = "BlockFixture"; //$NON-NLS-1$
    private static final String MODULE = "CommonModules/Calc/Module.bsl"; //$NON-NLS-1$
    private static final String OWNER = "CommonModule.Calc"; //$NON-NLS-1$
    private static final Pattern HASH_LINE = Pattern.compile("\ncontentHash: ([0-9a-f]{16})\n"); //$NON-NLS-1$
    private static final String BOM = "\uFEFF"; //$NON-NLS-1$

    private Tree tree;
    private com._1c.g5.v8.dt.core.platform.IBmModelManager models;
    private final AtomicBoolean modelGone = new AtomicBoolean();
    private final List<Runnable> restores = new ArrayList<>();

    @Before
    public void setUp() throws Exception
    {
        IWorkspace workspace = MockWorkspace.create();
        tree = new Tree(workspace);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(workspace.getRoot()).thenReturn(root);
        when(root.getProject(anyString())).thenReturn(tree.project);
        when(root.getProjects()).thenReturn(new IProject[] { tree.project });
        // The method-targeted modes compare and write inside ONE workspace operation: run it in place.
        IResourceRuleFactory rules = mock(IResourceRuleFactory.class);
        when(rules.modifyRule(any(IResource.class))).thenReturn(mock(ISchedulingRule.class));
        when(rules.createRule(any(IResource.class))).thenReturn(mock(ISchedulingRule.class));
        when(workspace.getRuleFactory()).thenReturn(rules);
        doAnswer(call -> {
            ((ICoreRunnable) call.getArgument(0)).run(null);
            return null;
        }).when(workspace).run(any(ICoreRunnable.class), any(ISchedulingRule.class), anyInt(),
            any(IProgressMonitor.class));
        Field customizerField = ResourcesPlugin.class.getDeclaredField("workspaceInitCustomizer"); //$NON-NLS-1$
        customizerField.setAccessible(true);
        Object customizer = customizerField.get(ResourcesPlugin.getPlugin());
        replace(customizer, customizer.getClass().getDeclaredField("workspace"), workspace); //$NON-NLS-1$

        Class<?> workbenchType = Class.forName("org.eclipse.ui.internal.Workbench"); //$NON-NLS-1$
        Class<?> unsafeType = Class.forName("sun.misc.Unsafe"); //$NON-NLS-1$
        Field unsafeField = unsafeType.getDeclaredField("theUnsafe"); //$NON-NLS-1$
        unsafeField.setAccessible(true);
        Object unsafe = unsafeField.get(null);
        Object workbench = unsafeType.getMethod("allocateInstance", Class.class).invoke(unsafe, workbenchType); //$NON-NLS-1$
        Display display = mock(Display.class);
        replace(workbench, workbenchType.getDeclaredField("display"), display); //$NON-NLS-1$
        doAnswer(call -> { ((Runnable) call.getArgument(0)).run(); return null; })
            .when(display).syncExec(any(Runnable.class));
        doAnswer(call -> { ((Runnable) call.getArgument(0)).run(); return null; })
            .when(display).asyncExec(any(Runnable.class));
        replace(null, workbenchType.getDeclaredField("instance"), workbench); //$NON-NLS-1$

        Activator activator = mock(Activator.class);
        IConfigurationProvider provider = mock(IConfigurationProvider.class);
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        config.setName(PROJECT);
        // The module's owner, so fqn=CommonModule.Calc resolves.
        CommonModule calc = MdClassFactory.eINSTANCE.createCommonModule();
        calc.setName("Calc"); //$NON-NLS-1$
        config.getCommonModules().add(calc);
        when(provider.getConfiguration(tree.project)).thenReturn(config);
        when(activator.getConfigurationProvider()).thenReturn(provider);
        models = mock(com._1c.g5.v8.dt.core.platform.IBmModelManager.class);
        var model = mock(com._1c.g5.v8.bm.integration.IBmModel.class);
        when(activator.getBmModelManager()).thenReturn(models);
        // A test may let EDT's model of the project go away right after the write (modelGone).
        when(models.getModel(tree.project)).thenAnswer(call -> modelGone.get() ? null : model);
        when(model.executeReadonlyTask(any())).thenAnswer(call ->
            ((com._1c.g5.v8.bm.integration.IBmTask<?>) call.getArgument(0)).execute(null, null));
        replace(null, Activator.class.getDeclaredField("plugin"), activator); //$NON-NLS-1$
        IModelEditingSupport support = mock(IModelEditingSupport.class);
        when(support.canEdit(any(), any())).thenReturn(true);
        VendorSupportGuard.setServiceForTests(() -> support);
    }

    @After
    public void tearDown()
    {
        VendorSupportGuard.setServiceForTests(null);
        for (int index = restores.size() - 1; index >= 0; index--)
        {
            restores.get(index).run();
        }
    }

    private static final String CRLF_MODULE = BOM + "Var Counter;\r\n" //$NON-NLS-1$
        + "\r\n" //$NON-NLS-1$
        + "Procedure A()\r\n" //$NON-NLS-1$
        + "\tValue = 1;\r\n" //$NON-NLS-1$
        + "EndProcedure\r\n" //$NON-NLS-1$
        + "\r\n" //$NON-NLS-1$
        + "Function B()\r\n" //$NON-NLS-1$
        + "\tReturn 2;\r\n" //$NON-NLS-1$
        + "EndFunction\r\n"; //$NON-NLS-1$

    private static String error(String response)
    {
        assertTrue("expected an error: " + response, response.startsWith("{")); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject json = JsonParser.parseString(response).getAsJsonObject();
        assertFalse(response, json.get("success").getAsBoolean()); //$NON-NLS-1$
        return json.get("error").getAsString(); //$NON-NLS-1$
    }

    private static org.eclipse.emf.ecore.resource.Resource resourceOf(com._1c.g5.v8.dt.bsl.model.Module module)
    {
        var resource = mock(org.eclipse.emf.ecore.resource.Resource.class);
        var contents = new org.eclipse.emf.common.util.BasicEList<org.eclipse.emf.ecore.EObject>();
        contents.add(module);
        when(resource.getContents()).thenReturn(contents);
        return resource;
    }

    /** The module loads throw {@code failures} in order, then answer {@code module}. */
    private org.eclipse.emf.ecore.resource.ResourceSet loadModuleAfter(
        com._1c.g5.v8.dt.bsl.model.Module module, Throwable... failures)
    {
        var provider = mock(com._1c.g5.v8.dt.bm.xtext.BmAwareResourceSetProvider.class);
        var set = mock(org.eclipse.emf.ecore.resource.ResourceSet.class);
        var resource = resourceOf(module);
        org.mockito.Mockito.doThrow(failures).doReturn(resource).when(set)
            .getResource(any(org.eclipse.emf.common.util.URI.class), anyBoolean());
        when(provider.get(tree.project)).thenReturn(set);
        when(Activator.getDefault().getResourceSetProvider()).thenReturn(provider);
        return set;
    }

    private static final String ONE_EDIT = "[{\"mode\":\"searchReplace\",\"oldSource\":\"Value = 1;\"," //$NON-NLS-1$
        + "\"source\":\"Value = 5;\"}]"; //$NON-NLS-1$

    /** A module EDT is re-indexing is loaded again, so its own vendor lock still refuses the write. */
    @Test
    public void aLockedModuleIsRefusedAlthoughItsFirstLoadsHitAContextRestart() throws Exception
    {
        IFile file = tree.module("src/" + MODULE, CRLF_MODULE); //$NON-NLS-1$
        String hash = readHash();
        var module = mock(com._1c.g5.v8.dt.bsl.model.Module.class);
        IModelEditingSupport support = mock(IModelEditingSupport.class);
        when(support.canEdit(any(), any())).thenAnswer(call -> call.getArgument(0) != module);
        VendorSupportGuard.setServiceForTests(() -> support);
        // Each attempt loads twice: the loader drops EDT's cached scopes and reads again.
        var restart = com.ditrix.edt.mcp.server.utils.HeadlessReadFixture.restartNpe();
        loadModuleAfter(module, restart, restart, restart);

        String message = error(write(Map.of("edits", ONE_EDIT, "expectedHash", hash))); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(message, message.contains("the module is under vendor support")); //$NON-NLS-1$
        assertEquals(CRLF_MODULE, tree.text(file));
    }

    /** The loader repairs EDT's cached scopes and reads the module again: its own vendor lock refuses the write. */
    @Test
    public void aLockedModuleIsRefusedWhenItLoadsOnlyAfterEdtsScopesWereDropped() throws Exception
    {
        IFile file = tree.module("src/" + MODULE, CRLF_MODULE); //$NON-NLS-1$
        String hash = readHash();
        var module = mock(com._1c.g5.v8.dt.bsl.model.Module.class);
        IModelEditingSupport support = mock(IModelEditingSupport.class);
        when(support.canEdit(any(), any())).thenAnswer(call -> call.getArgument(0) != module);
        VendorSupportGuard.setServiceForTests(() -> support);
        var resource = resourceOf(module);
        var good = mock(org.eclipse.emf.ecore.resource.ResourceSet.class);
        when(good.getResource(any(org.eclipse.emf.common.util.URI.class), anyBoolean())).thenReturn(resource);
        var broken = mock(org.eclipse.emf.ecore.resource.ResourceSet.class);
        org.mockito.Mockito.doThrow(com.ditrix.edt.mcp.server.utils.HeadlessReadFixture.restartNpe()).when(broken)
            .getResource(any(org.eclipse.emf.common.util.URI.class), anyBoolean());
        var provider = mock(com._1c.g5.v8.dt.bm.xtext.BmAwareResourceSetProvider.class);
        when(Activator.getDefault().getResourceSetProvider()).thenReturn(provider);
        // The broken set answers until the scopes are dropped, as in EDT: only a repair gets the good one.
        var scopes = new com._1c.g5.v8.dt.bsl.scoping.BslCachedScopeProvider();
        scopes.addPropertyScope(tree.project, org.eclipse.xtext.scoping.IScope.NULLSCOPE);
        when(provider.get(tree.project))
            .thenAnswer(call -> scopes.getPropertyScope(tree.project) == null ? good : broken);

        String message = error(write(Map.of("edits", ONE_EDIT, "expectedHash", hash))); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(message, message.contains("the module is under vendor support")); //$NON-NLS-1$
        assertEquals(CRLF_MODULE, tree.text(file));
        org.mockito.Mockito.verify(provider, org.mockito.Mockito.times(2)).get(tree.project);
    }

    /** A module that cannot be loaded for the check is not written: the answer asks to retry. */
    @Test
    public void aWriteIsRefusedWhileEdtKeepsRestartingTheProjectContext() throws Exception
    {
        IFile file = tree.module("src/" + MODULE, CRLF_MODULE); //$NON-NLS-1$
        String hash = readHash();
        var restart = com.ditrix.edt.mcp.server.utils.HeadlessReadFixture.restartNpe();
        loadModuleAfter(mock(com._1c.g5.v8.dt.bsl.model.Module.class), restart, restart, restart, restart);

        String message = error(write(Map.of("edits", ONE_EDIT, "expectedHash", hash))); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(message, message.contains("EDT was restarting the context of project '" + PROJECT + "'")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(CRLF_MODULE, tree.text(file));
    }

    /** One call, three edits of a CRLF module with a BOM: every edit lands, the BOM and CRLF are kept. */
    @Test
    public void aBatchEditsOneModuleInOneWriteKeepingCrlfAndBom() throws Exception
    {
        IFile file = tree.module("src/" + MODULE, CRLF_MODULE); //$NON-NLS-1$
        String edits = "[{\"mode\":\"replaceLines\",\"startLine\":8,\"endLine\":8,\"source\":\"\\tReturn 3;\"}," //$NON-NLS-1$
            + "{\"mode\":\"searchReplace\",\"oldSource\":\"Value = 1;\",\"source\":\"Value = 5;\"}," //$NON-NLS-1$
            + "{\"mode\":\"insertLines\",\"afterLine\":1,\"source\":\"Var Total;\"}]"; //$NON-NLS-1$
        String response = write(Map.of("edits", edits, "expectedHash", readHash())); //$NON-NLS-1$ //$NON-NLS-2$
        hashOf(response);
        assertEquals(BOM + "Var Counter;\r\nVar Total;\r\n\r\nProcedure A()\r\n\tValue = 5;\r\nEndProcedure\r\n\r\n" //$NON-NLS-1$
            + "Function B()\r\n\tReturn 3;\r\nEndFunction\r\n", tree.text(file)); //$NON-NLS-1$
        assertTrue(response, response.contains("\nmode: edits\n")); //$NON-NLS-1$
        assertTrue(response, response.contains("0 replaceLines: lines 8-8 -> 9-9")); //$NON-NLS-1$
        assertTrue(response, response.contains("2 insertLines: inserted after line 1 -> 2-2")); //$NON-NLS-1$
    }

    /** The edits' order in the call does not matter: positions refer to the module as read. */
    @Test
    public void aBatchGivesOneResultInAnyOrder() throws Exception
    {
        String[] items = {
            "{\"mode\":\"deleteLines\",\"startLine\":1,\"endLine\":2}", //$NON-NLS-1$
            "{\"mode\":\"replaceMethod\",\"methodName\":\"B\",\"source\":\"Function B()\\n\\tReturn 9;\\nEndFunction\"}", //$NON-NLS-1$
            "{\"mode\":\"insertLines\",\"afterLine\":4,\"source\":\"\\tValue = 2;\"}" }; //$NON-NLS-1$
        String[][] orders = { { items[0], items[1], items[2] }, { items[2], items[1], items[0] },
            { items[1], items[0], items[2] } };
        String expected = null;
        IFile file = tree.module("src/" + MODULE, CRLF_MODULE); //$NON-NLS-1$
        for (String[] order : orders)
        {
            tree.contents.get(file).set(CRLF_MODULE.getBytes(StandardCharsets.UTF_8));
            hashOf(write(Map.of("edits", "[" + String.join(",", order) + "]", "expectedHash", readHash()))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            String text = tree.text(file);
            assertTrue(text, text.contains("\tValue = 1;\r\n\tValue = 2;\r\nEndProcedure")); //$NON-NLS-1$
            assertTrue(text, text.contains("Return 9;")); //$NON-NLS-1$
            assertFalse(text, text.contains("Var Counter")); //$NON-NLS-1$
            if (expected == null)
            {
                expected = text;
            }
            assertEquals(expected, text);
        }
    }

    /** All or nothing: a failing edit is named by its index, and the module keeps every byte. */
    @Test
    public void aFailingEditLeavesTheModuleUntouched() throws Exception
    {
        IFile file = tree.module("src/" + MODULE, CRLF_MODULE); //$NON-NLS-1$
        String edits = "[{\"mode\":\"searchReplace\",\"oldSource\":\"Value = 1;\",\"source\":\"Value = 5;\"}," //$NON-NLS-1$
            + "{\"mode\":\"replaceMethod\",\"methodName\":\"Missing\",\"source\":\"Procedure Missing()\\nEndProcedure\"}]"; //$NON-NLS-1$
        String message = error(write(Map.of("edits", edits, "expectedHash", readHash()))); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(message, message.startsWith("edits[1] (replaceMethod): ")); //$NON-NLS-1$
        assertEquals(CRLF_MODULE, tree.text(file));
    }

    private static final String REPEATED = "Procedure A()\n\tX = 1;\n\tX = 1;\nEndProcedure\n"; //$NON-NLS-1$

    /** Repeated lines: two edits naming one of them overlap in either order, and nothing is written. */
    @Test
    public void editsNamingOneOfTwoRepeatedLinesOverlapInEitherOrder() throws Exception
    {
        IFile file = tree.module("src/" + MODULE, REPEATED); //$NON-NLS-1$
        String delete = "{\"mode\":\"deleteLines\",\"startLine\":2,\"endLine\":2}"; //$NON-NLS-1$
        String replace = "{\"mode\":\"replaceLines\",\"startLine\":2,\"endLine\":2,\"source\":\"\\tY = 2;\"}"; //$NON-NLS-1$
        for (String edits : List.of("[" + delete + "," + replace + "]", "[" + replace + "," + delete + "]")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        {
            String message = error(write(Map.of("edits", edits, "expectedHash", readHash()))); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(message, message.contains("edits[0] (line 2) and edits[1] (line 2) overlap")); //$NON-NLS-1$
            assertEquals(REPEATED, tree.text(file));
        }
    }

    /** Repeated lines: edits of the first and the second apply at the lines they name, in either order. */
    @Test
    public void editsOfNeighbouringRepeatedLinesLandWhereTheyNameInEitherOrder() throws Exception
    {
        IFile file = tree.module("src/" + MODULE, REPEATED); //$NON-NLS-1$
        String delete = "{\"mode\":\"deleteLines\",\"startLine\":2,\"endLine\":2}"; //$NON-NLS-1$
        String replace = "{\"mode\":\"replaceLines\",\"startLine\":3,\"endLine\":3,\"source\":\"\\tY = 2;\"}"; //$NON-NLS-1$
        for (String edits : List.of("[" + delete + "," + replace + "]", "[" + replace + "," + delete + "]")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        {
            tree.contents.get(file).set(REPEATED.getBytes(StandardCharsets.UTF_8));
            String response = write(Map.of("edits", edits, "expectedHash", readHash())); //$NON-NLS-1$ //$NON-NLS-2$
            hashOf(response);
            assertEquals("Procedure A()\n\tY = 2;\nEndProcedure\n", tree.text(file)); //$NON-NLS-1$
            assertTrue(response, response.contains("deleteLines: lines 2-2 -> none")); //$NON-NLS-1$
            assertTrue(response, response.contains("replaceLines: lines 3-3 -> 2-2")); //$NON-NLS-1$
        }
    }

    /** A line edit that moves a method's terminator above its code is refused; nothing is written. */
    @Test
    public void anEditThatMovesATerminatorIsRefused() throws Exception
    {
        String module = "Procedure A()\n\tX = 1;\nEndProcedure\n"; //$NON-NLS-1$
        IFile file = tree.module("src/" + MODULE, module); //$NON-NLS-1$
        String message = error(write(Map.of("mode", "replaceLines", "startLine", "2", "endLine", "3", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            "source", "EndProcedure\n\tX = 2;", "expectedHash", readHash()))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(message, message.contains("moves the declaration or the end of a method (Procedure a at lines 1-3 " //$NON-NLS-1$
            + "becomes Procedure a at lines 1-2)")); //$NON-NLS-1$
        assertEquals(module, tree.text(file));
        // The terminator line itself may be rewritten where it stays the method's end.
        hashOf(write(Map.of("mode", "replaceLines", "startLine", "2", "endLine", "3", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            "source", "\tY = 1;\n\tZ = 2;\nEndProcedure // A", "expectedHash", readHash()))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("Procedure A()\n\tY = 1;\n\tZ = 2;\nEndProcedure // A\n", tree.text(file)); //$NON-NLS-1$
    }

    /** The same in Russian, the stand's case: the terminator moved up is refused; so is its inverse. */
    @Test
    public void aRussianEditThatMovesATerminatorIsRefused() throws Exception
    {
        String module = "\u0424\u0443\u043d\u043a\u0446\u0438\u044f Add(A, B) \u042d\u043a\u0441\u043f\u043e\u0440\u0442\n" //$NON-NLS-1$
            + "\t\u0412\u043e\u0437\u0432\u0440\u0430\u0442 A + B;\n\u041a\u043e\u043d\u0435\u0446\u0424\u0443\u043d\u043a\u0446\u0438\u0438\n"; //$NON-NLS-1$
        IFile file = tree.module("src/" + MODULE, module); //$NON-NLS-1$
        String message = error(write(Map.of("mode", "replaceLines", "startLine", "2", "endLine", "3", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            "source", "\u041a\u043e\u043d\u0435\u0446\u0424\u0443\u043d\u043a\u0446\u0438\u0438\n\tX = 2;", //$NON-NLS-1$ //$NON-NLS-2$
            "expectedHash", readHash()))); //$NON-NLS-1$
        assertTrue(message, message.contains("moves the declaration or the end of a method")); //$NON-NLS-1$
        assertEquals(module, tree.text(file));
        // The broken module is repaired by replaceMethod, not by the inverse line edit.
        String broken = "\u0424\u0443\u043d\u043a\u0446\u0438\u044f Add(A, B) \u042d\u043a\u0441\u043f\u043e\u0440\u0442\n" //$NON-NLS-1$
            + "\u041a\u043e\u043d\u0435\u0446\u0424\u0443\u043d\u043a\u0446\u0438\u0438\n\tX = 2;\n"; //$NON-NLS-1$
        tree.contents.get(file).set(broken.getBytes(StandardCharsets.UTF_8));
        error(write(Map.of("mode", "replaceLines", "startLine", "2", "endLine", "3", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            "source", "\t\u0412\u043e\u0437\u0432\u0440\u0430\u0442 A + B;\n\u041a\u043e\u043d\u0435\u0446\u0424\u0443\u043d\u043a\u0446\u0438\u0438", //$NON-NLS-1$ //$NON-NLS-2$
            "expectedHash", readHash()))); //$NON-NLS-1$
        assertEquals(broken, tree.text(file));
    }

    /** Code inserted between a method's documentation and its declaration is module code: refused. */
    @Test
    public void anInsertionThatDetachesCodeFromItsMethodIsRefused() throws Exception
    {
        String module = "// Doc.\nProcedure A()\nEndProcedure\n"; //$NON-NLS-1$
        IFile file = tree.module("src/" + MODULE, module); //$NON-NLS-1$
        String message = error(write(Map.of("mode", "insertLines", "afterLine", "1", "source", "X = 1;", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            "expectedHash", readHash()))); //$NON-NLS-1$
        assertTrue(message, message.contains("puts code outside method A")); //$NON-NLS-1$
        assertEquals(module, tree.text(file));
    }

    /** deleteMethods of A and C leaves B to another edit of the same batch. */
    @Test
    public void aDeletionOfTwoMethodsLeavesTheOneBetweenToAnotherEdit() throws Exception
    {
        IFile file = tree.module("src/" + MODULE, "Procedure A()\nEndProcedure\n\nProcedure B()\n\tX = 1;\n" //$NON-NLS-1$ //$NON-NLS-2$
            + "EndProcedure\n\nProcedure C()\nEndProcedure\n"); //$NON-NLS-1$
        String edits = "[{\"mode\":\"deleteMethods\",\"methodNames\":[\"A\",\"C\"]}," //$NON-NLS-1$
            + "{\"mode\":\"replaceLines\",\"startLine\":5,\"endLine\":5,\"source\":\"\\tX = 2;\"}]"; //$NON-NLS-1$
        String response = write(Map.of("edits", edits, "expectedHash", readHash())); //$NON-NLS-1$ //$NON-NLS-2$
        hashOf(response);
        String text = tree.text(file);
        assertTrue(text, text.contains("Procedure B()\n\tX = 2;\nEndProcedure")); //$NON-NLS-1$
        assertFalse(text, text.contains("Procedure A")); //$NON-NLS-1$
        assertFalse(text, text.contains("Procedure C")); //$NON-NLS-1$
    }

    /** Two edits that together open a multi-line literal: the dash inside it is string data, kept. */
    @Test
    public void suppliedCharactersAreNormalizedInTheComposedModule() throws Exception
    {
        IFile file = tree.module("src/" + MODULE, "Procedure A()\n\tX = 1;\n\tY = 2;\nEndProcedure\n"); //$NON-NLS-1$
        String edits = "[{\"mode\":\"replaceLines\",\"startLine\":2,\"endLine\":2,\"source\":\"\\tText = \\\"first\"}," //$NON-NLS-1$
            + "{\"mode\":\"replaceLines\",\"startLine\":3,\"endLine\":3,\"source\":\"\\t|second\u2014\\\";\"}]"; //$NON-NLS-1$
        hashOf(write(Map.of("edits", edits, "expectedHash", readHash()))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Procedure A()\n\tText = \"first\n\t|second\u2014\";\nEndProcedure\n", tree.text(file)); //$NON-NLS-1$
    }

    /** A batch moves a method: delete A, insert A after B. The duplicate check judges the composed module. */
    @Test
    public void aBatchMovesAMethodAfterAnother() throws Exception
    {
        IFile file = tree.module("src/" + MODULE, "Procedure A()\nEndProcedure\n\nProcedure B()\nEndProcedure\n"); //$NON-NLS-1$
        String edits = "[{\"mode\":\"deleteMethods\",\"methodNames\":[\"A\"]}," //$NON-NLS-1$
            + "{\"mode\":\"insertAfter\",\"methodName\":\"B\",\"source\":\"Procedure A()\\nEndProcedure\"}]"; //$NON-NLS-1$
        String response = write(Map.of("edits", edits, "expectedHash", readHash())); //$NON-NLS-1$ //$NON-NLS-2$
        hashOf(response);
        assertEquals("Procedure B()\nEndProcedure\n\nProcedure A()\nEndProcedure\n", tree.text(file)); //$NON-NLS-1$
        // A is declared in the module written: the move deleted nothing that is still called.
        assertFalse(response, response.contains("still called")); //$NON-NLS-1$
        // Alone, the insertion of a taken name is still refused.
        String message = error(write(Map.of("mode", "insertAfter", "methodName", "A", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "source", "Procedure B()\nEndProcedure", "expectedHash", readHash()))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(message, message.contains("cannot insert method 'B'")); //$NON-NLS-1$
    }

    /** Two insertions after one method share the blank lines after it, however many there are. */
    @Test
    public void twoInsertionsAfterOneMethodShareALongBlankRun() throws Exception
    {
        IFile file = tree.module("src/" + MODULE, "Procedure A()\nEndProcedure\n\n\nProcedure B()\nEndProcedure\n"); //$NON-NLS-1$ //$NON-NLS-2$
        String edits = "[{\"mode\":\"insertAfter\",\"methodName\":\"A\",\"source\":\"Procedure C()\\nEndProcedure\"}," //$NON-NLS-1$
            + "{\"mode\":\"insertAfter\",\"methodName\":\"A\",\"source\":\"Procedure D()\\nEndProcedure\"}]"; //$NON-NLS-1$
        hashOf(write(Map.of("edits", edits, "expectedHash", readHash()))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Procedure A()\nEndProcedure\n\nProcedure C()\nEndProcedure\n\nProcedure D()\nEndProcedure\n\n" //$NON-NLS-1$
            + "Procedure B()\nEndProcedure\n", tree.text(file)); //$NON-NLS-1$
    }

    /** An appended method keeps one blank line from the method above it, as insertAfter does; other text is not moved. */
    @Test
    public void anAppendedMethodKeepsOneBlankLineAboveIt() throws Exception
    {
        IFile file = tree.module("src/" + MODULE, "Function F() Export\n\tReturn 1;\nEndFunction\n"); //$NON-NLS-1$ //$NON-NLS-2$
        hashOf(write(Map.of("mode", "append", "source", "Procedure B()\nEndProcedure"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals("Function F() Export\n\tReturn 1;\nEndFunction\n\nProcedure B()\nEndProcedure\n", tree.text(file)); //$NON-NLS-1$
        hashOf(write(Map.of("edits", "[{\"mode\":\"append\",\"source\":\"// Doc\\nProcedure C()\\nEndProcedure\"}]", //$NON-NLS-1$ //$NON-NLS-2$
            "expectedHash", readHash()))); //$NON-NLS-1$
        assertEquals("Function F() Export\n\tReturn 1;\nEndFunction\n\nProcedure B()\nEndProcedure\n\n// Doc\n" //$NON-NLS-1$
            + "Procedure C()\nEndProcedure\n", tree.text(file)); //$NON-NLS-1$
        // A comment or code of the module body is appended as it was.
        hashOf(write(Map.of("mode", "append", "source", "// The end.", "expectedHash", readHash()))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertTrue(tree.text(file), tree.text(file).endsWith("EndProcedure\n// The end.\n")); //$NON-NLS-1$
    }

    /** A module that already ends with blank lines, or a source that starts with them, gets one blank line, not more. */
    @Test
    public void anAppendedMethodAfterBlankLinesGetsOnlyOne() throws Exception
    {
        IFile file = tree.module("src/" + MODULE, "Procedure A()\nEndProcedure\n\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        hashOf(write(Map.of("mode", "append", "source", "\n&AtServer\nProcedure B()\nEndProcedure\n"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals("Procedure A()\nEndProcedure\n\n&AtServer\nProcedure B()\nEndProcedure\n", tree.text(file)); //$NON-NLS-1$
    }

    /** Async on a line of its own above the declaration belongs to the method, so the blank line goes above it. */
    @Test
    public void anAppendedMethodWithAsyncOnItsOwnLineKeepsTheBlankLine() throws Exception
    {
        for (String method : List.of("Async\nProcedure B()\nEndProcedure\n", //$NON-NLS-1$
            "// Doc\n&AtClient\nAsync // why\nProcedure B()\nEndProcedure\n", //$NON-NLS-1$
            "\u0410\u0441\u0438\u043D\u0445\n\u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u0430 B()\n\u041A\u043E\u043D\u0435\u0446\u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u044B\n")) //$NON-NLS-1$
        {
            IFile file = tree.module("src/" + MODULE, "Procedure A()\nEndProcedure\n"); //$NON-NLS-1$ //$NON-NLS-2$
            hashOf(write(Map.of("mode", "append", "source", method))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertEquals("Procedure A()\nEndProcedure\n\n" + method, tree.text(file)); //$NON-NLS-1$
        }
    }

    /** A directive on the declaration line: the append takes it only in a module that already holds such a line. */
    @Test
    public void anAppendedMethodWithItsDirectiveOnTheDeclarationLineKeepsTheBlankLine() throws Exception
    {
        for (String method : List.of("&AtServer Procedure B()\nEndProcedure\n", //$NON-NLS-1$
            "&\u041D\u0430\u0421\u0435\u0440\u0432\u0435\u0440\u0435 \u0410\u0441\u0438\u043D\u0445 \u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u0430 B()\n\u041A\u043E\u043D\u0435\u0446\u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u044B\n")) //$NON-NLS-1$
        {
            String module = "&AtServer Procedure A()\nEndProcedure\n"; //$NON-NLS-1$
            IFile file = tree.module("src/" + MODULE, module); //$NON-NLS-1$
            hashOf(write(Map.of("mode", "append", "source", method))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertEquals(module + "\n" + method, tree.text(file)); //$NON-NLS-1$
        }
    }

    /**
     * A method written with its terminator on the declaration line is valid BSL the method scan cannot read: the
     * append is refused, so the next line edit is still judged by the boundary rule.
     */
    @Test
    public void anEditThatLeavesTheModuleUnreadableIsRefused() throws Exception
    {
        String module = "Procedure A()\nEndProcedure\n"; //$NON-NLS-1$
        IFile file = tree.module("src/" + MODULE, module); //$NON-NLS-1$
        String message = error(write(Map.of("mode", "append", "source", "\nProcedure B() EndProcedure"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(message, message.contains("mode=append leaves a module the method scan cannot read")); //$NON-NLS-1$
        assertTrue(message, message.contains("on a line of its own")); //$NON-NLS-1$
        assertEquals(module, tree.text(file));
        String crossing = error(write(Map.of("mode", "replaceLines", "startLine", "1", "endLine", "2", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            "source", "Procedure A()\nEndProcedure\nProcedure C()\nEndProcedure", "expectedHash", readHash()))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(crossing, crossing.contains("changes the module's method declarations")); //$NON-NLS-1$
        String batch = error(write(Map.of("edits", "[{\"mode\":\"append\",\"source\":\"Procedure B() EndProcedure\"}]", //$NON-NLS-1$ //$NON-NLS-2$
            "expectedHash", readHash()))); //$NON-NLS-1$
        assertTrue(batch, batch.startsWith("edits[0] (append) leaves a module the method scan cannot read")); //$NON-NLS-1$
        assertEquals(module, tree.text(file));
    }

    /** A no-break space in a replaced method's declaration is normalized before the method is read. */
    @Test
    public void aReplacedMethodWithANoBreakSpaceInItsDeclarationIsWritten() throws Exception
    {
        IFile file = tree.module("src/" + MODULE, "Procedure A()\n\tX = 1;\nEndProcedure\n"); //$NON-NLS-1$ //$NON-NLS-2$
        String response = write(Map.of("mode", "replaceMethod", "methodName", "A", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "source", "Procedure\u00a0A()\n\tX = 2;\nEndProce\u00addure", "expectedHash", readHash())); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        hashOf(response);
        assertEquals("Procedure A()\n\tX = 2;\nEndProcedure\n", tree.text(file)); //$NON-NLS-1$
        String batch = write(Map.of("edits", "[{\"mode\":\"replaceMethod\",\"methodName\":\"A\"," //$NON-NLS-1$ //$NON-NLS-2$
            + "\"source\":\"Procedure\u00a0A()\\n\\tX = 3;\\nEndProcedure\"}]", "expectedHash", readHash())); //$NON-NLS-1$ //$NON-NLS-2$
        hashOf(batch);
        assertEquals("Procedure A()\n\tX = 3;\nEndProcedure\n", tree.text(file)); //$NON-NLS-1$
    }

    /** The method modes address a method the module itself writes with no-break spaces, its directive included. */
    @Test
    public void aMethodWrittenWithNoBreakSpacesIsAddressed() throws Exception
    {
        IFile file = tree.module("src/" + MODULE, //$NON-NLS-1$
            "\u00A0&AtServer\n\u00A0Procedure\u00A0A()\n\tX = 1;\n\u00A0EndProcedure\u00A0\n"); //$NON-NLS-1$
        hashOf(write(Map.of("mode", "insertBefore", "methodName", "A", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "source", "Procedure B()\nEndProcedure", "expectedHash", readHash()))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("Procedure B()\nEndProcedure\n\n" //$NON-NLS-1$
            + "\u00A0&AtServer\n\u00A0Procedure\u00A0A()\n\tX = 1;\n\u00A0EndProcedure\u00A0\n", tree.text(file)); //$NON-NLS-1$
        hashOf(write(Map.of("mode", "replaceMethod", "methodName", "A", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "source", "Procedure A()\nEndProcedure", "expectedHash", readHash()))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("Procedure B()\nEndProcedure\n\nProcedure A()\nEndProcedure\n", tree.text(file)); //$NON-NLS-1$
    }

    /** In a module separated by bare carriage returns, a searchReplace lands on the line the reader counts. */
    @Test
    public void aSearchReplaceInACarriageReturnModuleCountsItsLines() throws Exception
    {
        IFile file = tree.module("src/" + MODULE, //$NON-NLS-1$
            "Procedure A()\r\tX = 1;\rEndProcedure\r\rProcedure B()\r\tY = 1;\rEndProcedure\r"); //$NON-NLS-1$
        hashOf(write(Map.of("oldSource", "Y = 1;", "source", "Y = 2;"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        // The module has no LF to keep, so the project's separator writes it: compare the lines.
        assertEquals("Procedure A()\n\tX = 1;\nEndProcedure\n\nProcedure B()\n\tY = 2;\nEndProcedure\n", //$NON-NLS-1$
            tree.text(file).replace("\r\n", "\n").replace('\r', '\n')); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Two edits of one line are refused by both indexes; nothing is written. */
    @Test
    public void overlappingEditsAreRefused() throws Exception
    {
        IFile file = tree.module("src/" + MODULE, CRLF_MODULE); //$NON-NLS-1$
        String edits = "[{\"mode\":\"replaceLines\",\"startLine\":4,\"endLine\":4,\"source\":\"\\tValue = 2;\"}," //$NON-NLS-1$
            + "{\"mode\":\"searchReplace\",\"oldSource\":\"Value = 1;\",\"source\":\"Value = 3;\"}]"; //$NON-NLS-1$
        String message = error(write(Map.of("edits", edits, "expectedHash", readHash()))); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(message, message.contains("edits[0] (line 4) and edits[1] (line 4) overlap")); //$NON-NLS-1$
        assertEquals(CRLF_MODULE, tree.text(file));
    }

    /** A searchReplace across two methods is refused; the method modes are named instead. */
    @Test
    public void aSearchReplaceAcrossMethodsIsRefused() throws Exception
    {
        IFile file = tree.module("src/" + MODULE, CRLF_MODULE); //$NON-NLS-1$
        String message = error(write(Map.of("oldSource", "\tValue = 1;\nEndProcedure\n\nFunction B()\n\tReturn 2;", //$NON-NLS-1$ //$NON-NLS-2$
            "source", "\tValue = 2;\nEndProcedure\n\nFunction B()\n\tReturn 3;"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(message, message.contains("crosses the boundary of method A, B")); //$NON-NLS-1$
        assertEquals(CRLF_MODULE, tree.text(file));
    }

    /** The cap of oldSource names the line mode; the new text has no cap of its own. */
    @Test
    public void aLongOldSourceIsRefusedNamingReplaceLines() throws Exception
    {
        IFile file = tree.module("src/" + MODULE, CRLF_MODULE); //$NON-NLS-1$
        String message = error(write(Map.of("oldSource", "x".repeat(501), "source", "y"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(message, message.contains("501 characters")); //$NON-NLS-1$
        assertTrue(message, message.contains("mode=replaceLines")); //$NON-NLS-1$
        hashOf(write(Map.of("oldSource", "Value = 1;", "source", "Value = 1; // " + "z".repeat(600)))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertTrue(tree.text(file).contains("z".repeat(600))); //$NON-NLS-1$
    }

    /** Line modes at the edges: the last line of a module without a final line break, and the top. */
    @Test
    public void lineModesReachTheFirstAndTheLastLine() throws Exception
    {
        IFile file = tree.module("src/" + MODULE, "Procedure A()\n\tValue = 1;\nEndProcedure"); //$NON-NLS-1$ //$NON-NLS-2$
        String hash = hashOf(write(Map.of("mode", "insertLines", "afterLine", "0", "source", "// head\n", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            "expectedHash", readHash()))); //$NON-NLS-1$
        assertEquals("// head\nProcedure A()\n\tValue = 1;\nEndProcedure\n", tree.text(file)); //$NON-NLS-1$
        hashOf(write(Map.of("mode", "insertLines", "afterLine", "4", "source", "// tail", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            "expectedHash", hash))); //$NON-NLS-1$
        assertEquals("// head\nProcedure A()\n\tValue = 1;\nEndProcedure\n// tail\n", tree.text(file)); //$NON-NLS-1$
        hashOf(write(Map.of("mode", "deleteLines", "startLine", "1", "endLine", "1", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            "expectedHash", readHash()))); //$NON-NLS-1$
        assertEquals("Procedure A()\n\tValue = 1;\nEndProcedure\n// tail\n", tree.text(file)); //$NON-NLS-1$
        String message = error(write(Map.of("mode", "replaceLines", "startLine", "4", "endLine", "5", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            "source", "x", "expectedHash", readHash()))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(message, message.contains("has 4 lines")); //$NON-NLS-1$
    }

    /** A line mode without expectedHash is refused: its numbers mean the module as read. */
    @Test
    public void aLineModeNeedsExpectedHash() throws Exception
    {
        IFile file = tree.module("src/" + MODULE, CRLF_MODULE); //$NON-NLS-1$
        String message = error(write(Map.of("mode", "deleteLines", "startLine", "1", "endLine", "1"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        assertTrue(message, message.contains("expectedHash is required for mode=deleteLines")); //$NON-NLS-1$
        assertEquals(CRLF_MODULE, tree.text(file));
    }

    /** create writes a missing or blank module and refuses one that holds code, naming the block modes. */
    @Test
    public void createWritesOnlyAMissingOrBlankModule() throws Exception
    {
        IFile file = tree.module("src/" + MODULE, CRLF_MODULE); //$NON-NLS-1$
        String message = error(write(Map.of("mode", "create", "source", "// new\n"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(message, message.contains("already holds code")); //$NON-NLS-1$
        assertTrue(message, message.contains("replaceLines")); //$NON-NLS-1$
        assertEquals(CRLF_MODULE, tree.text(file));
        tree.contents.get(file).set("\r\n  \r\n".getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
        hashOf(write(Map.of("mode", "create", "source", "// new\n"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(tree.text(file), tree.text(file).endsWith("// new\r\n")); //$NON-NLS-1$
    }

    /**
     * A blank module has no method a later edit could damage: create writes a method on one line. An append of the
     * same text to a module with methods is refused.
     */
    @Test
    public void createOfABlankModuleMayWriteAMethodOnOneLine() throws Exception
    {
        IFile file = tree.module("src/" + MODULE, "\r\n"); //$NON-NLS-1$
        hashOf(write(Map.of("mode", "create", "source", "Procedure B() EndProcedure\n"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(tree.text(file), tree.text(file).contains("Procedure B() EndProcedure")); //$NON-NLS-1$
        String module = "Procedure A()\nEndProcedure\n"; //$NON-NLS-1$
        tree.contents.get(file).set(module.getBytes(StandardCharsets.UTF_8));
        String message = error(write(Map.of("mode", "append", "source", "Procedure B() EndProcedure\n"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(message, message.contains("mode=append leaves a module the method scan cannot read")); //$NON-NLS-1$
        assertEquals(module, tree.text(file));
    }

    /** A line edit across two methods is refused by the boundary rule, even when it also leaves a method open. */
    @Test
    public void aLineEditAcrossMethodsNamesTheBoundaryFirst() throws Exception
    {
        String module = "Function Add()\n\tReturn 1;\nEndFunction\n\nProcedure Test()\nEndProcedure\n"; //$NON-NLS-1$
        IFile file = tree.module("src/" + MODULE, module); //$NON-NLS-1$
        String message = error(write(Map.of("mode", "deleteLines", "startLine", "3", "endLine", "5", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            "expectedHash", readHash()))); //$NON-NLS-1$
        assertTrue(message, message.contains("crosses the boundary of method Add, Test")); //$NON-NLS-1$
        assertFalse(message, message.contains("on a line of its own")); //$NON-NLS-1$
        assertEquals(module, tree.text(file));
    }

    /** With the whole-module overwrite off, replace of a module that holds code is refused; on, it writes. */
    @Test
    public void replaceOverCodeFollowsTheOverwriteSwitch() throws Exception
    {
        IFile file = tree.module("src/" + MODULE, CRLF_MODULE); //$NON-NLS-1$
        Map<String, String> params = new HashMap<>(Map.of("mode", "replace", "overwrite", "true", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "source", "// all new\n", "projectName", PROJECT, "fqn", OWNER)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        String message = error(new WriteModuleSourceTool(false).execute(params));
        assertTrue(message, message.contains("is off in this server's settings")); //$NON-NLS-1$
        assertTrue(message, message.contains("several at once in edits")); //$NON-NLS-1$
        assertEquals(CRLF_MODULE, tree.text(file));
        hashOf(new WriteModuleSourceTool(true).execute(params));
        assertEquals(BOM + "// all new\r\n", tree.text(file)); //$NON-NLS-1$
    }

    /** Off, replace still creates a module that does not exist yet: the old seeding call keeps working. */
    @Test
    public void replaceStillCreatesAMissingModuleWhenOverwriteIsOff() throws Exception
    {
        tree.folder("src/CommonModules/Calc"); //$NON-NLS-1$
        Map<String, String> params = new HashMap<>(Map.of("mode", "replace", "source", "// first\n", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "projectName", PROJECT, "fqn", OWNER)); //$NON-NLS-1$ //$NON-NLS-2$
        String response = new WriteModuleSourceTool(false).execute(params);
        assertTrue(response, response.contains("\nnewFile: true\n")); //$NON-NLS-1$
    }

    /** The schema offers replace, overwrite and expectedSource only with the overwrite on. */
    @Test
    public void theSchemaFollowsTheOverwriteSwitch()
    {
        JsonObject off = JsonParser.parseString(new WriteModuleSourceTool(false).getInputSchema()).getAsJsonObject()
            .getAsJsonObject("properties"); //$NON-NLS-1$
        assertFalse(off.getAsJsonObject("mode").get("enum").toString().contains("\"replace\"")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(off.getAsJsonObject("mode").get("enum").toString().contains("\"create\"")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse(off.has("overwrite")); //$NON-NLS-1$
        assertFalse(off.has("expectedSource")); //$NON-NLS-1$
        assertTrue(off.has("edits")); //$NON-NLS-1$
        JsonObject on = JsonParser.parseString(new WriteModuleSourceTool(true).getInputSchema()).getAsJsonObject()
            .getAsJsonObject("properties"); //$NON-NLS-1$
        assertTrue(on.getAsJsonObject("mode").get("enum").toString().contains("\"replace\"")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(on.has("overwrite")); //$NON-NLS-1$
        assertTrue(on.has("expectedSource")); //$NON-NLS-1$
    }

    /** A module the method scan cannot judge is still editable in blocks; the answer says the check was skipped. */
    @Test
    public void anUnterminatedModuleIsEditedWithAWarning() throws Exception
    {
        IFile file = tree.module("src/" + MODULE, "Procedure A()\n\tValue = 1;\n"); //$NON-NLS-1$ //$NON-NLS-2$
        String response = write(Map.of("oldSource", "\tValue = 1;\n", "source", "\tValue = 1;\nEndProcedure\n", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "skipSyntaxCheck", "true")); //$NON-NLS-1$ //$NON-NLS-2$
        hashOf(response);
        assertTrue(response, response.contains("method-boundary check was skipped")); //$NON-NLS-1$
        assertEquals("Procedure A()\n\tValue = 1;\nEndProcedure\n", tree.text(file)); //$NON-NLS-1$
    }

    /** Top-level edit arguments beside edits are refused, so nothing is silently dropped. */
    @Test
    public void editsRefusesTopLevelEditArguments() throws Exception
    {
        tree.module("src/" + MODULE, CRLF_MODULE); //$NON-NLS-1$
        String message = error(write(Map.of("edits", "[{\"mode\":\"deleteLines\",\"startLine\":1,\"endLine\":1}]", //$NON-NLS-1$ //$NON-NLS-2$
            "source", "x", "expectedHash", readHash()))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(message, message.contains("drop the top-level source")); //$NON-NLS-1$
        String noHash = error(write(Map.of("edits", "[{\"mode\":\"deleteLines\",\"startLine\":1,\"endLine\":1}]"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(noHash, noHash.contains("expectedHash is required with edits")); //$NON-NLS-1$
        String extra = error(write(Map.of("edits", "[{\"mode\":\"deleteLines\",\"startLine\":1,\"endLine\":1,\"source\":\"x\"}]", //$NON-NLS-1$ //$NON-NLS-2$
            "expectedHash", readHash()))); //$NON-NLS-1$
        assertTrue(extra, extra.contains("edits[0] (deleteLines) takes startLine, endLine, not source")); //$NON-NLS-1$
    }

    /** A batch deletes methods and module-level lines together: the route that empties a module. */
    @Test
    public void aBatchEmptiesAModule() throws Exception
    {
        IFile file = tree.module("src/" + MODULE, CRLF_MODULE); //$NON-NLS-1$
        String edits = "[{\"mode\":\"deleteMethods\",\"methodNames\":[\"A\",\"B\"]}," //$NON-NLS-1$
            + "{\"mode\":\"deleteLines\",\"startLine\":1,\"endLine\":1}]"; //$NON-NLS-1$
        String response = write(Map.of("edits", edits, "expectedHash", readHash())); //$NON-NLS-1$ //$NON-NLS-2$
        hashOf(response);
        assertTrue(tree.text(file), tree.text(file).replace(BOM, "").isBlank()); //$NON-NLS-1$
        assertTrue(response, response.contains("deletedMethods")); //$NON-NLS-1$
    }

    private String write(Map<String, String> extra)
    {
        Map<String, String> params = new HashMap<>(extra);
        params.put("projectName", PROJECT); //$NON-NLS-1$
        params.putIfAbsent("fqn", OWNER); //$NON-NLS-1$
        return new WriteModuleSourceTool(false).execute(params);
    }

    private String readHash()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", PROJECT); //$NON-NLS-1$
        params.put("fqn", OWNER); //$NON-NLS-1$
        return hashOf(new ReadModuleSourceTool().execute(params));
    }

    private static String hashOf(String response)
    {
        assertFalse("expected a success response: " + response, response.startsWith("{")); //$NON-NLS-1$ //$NON-NLS-2$
        Matcher matcher = HASH_LINE.matcher(response);
        assertTrue("the response must carry contentHash: " + response, matcher.find()); //$NON-NLS-1$
        return matcher.group(1);
    }

    private void replace(Object target, Field field, Object value) throws Exception
    {
        field.setAccessible(true);
        Object previous = field.get(target);
        restores.add(() -> {
            try { field.set(target, previous); }
            catch (IllegalAccessException e) { throw new AssertionError(e); }
        });
        field.set(target, value);
    }

    /** An in-memory resource tree (from {@link ModulePathCaseRoundTwoTest}): files keep the exact bytes written. */
    private static final class Tree
    {
        final IProject project = MockLocations.stub(mock(IProject.class));
        final IWorkspace workspace;
        final IProjectDescription description = mock(IProjectDescription.class);
        final Map<String, IFolder> folders = new HashMap<>();
        final Map<String, IFile> files = new HashMap<>();
        final Map<IFile, AtomicReference<byte[]>> contents = new HashMap<>();
        final Map<IContainer, List<IResource>> children = new HashMap<>();
        /** Another writer that changes a file right after the next write of it, once. */
        final Map<IFile, Runnable> afterWrite = new HashMap<>();

        Tree(IWorkspace workspace) throws Exception
        {
            this.workspace = workspace;
            when(project.getName()).thenReturn(PROJECT);
            when(project.getFullPath()).thenReturn(new Path("/" + PROJECT)); //$NON-NLS-1$
            when(project.exists()).thenReturn(true);
            when(project.isOpen()).thenReturn(true);
            when(description.getNatureIds()).thenReturn(new String[0]);
            when(project.getDescription()).thenReturn(description);
            when(project.getFile(any(IPath.class))).thenAnswer(call -> handle(call.getArgument(0).toString()));
            container(project);
        }

        void container(IContainer container) throws Exception
        {
            children.put(container, new ArrayList<>());
            when(container.members()).thenAnswer(call -> children.get(container).toArray(IResource[]::new));
        }

        IFolder folder(String path) throws Exception
        {
            if (folders.containsKey(path)) { return folders.get(path); }
            IPath relative = new Path(path);
            IContainer parent = relative.segmentCount() == 1 ? project : folder(relative.removeLastSegments(1).toString());
            IFolder folder = MockLocations.stub(mock(IFolder.class));
            when(folder.getName()).thenReturn(relative.lastSegment());
            when(folder.getType()).thenReturn(IResource.FOLDER);
            when(folder.exists()).thenReturn(true);
            when(folder.getParent()).thenReturn(parent);
            when(folder.getFullPath()).thenReturn(new Path("/" + PROJECT).append(relative)); //$NON-NLS-1$
            when(folder.getFile(any(IPath.class))).thenAnswer(call -> handle(relative.append((IPath) call.getArgument(0)).toString()));
            children.get(parent).add(folder);
            container(folder);
            folders.put(path, folder);
            return folder;
        }

        IFile handle(String path) throws Exception
        {
            if (files.containsKey(path)) { return files.get(path); }
            IPath relative = new Path(path);
            IFile file = MockLocations.stub(mock(IFile.class));
            AtomicReference<byte[]> bytes = new AtomicReference<>();
            when(file.getName()).thenReturn(relative.lastSegment());
            when(file.getCharset()).thenReturn("UTF-8"); //$NON-NLS-1$
            when(file.getType()).thenReturn(IResource.FILE);
            when(file.getProject()).thenReturn(project);
            when(file.getWorkspace()).thenReturn(workspace);
            when(file.getFullPath()).thenReturn(new Path("/" + PROJECT).append(relative)); //$NON-NLS-1$
            when(file.getProjectRelativePath()).thenReturn(relative);
            when(file.getParent()).thenAnswer(call -> folders.get(relative.removeLastSegments(1).toString()));
            when(file.exists()).thenAnswer(call -> bytes.get() != null);
            when(file.isSynchronized(org.mockito.ArgumentMatchers.anyInt())).thenReturn(true);
            when(file.getContents()).thenAnswer(call -> new ByteArrayInputStream(bytes.get()));
            doAnswer(call -> {
                bytes.set(((InputStream) call.getArgument(0)).readAllBytes());
                Runnable foreign = afterWrite.remove(file);
                if (foreign != null)
                {
                    foreign.run();
                }
                return null;
            }).when(file).setContents(any(InputStream.class), anyInt(), isNull());
            doAnswer(call -> { bytes.set(((InputStream) call.getArgument(0)).readAllBytes()); return null; })
                .when(file).create(any(InputStream.class), anyBoolean(), isNull());
            files.put(path, file);
            contents.put(file, bytes);
            return file;
        }

        IFile module(String path, String text) throws Exception
        {
            IFolder parent = folder(new Path(path).removeLastSegments(1).toString());
            IFile file = handle(path);
            contents.get(file).set(text.getBytes(StandardCharsets.UTF_8));
            children.get(parent).add(file);
            return file;
        }

        String text(IFile file)
        {
            return new String(contents.get(file).get(), StandardCharsets.UTF_8);
        }
    }
}
