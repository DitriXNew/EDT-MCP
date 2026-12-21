/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceRuleFactory;
import org.eclipse.core.resources.IResourceStatus;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.MultiStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.core.runtime.jobs.MultiRule;
import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.impl.WriteModuleSourceTool.Landed;
import com.ditrix.edt.mcp.server.tools.impl.WriteModuleSourceTool.WritePlan;
import com.ditrix.edt.mcp.server.utils.ContentHash;
import com.ditrix.edt.mcp.server.utils.ModuleRollback;
import com.ditrix.edt.mcp.server.utils.RejectLevel;
import com.ditrix.edt.mcp.server.utils.ResourceFakes;
import com.ditrix.edt.mcp.server.utils.ResourceFakes.DiskFile;
import com.ditrix.edt.mcp.server.utils.ResourceFakes.DiskFolder;
import com.ditrix.edt.mcp.server.utils.ResourceFakes.DiskWorkspace;
import com.ditrix.edt.mcp.server.utils.WriteStartGate;

/**
 * Tests the platform calls of a guarded {@code write_module_source} (issue #1067, {@code rejectOnNewMarkers}) over
 * fake resources: nothing is forced when guarded, only the folders this call created are recorded for the
 * rollback, the platform's refusal of a stale module is told apart, and an explicit empty level is not "not sent".
 * <p>
 * The last two sections run the WHOLE write - {@code writeExisting} and {@code writeNew}, the methods the tool
 * itself calls - over a workspace with the platform's own refusals, and check the order of its steps: a step that
 * is dropped or moved fails a test here, not only a helper that answers wrongly.
 */
public class WriteModuleSourceGuardedWriteTest
{
    private static final byte[] BYTES = { 1, 2, 3 };

    /** A gate that never expires: these tests are about the write, not its wait. */
    private static final WriteStartGate OPEN = WriteStartGate.of(() -> false, () -> true, 1L);

