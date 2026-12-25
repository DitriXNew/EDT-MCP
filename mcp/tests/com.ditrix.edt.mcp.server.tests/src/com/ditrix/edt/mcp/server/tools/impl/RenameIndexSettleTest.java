/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.ditrix.edt.mcp.server.tools.rename.RenamePreflight;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.core.resources.IResourceChangeEvent;
import org.eclipse.core.resources.IResourceChangeListener;
import org.eclipse.core.resources.IncrementalProjectBuilder;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.BuildUtils.BuildWait;
import com.ditrix.edt.mcp.server.utils.SkippedChecks;

/**
 * The rename pre-flight brings the BSL index up to date BEFORE it settles the derived data, so the rename's
 * reference finder sees a module written or rewritten right before it (#935, #1617):
 * {@link RenamePreflight#indexedThenSettled} and the production wiring.
 */
public class RenameIndexSettleTest
{
    private static final String PROJECT = "Project935"; //$NON-NLS-1$

    @Test
    public void testTheBuildIsAwaitedBeforeTheCascadeSettle()
    {
        List<String> order = new ArrayList<>();
        RenamePreflight.CascadeSettler settler = RenamePreflight.indexedThenSettled(
            timeout -> {
                order.add("build"); //$NON-NLS-1$
                return BuildWait.DRAINED;
            },
            (project, timeout) -> {
                order.add("cascade:" + project); //$NON-NLS-1$
                return null;
            });

        assertNull(settler.settle(PROJECT, 60_000));
        assertEquals(List.of("build", "cascade:" + PROJECT), order); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testACascadeRefusalIsPassedThrough()
    {
        RenamePreflight.CascadeSettler settler = RenamePreflight.indexedThenSettled(
            timeout -> BuildWait.DRAINED, (project, timeout) -> "still building"); //$NON-NLS-1$

        assertEquals("still building", settler.settle(PROJECT, 60_000)); //$NON-NLS-1$
    }

    @Test
    public void testABuildStillPendingRefusesWithoutSettlingOrRenaming()
    {
        List<String> cascade = new ArrayList<>();
        RenamePreflight.CascadeSettler settler = RenamePreflight.indexedThenSettled(
            timeout -> BuildWait.TIMED_OUT, (project, timeout) -> {
                cascade.add(project);
                return null;
            });

        String refusal = settler.settle(PROJECT, 60_000);

        assertNotNull("a pending build must refuse the rename, not let it run on a stale index", refusal); //$NON-NLS-1$
        assertTrue(refusal, refusal.startsWith("Project is building: the workspace build that indexes the BSL modules")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("within 60s")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("write_module_source")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("Nothing was renamed.")); //$NON-NLS-1$
        assertTrue(refusal, refusal.endsWith("Please wait and retry.")); //$NON-NLS-1$
        assertTrue("the cascade settle must not run once the build wait failed", cascade.isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void testTheBuildGetsTheWholeBudgetAndTheCascadeWhatIsLeft()
    {
        AtomicLong buildBudget = new AtomicLong(-1);
        AtomicLong cascadeBudget = new AtomicLong(-1);
        RenamePreflight.CascadeSettler settler = RenamePreflight.indexedThenSettled(
            timeout -> {
                buildBudget.set(timeout);
                sleep(400);
                return BuildWait.DRAINED;
            },
            (project, timeout) -> {
                cascadeBudget.set(timeout);
                return null;
            });

        settler.settle(PROJECT, 10_000);

        assertEquals(10_000, buildBudget.get());
        assertTrue("the cascade shares the deadline: " + cascadeBudget.get(), //$NON-NLS-1$
            cascadeBudget.get() >= 0 && cascadeBudget.get() <= 9_650);
    }

    @Test
    public void testTheCascadeBudgetNeverGoesNegative()
    {
        AtomicLong cascadeBudget = new AtomicLong(-1);
        RenamePreflight.CascadeSettler settler = RenamePreflight.indexedThenSettled(
            timeout -> {
                sleep(150);
                return BuildWait.DRAINED;
            },
            (project, timeout) -> {
                cascadeBudget.set(timeout);
                return null;
            });

        settler.settle(PROJECT, 50);

        assertEquals(0, cascadeBudget.get());
    }

    @Test
    public void testTheProductionSettlerWaitsForAPendingWorkspaceBuild()
    {
        // A job in the auto-build family, scheduled with a delay exactly like the AutoBuildJob a
        // module write leaves behind. The project does not exist, so the derived-data settle that
        // follows returns at once and the elapsed time is the build wait alone.
        Job build = new Job("test #935 auto-build stand-in") //$NON-NLS-1$
        {
            @Override
            protected IStatus run(IProgressMonitor monitor)
            {
                RenameIndexSettleTest.sleep(300);
                return Status.OK_STATUS;
            }

            @Override
            public boolean belongsTo(Object family)
            {
                return family == ResourcesPlugin.FAMILY_AUTO_BUILD;
            }
        };
        build.setSystem(true);
        build.schedule(600);
        long start = System.nanoTime();

        String refusal = RenamePreflight.productionSettler().settle("NoSuchProject935", 30_000); //$NON-NLS-1$

        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertNull(refusal);
        assertNotNull("the production pre-flight returned before the pending build had run", build.getResult()); //$NON-NLS-1$
        assertTrue("waited " + elapsed + " ms", elapsed >= 800); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testEveryNonDrainedOutcomeRefusesTheRename()
    {
        for (BuildWait outcome : BuildWait.values())
        {
            if (outcome == BuildWait.DRAINED)
            {
                continue;
            }
            List<String> cascade = new ArrayList<>();
            String refusal = RenamePreflight.indexedThenSettled(timeout -> outcome,
                (project, timeout) -> {
                    cascade.add(project);
                    return null;
                }).settle(PROJECT, 60_000);
            assertNotNull(outcome + " must refuse", refusal); //$NON-NLS-1$
            assertTrue(outcome + ": " + refusal, refusal.contains("Nothing was renamed.")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(outcome + " must not settle or rename", cascade.isEmpty()); //$NON-NLS-1$
        }
    }

    private static String refusal(BuildWait outcome)
    {
        return RenamePreflight.indexedThenSettled(timeout -> outcome, (project, timeout) -> null)
            .settle(PROJECT, 60_000);
    }

    @Test
    public void testASuspendedManagerSaysWhyTheBuildCannotRun()
    {
        String refusal = refusal(BuildWait.SUSPENDED);
        assertTrue(refusal, refusal.contains("job manager is suspended")); //$NON-NLS-1$
        assertTrue(refusal, refusal.endsWith("Please wait and retry.")); //$NON-NLS-1$
    }

    @Test
    public void testAFailedBuildAsksForABuildNotJustARetry()
    {
        // A canceled build leaves the index stale and schedules nothing new: waiting alone would
        // not fix it, so the advice is to build.
        String refusal = refusal(BuildWait.FAILED);
        assertTrue(refusal, refusal.contains("ended canceled or with an error")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("Build the project")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("clean_project")); //$NON-NLS-1$
    }

    @Test
    public void testAnInterruptedWaitIsNotCalledATimeout()
    {
        String refusal = refusal(BuildWait.INTERRUPTED);
        assertTrue(refusal, refusal.contains("interrupted")); //$NON-NLS-1$
        assertTrue(refusal, !refusal.contains("within")); //$NON-NLS-1$
    }

    /** Eclipse skips the automatic build after EDT's explicit one, so an empty queue proves nothing (#1617). */
    @Test
    public void testTheProductionSettlerBuildsChangesNoBuildIsScheduledFor()
    {
        AtomicBoolean built = new AtomicBoolean();
        IResourceChangeListener listener = event -> built.compareAndSet(false,
            event.getBuildKind() == IncrementalProjectBuilder.INCREMENTAL_BUILD);
        ResourcesPlugin.getWorkspace().addResourceChangeListener(listener, IResourceChangeEvent.PRE_BUILD);
        try
        {
            assertNull(RenamePreflight.productionSettler().settle("NoSuchProject1617", 30_000)); //$NON-NLS-1$
        }
        finally
        {
            ResourcesPlugin.getWorkspace().removeResourceChangeListener(listener);
        }
        assertTrue("the rename pre-flight ran no build of its own", built.get()); //$NON-NLS-1$
    }

    @Test
    public void testSkippedChecksAddANoteInsteadOfRefusing()
    {
        String report = "---\naction: executed\n---\n# Rename\n"; //$NON-NLS-1$
        String noted = RenamePreflight.withSkippedChecksNote(report, () -> new SkippedChecks(true, List.of()));
        assertTrue(noted, noted.startsWith(report));
        assertTrue(noted, noted.contains("**Note:** BSL references may be missing: ")); //$NON-NLS-1$
        assertTrue(noted, noted.contains("search_in_code")); //$NON-NLS-1$
        assertEquals(report, RenamePreflight.withSkippedChecksNote(report, () -> SkippedChecks.NONE));
    }

    @Test
    public void testAnErrorPayloadGetsNoNote()
    {
        String error = "{\"isError\":true}"; //$NON-NLS-1$
        assertEquals(error, RenamePreflight.withSkippedChecksNote(error, () -> new SkippedChecks(true, List.of())));
        assertNull(RenamePreflight.withSkippedChecksNote(null, () -> new SkippedChecks(true, List.of())));
    }

    private static void sleep(long ms)
    {
        try
        {
            Thread.sleep(ms);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
    }
}
