/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Status;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com._1c.g5.v8.bm.core.BmDeadlockDetectedException;
import com.ditrix.edt.mcp.server.utils.CopyWrites;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** The cleanup of a rolled-back native copy and its answer, against real directories. */
public class CloneRollbackTest
{
    private static final String FORM = "Reports/\u041a\u043e\u043f\u0438\u044f/Forms/F"; //$NON-NLS-1$
    private static final String SHEET = FORM + "/Attributes/A/ExtInfo/SpreadsheetData.mxlx"; //$NON-NLS-1$
    private static final String FAILED = "Reports/\u041a\u043e\u043f\u0438\u044f/Templates/T/Ext/Template.mxlx"; //$NON-NLS-1$

    private Path root;

    @Before
    public void createRoot() throws IOException
    {
        root = Files.createTempDirectory("clone-rollback"); //$NON-NLS-1$
    }

    @After
    public void deleteRoot() throws IOException
    {
        try (Stream<Path> entries = Files.walk(root))
        {
            for (Path entry : entries.sorted(Comparator.reverseOrder()).toList())
            {
                Files.deleteIfExists(entry);
            }
        }
    }

    @Test
    public void removesWhatTheCopyCreatedDeepestFolderFirstAndNothingElse() throws Exception
    {
        IProject project = mock(IProject.class);
        write(SHEET);
        write(FAILED);
        IFile sheet = file(project, SHEET);
        IFile failed = file(project, FAILED);
        doThrow(new CoreException(Status.error("locked"))).when(failed).delete(anyBoolean(), any()); //$NON-NLS-1$
        IFile gone = file(project, "Reports/Gone.mdo"); //$NON-NLS-1$
        IFolder attributes = folder(project, FORM + "/Attributes"); //$NON-NLS-1$
        IFolder busy = folder(project, FORM + "/Attributes/A"); //$NON-NLS-1$
        folder(project, FORM + "/Attributes/A/ExtInfo"); //$NON-NLS-1$
        // A file the workspace does not list (hidden, team-private or not yet refreshed) in a folder the copy created.
        Path foreign = write(FORM + "/Attributes/A/.notes"); //$NON-NLS-1$

        CloneRollback.Outcome outcome = CloneRollback.remove(project, List.of(SHEET, FAILED, "Reports/Gone.mdo"), //$NON-NLS-1$
            new LinkedHashSet<>(List.of(FORM + "/Attributes", FORM + "/Attributes/A", //$NON-NLS-1$ //$NON-NLS-2$
                FORM + "/Attributes/A/ExtInfo")), //$NON-NLS-1$
            List.of());

        verify(sheet).delete(false, null);
        verify(gone, never()).delete(anyBoolean(), any());
        verify(busy, never()).delete(anyBoolean(), any());
        verify(attributes, never()).delete(anyBoolean(), any());
        assertTrue("content the copy did not write is never deleted", Files.exists(foreign)); //$NON-NLS-1$
        assertEquals(List.of(SHEET, FORM + "/Attributes/A/ExtInfo/"), outcome.removed()); //$NON-NLS-1$
        assertEquals(List.of(FAILED), outcome.remaining());
        assertEquals(List.of(FORM + "/Attributes/A/", FORM + "/Attributes/"), outcome.kept()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Absence is physical: a file on disk the workspace has not registered is never reported as gone. */
    @Test
    public void aFileTheWorkspaceHasNotRegisteredIsNotClaimedAbsent() throws Exception
    {
        IProject project = mock(IProject.class);
        String unseen = "Reports/Unseen.mdo"; //$NON-NLS-1$
        String late = "Reports/Late.mdo"; //$NON-NLS-1$
        Path unseenOnDisk = write(unseen);
        Path lateOnDisk = write(late);
        IFile unseenFile = file(project, unseen);
        when(unseenFile.exists()).thenReturn(false);
        IFile refreshed = file(project, late);
        AtomicBoolean synced = new AtomicBoolean();
        when(refreshed.exists()).thenAnswer(call -> synced.get() && Files.exists(lateOnDisk));
        doAnswer(call -> {
            synced.set(true);
            return null;
        }).when(refreshed).refreshLocal(anyInt(), any());

        CloneRollback.Outcome outcome =
            CloneRollback.remove(project, List.of(unseen, late), new LinkedHashSet<>(), List.of());

        assertEquals(List.of(late), outcome.removed());
        assertFalse(Files.exists(lateOnDisk));
        assertEquals(List.of(unseen), outcome.remaining());
        assertTrue(Files.exists(unseenOnDisk));
    }

    /** One removal that throws does not stop the others; it is reported, not thrown. */
    @Test
    public void aRemovalThatThrowsIsReportedAndTheRestStillRun() throws Exception
    {
        IProject project = mock(IProject.class);
        String cancelled = "Reports/Cancelled.mdo"; //$NON-NLS-1$
        String next = "Reports/Next.mdo"; //$NON-NLS-1$
        write(cancelled);
        Path nextOnDisk = write(next);
        IFile cancelledFile = file(project, cancelled);
        doThrow(new OperationCanceledException()).when(cancelledFile).delete(anyBoolean(), any());
        file(project, next);
        when(project.getFolder("Reports/Broken")).thenThrow(new OperationCanceledException()); //$NON-NLS-1$

        CloneRollback.Outcome outcome = CloneRollback.remove(project, List.of(cancelled, next),
            new LinkedHashSet<>(List.of("Reports/Broken")), List.of("Reports/WS/*.xsd")); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(List.of(next), outcome.removed());
        assertFalse(Files.exists(nextOnDisk));
        assertEquals(List.of(cancelled, "Reports/Broken/", "Reports/WS/*.xsd"), outcome.remaining()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void onlyARolledBackBodyRemovesFiles()
    {
        IProject project = mock(IProject.class);
        CloneRollback success = new CloneRollback();
        assertEquals("ok", success.write(project, () -> success.body(() -> "ok"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(success.outcome());

        CloneRollback outside = new CloneRollback();
        assertThrows(IllegalStateException.class, () -> outside.write(project, () -> {
            throw new IllegalStateException("export"); //$NON-NLS-1$
        }));
        assertNull("a failure after the body is not a rollback", outside.outcome()); //$NON-NLS-1$

        CloneRollback rolledBack = new CloneRollback();
        assertThrows(IllegalStateException.class, () -> rolledBack.write(project, () -> rolledBack.body(() -> {
            throw new IllegalStateException("verification"); //$NON-NLS-1$
        })));
        assertNotNull(rolledBack.outcome());
        assertTrue(rolledBack.outcome().removed().isEmpty());
    }

    /** BM retries a deadlocked body; when a later attempt commits, a failure after it is no rollback. */
    @Test
    public void aBodyRetriedAfterADeadlockThatCommitsIsNotARollback()
    {
        IProject project = mock(IProject.class);
        CloneRollback rollback = new CloneRollback();
        assertThrows(IllegalStateException.class, () -> rollback.write(project, () -> {
            try
            {
                rollback.body(() -> {
                    throw new IllegalStateException("deadlock"); //$NON-NLS-1$
                });
            }
            catch (IllegalStateException deadlock)
            {
                rollback.body(() -> "committed"); //$NON-NLS-1$
            }
            throw new IllegalStateException("export"); //$NON-NLS-1$
        }));
        assertNull(rollback.outcome());
    }

    /** The deadlock signal is an Error. The first attempt's files go before the body runs again. */
    @Test
    public void aDeadlockedAttemptIsCleanedUpBeforeTheBodyRunsAgain()
    {
        IProject project = mock(IProject.class);
        when(project.getFile(SHEET)).thenThrow(new IllegalStateException("locked")); //$NON-NLS-1$
        CloneRollback rollback = new CloneRollback();
        assertThrows(IllegalStateException.class, () -> rollback.write(project, () -> {
            assertThrows(BmDeadlockDetectedException.class, () -> rollback.body(() -> {
                rollback.copiers.add(copierThatWrote(SHEET));
                throw new BmDeadlockDetectedException();
            }));
            return rollback.body(() -> {
                verify(project).getFile(SHEET);
                assertTrue("the next attempt starts with no copier", rollback.copiers.isEmpty()); //$NON-NLS-1$
                throw new IllegalStateException("drift"); //$NON-NLS-1$
            });
        }));
        assertEquals("a file the first attempt left stays named", List.of(SHEET), rollback.outcome().remaining()); //$NON-NLS-1$
    }

    private static CopyWrites copierThatWrote(String path)
    {
        CopyWrites copier = mock(CopyWrites.class);
        when(copier.writtenFiles()).thenReturn(List.of(path));
        when(copier.createdFolders()).thenReturn(List.of());
        when(copier.uncertainWrites()).thenReturn(List.of());
        return copier;
    }

    @Test
    public void aCleanRollbackIsNotAnUnknownOutcomeAndKeepsForeignFolders()
    {
        String kept = FORM + "/Attributes/A/"; //$NON-NLS-1$
        JsonObject answer = json(CloneProblems.rolledBack("Clone reference still targets the source.", //$NON-NLS-1$
            "Retry advice", new CloneRollback.Outcome(List.of(SHEET), List.of(), List.of(kept)))); //$NON-NLS-1$
        assertTrue(answer.get("rolledBack").getAsBoolean()); //$NON-NLS-1$
        assertFalse(answer.has("mutationOutcomeUnknown")); //$NON-NLS-1$
        assertFalse(answer.has("warning")); //$NON-NLS-1$
        assertEquals(SHEET, answer.getAsJsonArray("removedFiles").get(0).getAsString()); //$NON-NLS-1$
        assertTrue(answer.getAsJsonArray("remainingFiles").isEmpty()); //$NON-NLS-1$
        assertEquals(kept, answer.getAsJsonArray("keptFolders").get(0).getAsString()); //$NON-NLS-1$
        String error = answer.get("error").getAsString(); //$NON-NLS-1$
        assertTrue(error.contains("do not delete them or their content: " + kept)); //$NON-NLS-1$
        assertFalse(error.contains("Delete exactly")); //$NON-NLS-1$
    }

    @Test
    public void aRollbackThatLeftFilesNamesOnlyThemAndStaysUnknown()
    {
        String kept = FORM + "/Attributes/A/"; //$NON-NLS-1$
        JsonObject answer = json(CloneProblems.rolledBack("failed", "Retry advice", //$NON-NLS-1$ //$NON-NLS-2$
            new CloneRollback.Outcome(List.of(), List.of(FAILED), List.of(kept))));
        assertTrue(answer.get("mutationOutcomeUnknown").getAsBoolean()); //$NON-NLS-1$
        assertEquals("Retry advice", answer.get("warning").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, answer.getAsJsonArray("remainingFiles").size()); //$NON-NLS-1$
        assertEquals(FAILED, answer.getAsJsonArray("remainingFiles").get(0).getAsString()); //$NON-NLS-1$
        String error = answer.get("error").getAsString(); //$NON-NLS-1$
        assertTrue(error.contains( //
            "Delete exactly these before cloning again (a folder ending in '/' only when empty")); //$NON-NLS-1$
        assertTrue(error.contains("do not delete them or their content: " + kept)); //$NON-NLS-1$
    }

    private static JsonObject json(com.ditrix.edt.mcp.server.protocol.ToolResult result)
    {
        return JsonParser.parseString(result.toJson()).getAsJsonObject();
    }

    private Path write(String path) throws IOException
    {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "content"); //$NON-NLS-1$
        return file;
    }

    /** A workspace file backed by the disk: it exists when its location does, and delete removes the location. */
    private IFile file(IProject project, String path) throws CoreException
    {
        Path location = root.resolve(path);
        IFile file = mock(IFile.class);
        when(file.getLocation()).thenReturn(new org.eclipse.core.runtime.Path(location.toString()));
        when(file.exists()).thenAnswer(call -> Files.exists(location));
        doAnswer(call -> {
            Files.delete(location);
            return null;
        }).when(file).delete(false, null);
        when(project.getFile(path)).thenReturn(file);
        return file;
    }

    /** A workspace folder backed by the disk that lists no member (as with an unregistered or hidden file). */
    private IFolder folder(IProject project, String path) throws CoreException
    {
        Path location = root.resolve(path);
        IFolder folder = mock(IFolder.class);
        when(folder.getLocation()).thenReturn(new org.eclipse.core.runtime.Path(location.toString()));
        when(folder.exists()).thenAnswer(call -> Files.isDirectory(location));
        when(folder.members()).thenReturn(new IResource[0]);
        when(folder.members(anyInt())).thenReturn(new IResource[0]);
        // IResource.delete is recursive.
        doAnswer(call -> {
            try (Stream<Path> entries = Files.walk(location))
            {
                for (Path entry : entries.sorted(Comparator.reverseOrder()).toList())
                {
                    Files.delete(entry);
                }
            }
            return null;
        }).when(folder).delete(anyBoolean(), any());
        when(project.getFolder(path)).thenReturn(folder);
        return folder;
    }
}