    private static CoreException failure(int code)
    {
        return new CoreException(new Status(IStatus.ERROR, "test", code, "refused", null)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> RuntimeException sneaky(Throwable t) throws T
    {
        throw (T) t;
    }

    private static IContainer project()
    {
        return ResourceFakes.script().as(IProject.class);
    }

    /** A folder that exists from the start, or comes into being when created. */
    private static final class FolderFake
    {
        final List<String> events;
        final String name;
        boolean exists;
        CoreException createFailure;
        /** Whether somebody else creates the folder just as this call tries to. */
        boolean raceOnCreate;
        IContainer parent;
        IFolder folder;

        FolderFake(String name, boolean exists, List<String> events)
        {
            this.name = name;
            this.exists = exists;
            this.events = events;
        }

        IFolder build()
        {
            folder = ResourceFakes.script()
                .on("exists", args -> Boolean.valueOf(exists)) //$NON-NLS-1$
                .on("getParent", args -> parent) //$NON-NLS-1$
                .on("create", args -> { //$NON-NLS-1$
                    if (raceOnCreate)
                    {
                        exists = true;
                        throw sneaky(failure(IResourceStatus.RESOURCE_EXISTS));
                    }
                    if (createFailure != null)
                    {
                        throw sneaky(createFailure);
                    }
                    exists = true;
                    events.add("create " + name); //$NON-NLS-1$
                    return null;
                })
                .as(IFolder.class);
            return folder;
        }
    }

    private static final class FileFake
    {
        final List<String> events;
        final AtomicInteger setContentsFlags = new AtomicInteger(-1);
        final AtomicInteger createForce = new AtomicInteger(-1);
        IContainer parent;

        FileFake(List<String> events)
        {
            this.events = events;
        }

        IFile build()
        {
            return ResourceFakes.script()
                .on("getParent", args -> parent) //$NON-NLS-1$
                .on("setContents", args -> { //$NON-NLS-1$
                    setContentsFlags.set(((Integer) args[1]).intValue());
                    return null;
                })
                .on("create", args -> { //$NON-NLS-1$
                    createForce.set(((Boolean) args[1]).booleanValue() ? 1 : 0);
                    events.add("create file"); //$NON-NLS-1$
                    return null;
                })
                .as(IFile.class);
        }
    }

    // === the flags of the write ===

    @Test
    public void aGuardedWriteDoesNotForceAndAnUnguardedOneStillDoes()
    {
        assertEquals(IResource.KEEP_HISTORY, WriteModuleSourceTool.setContentsFlags(true));
        assertEquals(IResource.FORCE | IResource.KEEP_HISTORY, WriteModuleSourceTool.setContentsFlags(false));
    }

    @Test
    public void theFlagsReachSetContentsAndCreate() throws Exception
    {
        FileFake guarded = new FileFake(new ArrayList<>());
        WriteModuleSourceTool.writeBytes(guarded.build(), BYTES, true, true, null);
        assertEquals(IResource.KEEP_HISTORY, guarded.setContentsFlags.get());

        FileFake unguarded = new FileFake(new ArrayList<>());
        WriteModuleSourceTool.writeBytes(unguarded.build(), BYTES, true, false, null);
        assertEquals(IResource.FORCE | IResource.KEEP_HISTORY, unguarded.setContentsFlags.get());

        FolderFake dir = new FolderFake("dir", true, new ArrayList<>()); //$NON-NLS-1$
        FileFake newGuarded = new FileFake(new ArrayList<>());
        newGuarded.parent = dir.build();
        WriteModuleSourceTool.writeBytes(newGuarded.build(), BYTES, false, true, new ArrayList<IFolder>());
        assertEquals(0, newGuarded.createForce.get());

        FileFake newUnguarded = new FileFake(new ArrayList<>());
        newUnguarded.parent = dir.folder;
        WriteModuleSourceTool.writeBytes(newUnguarded.build(), BYTES, false, false, null);
        // #1430: a creation is never forced, so a file already on disk is not overwritten.
        assertEquals(0, newUnguarded.createForce.get());
    }

    // === the refusal of a stale module ===

    @Test
    public void thePlatformRefusalOfAStaleModuleIsToldApart()
    {
        assertTrue(WriteModuleSourceTool.isStaleModuleRefusal(failure(IResourceStatus.OUT_OF_SYNC_LOCAL)));
        assertTrue(WriteModuleSourceTool.isStaleModuleRefusal(failure(IResourceStatus.EXISTS_LOCAL)));
        assertTrue(WriteModuleSourceTool.isStaleModuleRefusal(failure(IResourceStatus.RESOURCE_EXISTS)));
        assertTrue(WriteModuleSourceTool.isStaleModuleRefusal(failure(IResourceStatus.RESOURCE_NOT_FOUND)));
        MultiStatus wrapped = new MultiStatus("test", IStatus.ERROR, "wrapped", null); //$NON-NLS-1$ //$NON-NLS-2$
        wrapped.add(new Status(IStatus.ERROR, "test", IResourceStatus.OUT_OF_SYNC_LOCAL, "child", null)); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(WriteModuleSourceTool.isStaleModuleRefusal(new CoreException(wrapped)));
        assertFalse(WriteModuleSourceTool.isStaleModuleRefusal(failure(IResourceStatus.FAILED_WRITE_LOCAL)));
        assertFalse(WriteModuleSourceTool.isStaleModuleRefusal(new IllegalStateException("x"))); //$NON-NLS-1$
    }

    @Test
    public void theStaleAnswerIsAnActionableErrorOfAWriteThatNeverHappened()
    {
        String answer = WriteModuleSourceTool.staleModuleError();
        assertTrue(answer, answer.contains("Nothing was written")); //$NON-NLS-1$
        assertTrue(answer, answer.contains("read_module_source")); //$NON-NLS-1$
        assertFalse(answer, answer.contains("mutationCommitted")); //$NON-NLS-1$
    }

    // === the folders this call created ===

    @Test
    public void aFolderCreatedByAnotherSaveInBetweenIsNotRecorded() throws Exception
    {
        List<String> events = new ArrayList<>();
        // The upper folder exists by the time this call looks (somebody created it), the lower one does not.
        FolderFake upper = new FolderFake("upper", true, events); //$NON-NLS-1$
        FolderFake lower = new FolderFake("lower", false, events); //$NON-NLS-1$
        upper.parent = project();
        upper.build();
        lower.parent = upper.folder;
        FileFake file = new FileFake(events);
        file.parent = lower.build();
        List<IFolder> created = new ArrayList<>();
        WriteModuleSourceTool.writeBytes(file.build(), BYTES, false, true, created);
        assertEquals(Arrays.asList(lower.folder), created);
        assertEquals(Arrays.asList("create lower", "create file"), events); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void everyFolderThisCallMakesIsRecordedDeepestFirst() throws Exception
    {
        List<String> events = new ArrayList<>();
        FolderFake top = new FolderFake("top", false, events); //$NON-NLS-1$
        FolderFake middle = new FolderFake("middle", false, events); //$NON-NLS-1$
        FolderFake bottom = new FolderFake("bottom", false, events); //$NON-NLS-1$
        top.parent = project();
        top.build();
        middle.parent = top.folder;
        middle.build();
        bottom.parent = middle.folder;
        FileFake file = new FileFake(events);
        file.parent = bottom.build();
        List<IFolder> created = new ArrayList<>();
        WriteModuleSourceTool.writeBytes(file.build(), BYTES, false, true, created);
        assertEquals(Arrays.asList("create top", "create middle", "create bottom", "create file"), events); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals(Arrays.asList(bottom.folder, middle.folder, top.folder), created);
    }

    @Test
    public void aFolderThatAnotherSaveCreatesWhileThisCallCreatesItIsNotRecorded() throws Exception
    {
        List<String> events = new ArrayList<>();
        FolderFake raced = new FolderFake("raced", false, events); //$NON-NLS-1$
        raced.parent = project();
        raced.raceOnCreate = true;
        FileFake file = new FileFake(events);
        file.parent = raced.build();
        List<IFolder> created = new ArrayList<>();
        WriteModuleSourceTool.writeBytes(file.build(), BYTES, false, true, created);
        assertTrue(created.isEmpty());
        assertEquals(Arrays.asList("create file"), events); //$NON-NLS-1$
    }

    @Test
    public void anUnguardedWriteStillFailsWhenTheFolderCannotBeCreated() throws Exception
    {
        FolderFake raced = new FolderFake("raced", false, new ArrayList<>()); //$NON-NLS-1$
        raced.parent = project();
        raced.raceOnCreate = true;
        FileFake file = new FileFake(new ArrayList<>());
        file.parent = raced.build();
        try
        {
            WriteModuleSourceTool.writeBytes(file.build(), BYTES, false, false, null);
            fail("the unguarded path is as before: the failure of the creation is not swallowed"); //$NON-NLS-1$
        }
        catch (CoreException expected)
        {
            assertEquals(IResourceStatus.RESOURCE_EXISTS, expected.getStatus().getCode());
        }
    }

    @Test
    public void aFolderThatFailsToBeCreatedForAnotherReasonStopsTheWrite() throws Exception
    {
        FolderFake broken = new FolderFake("broken", false, new ArrayList<>()); //$NON-NLS-1$
        broken.parent = project();
        broken.createFailure = failure(IResourceStatus.FAILED_WRITE_LOCAL);
        FileFake file = new FileFake(new ArrayList<>());
        file.parent = broken.build();
        List<IFolder> created = new ArrayList<>();
        try
        {
            WriteModuleSourceTool.writeBytes(file.build(), BYTES, false, true, created);
            fail("a folder that cannot be created stops the write"); //$NON-NLS-1$
        }
        catch (CoreException expected)
        {
            assertTrue(created.isEmpty());
        }
    }

    @Test
    public void onlyEmptyFoldersThisCallMadeAreRemovedWhenTheFileWasNotCreated()
    {
        Map<String, Boolean> deleted = new HashMap<>();
        IFolder empty = ResourceFakes.script()
            .on("exists", args -> Boolean.TRUE) //$NON-NLS-1$
            .on("members", args -> new IResource[0]) //$NON-NLS-1$
            .on("delete", args -> { //$NON-NLS-1$
                deleted.put("empty", Boolean.TRUE); //$NON-NLS-1$
                assertEquals(Integer.valueOf(IResource.KEEP_HISTORY), args[0]);
                return null;
            }).as(IFolder.class);
        IFolder filled = ResourceFakes.script()
            .on("exists", args -> Boolean.TRUE) //$NON-NLS-1$
            .on("members", args -> new IResource[] { ResourceFakes.script().as(IFile.class) }) //$NON-NLS-1$
            .as(IFolder.class);
        WriteModuleSourceTool.removeEmptyFolders(Arrays.asList(empty, filled));
        assertEquals(Boolean.TRUE, deleted.get("empty")); //$NON-NLS-1$
        assertEquals(1, deleted.size());
    }

    // === rejectOnNewMarkers sent empty ===

    @Test
    public void anExplicitEmptyLevelIsSuppliedAndRefusedBeforeAnythingIsWritten()
    {
        Map<String, String> params = new HashMap<>();
        params.put("rejectOnNewMarkers", ""); //$NON-NLS-1$ //$NON-NLS-2$
        String supplied = WriteModuleSourceTool.suppliedRejectLevel(params);
        assertEquals("", supplied); //$NON-NLS-1$
        AtomicInteger preferencesRead = new AtomicInteger();
        WriteModuleSourceTool.RejectSetting setting = WriteModuleSourceTool.resolveRejectSetting(supplied, true,
            false, () -> {
                preferencesRead.incrementAndGet();
                return RejectLevel.ERRORS;
            });
        assertEquals(0, preferencesRead.get());
        assertTrue(setting.error, setting.error.contains("invalid rejectOnNewMarkers ''")); //$NON-NLS-1$
        for (String wire : RejectLevel.wires())
        {
            assertTrue(setting.error, setting.error.contains(wire));
        }
        assertTrue(setting.error, setting.error.contains("Nothing was written")); //$NON-NLS-1$
    }

    @Test
    public void aLevelThatWasNotSentIsStillNull()
    {
        assertNull(WriteModuleSourceTool.suppliedRejectLevel(new HashMap<String, String>()));
        Map<String, String> params = new HashMap<>();
        params.put("rejectOnNewMarkers", "errors"); //$NON-NLS-1$ //$NON-NLS-2$
        assertSame("errors", WriteModuleSourceTool.suppliedRejectLevel(params)); //$NON-NLS-1$
    }

    @Test
    public void testAGuardedWriteAlsoHoldsTheRefreshRuleOfTheModule()
    {
        IFile file = org.mockito.Mockito.mock(IFile.class);
        IResourceRuleFactory rules = org.mockito.Mockito.mock(IResourceRuleFactory.class);
        ISchedulingRule modify = org.mockito.Mockito.mock(ISchedulingRule.class);
        ISchedulingRule refresh = org.mockito.Mockito.mock(ISchedulingRule.class);
        org.mockito.Mockito.when(rules.modifyRule(file)).thenReturn(modify);
        org.mockito.Mockito.when(rules.refreshRule(file)).thenReturn(refresh);

        assertSame("a write without a check keeps the modify rule alone", modify, //$NON-NLS-1$
            WriteModuleSourceTool.guardedWriteRule(rules, file, false));
        ISchedulingRule guarded = WriteModuleSourceTool.guardedWriteRule(rules, file, true);
        assertTrue("a guarded write combines the modify and the refresh rule", guarded instanceof MultiRule); //$NON-NLS-1$
        assertEquals(Arrays.asList(modify, refresh), Arrays.asList(((MultiRule)guarded).getChildren()));
    }

    // === the whole write of an existing module: its steps, in order ===

    private static final String MODULE = "Module.bsl"; //$NON-NLS-1$
    private static final String SYNC = MODULE + ".isSynchronized"; //$NON-NLS-1$
    private static final String REFRESH = MODULE + ".refreshLocal"; //$NON-NLS-1$
    private static final String PLAN = "plan"; //$NON-NLS-1$
    /** The workspace operation the write runs in, begun and ended. */
    private static final String RUN = "run"; //$NON-NLS-1$
    private static final String RAN = "ran"; //$NON-NLS-1$
    /** The raw bytes a rollback would restore, read without force. */
    private static final String READ_BEFORE = MODULE + ".getContents(false)"; //$NON-NLS-1$
    private static final String BASELINE = "confirmBaseline"; //$NON-NLS-1$
    private static final String WRITE_NO_FORCE = MODULE + ".setContents:" + IResource.KEEP_HISTORY; //$NON-NLS-1$
    private static final String WRITE_FORCED = MODULE + ".setContents:" + (IResource.FORCE | IResource.KEEP_HISTORY); //$NON-NLS-1$
    private static final String CREATE_NO_FORCE = MODULE + ".create:force=false"; //$NON-NLS-1$
    private static final String CRLF = "\r\n"; //$NON-NLS-1$

    private static final List<String> NEW_LINES =
        Arrays.asList("Procedure A()", "EndProcedure", "Procedure B()", "EndProcedure"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    /** What the module holds before the write: a BOM, CRLF, no line break at the end. */
    private static final byte[] BEFORE = bom("Procedure A()\r\nEndProcedure"); //$NON-NLS-1$
    /** What a write of {@link #NEW_LINES} into that module leaves, byte for byte. */
    private static final byte[] WRITTEN = WriteModuleSourceTool.moduleBytes(NEW_LINES, true, CRLF);

    private static byte[] bom(String text)
    {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        byte[] all = new byte[3 + body.length];
        all[0] = (byte) 0xEF;
        all[1] = (byte) 0xBB;
        all[2] = (byte) 0xBF;
        System.arraycopy(body, 0, all, 3, body.length);
        return all;
    }

    /** The {@code contentHash} of a module with a BOM, as {@code read_module_source} reports it. */
    private static String hashOf(byte[] withBom)
    {
        return ContentHash.of(new String(withBom, 3, withBom.length - 3, StandardCharsets.UTF_8));
    }

    /** What the tool's own catch reads when a write throws. */
    private static final class Facts
    {
        final AtomicBoolean entered = new AtomicBoolean();
        final AtomicBoolean committed = new AtomicBoolean();
        final AtomicReference<String> hash = new AtomicReference<>();
    }

    /** A plan of {@link #NEW_LINES} built from the text the module holds when it is planned, like planWrite's. */
    private static Callable<WritePlan> planner(DiskWorkspace workspace, DiskFile module)
    {
        return () -> {
            workspace.journal.add(PLAN);
            return new WritePlan(null, NEW_LINES, true, CRLF, 2, null, null).withReadHash(hashOf(module.disk));
        };
    }

    private static Landed writeExisting(DiskWorkspace workspace, DiskFile module, boolean guarded,
        Callable<WritePlan> planner, Facts facts) throws Exception
    {
        return WriteModuleSourceTool.writeExisting(module.file(), guarded, planner,
            () -> workspace.journal.add(BASELINE), OPEN,
            new WriteModuleSourceTool.WriteProgress(facts.entered, facts.committed, facts.hash));
    }

    @Test
    public void aGuardedWriteRefreshesAnOutOfSyncModuleThenPlansThenWritesWithoutForce() throws Exception
    {
        // Codex 4759815846: the refresh itself, and where it stands. Something saved the module outside the
        // resource API; the platform refuses a read or a write of it without force until the workspace has seen it.
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFile module = new DiskFile(workspace, MODULE, BEFORE.clone());
        byte[] theirs = bom("Procedure Theirs()\r\nEndProcedure\r\n"); //$NON-NLS-1$
        module.savedOutside(theirs);
        Facts facts = new Facts();

        Landed landed = writeExisting(workspace, module, true, planner(workspace, module), facts);

        assertNull(landed.plan.error);
        // One operation under the modify and the refresh rule; inside it: the sync check, the refresh, THEN the
        // plan, the bytes a rollback restores, the baseline, and the write without force.
        assertEquals(Arrays.asList(workspace.rule("modify", module.file()), workspace.rule("refresh", module.file())), //$NON-NLS-1$ //$NON-NLS-2$
            workspace.ranUnderRules());
        assertEquals(IWorkspace.AVOID_UPDATE, workspace.ranWithFlags);
        assertEquals(Arrays.asList("run", SYNC, REFRESH, PLAN, READ_BEFORE, BASELINE, WRITE_NO_FORCE, "ran"), //$NON-NLS-1$ //$NON-NLS-2$
            workspace.journal);
        assertArrayEquals(WRITTEN, module.disk);
        assertTrue(facts.entered.get());
        assertTrue(facts.committed.get());
        assertEquals(hashOf(WRITTEN), facts.hash.get());
        // The rollback is offered, and it restores what the disk held - the save from outside, not an older text.
        assertNotNull(landed.rollback);
        assertFalse(landed.rollback.isNewFile());
        assertEquals(hashOf(theirs), landed.rollback.beforeHash());
    }

    @Test
    public void aGuardedWriteOfAModuleInSyncDoesNotRefreshIt() throws Exception
    {
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFile module = new DiskFile(workspace, MODULE, BEFORE.clone());
        Facts facts = new Facts();
        Landed landed = writeExisting(workspace, module, true, planner(workspace, module), facts);
        assertNull(landed.plan.error);
        assertEquals(Arrays.asList("run", SYNC, PLAN, READ_BEFORE, BASELINE, WRITE_NO_FORCE, "ran"), workspace.journal); //$NON-NLS-1$ //$NON-NLS-2$
        assertArrayEquals(WRITTEN, module.disk);
        assertNotNull(landed.rollback);
    }

    @Test
    public void anUnguardedWriteOfAnExistingModuleIsAsEver() throws Exception
    {
        // Level none: the modify rule alone, no sync check, no refresh, no bytes read for a rollback, and FORCE -
        // even over a module that is out of sync.
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFile module = new DiskFile(workspace, MODULE, BEFORE.clone());
        module.savedOutside(bom("Procedure Theirs()\r\nEndProcedure\r\n")); //$NON-NLS-1$
        Facts facts = new Facts();
        Landed landed = writeExisting(workspace, module, false, planner(workspace, module), facts);
        assertNull(landed.plan.error);
        assertEquals(Collections.singletonList(workspace.rule("modify", module.file())), workspace.ranUnderRules()); //$NON-NLS-1$
        assertEquals(Arrays.asList("run", PLAN, BASELINE, WRITE_FORCED, "ran"), workspace.journal); //$NON-NLS-1$ //$NON-NLS-2$
        assertArrayEquals(WRITTEN, module.disk);
        assertNull(landed.rollback);
        assertTrue(facts.committed.get());

        // And a refusal of the platform is the failure it always was, not the answer of a guarded write.
        DiskFile vanished = new DiskFile(workspace, MODULE, BEFORE.clone());
        vanished.failure = ResourceFakes.refusal(IResourceStatus.RESOURCE_NOT_FOUND);
        Facts failed = new Facts();
        try
        {
            writeExisting(workspace, vanished, false, planner(workspace, vanished), failed);
            fail("the failure of an unguarded write is not turned into an answer"); //$NON-NLS-1$
        }
        catch (CoreException expected)
        {
            assertEquals(IResourceStatus.RESOURCE_NOT_FOUND, expected.getStatus().getCode());
        }
        assertTrue(failed.entered.get());
        assertFalse(failed.committed.get());
    }

    @Test
    public void aSaveLandingAfterThePlanIsNotOverwrittenByAGuardedWrite() throws Exception
    {
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFile module = new DiskFile(workspace, MODULE, BEFORE.clone());
        byte[] theirs = bom("Procedure Theirs()\r\nEndProcedure\r\n"); //$NON-NLS-1$
        Callable<WritePlan> planned = planner(workspace, module);
        Facts facts = new Facts();
        Landed landed = writeExisting(workspace, module, true, () -> {
            WritePlan plan = planned.call();
            // The save from outside lands right after the plan read the module.
            module.savedOutside(theirs);
            return plan;
        }, facts);
        assertTrue(landed.plan.error, landed.plan.error.contains("Nothing was written")); //$NON-NLS-1$
        assertTrue(landed.plan.error, landed.plan.error.contains("read_module_source")); //$NON-NLS-1$
        assertEquals(WriteModuleSourceTool.staleModuleError(), landed.plan.error);
        assertArrayEquals(theirs, module.disk);
        assertNull(landed.rollback);
        assertFalse(facts.committed.get());
        assertNull(facts.hash.get());
        assertEquals(Arrays.asList("run", SYNC, PLAN, READ_BEFORE, BASELINE, WRITE_NO_FORCE, "ran"), workspace.journal); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aPlanRefusedUnderTheRuleEndsTheWriteBeforeAnythingIsTouched() throws Exception
    {
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFile module = new DiskFile(workspace, MODULE, BEFORE.clone());
        Facts facts = new Facts();
        Landed landed = writeExisting(workspace, module, true, () -> {
            workspace.journal.add(PLAN);
            return WritePlan.refused("refused by the plan"); //$NON-NLS-1$
        }, facts);
        assertEquals("refused by the plan", landed.plan.error); //$NON-NLS-1$
        assertNull(landed.rollback);
        assertEquals(Arrays.asList("run", SYNC, PLAN, "ran"), workspace.journal); //$NON-NLS-1$ //$NON-NLS-2$
        assertArrayEquals(BEFORE, module.disk);
        assertFalse(facts.entered.get());
    }

    @Test
    public void bytesThatAreNotThePlannedTextAreWrittenOverButOfferNoRollback() throws Exception
    {
        // The plan read another text than the raw read finds (a save from outside between the two): the bytes are
        // not what the plan was built from, so they are never restored - the check stays undecided.
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFile module = new DiskFile(workspace, MODULE, BEFORE.clone());
        Facts facts = new Facts();
        Landed landed = writeExisting(workspace, module, true, () -> {
            workspace.journal.add(PLAN);
            return new WritePlan(null, NEW_LINES, true, CRLF, 2, null, null).withReadHash(ContentHash.of("another text")); //$NON-NLS-1$
        }, facts);
        assertNull(landed.plan.error);
        assertArrayEquals(WRITTEN, module.disk);
        assertNull(landed.rollback);
        assertTrue(facts.committed.get());
    }

    @Test
    public void theSnapshotOfAGuardedWriteRollsItBackByteForByte() throws Exception
    {
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFile module = new DiskFile(workspace, MODULE, BEFORE.clone());
        Landed landed = writeExisting(workspace, module, true, planner(workspace, module), new Facts());
        assertArrayEquals(WRITTEN, module.disk);

        ModuleRollback.Outcome outcome = ModuleRollback.restore(landed.rollback,
            ModuleRollback.platform(module.file(), Collections.<IFolder> emptyList()));
        assertEquals(ModuleRollback.Kind.DONE, outcome.kind());
        assertArrayEquals(BEFORE, module.disk);
    }

    @Test
    public void theSnapshotOfAGuardedWriteKeepsALaterSaveOfTheSameTextInOtherBytes() throws Exception
    {
        // Codex 4759815828, through the write that makes the snapshot: the identity is the bytes this very write
        // handed to the workspace. A save of the same text with LF for CRLF has the same contentHash and is kept.
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFile module = new DiskFile(workspace, MODULE, BEFORE.clone());
        Landed landed = writeExisting(workspace, module, true, planner(workspace, module), new Facts());
        byte[] theirs = WriteModuleSourceTool.moduleBytes(NEW_LINES, true, "\n"); //$NON-NLS-1$
        assertEquals(hashOf(WRITTEN), hashOf(theirs));
        module.savedOutside(theirs);

        ModuleRollback.Outcome outcome = ModuleRollback.restore(landed.rollback,
            ModuleRollback.platform(module.file(), Collections.<IFolder> emptyList()));
        assertEquals(ModuleRollback.Kind.REFUSED, outcome.kind());
        assertSame(ModuleRollback.Reason.MODULE_CHANGED, outcome.reason());
        assertArrayEquals(theirs, module.disk);
    }

    // === the whole creation of a new module: its folders, and what is undone when it does not come about ===

    private static WritePlan newModulePlan()
    {
        return new WritePlan(null, NEW_LINES, true, "\n", 0, null, null); //$NON-NLS-1$
    }

    private static Landed writeNew(DiskFile module, boolean guarded, List<IFolder> created, Facts facts)
        throws Exception
    {
        return WriteModuleSourceTool.writeNew(module.file(), newModulePlan(), guarded, created, OPEN,
            new WriteModuleSourceTool.WriteProgress(facts.entered, facts.committed, facts.hash));
    }

    private static String made(DiskFolder folder)
    {
        return folder.folder().getProjectRelativePath() + ".create"; //$NON-NLS-1$
    }

    private static String removed(DiskFolder folder)
    {
        return folder.folder().getProjectRelativePath() + ".delete:" + IResource.KEEP_HISTORY; //$NON-NLS-1$
    }

    @Test
    public void aFolderMadeBeforeTheNextOneFailsIsRemovedAgain() throws Exception
    {
        // Codex 4759815860: the upper folder is made, the lower one fails. Only the upper one is on record, and it
        // must not stay behind.
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFolder upper = new DiskFolder(workspace, "src/A", false); //$NON-NLS-1$
        DiskFolder lower = new DiskFolder(workspace, "src/A/B", false).in(upper); //$NON-NLS-1$
        lower.createFailure = ResourceFakes.refusal(IResourceStatus.FAILED_WRITE_LOCAL);
        DiskFile module = new DiskFile(workspace, MODULE, null).in(lower);
        List<IFolder> created = new ArrayList<>();
        Facts facts = new Facts();
        try
        {
            writeNew(module, true, created, facts);
            fail("a folder that cannot be created stops the write"); //$NON-NLS-1$
        }
        catch (CoreException expected)
        {
            assertEquals(IResourceStatus.FAILED_WRITE_LOCAL, expected.getStatus().getCode());
        }
        assertEquals(Arrays.asList(RUN, SYNC, made(upper), removed(upper), RAN), workspace.journal);
        assertEquals(Collections.singletonList(upper.folder()), created);
        assertFalse(upper.exists);
        assertFalse(lower.exists);
        assertFalse(module.known);
        assertTrue(facts.entered.get());
        assertFalse(facts.committed.get());
    }

    @Test
    public void theFoldersMadeForAFileThatIsThenNotCreatedAreRemovedDeepestFirst() throws Exception
    {
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFolder upper = new DiskFolder(workspace, "src/A", false); //$NON-NLS-1$
        DiskFolder lower = new DiskFolder(workspace, "src/A/B", false).in(upper); //$NON-NLS-1$
        DiskFile module = new DiskFile(workspace, MODULE, null).in(lower);
        module.failure = ResourceFakes.refusal(IResourceStatus.FAILED_WRITE_LOCAL);
        List<IFolder> created = new ArrayList<>();
        Facts facts = new Facts();
        try
        {
            writeNew(module, true, created, facts);
            fail("a file that cannot be created is a failure of the write"); //$NON-NLS-1$
        }
        catch (CoreException expected)
        {
            assertEquals(IResourceStatus.FAILED_WRITE_LOCAL, expected.getStatus().getCode());
        }
        assertEquals(Arrays.asList(RUN, SYNC, made(upper), made(lower), CREATE_NO_FORCE, removed(lower), removed(upper), RAN),
            workspace.journal);
        assertFalse(upper.exists);
        assertFalse(lower.exists);
        assertFalse(facts.committed.get());
    }

    @Test
    public void aFileThatAppearedMeanwhileIsAStaleRefusalAndTheFoldersMadeForItGo() throws Exception
    {
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFolder folder = new DiskFolder(workspace, "src/A", false); //$NON-NLS-1$
        DiskFile module = new DiskFile(workspace, MODULE, null).in(folder);
        module.failure = ResourceFakes.refusal(IResourceStatus.RESOURCE_EXISTS);
        List<IFolder> created = new ArrayList<>();
        Facts facts = new Facts();
        Landed landed = writeNew(module, true, created, facts);
        assertEquals(WriteModuleSourceTool.staleModuleError(), landed.plan.error);
        assertNull(landed.rollback);
        assertEquals(Arrays.asList(RUN, SYNC, made(folder), CREATE_NO_FORCE, removed(folder), RAN), workspace.journal);
        assertFalse(folder.exists);
        assertFalse(facts.committed.get());
    }

    @Test
    public void onlyTheFoldersThisCallMadeAreRemovedWhenTheFileIsNotCreated() throws Exception
    {
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFolder theirs = new DiskFolder(workspace, "src/A", true); //$NON-NLS-1$
        DiskFolder ours = new DiskFolder(workspace, "src/A/B", false).in(theirs); //$NON-NLS-1$
        DiskFile module = new DiskFile(workspace, MODULE, null).in(ours);
        module.failure = ResourceFakes.refusal(IResourceStatus.FAILED_WRITE_LOCAL);
        List<IFolder> created = new ArrayList<>();
        try
        {
            writeNew(module, true, created, new Facts());
            fail("a file that cannot be created is a failure of the write"); //$NON-NLS-1$
        }
        catch (CoreException expected)
        {
            assertEquals(Collections.singletonList(ours.folder()), created);
        }
        assertEquals(Arrays.asList(RUN, SYNC, made(ours), CREATE_NO_FORCE, removed(ours), RAN), workspace.journal);
        assertTrue("a folder that was there before the call is never removed", theirs.exists); //$NON-NLS-1$
        assertFalse(ours.exists);
    }

    @Test
    public void aFolderThisCallMadeThatSomebodyFilledMeanwhileStays() throws Exception
    {
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFolder folder = new DiskFolder(workspace, "src/A", false); //$NON-NLS-1$
        // Once the folder exists it holds a file of somebody else's.
        DiskFile theirs = new DiskFile(workspace, "Theirs.bsl", BEFORE.clone()).in(folder); //$NON-NLS-1$
        DiskFile module = new DiskFile(workspace, MODULE, null).in(folder);
        module.failure = ResourceFakes.refusal(IResourceStatus.FAILED_WRITE_LOCAL);
        try
        {
            writeNew(module, true, new ArrayList<IFolder>(), new Facts());
            fail("a file that cannot be created is a failure of the write"); //$NON-NLS-1$
        }
        catch (CoreException expected)
        {
            assertEquals(IResourceStatus.FAILED_WRITE_LOCAL, expected.getStatus().getCode());
        }
        assertEquals(Arrays.asList(RUN, SYNC, made(folder), CREATE_NO_FORCE, RAN), workspace.journal);
        assertTrue(folder.exists);
        assertTrue(theirs.known);
    }

    @Test
    public void aGuardedCreationOverAFileThatIsOnlyOnTheDiskIsRefusedBeforeAnythingIsMade() throws Exception
    {
        // A file made outside EDT: the workspace does not know it, and the platform refuses to create over it
        // without force - on every retry. The disk state is taken instead, so the repeated call sees the module.
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFolder folder = new DiskFolder(workspace, "src/A", false); //$NON-NLS-1$
        DiskFile module = new DiskFile(workspace, MODULE, null).in(folder);
        byte[] theirs = bom("Procedure Theirs()\r\nEndProcedure\r\n"); //$NON-NLS-1$
        module.savedOutside(theirs);
        List<IFolder> created = new ArrayList<>();
        Facts facts = new Facts();
        Landed landed = writeNew(module, true, created, facts);
        assertEquals(WriteModuleSourceTool.staleModuleError(), landed.plan.error);
        assertNull(landed.rollback);
        assertEquals(Arrays.asList(RUN, SYNC, REFRESH, RAN), workspace.journal);
        assertArrayEquals(theirs, module.disk);
        assertTrue("the next call sees the module", module.known); //$NON-NLS-1$
        assertTrue(created.isEmpty());
        assertFalse(folder.exists);
        assertFalse(facts.entered.get());
    }

    @Test
    public void anUnguardedCreationChecksTheDiskAndNeverForces() throws Exception
    {
        // Level none: nothing is collected, and a failure leaves the folders it made. Since #1430 a creation is
        // never forced and checks the disk first, whatever the marker setting.
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFolder folder = new DiskFolder(workspace, "src/A", false); //$NON-NLS-1$
        DiskFile module = new DiskFile(workspace, MODULE, null).in(folder);
        List<IFolder> created = new ArrayList<>();
        Facts facts = new Facts();
        Landed landed = writeNew(module, false, created, facts);
        assertNull(landed.plan.error);
        assertNull(landed.rollback);
        assertTrue(created.isEmpty());
        assertEquals(Arrays.asList(RUN, SYNC, made(folder), CREATE_NO_FORCE, RAN), workspace.journal);
        assertArrayEquals(WriteModuleSourceTool.moduleBytes(NEW_LINES, true, "\n"), module.disk); //$NON-NLS-1$
        assertTrue(facts.committed.get());

        DiskWorkspace failing = new DiskWorkspace();
        DiskFolder kept = new DiskFolder(failing, "src/B", false); //$NON-NLS-1$
        DiskFile broken = new DiskFile(failing, MODULE, null).in(kept);
        // A file that appeared meanwhile is a stale module, not an overwrite; unguarded, the folder stays.
        broken.failure = ResourceFakes.refusal(IResourceStatus.RESOURCE_EXISTS);
        Landed refused = writeNew(broken, false, created, new Facts());
        assertEquals(WriteModuleSourceTool.staleModuleError(), refused.plan.error);
        assertEquals(Arrays.asList(RUN, SYNC, made(kept), CREATE_NO_FORCE, RAN), failing.journal);
        assertTrue(kept.exists);
    }

    @Test
    public void anUnguardedCreationOverAFileThatIsOnlyOnTheDiskIsRefused() throws Exception
    {
        // #1430: an external save after the plan, unknown to the workspace, is kept at rejectOnNewMarkers=none too.
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFolder folder = new DiskFolder(workspace, "src/A", false); //$NON-NLS-1$
        DiskFile module = new DiskFile(workspace, MODULE, null).in(folder);
        byte[] theirs = bom("Procedure Theirs()\r\nEndProcedure\r\n"); //$NON-NLS-1$
        module.savedOutside(theirs);
        Facts facts = new Facts();
        Landed landed = writeNew(module, false, new ArrayList<>(), facts);
        assertEquals(WriteModuleSourceTool.staleModuleError(), landed.plan.error);
        assertEquals(Arrays.asList(RUN, SYNC, REFRESH, RAN), workspace.journal);
        assertArrayEquals(theirs, module.disk);
        assertTrue("the next call sees the module", module.known); //$NON-NLS-1$
        assertFalse(facts.entered.get());
    }

    @Test
    public void aCreationOverAModuleTheWorkspaceGotMeanwhileIsRefused() throws Exception
    {
        // #1430: the plan saw no module, another save created it before the rule was taken.
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFolder folder = new DiskFolder(workspace, "src/A", true); //$NON-NLS-1$
        byte[] theirs = bom("Procedure Theirs()\r\nEndProcedure\r\n"); //$NON-NLS-1$
        DiskFile module = new DiskFile(workspace, MODULE, theirs).in(folder);
        for (boolean guarded : new boolean[] { false, true })
        {
            workspace.journal.clear();
            Facts facts = new Facts();
            Landed landed = writeNew(module, guarded, new ArrayList<>(), facts);
            assertEquals(WriteModuleSourceTool.staleModuleError(), landed.plan.error);
            assertEquals(Arrays.asList(RUN, REFRESH, RAN), workspace.journal);
            assertArrayEquals(theirs, module.disk);
            assertFalse(facts.entered.get());
        }
    }

    @Test
    public void aGuardedCreationCollectsItsFoldersAndItsSnapshotRemovesExactlyThem() throws Exception
    {
        DiskWorkspace workspace = new DiskWorkspace();
        DiskFolder theirs = new DiskFolder(workspace, "src", true); //$NON-NLS-1$
        DiskFolder upper = new DiskFolder(workspace, "src/A", false).in(theirs); //$NON-NLS-1$
        DiskFolder lower = new DiskFolder(workspace, "src/A/B", false).in(upper); //$NON-NLS-1$
        DiskFile module = new DiskFile(workspace, MODULE, null).in(lower);
        List<IFolder> created = new ArrayList<>();
        Facts facts = new Facts();

        Landed landed = writeNew(module, true, created, facts);

        assertNull(landed.plan.error);
        assertEquals(Arrays.asList(RUN, SYNC, made(upper), made(lower), CREATE_NO_FORCE, RAN), workspace.journal);
        assertEquals(Arrays.asList(lower.folder(), upper.folder()), created);
        byte[] written = WriteModuleSourceTool.moduleBytes(NEW_LINES, true, "\n"); //$NON-NLS-1$
        assertArrayEquals(written, module.disk);
        assertTrue(facts.committed.get());
        assertEquals(hashOf(written), facts.hash.get());
        assertNotNull(landed.rollback);
        assertTrue(landed.rollback.isNewFile());

        ModuleRollback.Outcome outcome = ModuleRollback.restore(landed.rollback,
            ModuleRollback.platform(module.file(), created));
        assertEquals(ModuleRollback.Kind.DONE, outcome.kind());
        assertTrue(outcome.leftFolders().isEmpty());
        assertFalse(module.known);
        assertFalse(lower.exists);
        assertFalse(upper.exists);
        assertTrue("a folder that was there before the call is never removed", theirs.exists); //$NON-NLS-1$
    }
}
