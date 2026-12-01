/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyZeroInteractions;
import static org.mockito.Mockito.when;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.IJobManager;
import org.eclipse.core.runtime.jobs.Job;
import org.junit.After;
import org.junit.Test;

import com._1c.g5.v8.derived.IDerivedDataManager;
import com.ditrix.edt.mcp.server.utils.BuildUtils.BuildWait;

/**
 * Tests for {@link BuildUtils#awaitWorkspaceBuild(long)} and its seam
 * {@link BuildUtils#awaitJobFamilies}: the BOUNDED wait for the workspace build that a rename runs
 * before it collects references, so a module written just before is in the BSL index (#935).
 * <p>
 * The jobs here belong to a family of their own, so nothing in the test runtime's real workspace
 * build can make them pass or fail. Every job's work waits on a latch with a finite ceiling, so a
 * lost bound fails an elapsed-time assertion instead of hanging the suite. The suspended-manager
 * and re-check cases use a stand-in job manager: suspending the real one would stop every job of
 * the test runtime.
 */
public class BuildUtilsWorkspaceBuildTest
{
    private static final long CEILING_MS = 30_000;

    private final Object family = new Object();
    private final CountDownLatch release = new CountDownLatch(1);

    @After
    public void tearDown()
    {
        release.countDown();
        Job.getJobManager().cancel(family);
    }

    private Job familyJob(long runMs)
    {
        return familyJob(runMs, Status.OK_STATUS);
    }

