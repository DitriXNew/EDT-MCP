/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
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
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.metadata.mdclass.CommonModule;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.Document;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.protocol.ToolArgumentValidator;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;
import com.ditrix.edt.mcp.server.utils.MockLocations;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * #978: {@code write_module_source} copies named methods from another module of the same project
 * ({@code fromFqn} + {@code fromModuleType} + {@code methodNames}) and deletes named methods ({@code mode=deleteMethods}); a move is a
 * copy and a deletion bound by the source's token ({@code fromContentHash} as the deletion's {@code expectedHash}).
 * <p>
 * Runs {@code execute()} against the in-memory resource tree of {@link WriteModuleSourceContentHashTest}, so the
 * bytes on "disk" are exactly the bytes the tool writes and the read tool reads back.
 */
public class WriteModuleSourceMoveMethodsTest
{
    private static final String PROJECT = "MoveFixture"; //$NON-NLS-1$
    private static final String SOURCE = "CommonModule.Calc"; //$NON-NLS-1$
    private static final String TARGET = "CommonModule.Target"; //$NON-NLS-1$
    private static final String SOURCE_FILE = "src/CommonModules/Calc/Module.bsl"; //$NON-NLS-1$
    private static final String TARGET_FILE = "src/CommonModules/Target/Module.bsl"; //$NON-NLS-1$
    private static final String DOC = "Document.Накладная"; //$NON-NLS-1$
    private static final String DOC_FILE = "src/Documents/Накладная/ManagerModule.bsl"; //$NON-NLS-1$
    private static final String MANAGER = "ManagerModule"; //$NON-NLS-1$
    private static final String BOM = "\uFEFF"; //$NON-NLS-1$
    private static final String OTHER = "ExtA"; //$NON-NLS-1$
    private static final String MISSING = "NoSuchProject"; //$NON-NLS-1$
    private static final String CLOSED = "ClosedProject"; //$NON-NLS-1$

    private Tree tree;
    /** Another open project a copy may read from (#1400). */
    private Tree other;
    private com._1c.g5.v8.dt.core.platform.IBmModelManager models;
    private final AtomicBoolean modelGone = new AtomicBoolean();
    /** Whether EDT classifies the target project as a configuration extension. */
    private boolean targetIsExtension;
    /** Whether EDT classifies the source project ({@link #OTHER}) as a configuration extension. */
    private boolean sourceIsExtension;
    /** The base configuration both extensions extend unless a test changes one. */
    private final IProject base = mock(IProject.class);
    private IProject targetBase;
    private IProject sourceBase;
    private final List<Runnable> restores = new ArrayList<>();
    /** Another writer that changes a file after the tool read it and before its locked write runs, once. */
    private Runnable beforeLockedWrite;

