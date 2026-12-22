// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResourceChangeEvent;
import org.eclipse.core.resources.IResourceChangeListener;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.swt.widgets.Display;
import org.junit.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** {@link RefactoringApply} keeps EDT from seeing a half-applied refactoring's files. */
public class RefactoringApplyTest
{
    private final IWorkspace workspace = ResourcesPlugin.getWorkspace();

    @Test
    public void theChangesOfAnApplyAreDeliveredOnlyAfterIt() throws CoreException
    {
        IProject project = workspace.getRoot().getProject("RefactoringApplyTest"); //$NON-NLS-1$
        project.create(null);
        AtomicInteger changedFiles = new AtomicInteger();
        IResourceChangeListener listener = event -> countFiles(event, project, changedFiles);
        try
        {
            project.open(null);
            workspace.addResourceChangeListener(listener, IResourceChangeEvent.POST_CHANGE);
            AtomicInteger seenDuring = new AtomicInteger(-1);

            assertNull(RefactoringApply.run("test_tool", () -> { //$NON-NLS-1$
                write(project.getFile("a.txt")); //$NON-NLS-1$
                write(project.getFile("b.txt")); //$NON-NLS-1$
                seenDuring.set(changedFiles.get());
                assertSame(workspace.getRoot(), Job.getJobManager().currentRule());
            }));

            assertEquals("no change is announced while the refactoring runs", 0, seenDuring.get()); //$NON-NLS-1$
            assertEquals(2, changedFiles.get());
            assertNull(Job.getJobManager().currentRule());
        }
        finally
        {
            workspace.removeResourceChangeListener(listener);
            project.delete(true, true, null);
        }
    }

    /** EDT's UI thread waits only its short bound; the refusal names the bound that was used. */
    @Test
    public void theUiThreadWaitsOnlyItsShortBound() throws InterruptedException
    {
        assumeTrue("SWT UI tests require Windows or an available display", //$NON-NLS-1$
            Platform.OS_WIN32.equals(Platform.getOS()) || System.getenv("DISPLAY") != null); //$NON-NLS-1$
        Display current = Display.getCurrent();
        Display own = current == null ? new Display() : null;
        try
        {
            String refusal = refusedWhileHeld(() -> {
                // An interrupt ends the wait at once, so the bound is read, not waited for.
                Thread.currentThread().interrupt();
                return RefactoringApply.run("test_tool", () -> { }); //$NON-NLS-1$
            });

            assertTrue(refusal, refusal.contains("not free within " //$NON-NLS-1$
                + BoundedRule.UI_THREAD_RULE_WAIT_MS / 1000L + " s")); //$NON-NLS-1$
        }
        finally
        {
            if (own != null)
            {
                own.dispose();
            }
        }
    }

    @Test
    public void aBusyWorkspaceIsRefusedAndTheApplyNeverRuns() throws InterruptedException
    {
        AtomicBoolean ran = new AtomicBoolean();

        JsonObject refusal = JsonParser.parseString(refusedWhileHeld(() -> RefactoringApply.run(workspace,
            WriteStartGate.within(200L), "test_tool", () -> ran.set(true)))).getAsJsonObject(); //$NON-NLS-1$

        assertEquals("workspaceBusy", refusal.get("reason").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(refusal.toString(), refusal.get("busyWith").toString().contains("Test workspace holder")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(ran.get());
    }

    /** Runs {@code apply} while another job holds the workspace root. */
    private String refusedWhileHeld(Supplier<String> apply) throws InterruptedException
    {
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Job holder = Job.create("Test workspace holder", monitor -> { //$NON-NLS-1$
            holding.countDown();
            try
            {
                release.await(30, TimeUnit.SECONDS);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
            return Status.OK_STATUS;
        });
        holder.setRule(workspace.getRoot());
        holder.schedule();
        try
        {
            assertTrue(holding.await(30, TimeUnit.SECONDS));
            return apply.get();
        }
        finally
        {
            Thread.interrupted();
            release.countDown();
            holder.join(30_000L, new NullProgressMonitor());
        }
    }

    @Test
    public void aFailureOfTheApplyReachesTheCaller()
    {
        IllegalStateException failure = new IllegalStateException("boom"); //$NON-NLS-1$

        assertSame(failure, assertThrows(IllegalStateException.class, () -> RefactoringApply.run("test_tool", () -> { //$NON-NLS-1$
            throw failure;
        })));
        assertNull(Job.getJobManager().currentRule());
    }

    private static void write(IFile file)
    {
        try
        {
            file.create(new byte[] { 1 }, true, false, null);
        }
        catch (CoreException e)
        {
            throw new IllegalStateException(e);
        }
    }

    private static void countFiles(IResourceChangeEvent event, IProject project, AtomicInteger changedFiles)
    {
        for (String name : new String[] { "a.txt", "b.txt" }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            if (event.getDelta().findMember(project.getFullPath().append(new Path(name))) != null)
            {
                changedFiles.incrementAndGet();
            }
        }
    }
}
