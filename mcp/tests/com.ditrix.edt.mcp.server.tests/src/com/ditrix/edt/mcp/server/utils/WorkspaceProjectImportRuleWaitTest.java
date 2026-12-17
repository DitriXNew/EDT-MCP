// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.IWorkspaceRunnable;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** import_existing_project bounds its wait for the workspace root rule (#1352). */
public class WorkspaceProjectImportRuleWaitTest
{
    private static final long BOUND_MS = 30_000L;

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    private final long[] now = { 0L };
    private final IWorkspace workspace = mock(IWorkspace.class);
    private final IWorkspaceRoot root = mock(IWorkspaceRoot.class);
    private final IProject project = mock(IProject.class);
    private final IProjectDescription description = mock(IProjectDescription.class);

    private WriteStartGate gate()
    {
        return WriteStartGate.of(() -> now[0] >= BOUND_MS, () -> true, BOUND_MS);
    }

    private ExistingProjectFolder folder() throws Exception
    {
        Path dir = temporary.newFolder().toPath();
        Files.createDirectories(dir.resolve("DT-INF")); //$NON-NLS-1$
        Files.writeString(dir.resolve(".project"), //$NON-NLS-1$
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?><projectDescription><name>Fixture</name><natures><nature>" //$NON-NLS-1$
                + ProjectImportValidation.NATURE_CONFIGURATION + "</nature></natures></projectDescription>", //$NON-NLS-1$
            StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("DT-INF/PROJECT.PMF"), //$NON-NLS-1$
            "Manifest-Version: 1.0\nRuntime-Version: 8.5.1\n", StandardCharsets.UTF_8); //$NON-NLS-1$
        return ExistingProjectFolder.inspect(dir).folder();
    }

    /** Another holder keeps the root rule for {@code polls} polls of 10 s each, like the platform's rule wait. */
    private void holdRootRule(int[] polls, Runnable afterGrant) throws Exception
    {
        when(workspace.getRoot()).thenReturn(root);
        when(description.getName()).thenReturn("Fixture"); //$NON-NLS-1$
        when(workspace.loadProjectDescription(any(IPath.class))).thenReturn(description);
        when(root.getProject("Fixture")).thenReturn(project); //$NON-NLS-1$
        doAnswer(call -> {
            IProgressMonitor monitor = call.getArgument(3);
            while (polls[0] > 0)
            {
                if (monitor.isCanceled())
                {
                    throw new OperationCanceledException();
                }
                polls[0]--;
                now[0] += 10_000L;
            }
            afterGrant.run();
            ((IWorkspaceRunnable)call.getArgument(0)).run(monitor);
            return null;
        }).when(workspace).run(any(IWorkspaceRunnable.class), any(), anyInt(), any());
    }

    private static void assertNothingImported(WorkspaceProjectImport.WorkspaceBusyException e)
    {
        String answer = e.answer();
        assertTrue(answer, ToolResult.isErrorPayload(answer));
        assertTrue(answer, answer.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
        assertFalse(answer, answer.contains(ToolResult.KEY_MUTATION_COMMITTED));
        assertFalse(answer, answer.contains(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
    }

    @Test
    public void aRootRuleHeldPastTheBoundImportsNothingEvenAfterItIsReleased() throws Exception
    {
        int[] polls = { 10 };
        holdRootRule(polls, () -> { });
        ExistingProjectFolder inspected = folder();
        WriteStartGate gate = gate();
        try
        {
            WorkspaceProjectImport.registerInWorkspace(workspace, inspected, gate);
            fail("a rule held past the bound must refuse the import"); //$NON-NLS-1$
        }
        catch (WorkspaceProjectImport.WorkspaceBusyException e)
        {
            assertNothingImported(e);
            assertTrue(e.answer(), e.answer().contains("\"reason\":\"workspaceBusy\"")); //$NON-NLS-1$
            assertTrue(e.answer(), e.answer().contains("import_existing_project")); //$NON-NLS-1$
        }
        polls[0] = 0;
        assertFalse(gate.enter());
        verify(project, never()).create(any(IProjectDescription.class), any());
        verify(project, never()).open(any());
        // The same import with a new gate goes through: the rule was the only obstacle.
        now[0] = 0L;
        assertSame(project, WorkspaceProjectImport.registerInWorkspace(workspace, inspected, gate()).project());
        verify(project).create(any(IProjectDescription.class), any());
    }

    @Test
    public void theBoundPassingAfterTheRuleIsGrantedStillImportsNothing() throws Exception
    {
        holdRootRule(new int[] { 0 }, () -> now[0] = BOUND_MS);
        try
        {
            WorkspaceProjectImport.registerInWorkspace(workspace, folder(), gate());
            fail("an expired gate must refuse the import"); //$NON-NLS-1$
        }
        catch (WorkspaceProjectImport.WorkspaceBusyException e)
        {
            assertNothingImported(e);
        }
        verify(project, never()).create(any(IProjectDescription.class), any());
        verify(project, never()).open(any());
    }

    @Test
    public void aFreeRuleImportsAsBefore() throws Exception
    {
        holdRootRule(new int[] { 0 }, () -> { });
        WriteStartGate gate = gate();
        assertTrue(WorkspaceProjectImport.registerInWorkspace(workspace, folder(), gate).created());
        assertTrue(gate.entered());
        verify(project).create(any(IProjectDescription.class), any());
        verify(project).open(any());
    }
}