    private Job familyJob(long runMs, IStatus outcome)
    {
        Job job = new Job("test #935 build stand-in") //$NON-NLS-1$
        {
            @Override
            protected IStatus run(IProgressMonitor monitor)
            {
                try
                {
                    if (runMs >= 0)
                    {
                        Thread.sleep(runMs);
                    }
                    else
                    {
                        release.await(CEILING_MS, TimeUnit.MILLISECONDS);
                    }
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
                return outcome;
            }

            @Override
            public boolean belongsTo(Object candidate)
            {
                return candidate == family;
            }
        };
        job.setSystem(true);
        return job;
    }

    @Test
    public void testTheWorkspaceBuildFamiliesAreTheAutoAndManualBuild()
    {
        assertEquals(List.of(ResourcesPlugin.FAMILY_AUTO_BUILD, ResourcesPlugin.FAMILY_MANUAL_BUILD),
            BuildUtils.WORKSPACE_BUILD_FAMILIES);
    }

    @Test
    public void testASleepingBuildIsPendingAndACanceledOneIsNot()
    {
        assertFalse(BuildUtils.hasPendingJobs(Job.getJobManager(), List.of(family)));
        Job job = familyJob(-1);
        job.schedule(60_000);
        assertTrue("a sleeping build is pending", BuildUtils.hasPendingJobs(Job.getJobManager(), List.of(family))); //$NON-NLS-1$
        job.cancel();
        assertFalse("a canceled build is not pending", //$NON-NLS-1$
            BuildUtils.hasPendingJobs(Job.getJobManager(), List.of(family)));
    }

    @Test
    public void testAWatchRemembersABuildThatWasScheduledAndHasFinishedSinceItWasOpened() throws Exception
    {
        try (BuildUtils.BuildWatch watch = BuildUtils.watchJobFamilies(Job.getJobManager(), List.of(family)))
        {
            assertEquals(0L, watch.events());
            Job other = new Job("test #1067 job of another family") //$NON-NLS-1$
            {
                @Override
                protected IStatus run(IProgressMonitor monitor)
                {
                    return Status.OK_STATUS;
                }
            };
            other.schedule();
            other.join();
            assertEquals("a job of another family is not a build", 0L, watch.events()); //$NON-NLS-1$
            Job job = familyJob(0);
            job.schedule();
            job.join();
            assertFalse("the finished build has left the queue", //$NON-NLS-1$
                BuildUtils.hasPendingJobs(Job.getJobManager(), List.of(family)));
            assertTrue("only the watch still knows a build ran", watch.events() > 0L); //$NON-NLS-1$
            assertFalse("it ended well", watch.buildFailed()); //$NON-NLS-1$
            assertFalse("and its end was notified before the join returned", watch.buildUnfinished()); //$NON-NLS-1$
        }
    }

    @Test
    public void testAWatchKeepsAFailedBuildOnRecordUntilTheSameJobRunsAgainAndEndsWell() throws Exception
    {
        AtomicReference<IStatus> outcome = new AtomicReference<>(Status.CANCEL_STATUS);
        Job job = new Job("test #1067 build that fails once") //$NON-NLS-1$
        {
            @Override
            protected IStatus run(IProgressMonitor monitor)
            {
                return outcome.get();
            }

            @Override
            public boolean belongsTo(Object candidate)
            {
                return candidate == family;
            }
        };
        job.setSystem(true);
        try (BuildUtils.BuildWatch watch = BuildUtils.watchJobFamilies(Job.getJobManager(), List.of(family)))
        {
            assertFalse(watch.buildFailed());
            job.schedule();
            job.join();
            awaitWatch("a build that ended canceled is on record", watch, true); //$NON-NLS-1$
            assertFalse("though it has left the queue", //$NON-NLS-1$
                BuildUtils.hasPendingJobs(Job.getJobManager(), List.of(family)));
            long afterFailure = watch.events();
            outcome.set(Status.OK_STATUS);
            job.schedule();
            job.join();
            awaitWatch("its next run ended well and made up for it", watch, false); //$NON-NLS-1$
            assertTrue("the count only grows", watch.events() > afterFailure); //$NON-NLS-1$
        }
    }

    /** The job manager notifies its listeners after a job has left the queue: wait, bounded, for the notification. */
    private static void awaitWatch(String message, BuildUtils.BuildWatch watch, boolean failed) throws Exception
    {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(CEILING_MS);
        while (watch.buildFailed() != failed && System.nanoTime() - deadline < 0)
        {
            Thread.sleep(10);
        }
        assertEquals(message, Boolean.valueOf(failed), Boolean.valueOf(watch.buildFailed()));
    }

    @Test
    public void testAValidationProbeThatFailsIsUnknownNotPending()
    {
        // Codex 4748076580: a probe that throws used to answer "not validated", which a caller waits on and asks
        // again. Every failure is UNKNOWN - the build queue, the manager lookup, the manager itself.
        IDerivedDataManager derivedData = mock(IDerivedDataManager.class);
        when(derivedData.isIdle()).thenThrow(new IllegalStateException("disposed")); //$NON-NLS-1$
        assertEquals(BuildUtils.Validation.UNKNOWN, BuildUtils.validationOf(() -> false, () -> derivedData));
        assertEquals(BuildUtils.Validation.UNKNOWN, BuildUtils.validationOf(() -> {
            throw new IllegalStateException("no job manager"); //$NON-NLS-1$
        }, () -> derivedData));
        assertEquals(BuildUtils.Validation.UNKNOWN, BuildUtils.validationOf(() -> false, () -> {
            throw new IllegalStateException("no provider"); //$NON-NLS-1$
        }));
        assertEquals("a manager that is not there cannot vouch for anything", BuildUtils.Validation.UNKNOWN, //$NON-NLS-1$
            BuildUtils.validationOf(() -> false, () -> null));
    }

    @Test
    public void testAValidationProbeAnswersFromTheBuildQueueFirstAndThenTheDerivedData()
    {
        IDerivedDataManager derivedData = mock(IDerivedDataManager.class);
        assertEquals(BuildUtils.Validation.PENDING, BuildUtils.validationOf(() -> true, () -> derivedData));
        verifyZeroInteractions(derivedData);
        assertEquals("the derived data is busy", BuildUtils.Validation.PENDING, //$NON-NLS-1$
            BuildUtils.validationOf(() -> false, () -> derivedData));
        when(derivedData.isIdle()).thenReturn(true);
        assertEquals("idle but not fully computed", BuildUtils.Validation.PENDING, //$NON-NLS-1$
            BuildUtils.validationOf(() -> false, () -> derivedData));
        when(derivedData.isAllComputed()).thenReturn(true);
        assertEquals(BuildUtils.Validation.VALIDATED, BuildUtils.validationOf(() -> false, () -> derivedData));
    }

    @Test
    public void testAWatchSeesABuildThatIsOnlyScheduledAndAClosedWatchSeesNothing()
    {
        BuildUtils.BuildWatch closed = BuildUtils.watchJobFamilies(Job.getJobManager(), List.of(family));
        closed.close();
        closed.close();
        try (BuildUtils.BuildWatch watch = BuildUtils.watchJobFamilies(Job.getJobManager(), List.of(family)))
        {
            Job sleeping = familyJob(-1);
            sleeping.schedule(60_000);
            assertTrue("a sleeping build was scheduled", watch.events() > 0L); //$NON-NLS-1$
            assertTrue("and has not ended", watch.buildUnfinished()); //$NON-NLS-1$
            long scheduled = watch.events();
            sleeping.cancel();
            assertFalse("a build canceled in the queue has ended", watch.buildUnfinished()); //$NON-NLS-1$
            assertTrue("without having validated anything", watch.buildFailed()); //$NON-NLS-1$
            assertTrue(watch.events() > scheduled);
        }
        assertEquals(0L, closed.events());
    }

    @Test
    public void testNoPendingJobReturnsAtOnce()
    {
        long start = System.nanoTime();
        assertEquals(BuildWait.DRAINED, BuildUtils.awaitJobFamilies(Job.getJobManager(), List.of(family), 5_000));
        assertTrue("nothing pending must not wait", elapsedMs(start) < 1_000); //$NON-NLS-1$
    }

    @Test
    public void testASleepingBuildIsWaitedForUntilItHasRun()
    {
        // The auto-build is scheduled with a delay: it is SLEEPING when the write that caused it
        // returns. A wait that skips sleeping jobs is the #935 race all over again.
        Job job = familyJob(300);
        job.schedule(700);
        long start = System.nanoTime();

        BuildWait outcome = BuildUtils.awaitJobFamilies(Job.getJobManager(), List.of(family), CEILING_MS);

        assertEquals("the build finished well inside the deadline", BuildWait.DRAINED, outcome); //$NON-NLS-1$
        assertNotNull("the wait must not return before the scheduled build has run", job.getResult()); //$NON-NLS-1$
        assertTrue("the wait covered the delay and the run", elapsedMs(start) >= 900); //$NON-NLS-1$
    }

    @Test
    public void testABuildOutlivingTheDeadlineIsReportedNotWaitedOut()
    {
        Job job = familyJob(-1);
        job.schedule();
        long start = System.nanoTime();

        BuildWait outcome = BuildUtils.awaitJobFamilies(Job.getJobManager(), List.of(family), 800);

        long elapsed = elapsedMs(start);
        assertEquals("a build still running at the deadline is not a drained build", //$NON-NLS-1$
            BuildWait.TIMED_OUT, outcome);
        assertNull("the build is still running", job.getResult()); //$NON-NLS-1$
        assertTrue("the wait honoured its deadline (" + elapsed + " ms)", //$NON-NLS-1$ //$NON-NLS-2$
            elapsed >= 700 && elapsed < 10_000);
    }

    @Test
    public void testOneDeadlineCoversEveryFamily()
    {
        Object second = new Object();
        Job first = familyJob(-1);
        first.schedule();
        long start = System.nanoTime();

        // The first family never drains; the second must not get a fresh deadline of its own.
        BuildWait outcome = BuildUtils.awaitJobFamilies(Job.getJobManager(), List.of(family, second), 600);

        assertEquals(BuildWait.TIMED_OUT, outcome);
        assertTrue(elapsedMs(start) < 10_000);
    }

    @Test
    public void testAnInterruptedCallerDoesNotWait()
    {
        Job job = familyJob(-1);
        job.schedule();
        Thread.currentThread().interrupt();
        try
        {
            long start = System.nanoTime();
            assertEquals(BuildWait.INTERRUPTED,
                BuildUtils.awaitJobFamilies(Job.getJobManager(), List.of(family), CEILING_MS));
            assertTrue(elapsedMs(start) < 5_000);
            assertTrue("the interrupt must be kept for the caller", Thread.currentThread().isInterrupted()); //$NON-NLS-1$
        }
        finally
        {
            Thread.interrupted();
        }
    }

    @Test
    public void testACanceledBuildIsNotADrainedOne()
    {
        // AutoBuildJob.run returns CANCEL_STATUS for a build canceled outright (an INTERRUPTED one
        // reschedules itself and is waited for): the index it should have written is stale.
        Job job = familyJob(100, Status.CANCEL_STATUS);
        job.schedule();

        assertEquals(BuildWait.FAILED, BuildUtils.awaitJobFamilies(Job.getJobManager(), List.of(family), CEILING_MS));
    }

    @Test
    public void testAFailedBuildIsNotADrainedOne()
    {
        // A builder exception ends AutoBuildJob.run with the CoreException's (error) status.
        Job job = familyJob(100, new Status(IStatus.ERROR, "test", "builder failed")); //$NON-NLS-1$ //$NON-NLS-2$
        job.schedule();

        assertEquals(BuildWait.FAILED, BuildUtils.awaitJobFamilies(Job.getJobManager(), List.of(family), CEILING_MS));
    }

    @Test
    public void testAWarningBuildIsStillDrained()
    {
        Job job = familyJob(100, new Status(IStatus.WARNING, "test", "builder warned")); //$NON-NLS-1$ //$NON-NLS-2$
        job.schedule();

        assertEquals(BuildWait.DRAINED, BuildUtils.awaitJobFamilies(Job.getJobManager(), List.of(family), CEILING_MS));
    }

    @Test
    public void testAPendingBuildUnderASuspendedManagerIsRefusedWithoutJoining()
    {
        // IJobManager.join waits only for RUNNING jobs while the manager is suspended (JobManager
        // selects state mask 4 instead of 7), so joining would return with the build still asleep.
        List<String> calls = new ArrayList<>();
        IJobManager manager = fakeManager(calls, true, Map.of(family, new int[] {1}));

        assertEquals(BuildWait.SUSPENDED, BuildUtils.awaitJobFamilies(manager, List.of(family), CEILING_MS));
        assertTrue("a suspended manager must not be joined: " + calls, !calls.contains("join:A")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testASuspendedManagerWithNothingPendingIsDrained()
    {
        IJobManager manager = fakeManager(new ArrayList<>(), true, Map.of(family, new int[] {0}));

        assertEquals(BuildWait.DRAINED, BuildUtils.awaitJobFamilies(manager, List.of(family), CEILING_MS));
    }

    @Test
    public void testAnEarlierFamilyIsCheckedAgainAfterALaterOneWasJoined()
    {
        // Family A drains, then B is joined - and meanwhile a new build was scheduled in A. One pass
        // in order would return DRAINED with A's build still asleep.
        Object second = new Object();
        List<String> calls = new ArrayList<>();
        // find(A) answers pending, pending again (scheduled while B was joined), then empty.
        IJobManager manager = fakeManager(calls, false,
            Map.of(family, new int[] {1, 1, 0}, second, new int[] {1, 0}));

        assertEquals(BuildWait.DRAINED, BuildUtils.awaitJobFamilies(manager, List.of(family, second), CEILING_MS));
        assertEquals("A must be joined again after B: " + calls, 2, //$NON-NLS-1$
            calls.stream().filter("join:A"::equals).count());
    }

    @Test
    public void testAnInterruptDuringTheJoinIsReportedAsAnInterruptNotATimeout()
    {
        Job pending = familyJob(0);
        IJobManager manager = (IJobManager)Proxy.newProxyInstance(IJobManager.class.getClassLoader(),
            new Class<?>[] {IJobManager.class}, (proxy, method, args) -> {
                switch (method.getName())
                {
                case "find": //$NON-NLS-1$
                    return new Job[] {pending};
                case "isSuspended": //$NON-NLS-1$
                    return false;
                case "join": //$NON-NLS-1$
                    throw new InterruptedException();
                default:
                    throw new UnsupportedOperationException(method.getName());
                }
            });
        try
        {
            assertEquals(BuildWait.INTERRUPTED, BuildUtils.awaitJobFamilies(manager, List.of(family), CEILING_MS));
            assertTrue("the interrupt must be restored for the caller", Thread.currentThread().isInterrupted()); //$NON-NLS-1$
        }
        finally
        {
            Thread.interrupted();
        }
    }

    /**
     * A stand-in job manager: {@code find} answers, per family, the next count of pending jobs from
     * its script (the last entry repeats); {@code join} returns at once and is recorded.
     */
    private IJobManager fakeManager(List<String> calls, boolean suspended, Map<Object, int[]> script)
    {
        Map<Object, int[]> cursor = new java.util.HashMap<>();
        for (Object key : script.keySet())
        {
            cursor.put(key, new int[] {0});
        }
        return (IJobManager)Proxy.newProxyInstance(IJobManager.class.getClassLoader(),
            new Class<?>[] {IJobManager.class}, (proxy, method, args) -> {
                String label = args != null && args.length > 0 && args[0] == family ? "A" : "B"; //$NON-NLS-1$ //$NON-NLS-2$
                switch (method.getName())
                {
                case "find": //$NON-NLS-1$
                {
                    int[] counts = script.get(args[0]);
                    int[] at = cursor.get(args[0]);
                    int n = counts[Math.min(at[0], counts.length - 1)];
                    at[0]++;
                    calls.add("find:" + label + "=" + n); //$NON-NLS-1$ //$NON-NLS-2$
                    Job[] jobs = new Job[n];
                    for (int i = 0; i < n; i++)
                    {
                        jobs[i] = familyJob(0);
                    }
                    return jobs;
                }
                case "join": //$NON-NLS-1$
                    calls.add("join:" + label); //$NON-NLS-1$
                    return null;
                case "isSuspended": //$NON-NLS-1$
                    return suspended;
                default:
                    throw new UnsupportedOperationException(method.getName());
                }
            });
    }

    private static long elapsedMs(long start)
    {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }
}
