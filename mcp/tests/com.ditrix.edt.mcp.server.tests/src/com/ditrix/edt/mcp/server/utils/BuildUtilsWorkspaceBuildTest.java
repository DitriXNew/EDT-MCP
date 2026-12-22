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
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyZeroInteractions;
import static org.mockito.Mockito.when;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResourceStatus;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.MultiStatus;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.IJobChangeListener;
import org.eclipse.core.runtime.jobs.IJobManager;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.MultiRule;
import org.junit.After;
import org.junit.Test;
import org.mockito.stubbing.Answer;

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

    @Test
    public void testScopedWatchTracksAllBuildsButOnlyTargetFailuresFromTheDoneEvent()
    {
        IProject target = projectRule("/Target"); //$NON-NLS-1$
        Job job = familyJob(0);
        AtomicReference<IJobChangeListener> listener = new AtomicReference<>();
        IJobChangeEvent event = mock(IJobChangeEvent.class);
        when(event.getJob()).thenReturn(job);
        IResourceStatus targetFailure = mock(IResourceStatus.class);
        when(targetFailure.matches(IStatus.ERROR | IStatus.CANCEL)).thenReturn(true);
        when(targetFailure.matches(IStatus.ERROR)).thenReturn(true);
        when(targetFailure.getPath()).thenReturn(new Path("/Target/src/Configuration.mdo")); //$NON-NLS-1$
        when(targetFailure.getChildren()).thenReturn(new IStatus[0]);
        IResourceStatus otherFailure = mock(IResourceStatus.class);
        when(otherFailure.matches(IStatus.ERROR | IStatus.CANCEL)).thenReturn(true);
        when(otherFailure.matches(IStatus.ERROR)).thenReturn(true);
        when(otherFailure.getPath()).thenReturn(new Path("/TargetOther/src/Configuration.mdo")); //$NON-NLS-1$
        when(otherFailure.getChildren()).thenReturn(new IStatus[0]);
        try (BuildUtils.BuildWatch watch = BuildUtils.watchJobFamilies(
            queueOf(listener, () -> new Job[0]), List.of(family),
            (ended, result) -> BuildUtils.buildOutcomeForProject(ended, target, result)))
        {
            listener.get().scheduled(event);
            assertTrue(watch.snapshot().unfinished());
            when(event.getResult()).thenReturn(otherFailure);
            listener.get().done(event);
            assertEquals(2L, watch.snapshot().events());
            assertFalse(watch.snapshot().unfinished());
            assertFalse(watch.snapshot().failed());
            // The Job itself has no stored result; attribution must use the actual done-event status.
            assertNull(job.getResult());
            listener.get().scheduled(event);
            when(event.getResult()).thenReturn(targetFailure);
            listener.get().done(event);
            assertTrue(watch.snapshot().failed());
            listener.get().scheduled(event);
            job.setRule(target);
            when(event.getResult()).thenReturn(Status.OK_STATUS);
            listener.get().done(event);
            assertFalse(watch.snapshot().failed());
            assertEquals(6L, watch.snapshot().events());
        }
    }

    @Test
    public void testProjectFailureLatchChangesOnlyOnObservedTargetFailureOrSuccess()
    {
        IProject target = projectRule("/Target"); //$NON-NLS-1$
        IProject other = projectRule("/Other"); //$NON-NLS-1$
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.contains(root)).thenReturn(true);
        when(root.isConflicting(root)).thenReturn(true);
        Job job = familyJob(0);
        AtomicReference<IJobChangeListener> listener = new AtomicReference<>();
        IJobChangeEvent event = mock(IJobChangeEvent.class);
        when(event.getJob()).thenReturn(job);
        try (BuildUtils.BuildWatch watch = BuildUtils.watchJobFamilies(
            queueOf(listener, () -> new Job[0]), List.of(family),
            (ended, result) -> BuildUtils.buildOutcomeForProject(ended, target, result)))
        {
            long events = 0;
            for (ISchedulingRule broad : java.util.Arrays.asList(root,
                new MultiRule(new ISchedulingRule[] {target, other}), null))
            {
                for (int severity : new int[] {IStatus.ERROR, IStatus.CANCEL})
                {
                    job.setRule(target);
                    when(event.getResult()).thenReturn(new Status(severity, "test", "target failed")); //$NON-NLS-1$ //$NON-NLS-2$
                    listener.get().done(event);
                    events++;
                    assertTrue(watch.snapshot().failed());
                    job.setRule(broad);
                    for (IStatus unobserved : java.util.Arrays.asList(
                        resourceFailure(severity, "/Other/src/module.bsl"), //$NON-NLS-1$
                        new Status(severity, "test", "unattributed"), Status.OK_STATUS, //$NON-NLS-1$ //$NON-NLS-2$
                        new Status(IStatus.WARNING, "test", "warning"), null)) //$NON-NLS-1$ //$NON-NLS-2$
                    {
                        listener.get().scheduled(event);
                        assertTrue(watch.snapshot().unfinished());
                        when(event.getResult()).thenReturn(unobserved);
                        listener.get().done(event);
                        events += 2;
                        assertTrue("unattributed run must preserve the target failure", watch.snapshot().failed()); //$NON-NLS-1$
                        assertFalse(watch.snapshot().unfinished());
                        assertEquals(events, watch.snapshot().events());
                    }
                    job.setRule(other);
                    when(event.getResult()).thenReturn(Status.OK_STATUS);
                    listener.get().done(event);
                    events++;
                    assertTrue(watch.snapshot().failed());
                    job.setRule(target);
                    listener.get().done(event);
                    events++;
                    assertFalse("observed successful target run clears its failure", watch.snapshot().failed()); //$NON-NLS-1$
                    assertEquals(events, watch.snapshot().events());
                }
            }
        }
    }

    @Test
    public void testUnscopedWatchRetainsIndependentJobFailures()
    {
        AtomicReference<IJobChangeListener> listener = new AtomicReference<>();
        IJobChangeEvent event = mock(IJobChangeEvent.class);
        Job failed = familyJob(0);
        Job successful = familyJob(0);
        try (BuildUtils.BuildWatch watch = BuildUtils.watchJobFamilies(
            queueOf(listener, () -> new Job[0]), List.of(family)))
        {
            when(event.getJob()).thenReturn(failed);
            when(event.getResult()).thenReturn(Status.CANCEL_STATUS);
            listener.get().done(event);
            assertTrue(watch.snapshot().failed());
            when(event.getJob()).thenReturn(successful);
            when(event.getResult()).thenReturn(Status.OK_STATUS);
            listener.get().done(event);
            assertTrue(watch.snapshot().failed());
            when(event.getJob()).thenReturn(failed);
            listener.get().done(event);
            assertFalse(watch.snapshot().failed());
        }
    }

    @Test
    public void testFailedWatchAttributionCannotBecomeAnEmptySuccessfulSnapshot()
    {
        AtomicReference<IJobChangeListener> listener = new AtomicReference<>();
        IJobChangeEvent event = mock(IJobChangeEvent.class);
        when(event.getJob()).thenReturn(familyJob(0));
        when(event.getResult()).thenReturn(Status.CANCEL_STATUS);
        try (BuildUtils.BuildWatch watch = BuildUtils.watchJobFamilies(
            queueOf(listener, () -> new Job[0]), List.of(family), (job, result) -> {
                throw new IllegalStateException("project is unavailable"); //$NON-NLS-1$
            }))
        {
            listener.get().done(event);
            org.junit.Assert.assertThrows(IllegalStateException.class, watch::snapshot);
        }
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

    /**
     * A job manager that only keeps the watch's listener and answers {@code find} from a script, so a test delivers
     * every notification itself, at the moment it chooses.
     */
    private static IJobManager queueOf(AtomicReference<IJobChangeListener> listener, Supplier<Job[]> queue)
    {
        return (IJobManager)Proxy.newProxyInstance(IJobManager.class.getClassLoader(),
            new Class<?>[] { IJobManager.class }, (proxy, method, args) -> {
                switch (method.getName())
                {
                case "addJobChangeListener": //$NON-NLS-1$
                    listener.set((IJobChangeListener)args[0]);
                    return null;
                case "removeJobChangeListener": //$NON-NLS-1$
                    listener.set(null);
                    return null;
                case "find": //$NON-NLS-1$
                    return queue.get();
                default:
                    throw new UnsupportedOperationException(method.getName());
                }
            });
    }

    /**
     * A build job that calls back at the moment the watch files it: the watch keeps its jobs in hash sets, so it
     * asks for the job's hash code in the middle of applying a notification.
     */
    private final class FiledJob extends Job
    {
        Runnable whileFiled;

        FiledJob()
        {
            super("test #1067 build filed by a watch"); //$NON-NLS-1$
        }

        @Override
        protected IStatus run(IProgressMonitor monitor)
        {
            return Status.OK_STATUS;
        }

        @Override
        public boolean belongsTo(Object candidate)
        {
            return candidate == family;
        }

        @Override
        public int hashCode()
        {
            Runnable callback = whileFiled;
            if (callback != null)
            {
                callback.run();
            }
            return super.hashCode();
        }

        @Override
        public boolean equals(Object other)
        {
            return this == other;
        }
    }

    private static void deliver(IJobChangeListener listener, String notification, IJobChangeEvent event)
    {
        switch (notification)
        {
        case "scheduled": //$NON-NLS-1$
            listener.scheduled(event);
            break;
        case "awake": //$NON-NLS-1$
            listener.awake(event);
            break;
        case "sleeping": //$NON-NLS-1$
            listener.sleeping(event);
            break;
        case "aboutToRun": //$NON-NLS-1$
            listener.aboutToRun(event);
            break;
        case "running": //$NON-NLS-1$
            listener.running(event);
            break;
        default:
            listener.done(event);
            break;
        }
    }

    @Test
    public void testANotificationIsNeverSeenHalfAppliedByAReaderOnAnotherThread() throws Exception
    {
        // Codex 4749840526 (and 4748943045 before it): the watch wrote its count, its unfinished builds and its
        // failed builds one after another without a lock, so a reader between two of the writes saw a build that
        // was unfinished but not counted yet, or counted but with its outcome not on record. Here a reader on
        // another thread asks exactly while each notification is being applied, and must see all of it.
        for (String notification : List.of("scheduled", "awake", "sleeping", "aboutToRun", "running", "done")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        {
            boolean ends = "done".equals(notification); //$NON-NLS-1$
            AtomicReference<IJobChangeListener> listener = new AtomicReference<>();
            FiledJob job = new FiledJob();
            IJobChangeEvent event = mock(IJobChangeEvent.class);
            when(event.getJob()).thenReturn(job);
            when(event.getResult()).thenReturn(Status.CANCEL_STATUS);
            try (BuildUtils.BuildWatch watch =
                BuildUtils.watchJobFamilies(queueOf(listener, () -> new Job[0]), List.of(family)))
            {
                if (ends)
                {
                    listener.get().scheduled(event);
                }
                long before = watch.events();
                List<Thread> readers = new ArrayList<>();
                List<String> seen = java.util.Collections.synchronizedList(new ArrayList<>());
                job.whileFiled = () -> {
                    Thread reader = new Thread(() -> seen.add(watch.events() - before + " unfinished=" //$NON-NLS-1$
                        + watch.buildUnfinished() + " failed=" + watch.buildFailed())); //$NON-NLS-1$
                    readers.add(reader);
                    reader.start();
                    try
                    {
                        // A reader that is let through answers within this; one that has to wait for the
                        // notification answers after it.
                        reader.join(100);
                    }
                    catch (InterruptedException e)
                    {
                        Thread.currentThread().interrupt();
                    }
                };
                deliver(listener.get(), notification, event);
                job.whileFiled = null;
                for (Thread reader : readers)
                {
                    reader.join(CEILING_MS);
                }
                assertFalse(notification + ": the watch was asked while it applied the notification", //$NON-NLS-1$
                    seen.isEmpty());
                for (String reading : seen)
                {
                    assertEquals(notification, "1 unfinished=" + !ends + " failed=" + ends, reading); //$NON-NLS-1$ //$NON-NLS-2$
                }
            }
        }
    }

    @Test
    public void testABuildAlreadyInTheQueueWhenTheWatchOpensIsUnfinishedUntilItsEndIsNotified()
    {
        // Nothing of this build is ever notified to the watch but its end: it was scheduled before the watch
        // listened. When it leaves the queue the probe finds the queue empty while its outcome is still on its way.
        Job sleeping = familyJob(-1);
        sleeping.schedule(60_000);
        try (BuildUtils.BuildWatch watch = BuildUtils.watchJobFamilies(Job.getJobManager(), List.of(family)))
        {
            assertEquals("nothing was notified to this watch", 0L, watch.events()); //$NON-NLS-1$
            assertTrue("yet the end of the build in the queue is still to come", watch.buildUnfinished()); //$NON-NLS-1$
            sleeping.cancel();
            assertFalse(watch.buildUnfinished());
            assertTrue("and it came with its outcome", watch.buildFailed()); //$NON-NLS-1$
            assertTrue(watch.events() > 0L);
        }
    }

    @Test
    public void testABuildThatEndsWhileTheWatchIsBeingOpenedIsNotLeftUnfinished()
    {
        Job job = familyJob(0);
        IJobChangeEvent ended = mock(IJobChangeEvent.class);
        when(ended.getJob()).thenReturn(job);
        when(ended.getResult()).thenReturn(Status.OK_STATUS);
        // The build is in the queue when the watch asks for it, and its end is notified before the answer is back:
        // filing it as unfinished now would leave it so for good, and no check of the call would ever pass.
        AtomicReference<IJobChangeListener> listener = new AtomicReference<>();
        try (BuildUtils.BuildWatch watch = BuildUtils.watchJobFamilies(queueOf(listener, () -> {
            listener.get().done(ended);
            return new Job[] { job };
        }), List.of(family)))
        {
            assertFalse("it has ended: its end is not still to come", watch.buildUnfinished()); //$NON-NLS-1$
            assertEquals(1L, watch.events());
            assertFalse(watch.buildFailed());
        }
        // Scheduled again before the answer is back, it is unfinished - by that notification.
        AtomicReference<IJobChangeListener> second = new AtomicReference<>();
        try (BuildUtils.BuildWatch watch = BuildUtils.watchJobFamilies(queueOf(second, () -> {
            second.get().done(ended);
            second.get().scheduled(ended);
            return new Job[] { job };
        }), List.of(family)))
        {
            assertTrue(watch.buildUnfinished());
            assertEquals(2L, watch.events());
            second.get().done(ended);
            assertFalse(watch.buildUnfinished());
        }
    }

    @Test
    public void testADerivedDataWaitWithNoTimeLeftNeverReachesThePlatform() throws Exception
    {
        // EDT's DerivedDataManager.waitCompletion reads a timeout that is not positive as "no limit" and waits on
        // Object.wait() until the last computation ends: the caller whose time ran out would never come back.
        IDerivedDataManager derivedData = mock(IDerivedDataManager.class);
        when(derivedData.waitAllComputations(org.mockito.ArgumentMatchers.anyLong())).thenReturn(true);
        assertEquals(BuildUtils.DerivedDataState.PENDING, BuildUtils.derivedDataStateOf("P", () -> derivedData, 0L)); //$NON-NLS-1$
        assertEquals(BuildUtils.DerivedDataState.PENDING, BuildUtils.derivedDataStateOf("P", () -> derivedData, -1L)); //$NON-NLS-1$
        assertEquals(BuildUtils.DerivedDataState.PENDING,
            BuildUtils.derivedDataStateWithin("NoTimeLeft", () -> derivedData, 0L)); //$NON-NLS-1$
        assertEquals(BuildUtils.DerivedDataState.PENDING, BuildUtils.awaitDerivedDataWithin(null, -5L));
        org.mockito.Mockito.verifyZeroInteractions(derivedData);
        assertEquals(BuildUtils.DerivedDataState.COMPUTED, BuildUtils.derivedDataStateOf("P", () -> derivedData, 1L)); //$NON-NLS-1$
    }

    @Test
    public void testTheBoundedDerivedDataWaitComesBackAtItsDeadlineWhateverThePlatformDoes() throws Exception
    {
        // the platform wait ignores its timeout (its first leg waits with none): the caller is back anyway
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        IDerivedDataManager stuck = mock(IDerivedDataManager.class);
        when(stuck.waitAllComputations(org.mockito.ArgumentMatchers.anyLong())).thenAnswer(call -> {
            entered.countDown();
            release.await(30, java.util.concurrent.TimeUnit.SECONDS);
            return true;
        });
        try
        {
            long start = System.nanoTime();
            assertEquals(BuildUtils.DerivedDataState.PENDING,
                BuildUtils.derivedDataStateWithin("StuckDerivedData", () -> stuck, 2_000L)); //$NON-NLS-1$
            long waitedMs = (System.nanoTime() - start) / 1_000_000L;
            assertTrue("back at the deadline, waited " + waitedMs, waitedMs < 10_000L); //$NON-NLS-1$
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
            // the platform wait of that project is still out: a second one is not started behind it
            IDerivedDataManager second = mock(IDerivedDataManager.class);
            assertEquals(BuildUtils.DerivedDataState.PENDING,
                BuildUtils.derivedDataStateWithin("StuckDerivedData", () -> second, 2_000L)); //$NON-NLS-1$
            org.mockito.Mockito.verifyZeroInteractions(second);
        }
        finally
        {
            release.countDown();
        }

        // a wait that comes back in time gives its own answer, and what could not be asked is not "pending"
        IDerivedDataManager quick = mock(IDerivedDataManager.class);
        when(quick.waitAllComputations(org.mockito.ArgumentMatchers.anyLong())).thenReturn(true);
        assertEquals(BuildUtils.DerivedDataState.COMPUTED,
            BuildUtils.derivedDataStateWithin("QuickDerivedData", () -> quick, 5_000L)); //$NON-NLS-1$
        assertEquals(BuildUtils.DerivedDataState.UNOBSERVABLE,
            BuildUtils.derivedDataStateWithin("NoDerivedData", () -> null, 5_000L)); //$NON-NLS-1$
    }

    @Test
    public void testADerivedDataWaitKeepsADeadlineApartFromAWaitThatCouldNotBeMade() throws Exception
    {
        // Codex 4749840532: the wait answered a boolean, so a manager that is not there and a platform call that
        // threw read the same as a deadline that passed.
        IDerivedDataManager derivedData = mock(IDerivedDataManager.class);
        assertEquals("the deadline passed", BuildUtils.DerivedDataState.PENDING, //$NON-NLS-1$
            BuildUtils.derivedDataStateOf("P", () -> derivedData, 5L)); //$NON-NLS-1$
        when(derivedData.waitAllComputations(5L)).thenReturn(true);
        assertEquals(BuildUtils.DerivedDataState.COMPUTED, BuildUtils.derivedDataStateOf("P", () -> derivedData, 5L)); //$NON-NLS-1$
        when(derivedData.waitAllComputations(5L)).thenThrow(new IllegalStateException("disposed")); //$NON-NLS-1$
        assertEquals(BuildUtils.DerivedDataState.UNOBSERVABLE,
            BuildUtils.derivedDataStateOf("P", () -> derivedData, 5L)); //$NON-NLS-1$
        assertEquals("a manager that is not there", BuildUtils.DerivedDataState.UNOBSERVABLE, //$NON-NLS-1$
            BuildUtils.derivedDataStateOf("P", () -> null, 5L)); //$NON-NLS-1$
        assertEquals(BuildUtils.DerivedDataState.UNOBSERVABLE, BuildUtils.derivedDataStateOf("P", () -> { //$NON-NLS-1$
            throw new IllegalStateException("no provider"); //$NON-NLS-1$
        }, 5L));
        assertEquals("a project that is gone", BuildUtils.DerivedDataState.UNOBSERVABLE, //$NON-NLS-1$
            BuildUtils.derivedDataStateJoining("?", () -> BuildUtils.resolveDerivedDataManager(null), 5_000L, //$NON-NLS-1$
                () -> 0L));
        IDerivedDataManager untouched = mock(IDerivedDataManager.class);
        Thread.currentThread().interrupt();
        try
        {
            assertEquals("an interrupted thread does not wait at all", BuildUtils.DerivedDataState.UNOBSERVABLE, //$NON-NLS-1$
                BuildUtils.derivedDataStateOf("P", () -> untouched, 5L)); //$NON-NLS-1$
        }
        finally
        {
            assertTrue("the interrupt is kept", Thread.interrupted()); //$NON-NLS-1$
        }
        verifyZeroInteractions(untouched);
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

    /** EDT's derived data reads idle and computed until it has taken a requested check out of its queue. */
    @Test
    public void testARequestedCheckStillInEdtsQueueIsPending()
    {
        AtomicBoolean handedOver = new AtomicBoolean();
        IDerivedDataManager derivedData = mock(IDerivedDataManager.class);
        when(derivedData.updateDerivedData(any(), anyLong(), any())).thenAnswer(call -> {
            handedOver.set(true);
            return true;
        });
        when(derivedData.isIdle()).thenAnswer(call -> !handedOver.get());
        when(derivedData.isAllComputed()).thenAnswer(call -> !handedOver.get());

        assertEquals(BuildUtils.Validation.PENDING,
            BuildUtils.validationOfRequestedChecks(() -> false, () -> derivedData, 1000L));
    }

    @Test
    public void testAFailedHandOverOfRequestedChecksIsUnknown()
    {
        assertEquals(BuildUtils.Validation.UNKNOWN, validationAfterHandOver(1000L, call -> {
            throw new IllegalStateException("disposed"); //$NON-NLS-1$
        }));
    }

    /** Refused, or out of time: EDT answers {@code true} to the second one too. */
    @Test
    public void testAnUnconfirmedHandOverOfRequestedChecksIsPending()
    {
        assertEquals(BuildUtils.Validation.PENDING, validationAfterHandOver(1000L, call -> false));
        assertEquals(BuildUtils.Validation.PENDING, validationAfterHandOver(0L, call -> true));
    }

    @Test
    public void testAnInterruptDuringTheHandOverIsNeverValidated()
    {
        try
        {
            assertEquals(BuildUtils.Validation.PENDING, validationAfterHandOver(1000L, call -> {
                Thread.currentThread().interrupt();
                return true;
            }));
        }
        finally
        {
            assertTrue("the caller still sees the interrupt", Thread.interrupted()); //$NON-NLS-1$
        }
    }

    /** The probe over derived data that reads idle and computed whatever the hand-over did. */
    private static BuildUtils.Validation validationAfterHandOver(long timeoutMs, Answer<Boolean> handOver)
    {
        IDerivedDataManager derivedData = mock(IDerivedDataManager.class);
        when(derivedData.updateDerivedData(any(), anyLong(), any())).thenAnswer(handOver);
        when(derivedData.isIdle()).thenReturn(true);
        when(derivedData.isAllComputed()).thenReturn(true);
        return BuildUtils.validationOfRequestedChecks(() -> false, () -> derivedData, timeoutMs);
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
    public void testProjectWaitIgnoresUnrelatedErrorsAndCancellations() throws Exception
    {
        IProject target = mock(IProject.class);
        when(target.getFullPath()).thenReturn(new Path("/Target")); //$NON-NLS-1$
        for (IStatus failure : List.of(Status.CANCEL_STATUS,
            new Status(IStatus.ERROR, "test", "unscoped workspace failure"), //$NON-NLS-1$ //$NON-NLS-2$
            resourceFailure(IStatus.ERROR, "/Other/src/module.bsl"), //$NON-NLS-1$
            resourceFailure(IStatus.CANCEL, "/TargetOther/src/module.bsl"))) //$NON-NLS-1$
        {
            Job job = familyJob(0, failure);
            IJobManager manager = completingManager(job);
            assertEquals(BuildWait.DRAINED, BuildUtils.awaitJobFamilies(manager, List.of(family), CEILING_MS,
                joined -> BuildUtils.failedForProject(joined, target)));
            assertNotNull(job.getResult());
            assertFalse(BuildUtils.failedForProject(job, target));
        }
    }

    @Test
    public void testProjectWaitKeepsTargetErrorsAndCancellationsIncludingNestedStatuses() throws Exception
    {
        IProject target = mock(IProject.class);
        when(target.getFullPath()).thenReturn(new Path("/Target")); //$NON-NLS-1$
        when(target.contains(target)).thenReturn(true);
        when(target.isConflicting(target)).thenReturn(true);
        for (int severity : new int[] {IStatus.ERROR, IStatus.CANCEL})
        {
            IStatus nested = new MultiStatus("test", 0, new IStatus[] { //$NON-NLS-1$
                resourceFailure(severity, "/Other/src/module.bsl"), //$NON-NLS-1$
                new MultiStatus("test", 0, new IStatus[] { //$NON-NLS-1$
                    resourceFailure(severity, "/Target/src/module.bsl")}, "nested", null)}, "build", null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            Job job = familyJob(0, nested);
            assertEquals(BuildWait.FAILED,
                BuildUtils.awaitJobFamilies(completingManager(job), List.of(family), CEILING_MS,
                    joined -> BuildUtils.failedForProject(joined, target)));
        }
        Job cancelled = familyJob(0, Status.CANCEL_STATUS);
        cancelled.setRule(target);
        assertEquals(BuildWait.FAILED,
            BuildUtils.awaitJobFamilies(completingManager(cancelled), List.of(family), CEILING_MS,
                joined -> BuildUtils.failedForProject(joined, target)));
    }

    private static IResourceStatus resourceFailure(int severity, String path)
    {
        IResourceStatus status = mock(IResourceStatus.class);
        when(status.matches(IStatus.ERROR | IStatus.CANCEL)).thenReturn(true);
        when(status.matches(IStatus.ERROR)).thenReturn(severity == IStatus.ERROR);
        when(status.getSeverity()).thenReturn(severity);
        when(status.getChildren()).thenReturn(new IStatus[0]);
        when(status.getPath()).thenReturn(new Path(path));
        return status;
    }

    @Test
    public void testProjectWaitScopesBroadRulesByAffectedStatusPaths() throws Exception
    {
        IProject target = projectRule("/Target"); //$NON-NLS-1$
        IProject other = projectRule("/Other"); //$NON-NLS-1$
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.contains(root)).thenReturn(true);
        when(root.contains(target)).thenReturn(true);
        when(root.isConflicting(root)).thenReturn(true);
        for (ISchedulingRule rule : java.util.Arrays.asList(root,
            new MultiRule(new ISchedulingRule[] {other, target}), null))
        {
            for (int severity : new int[] {IStatus.ERROR, IStatus.CANCEL})
            {
                IStatus unscoped = new Status(severity, "test", "unscoped build failure"); //$NON-NLS-1$ //$NON-NLS-2$
                IStatus otherFailure = resourceFailure(severity, "/Other/src/module.bsl"); //$NON-NLS-1$
                IStatus targetFailure = resourceFailure(severity, "/Target/src/module.bsl"); //$NON-NLS-1$
                IStatus nested = new MultiStatus("test", 0, new IStatus[] {otherFailure, //$NON-NLS-1$
                    new MultiStatus("test", 0, new IStatus[] {targetFailure}, "nested", null)}, "build", null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                for (IStatus failure : List.of(unscoped, otherFailure, targetFailure, nested))
                {
                    Job job = familyJob(0, failure);
                    job.setRule(rule);
                    BuildWait expected = failure == targetFailure || failure == nested
                        ? BuildWait.FAILED : BuildWait.DRAINED;
                    assertEquals(expected,
                        BuildUtils.awaitJobFamilies(completingManager(job), List.of(family), CEILING_MS,
                            joined -> BuildUtils.failedForProject(joined, target)));
                    assertNotNull("DRAINED requires observing the joined job finish", job.getResult()); //$NON-NLS-1$
                }
            }
        }
    }

    @Test
    public void testScopedWatchUsesStatusPathsForWorkspaceAndMixedRules()
    {
        IProject target = projectRule("/Target"); //$NON-NLS-1$
        IProject other = projectRule("/Other"); //$NON-NLS-1$
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.contains(root)).thenReturn(true);
        when(root.contains(target)).thenReturn(true);
        when(root.isConflicting(root)).thenReturn(true);
        for (ISchedulingRule rule : java.util.Arrays.asList(root,
            new MultiRule(new ISchedulingRule[] {other, target}), null))
        {
            Job job = familyJob(0);
            job.setRule(rule);
            AtomicReference<IJobChangeListener> listener = new AtomicReference<>();
            IJobChangeEvent event = mock(IJobChangeEvent.class);
            when(event.getJob()).thenReturn(job);
            try (BuildUtils.BuildWatch watch = BuildUtils.watchJobFamilies(
                queueOf(listener, () -> new Job[0]), List.of(family),
                (ended, result) -> BuildUtils.buildOutcomeForProject(ended, target, result)))
            {
                long events = 0;
                for (int severity : new int[] {IStatus.ERROR, IStatus.CANCEL})
                {
                    IStatus targetFailure = resourceFailure(severity, "/Target/src/module.bsl"); //$NON-NLS-1$
                    IStatus nested = new MultiStatus("test", 0, new IStatus[] { //$NON-NLS-1$
                        resourceFailure(severity, "/Other/src/module.bsl"), //$NON-NLS-1$
                        new MultiStatus("test", 0, new IStatus[] {targetFailure}, "nested", null)}, "build", null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    for (IStatus failure : List.of(targetFailure, nested,
                        resourceFailure(severity, "/TargetOther/src/module.bsl"), //$NON-NLS-1$
                        resourceFailure(severity, "/Other/src/module.bsl"), //$NON-NLS-1$
                        new Status(severity, "test", "unscoped build failure"))) //$NON-NLS-1$ //$NON-NLS-2$
                    {
                        listener.get().scheduled(event);
                        assertTrue(watch.snapshot().unfinished());
                        when(event.getResult()).thenReturn(failure);
                        listener.get().done(event);
                        assertEquals(events += 2, watch.snapshot().events());
                        assertFalse(watch.snapshot().unfinished());
                        assertEquals(failure == targetFailure || failure == nested, watch.snapshot().failed());
                        assertNull("the done event is the only failure evidence", job.getResult()); //$NON-NLS-1$
                        job.setRule(target);
                        when(event.getResult()).thenReturn(Status.OK_STATUS);
                        listener.get().done(event);
                        events++;
                        assertFalse(watch.snapshot().failed());
                        job.setRule(rule);
                    }
                }
            }
        }
    }

    @Test
    public void testProjectRuleAttributesOnlyErrorOrCancellation()
    {
        IProject target = projectRule("/Target"); //$NON-NLS-1$
        Job job = familyJob(0);
        job.setRule(target);
        assertTrue(BuildUtils.failedForProject(job, target, Status.CANCEL_STATUS));
        assertTrue(BuildUtils.failedForProject(job, target,
            new Status(IStatus.ERROR, "test", "target build failed"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(BuildUtils.failedForProject(job, target, null));
        assertFalse(BuildUtils.failedForProject(job, target, Status.OK_STATUS));
        assertFalse(BuildUtils.failedForProject(job, target,
            new Status(IStatus.WARNING, "test", "target warning"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testProjectWaitRecognizesRulesContainedByTheProject() throws Exception
    {
        IProject target = projectRule("/Target"); //$NON-NLS-1$
        ISchedulingRule child = new ISchedulingRule()
        {
            @Override public boolean contains(ISchedulingRule rule) { return rule == this; }
            @Override public boolean isConflicting(ISchedulingRule rule) { return rule == this || rule == target; }
        };
        when(target.contains(child)).thenReturn(true);
        Job job = familyJob(0, Status.CANCEL_STATUS);
        job.setRule(child);
        assertEquals(BuildWait.FAILED,
            BuildUtils.awaitJobFamilies(completingManager(job), List.of(family), CEILING_MS,
                joined -> BuildUtils.failedForProject(joined, target)));
    }

    @Test
    public void testContainingRulesDoNotAttributeOtherProjectsOrPromoteWarnings() throws Exception
    {
        IProject target = projectRule("/Target"); //$NON-NLS-1$
        IProject other = projectRule("/Other"); //$NON-NLS-1$
        for (ISchedulingRule rule : List.of(other, new MultiRule(new ISchedulingRule[] {other})))
        {
            Job job = familyJob(0, Status.CANCEL_STATUS);
            job.setRule(rule);
            assertEquals(BuildWait.DRAINED,
                BuildUtils.awaitJobFamilies(completingManager(job), List.of(family), CEILING_MS,
                    joined -> BuildUtils.failedForProject(joined, target)));
        }
        Job warning = familyJob(0, new Status(IStatus.WARNING, "test", "target warning")); //$NON-NLS-1$ //$NON-NLS-2$
        warning.setRule(new MultiRule(new ISchedulingRule[] {other, target}));
        assertEquals(BuildWait.DRAINED,
            BuildUtils.awaitJobFamilies(completingManager(warning), List.of(family), CEILING_MS,
                joined -> BuildUtils.failedForProject(joined, target)));
    }

    private static IProject projectRule(String path)
    {
        IProject project = mock(IProject.class);
        when(project.getFullPath()).thenReturn(new Path(path));
        when(project.contains(project)).thenReturn(true);
        when(project.isConflicting(project)).thenReturn(true);
        return project;
    }

    /** The join runs a real job, so the wait reads its real final state/result without a timing race. */
    private static IJobManager completingManager(Job job)
    {
        java.util.concurrent.atomic.AtomicBoolean pending = new java.util.concurrent.atomic.AtomicBoolean(true);
        return (IJobManager)Proxy.newProxyInstance(IJobManager.class.getClassLoader(),
            new Class<?>[] {IJobManager.class}, (proxy, method, args) -> {
                switch (method.getName())
                {
                case "find": //$NON-NLS-1$
                    return pending.get() ? new Job[] {job} : new Job[0];
                case "isSuspended": //$NON-NLS-1$
                    return false;
                case "join": //$NON-NLS-1$
                    job.schedule();
                    job.join();
                    pending.set(false);
                    return null;
                default:
                    throw new UnsupportedOperationException(method.getName());
                }
            });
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

    /** Codex 4750744323: a watch whose initial queue tracking fails never reaches the caller - it must not leak. */
    @Test
    public void testAWatchWhoseQueueTrackingFailsUnregistersItsListener()
    {
        IJobManager manager = mock(IJobManager.class);
        Object family = new Object();
        IllegalStateException broken = new IllegalStateException("job manager unavailable"); //$NON-NLS-1$
        when(manager.find(family)).thenThrow(broken);
        try
        {
            BuildUtils.watchJobFamilies(manager, List.of(family));
            fail("the tracking failure is expected to reach the caller"); //$NON-NLS-1$
        }
        catch (IllegalStateException e)
        {
            assertTrue(e == broken);
        }
        verify(manager).addJobChangeListener(any(IJobChangeListener.class));
        verify(manager).removeJobChangeListener(any(IJobChangeListener.class));
    }

}