    @Before
    public void setUp() throws Exception
    {
        IWorkspace workspace = (IWorkspace) mock(Class.forName("org.eclipse.core.internal.resources.Workspace")); //$NON-NLS-1$
        tree = new Tree(workspace, PROJECT);
        other = new Tree(workspace, OTHER);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(workspace.getRoot()).thenReturn(root);
        when(root.getProject(anyString())).thenReturn(tree.project);
        when(root.getProject(OTHER)).thenReturn(other.project);
        IProject missing = mock(IProject.class);
        when(root.getProject(MISSING)).thenReturn(missing);
        IProject closed = mock(IProject.class);
        when(closed.exists()).thenReturn(true);
        when(root.getProject(CLOSED)).thenReturn(closed);
        when(root.getProjects()).thenReturn(new IProject[] { tree.project, other.project });
        // The method-targeted modes compare and write inside ONE workspace operation: run it in place.
        IResourceRuleFactory rules = mock(IResourceRuleFactory.class);
        when(rules.modifyRule(any(IResource.class))).thenReturn(mock(ISchedulingRule.class));
        when(rules.createRule(any(IResource.class))).thenReturn(mock(ISchedulingRule.class));
        when(workspace.getRuleFactory()).thenReturn(rules);
        doAnswer(call -> {
            Runnable foreign = beforeLockedWrite;
            beforeLockedWrite = null;
            if (foreign != null)
            {
                foreign.run();
            }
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
        Configuration config = configuration(PROJECT);
        when(provider.getConfiguration(tree.project)).thenReturn(config);
        Configuration otherConfig = configuration(OTHER);
        when(provider.getConfiguration(other.project)).thenReturn(otherConfig);
        when(activator.getConfigurationProvider()).thenReturn(provider);
        models = mock(com._1c.g5.v8.dt.core.platform.IBmModelManager.class);
        var model = mock(com._1c.g5.v8.bm.integration.IBmModel.class);
        when(activator.getBmModelManager()).thenReturn(models);
        // A test may let EDT's model of the project go away right after the write (modelGone).
        when(models.getModel(tree.project)).thenAnswer(call -> modelGone.get() ? null : model);
        when(models.getModel(other.project)).thenReturn(model);
        when(model.executeReadonlyTask(any())).thenAnswer(call ->
            ((com._1c.g5.v8.bm.integration.IBmTask<?>) call.getArgument(0)).execute(null, null));
        // The target and the source project are extensions, of the bases below, only when a test says so (#1400).
        IDtProjectManager dtProjects = mock(IDtProjectManager.class);
        IV8ProjectManager v8Projects = mock(IV8ProjectManager.class);
        IDtProject dtTarget = mock(IDtProject.class);
        IDtProject dtSource = mock(IDtProject.class);
        IExtensionProject targetExtension = mock(IExtensionProject.class);
        IExtensionProject sourceExtension = mock(IExtensionProject.class);
        when(activator.getDtProjectManager()).thenReturn(dtProjects);
        when(activator.getV8ProjectManager()).thenReturn(v8Projects);
        when(dtProjects.getDtProject(tree.project)).thenReturn(dtTarget);
        when(dtProjects.getDtProject(other.project)).thenReturn(dtSource);
        when(v8Projects.getProject(dtTarget)).thenAnswer(call -> targetIsExtension ? targetExtension : null);
        when(v8Projects.getProject(dtSource)).thenAnswer(call -> sourceIsExtension ? sourceExtension : null);
        when(targetExtension.getParentProject()).thenAnswer(call -> targetBase);
        when(sourceExtension.getParentProject()).thenAnswer(call -> sourceBase);
        when(base.getName()).thenReturn("Base"); //$NON-NLS-1$
        targetBase = base;
        sourceBase = base;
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

    // ==================== schema ====================

    /** source is no longer always required: a copy and a deletion replace it; projectName and fqn are required. */
    @Test
    public void theSchemaDeclaresTheCopyAndDeleteParametersAndRequiresTheProjectAndTheModule()
    {
        JsonObject schema = JsonParser.parseString(new WriteModuleSourceTool().getInputSchema()).getAsJsonObject();
        assertEquals("[\"projectName\",\"fqn\"]", schema.get("required").toString()); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject properties = schema.getAsJsonObject("properties"); //$NON-NLS-1$
        assertEquals("string", properties.getAsJsonObject("fromFqn").get("type").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("string", properties.getAsJsonObject("fromModuleType").get("type").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse("the retired path argument is gone", properties.has("fromModulePath")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("array", properties.getAsJsonObject("methodNames").get("type").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(properties.getAsJsonObject("mode").get("enum").toString().contains("\"deleteMethods\"")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * The tools/call argument check (#976) lets every call shape of a copy and a deletion through - no source,
     * methodNames as a JSON array, as JSON text or as a comma list, mode=deleteMethods - and refuses what the
     * schema rules out: an unknown mode and a non-string name.
     */
    @Test
    public void theArgumentCheckAcceptsTheCopyAndDeleteShapesAndRefusesTheWrongOnes()
    {
        String schema = new WriteModuleSourceTool().getInputSchema();
        assertNull(ToolArgumentValidator.validate(WriteModuleSourceTool.NAME, schema, Map.of("projectName", PROJECT, //$NON-NLS-1$
            "fqn", TARGET, "fromFqn", SOURCE, "methodNames", List.of("Add", "Маркер")))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertNull(ToolArgumentValidator.validate(WriteModuleSourceTool.NAME, schema, Map.of("projectName", PROJECT, //$NON-NLS-1$
            "fqn", SOURCE, "mode", "deleteMethods", "methodNames", "[\"Add\"]", "expectedHash", "0123456789abcdef"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
        assertNull(ToolArgumentValidator.validate(WriteModuleSourceTool.NAME, schema, Map.of("projectName", PROJECT, //$NON-NLS-1$
            "fqn", TARGET, "mode", "insertAfter", "methodName", "A", "fromFqn", DOC, "fromModuleType", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            "ManagerModule", "methodNames", "Add, Test"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String mode = ToolArgumentValidator.validate(WriteModuleSourceTool.NAME, schema, Map.of("projectName", PROJECT, //$NON-NLS-1$
            "fqn", SOURCE, "mode", "deleteMethod", "methodNames", List.of("Add"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertNotNull(mode);
        assertTrue(mode, mode.contains("'deleteMethods'")); //$NON-NLS-1$
        String item = ToolArgumentValidator.validate(WriteModuleSourceTool.NAME, schema, Map.of("projectName", PROJECT, //$NON-NLS-1$
            "fqn", TARGET, "fromFqn", SOURCE, "methodNames", List.of(Map.of("name", "Add")))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertNotNull(item);
        assertTrue(item, item.contains("methodNames[0]")); //$NON-NLS-1$
    }

    // ==================== copy ====================

    /**
     * A copy from a CRLF module with a BOM into an LF module: the method's text arrives line for line, in the
     * TARGET's line delimiter; the source is not touched; the answer addresses the source by fqn and moduleType
     * (no path) and carries the source's token (the one read_module_source reports for it) and the target's.
     */
    @Test
    public void aCopyAppendsTheMethodInTheTargetsDelimiterAndAnswersBothTokens() throws Exception
    {
        String sourceText = BOM + "// Adds.\r\nFunction Add(A, B) Export\r\n\tReturn A + B;  \r\nEndFunction\r\n\r\n" //$NON-NLS-1$
            + "Procedure Test() Export\r\n\tResult = Add(1, 2);\r\nEndProcedure\r\n"; //$NON-NLS-1$
        IFile source = tree.module(SOURCE_FILE, sourceText);
        IFile target = tree.module(TARGET_FILE, "Procedure Existing()\nEndProcedure\n"); //$NON-NLS-1$
        String sourceHash = readHash(SOURCE);

        String response = write(TARGET, Map.of("fromFqn", SOURCE, "methodNames", "[\"add\"]")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertEquals("Procedure Existing()\nEndProcedure\n\n// Adds.\nFunction Add(A, B) Export\n\tReturn A + B;  \n" //$NON-NLS-1$
            + "EndFunction\n", tree.text(target)); //$NON-NLS-1$
        assertEquals("the source is only read", sourceText, tree.text(source)); //$NON-NLS-1$
        assertTrue(response, response.contains("\nmode: append\n")); //$NON-NLS-1$
        assertTrue(response, response.contains("\ncopiedMethods: [\"Add\"]\n")); //$NON-NLS-1$
        assertTrue(response, response.contains("\nfromFqn: " + SOURCE + "\nfromModuleType: Module\n")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(response, response.contains("src/")); //$NON-NLS-1$
        assertFalse(response, response.contains(".bsl")); //$NON-NLS-1$
        assertEquals(sourceHash, field(response, "fromContentHash")); //$NON-NLS-1$
        assertEquals(readHash(TARGET), field(response, "contentHash")); //$NON-NLS-1$
        assertTrue(response, response.contains("expectedHash=" + sourceHash)); //$NON-NLS-1$
    }

    /** A copy is existing code moved as it is: the look-alike characters a source write normalizes stay. */
    @Test
    public void aCopyDoesNotNormalizeTheCopiedText() throws Exception
    {
        tree.module(SOURCE_FILE, "Procedure P()\n\tX = \"a–b c\";\nEndProcedure\n"); //$NON-NLS-1$
        IFile target = tree.module(TARGET_FILE, "Procedure Existing()\nEndProcedure\n"); //$NON-NLS-1$
        String response = write(TARGET, Map.of("fromFqn", SOURCE, "methodNames", "[\"P\"]")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse(response, response.contains("normalizedCharacters")); //$NON-NLS-1$
        assertTrue(tree.text(target), tree.text(target).contains("\"a–b c\"")); //$NON-NLS-1$
    }

    /** A method written on one line cannot be copied: the source refuses it, so the target stays readable. */
    @Test
    public void aCopyOfAMethodWrittenOnOneLineIsRefused() throws Exception
    {
        tree.module(SOURCE_FILE, "Procedure P() EndProcedure\n"); //$NON-NLS-1$
        String before = "Procedure Existing()\nEndProcedure\n"; //$NON-NLS-1$
        IFile target = tree.module(TARGET_FILE, before);
        String error = refused(write(TARGET, Map.of("fromFqn", SOURCE, "methodNames", "[\"P\"]"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(error, error.contains("keep the terminator on a line of its own")); //$NON-NLS-1$
        assertEquals(before, tree.text(target));
    }

    /** replace creates a module that does not exist yet from the copied methods alone, in request order. */
    @Test
    public void aCopyWithReplaceCreatesANewModule() throws Exception
    {
        tree.module(SOURCE_FILE, "Function Add(A, B) Export\n\tReturn A + B;\nEndFunction\n\n" //$NON-NLS-1$
            + "Procedure Test() Export\nEndProcedure\n"); //$NON-NLS-1$
        tree.folder("src/CommonModules/Target"); //$NON-NLS-1$
        String response = write(TARGET, Map.of("mode", "replace", "fromFqn", SOURCE, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "methodNames", "[\"Test\", \"Add\"]")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(response, response.contains("\nnewFile: true\n")); //$NON-NLS-1$
        String text = tree.text(tree.handle(TARGET_FILE)).replace("\r\n", "\n"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(BOM + "Procedure Test() Export\nEndProcedure\n\nFunction Add(A, B) Export\n\tReturn A + B;\n" //$NON-NLS-1$
            + "EndFunction\n", text); //$NON-NLS-1$
        assertTrue(response, response.contains("\ncopiedMethods: [\"Test\", \"Add\"]\n")); //$NON-NLS-1$
    }

    /** replace over an EXISTING target would discard it: a copy refuses it, naming the target by its address. */
    @Test
    public void aCopyWithReplaceOverAnExistingModuleIsRefused() throws Exception
    {
        tree.module(SOURCE_FILE, "Procedure P()\nEndProcedure\n"); //$NON-NLS-1$
        IFile target = tree.module(TARGET_FILE, "Procedure Existing()\nEndProcedure\n"); //$NON-NLS-1$
        String error = refused(write(TARGET, Map.of("mode", "replace", "overwrite", "true", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "fromFqn", SOURCE, "methodNames", "[\"P\"]"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(error, error.contains("'" + TARGET + " Module' already exists")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Procedure Existing()\nEndProcedure\n", tree.text(target)); //$NON-NLS-1$
    }

    /** A blank target that got code before the locked write is not overwritten by a create/replace copy. */
    @Test
    public void aCopyIntoATargetThatGotCodeBeforeItsLockedWriteIsRefused() throws Exception
    {
        tree.module(SOURCE_FILE, "Procedure P()\nEndProcedure\n"); //$NON-NLS-1$
        String theirs = "Procedure Theirs()\nEndProcedure\n"; //$NON-NLS-1$
        IFile target = tree.module(TARGET_FILE, ""); //$NON-NLS-1$
        for (String mode : List.of("create", "replace")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            tree.contents.get(target).set(new byte[0]);
            beforeLockedWrite = () -> tree.contents.get(target).set(theirs.getBytes(StandardCharsets.UTF_8));
            String error = refused(write(TARGET, Map.of("mode", mode, "fromFqn", SOURCE, //$NON-NLS-1$ //$NON-NLS-2$
                "methodNames", "[\"P\"]"))); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(error, error.contains("'" + TARGET + " Module' already exists")); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(theirs, tree.text(target));
        }
    }

    /** insertAfter takes the target's anchor and its expectedHash, like any method-targeted insert. */
    @Test
    public void aCopyInsertsAfterAnAnchorOfTheTarget() throws Exception
    {
        tree.module(SOURCE_FILE, "Procedure P()\nEndProcedure\n"); //$NON-NLS-1$
        IFile target = tree.module(TARGET_FILE, "Procedure A()\nEndProcedure\n\nProcedure Z()\nEndProcedure\n"); //$NON-NLS-1$
        write(TARGET, Map.of("mode", "insertAfter", "methodName", "A", "expectedHash", readHash(TARGET), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "fromFqn", SOURCE, "methodNames", "[\"P\"]")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("Procedure A()\nEndProcedure\n\nProcedure P()\nEndProcedure\n\nProcedure Z()\nEndProcedure\n", //$NON-NLS-1$
            tree.text(target));
    }

    /** The Russian name is the name: a Russian method is found and copied by it, ignoring case. */
    @Test
    public void aRussianMethodIsCopiedByItsRussianName() throws Exception
    {
        tree.module(SOURCE_FILE, "Функция Маркер() Экспорт\n\tВозврат 1;\nКонецФункции\n"); //$NON-NLS-1$
        IFile target = tree.module(TARGET_FILE, "Процедура Есть()\nКонецПроцедуры\n"); //$NON-NLS-1$
        String response = write(TARGET, Map.of("fromFqn", SOURCE, "methodNames", "[\"маркер\"]")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(response, response.contains("copiedMethods: [\"Маркер\"]")); //$NON-NLS-1$
        assertTrue(tree.text(target), tree.text(target).endsWith("\n\nФункция Маркер() Экспорт\n\tВозврат 1;\nКонецФункции\n")); //$NON-NLS-1$
    }

    /**
     * The copy source and the target are addressed by the Russian type and kind tokens as well: the answer names
     * them by their canonical English fqn and moduleType.
     */
    @Test
    public void aCopyIsAddressedByRussianTokens() throws Exception
    {
        tree.module(SOURCE_FILE, "Procedure P()\nEndProcedure\n"); //$NON-NLS-1$
        IFile target = tree.module(TARGET_FILE, "Procedure Existing()\nEndProcedure\n"); //$NON-NLS-1$
        String response = write("\u041E\u0431\u0449\u0438\u0439\u041C\u043E\u0434\u0443\u043B\u044C.Target", //$NON-NLS-1$
            Map.of("fromFqn", "\u041E\u0431\u0449\u0438\u0439\u041C\u043E\u0434\u0443\u043B\u044C.Calc", //$NON-NLS-1$ //$NON-NLS-2$
                "methodNames", "[\"P\"]")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(tree.text(target), tree.text(target).endsWith("\n\nProcedure P()\nEndProcedure\n")); //$NON-NLS-1$
        assertTrue(response, response.contains("\nfromFqn: " + SOURCE + "\nfromModuleType: Module\n")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(response, response.contains("call mode=deleteMethods with fqn=" + SOURCE + " moduleType=Module " //$NON-NLS-1$ //$NON-NLS-2$
            + "with the same methodNames")); //$NON-NLS-1$
    }

    /** A repeated copy is refused - the target already declares the method - and changes nothing. */
    @Test
    public void aRepeatedCopyIsRefused() throws Exception
    {
        tree.module(SOURCE_FILE, "Procedure P()\nEndProcedure\n"); //$NON-NLS-1$
        IFile target = tree.module(TARGET_FILE, "Procedure Existing()\nEndProcedure\n"); //$NON-NLS-1$
        write(TARGET, Map.of("fromFqn", SOURCE, "methodNames", "[\"P\"]")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String once = tree.text(target);
        String error = refused(write(TARGET, Map.of("fromFqn", SOURCE, "methodNames", "[\"P\"]"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(error, error.contains("already declares it")); //$NON-NLS-1$
        assertEquals(once, tree.text(target));
    }

    /**
     * Codex #981: a copy into an existing module without expectedHash is spliced into the text read UNDER the
     * modify rule, so a save that lands after the first read is kept, not overwritten by a stale snapshot.
     */
    @Test
    public void aCopyKeepsAnEditThatLandedBeforeItsLockedWrite() throws Exception
    {
        tree.module(SOURCE_FILE, "Procedure P()\nEndProcedure\n"); //$NON-NLS-1$
        IFile target = tree.module(TARGET_FILE, "Procedure Existing()\nEndProcedure\n"); //$NON-NLS-1$
        String theirs = "Procedure Existing()\nEndProcedure\n\nProcedure Theirs()\nEndProcedure\n"; //$NON-NLS-1$
        beforeLockedWrite = () -> tree.contents.get(target).set(theirs.getBytes(StandardCharsets.UTF_8));
        String response = write(TARGET, Map.of("fromFqn", SOURCE, "methodNames", "[\"P\"]")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(theirs + "\nProcedure P()\nEndProcedure\n", tree.text(target)); //$NON-NLS-1$
        assertTrue(response, response.contains("\nlinesBefore: 5\n")); //$NON-NLS-1$
        assertEquals(readHash(TARGET), field(response, "contentHash")); //$NON-NLS-1$
    }

    /** ...and a method that appeared in the target in that window refuses the copy, leaving the save as it is. */
    @Test
    public void aCopyIsRefusedWhenTheNameAppearedInTheTargetBeforeItsLockedWrite() throws Exception
    {
        tree.module(SOURCE_FILE, "Procedure P()\nEndProcedure\n"); //$NON-NLS-1$
        IFile target = tree.module(TARGET_FILE, "Procedure Existing()\nEndProcedure\n"); //$NON-NLS-1$
        String theirs = "Procedure P()\n\tTheirs = 1;\nEndProcedure\n"; //$NON-NLS-1$
        beforeLockedWrite = () -> tree.contents.get(target).set(theirs.getBytes(StandardCharsets.UTF_8));
        String error = refused(write(TARGET, Map.of("fromFqn", SOURCE, "methodNames", "[\"P\"]"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(error, error.contains("already declares it")); //$NON-NLS-1$
        assertEquals(theirs, tree.text(target));
    }

    /**
     * Codex #981: deleting every method leaves a module with no lines - an empty file, not one line delimiter -
     * so linesAfter, the file and read_module_source agree, and contentHash is the read tool's.
     */
    @Test
    public void deletingEveryMethodLeavesAnEmptyModule() throws Exception
    {
        IFile module = tree.module(SOURCE_FILE, "Procedure A()\r\nEndProcedure\r\n"); //$NON-NLS-1$
        String response = write(SOURCE, Map.of("mode", "deleteMethods", "methodNames", "[\"A\"]", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "expectedHash", readHash(SOURCE))); //$NON-NLS-1$
        assertEquals("", tree.text(module)); //$NON-NLS-1$
        assertTrue(response, response.contains("\nlinesAfter: 0\n")); //$NON-NLS-1$
        assertEquals(readHash(SOURCE), field(response, "contentHash")); //$NON-NLS-1$
        IFile withBom = tree.module(TARGET_FILE, BOM + "Procedure A()\nEndProcedure\n"); //$NON-NLS-1$
        write(TARGET, Map.of("mode", "deleteMethods", "methodNames", "[\"A\"]", "expectedHash", readHash(TARGET))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertEquals("the BOM state is kept, nothing else is written", BOM, tree.text(withBom)); //$NON-NLS-1$
    }

    /** A missing name refuses the whole copy: nothing is written, the others are not copied either. */
    @Test
    public void aMissingNameRefusesTheWholeCopy() throws Exception
    {
        tree.module(SOURCE_FILE, "Procedure P()\nEndProcedure\n"); //$NON-NLS-1$
        IFile target = tree.module(TARGET_FILE, "Procedure Existing()\nEndProcedure\n"); //$NON-NLS-1$
        String error = refused(write(TARGET, Map.of("fromFqn", SOURCE, "methodNames", "[\"P\", \"Nope\"]"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(error, error.contains("'Nope' not found")); //$NON-NLS-1$
        assertEquals("Procedure Existing()\nEndProcedure\n", tree.text(target)); //$NON-NLS-1$
    }

    /** The argument refusals, each before anything is read or written; the copy source's name fromFqn/fromModuleType. */
    @Test
    public void theArgumentRulesOfACopyAndADeletion() throws Exception
    {
        tree.module(SOURCE_FILE, "Procedure P()\nEndProcedure\n"); //$NON-NLS-1$
        IFile target = tree.module(TARGET_FILE, "Procedure Existing()\nEndProcedure\n"); //$NON-NLS-1$
        String names = "[\"P\"]"; //$NON-NLS-1$
        assertRefused("alternatives", Map.of("fromFqn", SOURCE, "methodNames", names, "source", "x")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertRefused("takes no source", Map.of("mode", "deleteMethods", "methodNames", names, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "expectedHash", readHash(TARGET), "source", "x")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertRefused("got 'replaceMethod'", Map.of("mode", "replaceMethod", "methodName", "Existing", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "expectedHash", readHash(TARGET), "fromFqn", SOURCE, "methodNames", names)); //$NON-NLS-1$ //$NON-NLS-2$
        assertRefused("got 'deleteMethods'", Map.of("mode", "deleteMethods", "expectedHash", readHash(TARGET), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "fromFqn", SOURCE, "methodNames", names)); //$NON-NLS-1$ //$NON-NLS-2$
        assertRefused("methodNames applies only with fromFqn", //$NON-NLS-1$
            Map.of("mode", "append", "source", "// x\n", "methodNames", names)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertRefused("methodNames is required", Map.of("fromFqn", SOURCE)); //$NON-NLS-1$ //$NON-NLS-2$
        assertRefused("twice", Map.of("fromFqn", SOURCE, "methodNames", "[\"P\", \"p\"]")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertRefused("expectedHash is required for mode=deleteMethods", //$NON-NLS-1$
            Map.of("mode", "deleteMethods", "methodNames", "[\"Existing\"]")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertRefused("Copy source: Unknown metadata type 'CommonModules/'", //$NON-NLS-1$
            Map.of("fromFqn", "CommonModules/../Calc/Module.bsl", "methodNames", names)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertRefused("Unknown fromModuleType 'Bogus'", //$NON-NLS-1$
            Map.of("fromFqn", SOURCE, "fromModuleType", "Bogus", "methodNames", names)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertRefused("fromModuleType applies only with fromFqn", //$NON-NLS-1$
            Map.of("fromModuleType", "Module", "methodNames", names)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertRefused("target module itself", Map.of("fromFqn", TARGET, "methodNames", "[\"Existing\"]")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertRefused("Copy source: No metadata object 'CommonModule.Missing' in this project", //$NON-NLS-1$
            Map.of("fromFqn", "CommonModule.Missing", "methodNames", names)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertRefused("source is required", Map.of("mode", "append")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("no refusal touched the target", "Procedure Existing()\nEndProcedure\n", tree.text(target)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A source object that exists but whose module was never written is refused naming the copy source. */
    @Test
    public void aCopySourceWithoutAFileIsRefusedNamingTheCopySource() throws Exception
    {
        IFile target = tree.module(TARGET_FILE, "Procedure Existing()\nEndProcedure\n"); //$NON-NLS-1$
        String error = refused(write(TARGET, Map.of("fromFqn", SOURCE, "methodNames", "[\"P\"]"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(error, error.startsWith("Copy source: Module '" + SOURCE + " Module' has no source file yet")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(error, error.contains("src/")); //$NON-NLS-1$
        assertEquals("Procedure Existing()\nEndProcedure\n", tree.text(target)); //$NON-NLS-1$
    }

    // ==================== copy from another project (#1400) ====================

    /**
     * #1400: fromProjectName reads the source module from another open project - here the same module the target
     * is - with the method's annotation and preceding comment; the source is only read, and the answer names the
     * source project and how to finish the move there.
     */
    @Test
    public void aCopyReadsTheMethodsFromTheModuleOfAnotherProject() throws Exception
    {
        String sourceText = "// Печать накладной.\n&НаСервере\nПроцедура Печать() Экспорт\n\tА = 1;\nКонецПроцедуры\n"; //$NON-NLS-1$
        IFile source = other.module(DOC_FILE, sourceText);
        IFile target = tree.module(DOC_FILE, "Процедура Есть()\nКонецПроцедуры\n"); //$NON-NLS-1$

        String response = write(DOC, Map.of("moduleType", MANAGER, "fromProjectName", OTHER, "fromFqn", DOC, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "fromModuleType", MANAGER, "methodNames", "[\"печать\"]")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertEquals("Процедура Есть()\nКонецПроцедуры\n\n" + sourceText, tree.text(target)); //$NON-NLS-1$
        assertEquals("the source is only read", sourceText, other.text(source)); //$NON-NLS-1$
        assertTrue(response, response.contains("\ncopiedMethods: [\"Печать\"]\n")); //$NON-NLS-1$
        assertTrue(response, response.contains("\nfromFqn: " + DOC + "\nfromModuleType: " + MANAGER //$NON-NLS-1$ //$NON-NLS-2$
            + "\nfromProjectName: " + OTHER + "\n")); //$NON-NLS-1$ //$NON-NLS-2$
        String token = field(response, "fromContentHash"); //$NON-NLS-1$
        assertEquals(com.ditrix.edt.mcp.server.utils.ContentHash.of(sourceText), token);
        assertTrue(response, response.contains("call mode=deleteMethods with fqn=" + DOC + " moduleType=" + MANAGER //$NON-NLS-1$ //$NON-NLS-2$
            + " and projectName=" + OTHER + " with the same methodNames and expectedHash=" + token + ".")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** Without fromProjectName a copy answers without a source project and the move sentence names no project. */
    @Test
    public void aSameProjectCopyAnswersWithoutASourceProject() throws Exception
    {
        tree.module(SOURCE_FILE, "Procedure P()\nEndProcedure\n"); //$NON-NLS-1$
        tree.module(TARGET_FILE, "Procedure Existing()\nEndProcedure\n"); //$NON-NLS-1$
        other.module(SOURCE_FILE, "Procedure Other()\nEndProcedure\n"); //$NON-NLS-1$

        String response = write(TARGET, Map.of("fromFqn", SOURCE, "methodNames", "[\"P\"]")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertFalse(response, response.contains("fromProjectName")); //$NON-NLS-1$
        assertFalse(response, response.contains("projectName=")); //$NON-NLS-1$
        assertTrue(response, response.contains("\nfromFqn: " + SOURCE + "\nfromModuleType: Module\nfromContentHash: ")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(response, response.contains("To finish a move, call mode=deleteMethods with fqn=" + SOURCE //$NON-NLS-1$
            + " moduleType=Module with the same methodNames and expectedHash=")); //$NON-NLS-1$
    }

    /**
     * The refusals of fromProjectName, each before anything is written: without fromFqn, a project that does not
     * exist or is closed, a copy source that is no metadata address, and a source file that resolves outside the
     * SOURCE project through a link.
     */
    @Test
    public void theRefusalsOfACopyFromAnotherProject() throws Exception
    {
        IFile target = tree.module(TARGET_FILE, "Procedure Existing()\nEndProcedure\n"); //$NON-NLS-1$
        IFile linked = other.module(SOURCE_FILE, "Procedure P()\nEndProcedure\n"); //$NON-NLS-1$
        String names = "[\"P\"]"; //$NON-NLS-1$
        assertRefused("fromProjectName names the project fromFqn is read from", //$NON-NLS-1$
            Map.of("fromProjectName", OTHER, "mode", "append", "source", "// x\n")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertRefused("fromProjectName names the project fromFqn is read from", //$NON-NLS-1$
            Map.of("fromProjectName", OTHER, "mode", "deleteModule", "expectedHash", readHash(TARGET))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        for (String blank : List.of("", "  ")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            assertRefused("fromProjectName is empty", //$NON-NLS-1$
                Map.of("fromProjectName", blank, "fromFqn", SOURCE, "methodNames", names)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        assertRefused("Project not found: " + MISSING, //$NON-NLS-1$
            Map.of("fromProjectName", MISSING, "fromFqn", SOURCE, "methodNames", names)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertRefused("Project is closed: " + CLOSED, //$NON-NLS-1$
            Map.of("fromProjectName", CLOSED, "fromFqn", SOURCE, "methodNames", names)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertRefused("is not a metadata object address", Map.of("fromProjectName", OTHER, //$NON-NLS-1$ //$NON-NLS-2$
            "fromFqn", "../../" + PROJECT + "/" + SOURCE_FILE, "methodNames", names)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        when(linked.isLinked(IResource.CHECK_ANCESTORS)).thenReturn(true);
        assertRefused("of project '" + OTHER + "' lies outside the project", Map.of("fromProjectName", OTHER, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "fromFqn", SOURCE, "methodNames", names)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("no refusal touched the target", "Procedure Existing()\nEndProcedure\n", tree.text(target)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * #1400: an interception method moves into the SAME module of another extension - the annotation names a
     * method of the extended module, the same in both. The modules compare by their address; the source file's
     * folder is spelled in another case on disk.
     */
    @Test
    public void anInterceptionCopiesIntoTheSameModuleOfAnotherExtension() throws Exception
    {
        targetIsExtension = true;
        sourceIsExtension = true;
        String spelled = "src/documents/НАКЛАДНАЯ/managermodule.bsl"; //$NON-NLS-1$
        String sourceText = "// Печать.\n&НаСервере\n&После(\"Печать\")\nПроцедура Расш1_Печать()\n\tА = 1;\n" //$NON-NLS-1$
            + "КонецПроцедуры\n\n&Before(\"Post\")\nProcedure ExtA_Post()\nEndProcedure\n"; //$NON-NLS-1$
        IFile source = other.module(spelled, sourceText);
        IFile target = tree.module(DOC_FILE, "Процедура Есть()\nКонецПроцедуры\n"); //$NON-NLS-1$

        String response = write(DOC, Map.of("moduleType", MANAGER, "fromProjectName", OTHER, "fromFqn", DOC, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "fromModuleType", MANAGER, "methodNames", "[\"Расш1_Печать\", \"ExtA_Post\"]")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertTrue(response, response.contains("\ncopiedMethods: [\"Расш1_Печать\", \"ExtA_Post\"]\n")); //$NON-NLS-1$
        assertEquals("Процедура Есть()\nКонецПроцедуры\n\n" + sourceText, tree.text(target)); //$NON-NLS-1$
        assertEquals("the source is only read", sourceText, other.text(source)); //$NON-NLS-1$
    }

    /**
     * Everywhere else an interception method is refused as before #1400, and the refusal says where it can go: a
     * target that is no extension, another module of an extension, and the same project.
     */
    @Test
    public void anInterceptionIsRefusedOutsideTheSameModuleOfAnotherExtension() throws Exception
    {
        String intercepting = "&After(\"Add\")\nProcedure ExtA_Add()\nEndProcedure\n"; //$NON-NLS-1$
        other.module(SOURCE_FILE, intercepting);
        other.module(TARGET_FILE, intercepting);
        tree.module(SOURCE_FILE, intercepting);
        IFile target = tree.module(TARGET_FILE, "Procedure Existing()\nEndProcedure\n"); //$NON-NLS-1$
        String names = "[\"ExtA_Add\"]"; //$NON-NLS-1$
        String where = "copied only into the same module of another extension"; //$NON-NLS-1$

        Map<String, String> sameModule = Map.of("fromProjectName", OTHER, "fromFqn", TARGET, "methodNames", names); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertRefused(where, sameModule);
        assertRefused("here project '" + PROJECT + "' is not a configuration extension", sameModule); //$NON-NLS-1$ //$NON-NLS-2$
        targetIsExtension = true;
        assertRefused("here project '" + OTHER + "' is not a configuration extension", sameModule); //$NON-NLS-1$ //$NON-NLS-2$
        sourceIsExtension = true;
        assertRefused("here '" + TARGET + " Module' is another module than '" + SOURCE + " Module'", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            Map.of("fromProjectName", OTHER, "fromFqn", SOURCE, "methodNames", names)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertRefused("here the copy stays in one project", Map.of("fromFqn", SOURCE, "methodNames", names)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        IProject otherBase = mock(IProject.class);
        when(otherBase.getName()).thenReturn("OtherBase"); //$NON-NLS-1$
        sourceBase = otherBase;
        assertRefused("here '" + OTHER + "' extends 'OtherBase' but '" + PROJECT + "' extends 'Base'", sameModule); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        sourceBase = null;
        assertRefused("here the base configuration of extension '" + OTHER + "' cannot be resolved", sameModule); //$NON-NLS-1$ //$NON-NLS-2$
        sourceBase = base;
        targetBase = null;
        assertRefused("here the base configuration of extension '" + PROJECT + "' cannot be resolved", sameModule); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("no refusal touched the target", "Procedure Existing()\nEndProcedure\n", tree.text(target)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A base method the target already intercepts with the same kind - in either spelling, any case - is refused,
     * naming the existing interceptor; another kind of the same base method is copied. A same-NAMED method is
     * refused as for any copy.
     */
    @Test
    public void aSecondInterceptorOfTheSameKindIsRefusedNamingTheExistingOne() throws Exception
    {
        targetIsExtension = true;
        sourceIsExtension = true;
        other.module(TARGET_FILE, "&После(\"print\")\nПроцедура ExtA_Print()\nКонецПроцедуры\n\n" //$NON-NLS-1$
            + "&Before(\"Print\")\nProcedure ExtA_BeforePrint()\nEndProcedure\n\n" //$NON-NLS-1$
            + "&Around(\"Post\")\nProcedure Other()\nEndProcedure\n"); //$NON-NLS-1$
        String existing = "&AtServer &After(\"Print\")\nProcedure ExtB_Print()\nEndProcedure\n\n" //$NON-NLS-1$
            + "// &Before(\"Print\") was here\nProcedure Other()\nEndProcedure\n"; //$NON-NLS-1$
        IFile target = tree.module(TARGET_FILE, existing);

        String error = refused(write(TARGET, Map.of("fromProjectName", OTHER, "fromFqn", TARGET, //$NON-NLS-1$ //$NON-NLS-2$
            "methodNames", "[\"ExtA_Print\"]"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(error, error.contains("cannot copy 'ExtA_Print' (&After): the target module already intercepts " //$NON-NLS-1$
            + "'print' with &After in method 'ExtB_Print'")); //$NON-NLS-1$
        String sameName = refused(write(TARGET, Map.of("fromProjectName", OTHER, "fromFqn", TARGET, //$NON-NLS-1$ //$NON-NLS-2$
            "methodNames", "[\"Other\"]"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(sameName, sameName.contains("already declares it")); //$NON-NLS-1$
        assertEquals(existing, tree.text(target));

        write(TARGET, Map.of("fromProjectName", OTHER, "fromFqn", TARGET, //$NON-NLS-1$ //$NON-NLS-2$
            "methodNames", "[\"ExtA_BeforePrint\"]")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(tree.text(target), tree.text(target).endsWith("\n\n&Before(\"Print\")\nProcedure ExtA_BeforePrint()\n" //$NON-NLS-1$
            + "EndProcedure\n")); //$NON-NLS-1$
    }

    /**
     * The interceptor check runs again on the text read under the modify rule: an interceptor that appeared in
     * the target after the first read refuses an append, and the concurrent save is kept as it is.
     */
    @Test
    public void anInterceptorThatAppearedBeforeTheLockedWriteRefusesTheCopy() throws Exception
    {
        targetIsExtension = true;
        sourceIsExtension = true;
        other.module(TARGET_FILE, "&После(\"Print\")\nПроцедура ExtA_Print()\nКонецПроцедуры\n"); //$NON-NLS-1$
        IFile target = tree.module(TARGET_FILE, "Procedure Existing()\nEndProcedure\n"); //$NON-NLS-1$
        String theirs = "Procedure Existing()\nEndProcedure\n\n&After(\"print\")\nProcedure ExtB_Print()\nEndProcedure\n"; //$NON-NLS-1$
        beforeLockedWrite = () -> tree.contents.get(target).set(theirs.getBytes(StandardCharsets.UTF_8));
        String error = refused(write(TARGET, Map.of("fromProjectName", OTHER, "fromFqn", TARGET, //$NON-NLS-1$ //$NON-NLS-2$
            "methodNames", "[\"ExtA_Print\"]"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(error, error.contains("already intercepts 'Print' with &After in method 'ExtB_Print'")); //$NON-NLS-1$
        assertEquals(theirs, tree.text(target));
    }

    // ==================== delete and the move ====================

    /**
     * The move: copy, then delete from the source with expectedHash=fromContentHash. The deletion removes the
     * method with its preamble, collapses the seam, keeps the source's CRLF and BOM, and warns that the method
     * is still called there.
     */
    @Test
    public void aMoveIsACopyAndADeletionBoundByTheSourceToken() throws Exception
    {
        IFile source = tree.module(SOURCE_FILE, BOM + "// Adds.\r\nFunction Add(A, B) Export\r\n\tReturn A + B;\r\n" //$NON-NLS-1$
            + "EndFunction\r\n\r\nProcedure Test() Export\r\n\tResult = Add(1, 2);\r\nEndProcedure\r\n"); //$NON-NLS-1$
        tree.module(TARGET_FILE, "Procedure Existing()\nEndProcedure\n"); //$NON-NLS-1$
        String copied = write(TARGET, Map.of("fromFqn", SOURCE, "methodNames", "[\"Add\"]")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String token = field(copied, "fromContentHash"); //$NON-NLS-1$

        String deleted = write(SOURCE, Map.of("mode", "deleteMethods", "methodNames", "[\"Add\"]", "expectedHash", token)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$

        assertEquals(BOM + "Procedure Test() Export\r\n\tResult = Add(1, 2);\r\nEndProcedure\r\n", tree.text(source)); //$NON-NLS-1$
        assertTrue(deleted, deleted.contains("\ndeletedMethods: [\"Add\"]\n")); //$NON-NLS-1$
        assertTrue(deleted, deleted.contains("still called")); //$NON-NLS-1$
        assertTrue(deleted, deleted.contains("Add (line 2)")); //$NON-NLS-1$
        assertTrue(deleted, deleted.contains("text check")); //$NON-NLS-1$
        assertEquals(readHash(SOURCE), field(deleted, "contentHash")); //$NON-NLS-1$
    }

    /** Once the source changes after the copy, the deletion carrying the copy's token is refused. */
    @Test
    public void theDeletionIsRefusedOnceTheSourceChangedAfterTheCopy() throws Exception
    {
        IFile source = tree.module(SOURCE_FILE, "Procedure P()\nEndProcedure\n"); //$NON-NLS-1$
        tree.module(TARGET_FILE, "Procedure Existing()\nEndProcedure\n"); //$NON-NLS-1$
        String token = field(write(TARGET, Map.of("fromFqn", SOURCE, "methodNames", "[\"P\"]")), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "fromContentHash"); //$NON-NLS-1$
        String changed = "Procedure P()\n\tX = 1;\nEndProcedure\n"; //$NON-NLS-1$
        tree.contents.get(source).set(changed.getBytes(StandardCharsets.UTF_8));
        String error = refused(write(SOURCE, Map.of("mode", "deleteMethods", "methodNames", "[\"P\"]", "expectedHash", token))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertTrue(error, error.contains("expectedHash does not match")); //$NON-NLS-1$
        assertEquals(changed, tree.text(source));
    }

    /** A deleted method no one calls answers without a warning; a missing name deletes nothing. */
    @Test
    public void aDeletionWithoutRemainingCallsHasNoWarningAndAMissingNameDeletesNothing() throws Exception
    {
        IFile module = tree.module(SOURCE_FILE, "Procedure A()\nEndProcedure\n\nProcedure B()\nEndProcedure\n"); //$NON-NLS-1$
        String error = refused(write(SOURCE, Map.of("mode", "deleteMethods", "methodNames", "[\"A\", \"Z\"]", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "expectedHash", readHash(SOURCE)))); //$NON-NLS-1$
        assertTrue(error, error.contains("'Z' not found")); //$NON-NLS-1$
        assertEquals("Procedure A()\nEndProcedure\n\nProcedure B()\nEndProcedure\n", tree.text(module)); //$NON-NLS-1$
        String response = write(SOURCE, Map.of("mode", "deleteMethods", "methodNames", "[\"A\"]", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "expectedHash", readHash(SOURCE))); //$NON-NLS-1$
        assertFalse(response, response.contains("warning")); //$NON-NLS-1$
        assertEquals("Procedure B()\nEndProcedure\n", tree.text(module)); //$NON-NLS-1$
    }

    /** The replaceMethod kind refusal names the mode that really deletes a method. */
    @Test
    public void theKindChangeRefusalNamesDeleteMethods()
    {
        WriteModuleSourceTool.MethodEditResult result = WriteModuleSourceTool.applyMethodTargetedEdit(
            List.of("Function F()", "EndFunction"), "replaceMethod", "F", "Procedure F()\nEndProcedure\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertNotNull(result.error);
        assertTrue(result.error, result.error.contains("mode=deleteMethods")); //$NON-NLS-1$
        assertFalse(result.error, result.error.contains("delete plus insert")); //$NON-NLS-1$
    }

    private void assertRefused(String fragment, Map<String, String> extra)
    {
        String error = refused(write(TARGET, extra));
        assertTrue(fragment + " expected in: " + error, error.contains(fragment)); //$NON-NLS-1$
    }

    private static String refused(String response)
    {
        assertTrue("expected a refusal: " + response, response.startsWith("{")); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject error = JsonParser.parseString(response).getAsJsonObject();
        assertFalse(response, error.get("success").getAsBoolean()); //$NON-NLS-1$
        return error.get("error").getAsString(); //$NON-NLS-1$
    }

    /** A write addressed by {@code fqn}; a multi-module owner passes moduleType in {@code extra}. */
    private String write(String fqn, Map<String, String> extra)
    {
        Map<String, String> params = new HashMap<>(extra);
        params.put("projectName", PROJECT); //$NON-NLS-1$
        params.put("fqn", fqn); //$NON-NLS-1$
        return new WriteModuleSourceTool().execute(params);
    }

    private String readHash(String fqn)
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", PROJECT); //$NON-NLS-1$
        params.put("fqn", fqn); //$NON-NLS-1$
        return field(new ReadModuleSourceTool().execute(params), "contentHash"); //$NON-NLS-1$
    }

    /** The configuration both projects share: the two common modules and the document the copies address. */
    private static Configuration configuration(String name)
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        config.setName(name);
        for (String module : List.of("Calc", "Target")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            CommonModule common = MdClassFactory.eINSTANCE.createCommonModule();
            common.setName(module);
            config.getCommonModules().add(common);
        }
        Document document = MdClassFactory.eINSTANCE.createDocument();
        document.setName("Накладная"); //$NON-NLS-1$
        config.getDocuments().add(document);
        return config;
    }

    private static String field(String response, String key)
    {
        assertFalse("expected a success response: " + response, response.startsWith("{")); //$NON-NLS-1$ //$NON-NLS-2$
        Matcher matcher = Pattern.compile("\n" + key + ": \"?([0-9a-f]{16})\"?\n").matcher(response); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the response must carry " + key + ": " + response, matcher.find()); //$NON-NLS-1$ //$NON-NLS-2$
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

        final String name;

        Tree(IWorkspace workspace, String name) throws Exception
        {
            this.workspace = workspace;
            this.name = name;
            when(project.getName()).thenReturn(name);
            when(project.getFullPath()).thenReturn(new Path("/" + name)); //$NON-NLS-1$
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
            when(folder.getFullPath()).thenReturn(new Path("/" + name).append(relative)); //$NON-NLS-1$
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
            when(file.getFullPath()).thenReturn(new Path("/" + name).append(relative)); //$NON-NLS-1$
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
