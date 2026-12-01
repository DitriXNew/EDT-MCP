/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceRuleFactory;
import org.eclipse.core.resources.IResourceStatus;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.MultiStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.core.runtime.jobs.MultiRule;
import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.RejectLevel;
import com.ditrix.edt.mcp.server.utils.ResourceFakes;

/**
 * Tests the platform calls of a guarded {@code write_module_source} (issue #1067, {@code rejectOnNewMarkers}) over
 * fake resources: nothing is forced when guarded, only the folders this call created are recorded for the
 * rollback, the platform's refusal of a stale module is told apart, and an explicit empty level is not "not sent".
 */
public class WriteModuleSourceGuardedWriteTest
{
    private static final byte[] BYTES = { 1, 2, 3 };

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
        assertEquals(1, newUnguarded.createForce.get());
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
}
