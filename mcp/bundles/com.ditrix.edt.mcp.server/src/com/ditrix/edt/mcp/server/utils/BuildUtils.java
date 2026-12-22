/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResourceStatus;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.IJobManager;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.JobChangeAdapter;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.derived.IDerivedDataManager;
import com._1c.g5.v8.dt.core.platform.IDerivedDataManagerProvider;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;

/**
 * Utility class for build-related operations.
 */
public final class BuildUtils
{
    /**
     * The derived-data segments the {@code .mdo} export runs under: objects and their external
     * blobs. Mirrored, not imported: EDT declares them as public constants
     * ({@code CoreDerivedDataContributor.EXPORT_OBJECTS_SEGMENT_ID} /
     * {@code EXPORT_BLOBS_SEGMENT_ID}, verified in com._1c.g5.v8.dt.core 28.0.0), but the class
     * sits in an {@code internal} package the core bundle does not export, so importing it would
     * be an illegal OSGi dependency.
     * <p>
     * The pair is EDT's own: its synchronous save waits on exactly these two and no others. The
     * third export segment, {@code EXP_CL}, only removes emptied resource folders afterwards and
     * is deliberately not waited on here - the platform does not wait for it either.
     */
    private static final String EXPORT_OBJECTS_SEGMENT = "EXP_O"; //$NON-NLS-1$

    /** @see #EXPORT_OBJECTS_SEGMENT */
    private static final String EXPORT_BLOBS_SEGMENT = "EXP_B"; //$NON-NLS-1$

    /**
     * Per project: the most recently STARTED export wait. Keyed by project name and never larger
     * than the number of projects in the workspace.
     * <p>
     * This is the accumulation limit described on {@link #waitForDiskExport}: while a slot is
     * unreturned and unexpired, the platform call from a previous request is still outstanding, and
     * starting a second one would add another Job nobody can stop.
     */
    private static final ConcurrentMap<String, ExportWaitSlot> EXPORT_WAIT_RETURNED = new ConcurrentHashMap<>();

    /** Slot-key prefix of the per-object validation wait, kept apart from the export slot. */
    private static final String VALIDATION_SLOT_PREFIX = "validation:"; //$NON-NLS-1$

    /** Slot-key prefix of the joinable wait for ALL of a project's derived data ({@link #awaitDerivedDataJoining}). */
    private static final String DERIVED_DATA_SLOT_PREFIX = "derived-data:"; //$NON-NLS-1$

    /** Told the project's name when a derived-data wait joins an outstanding one; only a test replaces it. */
    private static final AtomicReference<Consumer<String>> derivedDataJoinObserver =
        new AtomicReference<>(name -> {
            // No observer outside tests.
        });

    /** Slot-key prefix of the bounded marker read of a write, apart from both waits. */
    private static final String MARKER_READ_SLOT_PREFIX = "markers:"; //$NON-NLS-1$

    /**
     * Slot-key prefix of the bounded lookups and reads of a module write's markers (#1067), a key of its own so the
     * module-object search never takes the marker-read slot a metadata write (modify_metadata) is using.
     */
    private static final String MODULE_MARKER_SLOT_PREFIX = "module-markers:"; //$NON-NLS-1$

    /**
     * Slot-key prefix of a bounded read of a project's files - a module's state line read back from a {@code .mdo},
     * and each read of the new-extension root look, of the root file and of each file beside it - apart from both
     * waits and the marker read.
     */
    private static final String STATE_LINE_READ_SLOT_PREFIX = "mdo-state-line:"; //$NON-NLS-1$

    /**
     * The clock every slot's hold is measured on: {@link System#nanoTime()}, monotonic - never the wall clock. A claim
     * lapses once its hold has ELAPSED, and the wall clock does not measure elapsed time: NTP corrects it, an operator
     * sets it, a virtual machine resumed from a snapshot reads earlier than before. A step forward would lapse a claim
     * while its platform call is still out, so a second job nobody can stop could be scheduled behind it; a step back
     * would hold a claim longer than the three times its timeout it is stated to hold. One clock for every slot,
     * because every slot is the one limiter ({@link #beginWait}). Only a test replaces it ({@link #useSlotClock}).
     */
    private static final AtomicReference<LongSupplier> slotClock = new AtomicReference<>(System::nanoTime);

    /** Nanoseconds in a millisecond, for the slots' clock. */
    private static final long NANOS_PER_MILLI = TimeUnit.MILLISECONDS.toNanos(1L);

    /**
     * The derived-data segments EDT's validation runs under: the check framework's model checks
     * (critical-data-integrity, normal, complex) and the validator segments. Mirrored, not imported,
     * for the same reason as {@link #EXPORT_OBJECTS_SEGMENT}: the declaring classes are internal.
     * The BSL language checks are left out - their markers are keyed by module URI, not by a BM top
     * object. A segment that does not apply to an object is never pending for it, so one list serves
     * every object kind. Only the ids a project's pipeline registers are ever sent (see
     * {@link #registeredSegments}).
     */
    static final List<String> VALIDATION_SEGMENTS = List.of("CDI_CHECKS_SEGMENT", //$NON-NLS-1$
        "M_CHECKS_SEGMENT", "CM_CHECKS_SEGMENT", "XDTO_VAL", "STYLE_VAL", "CMI_VAL", "AGGR_VAL"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$


    private BuildUtils()
    {
        // Utility class
    }
    
    /**
     * The job families of the Eclipse workspace build, in the order {@link #awaitWorkspaceBuild}
     * joins them. The build is what runs EDT's Xtext builder ({@code xtextBuilder} in every EDT
     * project's {@code .project}), and that builder is the only writer of the BSL index the
     * reference finder of a rename reads.
     */
    static final List<Object> WORKSPACE_BUILD_FAMILIES =
        List.of(ResourcesPlugin.FAMILY_AUTO_BUILD, ResourcesPlugin.FAMILY_MANUAL_BUILD);

    /** How a {@link #awaitWorkspaceBuild} ended. Only {@link #DRAINED} lets a rename read the index. */
    public enum BuildWait
    {
        /** No workspace build was sleeping, waiting or running at the end of a full pass. */
        DRAINED,
        /** A build was still pending when the deadline passed. */
        TIMED_OUT,
        /** The waiting thread was interrupted (its interrupt flag is kept). */
        INTERRUPTED,
        /**
         * A build is pending while the job manager is suspended: it cannot start, and
         * {@code IJobManager.join} would then wait only for jobs already RUNNING.
         */
        SUSPENDED,
        /**
         * A build this wait joined ended canceled or with an error, so the index it should have
         * written may be stale.
         */
        FAILED
    }

    /**
     * BOUNDED wait for the workspace build: {@link BuildWait#DRAINED} once a full pass over the
     * build families finds no build job sleeping, waiting or running, otherwise the reason it could
     * not be established.
     * <p>
     * Why a cascade needs it (#935): writing a {@code .bsl} file only SCHEDULES the auto-build -
     * {@code AutoBuildJob.build} puts the job to sleep for 100-1000 ms before it runs - and only
     * that build updates the Xtext index of BSL modules. A rename collects the module references it
     * rewrites through EDT's {@code BslBmReferenceFinder}, which looks a module up in that index
     * first: a reference written before the build ran is invisible to it, and the rename then
     * leaves it pointing at the old name. The derived-data pipeline does not cover this window -
     * it is idle until the build has run.
     * <p>
     * It never blocks past its deadline:
     * {@code IJobManager.join} polls its monitor about every 100 ms, and the monitor here reports
     * cancellation once the deadline has passed. Joining a family includes its SLEEPING jobs, so a
     * build that is scheduled but not yet started is waited for too - except while the job manager
     * is suspended, when {@code join} waits only for RUNNING jobs; a pending build is then reported
     * as {@link BuildWait#SUSPENDED} instead. The families are passed over again until one whole pass
     * finds them all empty, so a build scheduled in one family while another was being joined is
     * not missed. A joined build that ended canceled ({@code AutoBuildJob.canceled()} - unless
     * interrupted, which reschedules it and is waited for) or with an error status is
     * {@link BuildWait#FAILED}: its index may be stale.
     * <p>
     * What this cannot see: changes no build was scheduled for (automatic building off, see
     * {@link #isAutoBuilding()}), and a build that ended canceled or failed BEFORE this wait began.
     *
     * @param timeoutMs how long to wait at most
     * @return the outcome; only {@link BuildWait#DRAINED} means no workspace build is pending
     */
    public static BuildWait awaitWorkspaceBuild(long timeoutMs)
    {
        return awaitJobFamilies(Job.getJobManager(), WORKSPACE_BUILD_FAMILIES, timeoutMs);
    }

    /**
     * Waits for the same workspace families, but attributes failures only to this project.
     * Unscoped workspace failures cannot establish that this project's validation failed.
     */
    public static BuildWait awaitWorkspaceBuild(IProject project, long timeoutMs)
    {
        return awaitJobFamilies(Job.getJobManager(), WORKSPACE_BUILD_FAMILIES, timeoutMs,
            job -> failedForProject(job, project));
    }

    static boolean failedForProject(Job job, IProject project)
    {
        return failedForProject(job, project, job.getResult());
    }

    static boolean failedForProject(Job job, IProject project, IStatus result)
    {
        if (result == null || !result.matches(IStatus.ERROR | IStatus.CANCEL))
        {
            return false;
        }
        ISchedulingRule rule = job.getRule();
        // Only a project-local rule establishes attribution. AutoBuildJob locks the workspace root:
        // that and a MultiRule containing other projects require an affected path in the status.
        // An unattributed failure is not proof of settlement: the caller still probes queue/DD state.
        return (rule != null && (project.equals(rule) || project.contains(rule)))
            || failedInProject(result, project);
    }

    /** Only observed project success clears a prior project failure; absence of failure is not success. */
    enum BuildOutcome { FAILED, SUCCEEDED, UNATTRIBUTED }

    static BuildOutcome buildOutcomeForProject(Job job, IProject project, IStatus result)
    {
        if (failedForProject(job, project, result))
        {
            return BuildOutcome.FAILED;
        }
        ISchedulingRule rule = job.getRule();
        return result != null && result.isOK()
            && ((rule != null && (project.equals(rule) || project.contains(rule)))
                || statusInProject(result, project)) ? BuildOutcome.SUCCEEDED : BuildOutcome.UNATTRIBUTED;
    }

    private static boolean statusInProject(IStatus status, IProject project)
    {
        if (status instanceof IResourceStatus resource && resource.getPath() != null
            && project.getFullPath().isPrefixOf(resource.getPath()))
        {
            return true;
        }
        for (IStatus child : status.getChildren())
        {
            if (statusInProject(child, project))
            {
                return true;
            }
        }
        return false;
    }

    /** Eclipse builder failures can carry the affected resource path inside a MultiStatus. */
    static boolean failedInProject(IStatus status, IProject project)
    {
        if (status == null || !status.matches(IStatus.ERROR | IStatus.CANCEL))
        {
            return false;
        }
        if (status instanceof IResourceStatus resource && resource.getPath() != null
            && project.getFullPath().isPrefixOf(resource.getPath()))
        {
            return true;
        }
        for (IStatus child : status.getChildren())
        {
            if (failedInProject(child, project))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * A non-blocking probe: whether any workspace build (auto or manual) is sleeping, waiting or running. A save
     * only SCHEDULES the auto-build, and until it runs the derived data stays idle and "fully computed", so the
     * derived data alone cannot tell a state that still has a build ahead of it ({@link #probeValidation} asks
     * both). Never waits.
     *
     * @return {@code true} when a build job is pending or running; {@code false} when none is
     */
    public static boolean isWorkspaceBuildPending()
    {
        return hasPendingJobs(Job.getJobManager(), WORKSPACE_BUILD_FAMILIES);
    }

    /**
     * {@link #isWorkspaceBuildPending} over any job manager and families; package-visible so a test can drive
     * it with its own job family.
     *
     * @param manager the job manager to ask
     * @param families the families to look for
     * @return {@code true} when any family has a job sleeping, waiting or running
     */
    static boolean hasPendingJobs(IJobManager manager, List<Object> families)
    {
        for (Object family : families)
        {
            if (manager.find(family).length != 0)
            {
                return true;
            }
        }
        return false;
    }

    /**
     * What the workspace build jobs did since {@link #watchWorkspaceBuild} opened the watch: how many times one of
     * them changed state (was scheduled, woken, put to sleep, started or finished), whether one of them ended
     * canceled or with an error and has not run successfully since, and whether one of them has not been reported
     * finished yet. It listens to the job manager until it is closed.
     * <p>
     * <b>One reading, never three.</b> The three facts change together - a build that ends is counted, has its
     * outcome recorded and stops being unfinished in ONE notification - so they are read together too:
     * {@link #snapshot} answers all three as they were at one moment, with every notification either wholly in it or
     * wholly after it. A caller that has to decide anything from more than one of them takes ONE snapshot; the
     * single-fact methods are each a snapshot of their own, for a caller that needs one fact only.
     */
    public interface BuildWatch extends AutoCloseable
    {
        /** The three facts of a watch as they were at one moment ({@link BuildWatch#snapshot}). */
        final class Snapshot
        {
            private final long events;
            private final boolean unfinished;
            private final boolean failed;

            /**
             * @param events the number of state changes of workspace build jobs since the watch was opened
             * @param unfinished whether some tracked build has not been reported finished yet
             * @param failed whether an observed failure has no subsequent successful run in the watched scope
             */
            public Snapshot(long events, boolean unfinished, boolean failed)
            {
                this.events = events;
                this.unfinished = unfinished;
                this.failed = failed;
            }

            /**
             * @return the number of state changes of workspace build jobs since the watch was opened. It only
             *         grows, so two equal readings prove that no build job moved between them
             */
            public long events()
            {
                return events;
            }

            /**
             * @return whether some workspace build job that was in the queue when the watch was opened, or was
             *         seen scheduled, woken, put to sleep or started since, has not been reported finished yet: it
             *         is still in the queue, or it has just left it and the notification of its end - which
             *         carries its outcome - is still on its way
             */
            public boolean unfinished()
            {
                return unfinished;
            }

            /**
             * @return whether the latest run of some workspace build job that finished since the watch was opened
             *         ended canceled or with an error: what that build should have validated was not, and no later
             *         run of the same job has made up for it. A build that was interrupted and rescheduled itself
             *         (see {@link BuildUtils#awaitWorkspaceBuild}) reads {@code true} only until its next run ends
             *         well. For a project-scoped watch, this is the latest attributed target-project outcome:
             *         a successful target build clears its failure even when it ran in another Job. Foreign or
             *         unattributed outcomes leave that state unchanged
             */
            public boolean failed()
            {
                return failed;
            }
        }

        /**
         * @return the three facts as they are now, consistent with each other: every notification the job manager
         *         has delivered to the watch is wholly in the answer, and one being delivered right now is either
         *         wholly in it or wholly after it. Never waits for a job.
         */
        Snapshot snapshot();

        /** @return {@link Snapshot#events} of a snapshot taken now: the mark a later snapshot is compared with */
        default long events()
        {
            return snapshot().events();
        }

        /** @return {@link Snapshot#failed} of a snapshot taken now */
        default boolean buildFailed()
        {
            return snapshot().failed();
        }

        /** @return {@link Snapshot#unfinished} of a snapshot taken now */
        default boolean buildUnfinished()
        {
            return snapshot().unfinished();
        }

        /** Stops listening. Idempotent. */
        @Override
        void close();
    }

    /**
     * Opens a {@link BuildWatch} on the workspace build. The job manager queues the notification of a job's state
     * change while it holds its lock and delivers it right after, and it makes no further state change of the same
     * job before that job's earlier notifications were delivered ({@code JobManager.withWriteLock} and
     * {@code JobListeners.waitAndSendEvents}; verified in org.eclipse.core.jobs 3.15, which gives this order up
     * only after a listener has blocked it for 3 s). A build that is not in the queue has to be scheduled before it
     * can start, so it cannot start before the watch has counted its scheduling. Hence a reading of
     * {@link BuildWatch#events} (the mark), then an {@link #isWorkspaceBuildPending} probe that finds the queue
     * empty, then a {@link BuildWatch#snapshot} later with the count still at the mark prove that no build ran
     * between the probe and the snapshot. The probes alone cannot: a build scheduled and finished between two of
     * them leaves no trace in the queue.
     * <p>
     * A job leaves the queue BEFORE the notification of its end is delivered: for a moment the queue is empty and
     * the outcome is not on record yet. {@link BuildWatch.Snapshot#unfinished} covers that moment for every build
     * the watch tracks, and it tracks every build that was in the queue when it was opened or entered it later.
     * <p>
     * <b>Every notification against every reading.</b> The watch is a monitor: a notification (scheduled, awake,
     * sleeping, aboutToRun, running, done) changes the count, the unfinished builds and the failed builds under one
     * lock, and a snapshot reads the three under the same lock. So there is no order of separate writes and
     * separate reads to get right: a reader never sees a build counted but not yet unfinished, or finished but not
     * yet counted, or no longer unfinished with its outcome not yet on record. Whatever was notified before the
     * snapshot is in it - a start as a higher count and an unfinished build, an end as a higher count and its
     * outcome. Under the lock only the count, sets and scoped failure flag are touched, without calling the
     * job manager or waiting, so a listener never holds the job manager up.
     * <p>
     * Eclipse schedules a job of the auto-build family at the end of EVERY top-level workspace operation
     * ({@code Workspace.endOperation} -> {@code BuildManager.endTopLevel} -> {@code AutoBuildJob.build}; with
     * automatic build off it is the no-build stand-in of the same family; verified in org.eclipse.core.resources
     * 3.23), so the watch also sees every workspace operation that completed meanwhile.
     * <p>
     * Not seen: what happened before the watch was opened - a build that had left the queue by then, whatever its
     * outcome - and a state change whose notification the job manager has not begun to deliver yet. The latter
     * costs nothing: a build that was not in the queue cannot have started before its scheduling was notified, and
     * one that has left the queue stays unfinished until its end is.
     *
     * @return the open watch; the caller closes it
     */
    public static BuildWatch watchWorkspaceBuild()
    {
        return watchJobFamilies(Job.getJobManager(), WORKSPACE_BUILD_FAMILIES);
    }

    /** Watches all workspace activity; only observed target-project success clears a target failure. */
    public static BuildWatch watchWorkspaceBuild(IProject project)
    {
        return watchJobFamilies(Job.getJobManager(), WORKSPACE_BUILD_FAMILIES,
            (job, result) -> buildOutcomeForProject(job, project, result));
    }

    /**
     * {@link #watchWorkspaceBuild} over any job manager and families; package-visible so a test can drive it
     * with its own job family.
     *
     * @param manager the job manager to listen to
     * @param families the families to watch
     * @return the open watch
     */
    static BuildWatch watchJobFamilies(IJobManager manager, List<Object> families)
    {
        return watchJobFamilies(manager, families, (job, result) -> familyOutcome(result), false);
    }

    /** The outcome of a watched family's job by its result alone: an error or a cancel fails, only OK succeeds. */
    private static BuildOutcome familyOutcome(IStatus result)
    {
        if (result == null)
        {
            return BuildOutcome.UNATTRIBUTED;
        }
        if (result.matches(IStatus.ERROR | IStatus.CANCEL))
        {
            return BuildOutcome.FAILED;
        }
        return result.isOK() ? BuildOutcome.SUCCEEDED : BuildOutcome.UNATTRIBUTED;
    }

    /** The classifier describes one target project; success clears that project's failure across Jobs. */
    static BuildWatch watchJobFamilies(IJobManager manager, List<Object> families,
        BiFunction<Job, IStatus, BuildOutcome> outcomeOf)
    {
        return watchJobFamilies(manager, families, outcomeOf, true);
    }

    private static BuildWatch watchJobFamilies(IJobManager manager, List<Object> families,
        BiFunction<Job, IStatus, BuildOutcome> outcomeOf, boolean projectScoped)
    {
        FamilyWatch watch = new FamilyWatch(manager, families, outcomeOf, projectScoped);
        // Listening first, then the builds already in the queue: one that ends in between has its end notified to
        // the listener, which is how trackQueued tells it from one that is still to end.
        manager.addJobChangeListener(watch);
        try
        {
            watch.trackQueued();
        }
        catch (RuntimeException | Error e) // NOSONAR clean up, then rethrow the same failure
        {
            // The caller never receives this watch and so cannot close it: unregister the listener here.
            manager.removeJobChangeListener(watch);
            throw e;
        }
        return watch;
    }

    /**
     * The listener behind {@link #watchJobFamilies}: a monitor over the count, the unfinished builds and the failed
     * builds (see {@link #watchWorkspaceBuild}). Every method that touches them is synchronized on the watch and,
     * while it holds the lock, uses nothing but the count, sets and scoped failure flag.
     */
    private static final class FamilyWatch extends JobChangeAdapter implements BuildWatch
    {
        private final IJobManager manager;
        private final List<Object> families;
        private final BiFunction<Job, IStatus, BuildOutcome> outcomeOf;
        private final boolean projectScoped;
        /** Guarded by the watch: the latest attributed target outcome, independent of Job identity. */
        private boolean projectFailed;
        /** A failed attribution is not evidence that the observed build succeeded. */
        private RuntimeException observationFailure;
        /** Guarded by the watch: how many state changes of watched jobs were notified. */
        private long events;
        /** Guarded by the watch: independent Job failures for the unscoped workspace watch only. */
        private final Set<Job> failed = new HashSet<>();
        /**
         * Guarded by the watch: the jobs in the queue at the opening, or seen scheduled, woken, put to sleep or
         * started since, whose end has not been notified yet.
         */
        private final Set<Job> unfinished = new HashSet<>();
        /**
         * Guarded by the watch: while it is being opened, the jobs whose end was notified since it started to
         * listen; {@code null} once {@link #trackQueued} is through.
         */
        private Set<Job> endedWhileOpening = new HashSet<>();

        FamilyWatch(IJobManager manager, List<Object> families, BiFunction<Job, IStatus, BuildOutcome> outcomeOf,
            boolean projectScoped)
        {
            this.manager = manager;
            this.families = families;
            this.outcomeOf = outcomeOf;
            this.projectScoped = projectScoped;
        }

        /**
         * Tracks the builds that are already in the queue: nothing was notified of them to this watch, yet their
         * end is still to come, and until it is notified their outcome is unknown. A build found in the queue whose
         * end was notified before it got here (it ended in between) is left out - it is finished - unless it was
         * scheduled again, and then the notification of that has tracked it or will.
         */
        void trackQueued()
        {
            List<Job> queued = new ArrayList<>();
            for (Object family : families)
            {
                // Asked outside the lock: the job manager takes its own.
                queued.addAll(Arrays.asList(manager.find(family)));
            }
            synchronized (this)
            {
                for (Job job : queued)
                {
                    if (!endedWhileOpening.contains(job))
                    {
                        unfinished.add(job);
                    }
                }
                endedWhileOpening = null;
            }
        }

        @Override
        public synchronized Snapshot snapshot()
        {
            if (observationFailure != null)
            {
                throw new IllegalStateException("Workspace build outcome could not be observed", observationFailure); //$NON-NLS-1$
            }
            return new Snapshot(events, !unfinished.isEmpty(), projectScoped ? projectFailed : !failed.isEmpty());
        }

        @Override
        public void close()
        {
            manager.removeJobChangeListener(this);
        }

        @Override
        public void scheduled(IJobChangeEvent event)
        {
            note(event);
        }

        @Override
        public void awake(IJobChangeEvent event)
        {
            note(event);
        }

        @Override
        public void sleeping(IJobChangeEvent event)
        {
            note(event);
        }

        @Override
        public void aboutToRun(IJobChangeEvent event)
        {
            note(event);
        }

        @Override
        public void running(IJobChangeEvent event)
        {
            note(event);
        }

        @Override
        public void done(IJobChangeEvent event)
        {
            Job job = event.getJob();
            if (!watched(job))
            {
                return;
            }
            IStatus result = event.getResult();
            BuildOutcome outcome = BuildOutcome.UNATTRIBUTED;
            try
            {
                outcome = outcomeOf.apply(job, result);
            }
            catch (RuntimeException e)
            {
                synchronized (this)
                {
                    observationFailure = e;
                }
            }
            synchronized (this)
            {
                // Counted, its outcome recorded and no longer unfinished in one step: see watchWorkspaceBuild.
                events++;
                if (projectScoped)
                {
                    if (outcome != BuildOutcome.UNATTRIBUTED)
                    {
                        projectFailed = outcome == BuildOutcome.FAILED;
                    }
                }
                else if (outcome == BuildOutcome.FAILED)
                {
                    failed.add(job);
                }
                else if (outcome == BuildOutcome.SUCCEEDED)
                {
                    failed.remove(job);
                }
                unfinished.remove(job);
                if (endedWhileOpening != null)
                {
                    endedWhileOpening.add(job);
                }
            }
        }

        private void note(IJobChangeEvent event)
        {
            Job job = event.getJob();
            if (!watched(job))
            {
                return;
            }
            synchronized (this)
            {
                // Counted and unfinished in one step: see watchWorkspaceBuild.
                events++;
                unfinished.add(job);
            }
        }

        /** Asked outside the lock: {@code belongsTo} is the job's own code. */
        private boolean watched(Job job)
        {
            for (Object family : families)
            {
                if (job.belongsTo(family))
                {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * Whether Eclipse's "Build Automatically" is on. When it is off, writing a module schedules no
     * build at all, so a rename reads the index of the user's last build.
     *
     * @return {@code true} when the workspace builds automatically, or when that cannot be read
     */
    public static boolean isAutoBuilding()
    {
        try
        {
            return ResourcesPlugin.getWorkspace().isAutoBuilding();
        }
        catch (RuntimeException e) // NOSONAR no workspace: nothing to warn about
        {
            return true;
        }
    }

    /**
     * Whether Eclipse's "Build Automatically" is on, without the fail-open of {@link #isAutoBuilding()}.
     *
     * @return the setting
     * @throws IllegalStateException when the setting cannot be read: the state is unknown, not "on"
     */
    public static boolean isAutoBuildingOrThrow()
    {
        try
        {
            return ResourcesPlugin.getWorkspace().isAutoBuilding();
        }
        catch (RuntimeException e) // NOSONAR rethrown typed: the caller fails closed
        {
            throw new IllegalStateException("the auto-build setting cannot be read", e); //$NON-NLS-1$
        }
    }

    /** What a non-blocking probe of a project's validation found ({@link #probeValidation}). */
    public enum Validation
    {
        /** No workspace build is pending and the project's derived data is idle and fully computed. */
        VALIDATED,
        /** A workspace build is pending, or the derived data is still being computed. */
        PENDING,
        /**
         * The state could not be asked - a service is missing or the probe threw. It is neither of the two above: a
         * caller must not wait and ask again as if it were {@link #PENDING}.
         */
        UNKNOWN
    }

    /**
     * A non-blocking probe: whether EDT has validated everything it has seen of the project - no workspace build
     * is sleeping, waiting or running (a save whose build is only scheduled is not in the derived data yet), and
     * the project's derived data is idle and fully computed. Never waits and never throws; a failure is reported
     * as {@link Validation#UNKNOWN}, not as "not yet".
     *
     * @param project the project
     * @return the state
     */
    public static Validation probeValidation(IProject project)
    {
        return validationOf(BuildUtils::isWorkspaceBuildPending, () -> resolveDerivedDataManager(project));
    }

    /**
     * {@link #probeValidation} after EDT has taken over the checks requested so far. EDT puts a request into a queue
     * that another thread empties; until then the derived data still reads idle and computed. The hand-over can block,
     * so call this inside a bounded job only.
     *
     * @param project the project
     * @param timeoutMs how long to wait for the hand-over
     * @return the state; {@link Validation#PENDING} when the hand-over is not confirmed within the timeout or the
     *     thread was interrupted, {@link Validation#UNKNOWN} when it failed
     */
    public static Validation probeValidationOfRequestedChecks(IProject project, long timeoutMs)
    {
        return validationOfRequestedChecks(BuildUtils::isWorkspaceBuildPending,
            () -> resolveDerivedDataManager(project), timeoutMs);
    }

    static Validation validationOfRequestedChecks(BooleanSupplier buildPending,
        Supplier<IDerivedDataManager> derivedData, long timeoutMs)
    {
        try
        {
            IDerivedDataManager ddManager = derivedData.get();
            if (ddManager != null && !handedOver(ddManager, timeoutMs))
            {
                return Validation.PENDING;
            }
        }
        catch (RuntimeException e)
        {
            Log.warning("Could not hand the requested checks over to EDT: " + e); //$NON-NLS-1$
            return Validation.UNKNOWN;
        }
        return validationOf(buildPending, derivedData);
    }

    /** An empty update returns once EDT has emptied its queue; EDT also answers {@code true} when the time is up. */
    private static boolean handedOver(IDerivedDataManager ddManager, long timeoutMs)
    {
        long start = System.nanoTime();
        boolean accepted = ddManager.updateDerivedData((session, model) -> { }, timeoutMs, null);
        return accepted && !Thread.currentThread().isInterrupted()
            && System.nanoTime() - start < TimeUnit.MILLISECONDS.toNanos(timeoutMs);
    }

    /**
     * {@link #probeValidation} over any build-queue probe and derived-data source; package-visible so a test can
     * drive every outcome without a live EDT.
     *
     * @param buildPending whether a workspace build is pending
     * @param derivedData the project's derived-data manager, or {@code null} when it is unavailable
     * @return the state; {@link Validation#UNKNOWN} when either source threw or the manager is unavailable
     */
    static Validation validationOf(BooleanSupplier buildPending, Supplier<IDerivedDataManager> derivedData)
    {
        try
        {
            if (buildPending.getAsBoolean())
            {
                return Validation.PENDING;
            }
            IDerivedDataManager ddManager = derivedData.get();
            if (ddManager == null)
            {
                return Validation.UNKNOWN;
            }
            return ddManager.isIdle() && ddManager.isAllComputed() ? Validation.VALIDATED : Validation.PENDING;
        }
        catch (RuntimeException e) // NOSONAR reported as UNKNOWN: a probe that failed is not "pending"
        {
            Log.warning("Could not probe the validation state: " + e); //$NON-NLS-1$
            return Validation.UNKNOWN;
        }
    }

    /**
     * {@link #awaitWorkspaceBuild} over any job manager and families; package-visible so a test can
     * drive it with its own job family, or a stand-in job manager, instead of the live build.
     *
     * @param manager the job manager to join on
     * @param families the families to wait for, passed over under ONE deadline
     * @param timeoutMs how long to wait at most for all of them together
     * @return the outcome
     */
    static BuildWait awaitJobFamilies(IJobManager manager, List<Object> families, long timeoutMs)
    {
        return awaitJobFamilies(manager, families, timeoutMs, job -> true);
    }

    static BuildWait awaitJobFamilies(IJobManager manager, List<Object> families, long timeoutMs,
        Predicate<Job> failureApplies)
    {
        if (Thread.currentThread().isInterrupted())
        {
            return BuildWait.INTERRUPTED;
        }
        long start = System.nanoTime();
        long deadline = start + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, timeoutMs));
        boolean waited = false;
        boolean pendingInPass = true;
        while (pendingInPass)
        {
            pendingInPass = false;
            for (Object family : families)
            {
                BuildWait joined = joinFamily(manager, family, deadline, timeoutMs, failureApplies);
                if (joined == null)
                {
                    continue;
                }
                pendingInPass = true;
                waited = true;
                if (joined != BuildWait.DRAINED)
                {
                    return joined;
                }
            }
            if (pendingInPass && System.nanoTime() - deadline >= 0)
            {
                return BuildWait.TIMED_OUT;
            }
        }
        if (waited)
        {
            Log.info("Waited " + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) //$NON-NLS-1$
                + " ms for the workspace build"); //$NON-NLS-1$
        }
        return BuildWait.DRAINED;
    }

    /**
     * Joins one family's pending jobs under the deadline: {@code null} when none was pending,
     * {@link BuildWait#DRAINED} when the joined jobs ended well, else the outcome that ends the wait.
     */
    private static BuildWait joinFamily(IJobManager manager, Object family, long deadline, long timeoutMs,
        Predicate<Job> failureApplies)
    {
        Job[] pending = manager.find(family);
        if (pending.length == 0)
        {
            return null;
        }
        if (manager.isSuspended())
        {
            return BuildWait.SUSPENDED;
        }
        try
        {
            manager.join(family, new DeadlineMonitor(deadline));
        }
        catch (OperationCanceledException e)
        {
            Log.info("The workspace build did not finish within " + timeoutMs + " ms"); //$NON-NLS-1$ //$NON-NLS-2$
            return BuildWait.TIMED_OUT;
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return BuildWait.INTERRUPTED;
        }
        if (endedUnsuccessfully(pending, failureApplies))
        {
            return BuildWait.FAILED;
        }
        return BuildWait.DRAINED;
    }

    /**
     * Whether one of the joined jobs ended canceled or with an error. A job that is pending again
     * is not judged here: the next pass waits for its new run.
     */
    private static boolean endedUnsuccessfully(Job[] joined, Predicate<Job> failureApplies)
    {
        for (Job job : joined)
        {
            IStatus result = job.getResult();
            if (job.getState() == Job.NONE && result != null
                && (result.getSeverity() == IStatus.CANCEL || result.matches(IStatus.ERROR))
                && failureApplies.test(job))
            {
                return true;
            }
        }
        return false;
    }

    /** A monitor that reports cancellation once its deadline (a {@link System#nanoTime} value) passed. */
    private static final class DeadlineMonitor extends NullProgressMonitor
    {
        private final long deadline;

        DeadlineMonitor(long deadline)
        {
            this.deadline = deadline;
        }

        @Override
        public boolean isCanceled()
        {
            return super.isCanceled() || System.nanoTime() - deadline >= 0;
        }
    }

    
    /**
     * How a bounded wait for ALL of a project's derived data ended ({@link #awaitDerivedDataJoining}). Three states,
     * not a boolean, for the reason given on {@link DiskExportState}: "it did not finish in time" and "it could not
     * be waited for at all" must not collapse onto one value - the first may finish if waited for longer, the
     * second cannot.
     */
    public enum DerivedDataState
    {
        /** All the project's derived data completed within the deadline. */
        COMPUTED,
        /** The deadline passed first: the derived data is still being computed. */
        PENDING,
        /**
         * The wait could not be made or did not answer: the project or a derived-data service is unavailable, the
         * platform call threw, or the waiting thread was interrupted. NOT a timeout.
         */
        UNOBSERVABLE
    }

    /**
     * The platform's own wait for ALL of a project's derived data, run inside the bounded waits' jobs: a wait that
     * timed out is {@link DerivedDataState#PENDING}, one that could not be made is {@link DerivedDataState#UNOBSERVABLE}.
     * Never throws. Its timeout is not a bound (see {@link #awaitDerivedDataWithin}), so no caller waits on it directly;
     * package-visible so a test can drive every outcome without a live EDT.
     *
     * @param projectName the project's name, for the log
     * @param derivedData the project's derived-data manager, or {@code null} when it is unavailable
     * @param timeoutMs timeout in milliseconds
     * @return how the wait ended; never {@code null}
     */
    static DerivedDataState derivedDataStateOf(String projectName, Supplier<IDerivedDataManager> derivedData,
        long timeoutMs)
    {
        if (Thread.currentThread().isInterrupted())
        {
            return DerivedDataState.UNOBSERVABLE;
        }
        if (timeoutMs <= 0)
        {
            // EDT reads a timeout that is not positive as "no limit" (DerivedDataManager.waitCompletion then
            // waits on Object.wait() until the last computation ends): a caller whose time has run out must get
            // "not finished" back, not an unbounded wait.
            return DerivedDataState.PENDING;
        }
        try
        {
            IDerivedDataManager ddManager = derivedData.get();
            if (ddManager == null)
            {
                return DerivedDataState.UNOBSERVABLE;
            }

            // Wait for ALL derived data. Callers of this method depend on that: the cascade
            // pre-flight opens a BM batch session afterwards, and RevalidateObjectsTool reports
            // "Revalidation completed" on the strength of it. Waiting only for the model would let
            // both claim something that has not happened. The model-only probe lives in
            // ProjectStateChecker.isModelDataComputed, bounded and non-blocking, for the write gate.
            Log.info("Waiting for derived data computations for: " + projectName); //$NON-NLS-1$
            boolean completed = ddManager.waitAllComputations(timeoutMs);

            if (completed)
            {
                Log.info("Derived data computations completed for: " + projectName); //$NON-NLS-1$
            }
            else
            {
                Log.info("Derived data wait timed out for: " + projectName); //$NON-NLS-1$
            }
            return completed ? DerivedDataState.COMPUTED : DerivedDataState.PENDING;
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return DerivedDataState.UNOBSERVABLE;
        }
        catch (Exception e)
        {
            Log.error("Error waiting for derived data", e); //$NON-NLS-1$
            return DerivedDataState.UNOBSERVABLE;
        }
    }

    /**
     * {@link #derivedDataStateOf} with the deadline enforced on the CALLER. The platform's own timeout is not a
     * bound: its wait first drains the accumulated contexts on an {@code Object.wait()} that takes no timeout at
     * all, and only then starts counting the given time for the computations (see {@link #waitForDiskExport}). So
     * the platform wait runs in a {@link BoundedJob}; the caller is back at the deadline whatever the platform does,
     * and answers {@link DerivedDataState#PENDING} then.
     *
     * <p>The platform wait cannot be stopped, so at most one is outstanding per project - the slot of
     * {@link #beginValidationWait}, shared with the other waits for the same derived data: while an earlier one has
     * not come back the derived data is still being computed, and the answer is {@link DerivedDataState#PENDING} at
     * once.
     *
     * @param project the project
     * @param timeoutMs the hard deadline in milliseconds; not positive = no time left, answered
     *     {@link DerivedDataState#PENDING} without asking the platform
     * @return how the wait ended; never {@code null}
     */
    public static DerivedDataState awaitDerivedDataWithin(IProject project, long timeoutMs)
    {
        return derivedDataStateWithin(project == null ? "?" : project.getName(), //$NON-NLS-1$
            () -> resolveDerivedDataManager(project), timeoutMs);
    }

    /** {@link #awaitDerivedDataWithin} over any derived-data source; package-visible for tests. */
    static DerivedDataState derivedDataStateWithin(String projectName, Supplier<IDerivedDataManager> derivedData,
        long timeoutMs)
    {
        if (timeoutMs <= 0)
        {
            return DerivedDataState.PENDING;
        }
        AtomicBoolean returned = beginValidationWait(projectName, timeoutMs);
        if (returned == null)
        {
            // An earlier wait for the project has not come back: EDT is still computing what it waits for.
            return DerivedDataState.PENDING;
        }
        DerivedDataState[] answered = new DerivedDataState[1];
        BoundedJob.Result result = WorkHold.observing(
            () -> BoundedJob.run("Waiting for the derived data of " + projectName, timeoutMs, //$NON-NLS-1$
            monitor -> {
                try
                {
                    answered[0] = derivedDataStateOf(projectName, derivedData, timeoutMs);
                }
                finally
                {
                    returned.set(true);
                }
            }));
        if (result.getOutcome() == BoundedJob.Outcome.TIMED_OUT_BEFORE_START)
        {
            // Never ran and never will: nothing outstanding, reopen at once (see waitForDiskExport).
            returned.set(true);
        }
        return derivedDataStateAfter(result, answered[0]);
    }

    /**
     * Maps a bounded derived-data wait to its state: the answer of a wait that came back; a wait that raised or
     * was never made is {@link DerivedDataState#UNOBSERVABLE}; one the deadline cut off is
     * {@link DerivedDataState#PENDING}.
     */
    static DerivedDataState derivedDataStateAfter(BoundedJob.Result result, DerivedDataState answered)
    {
        if (result.getOutcome() == BoundedJob.Outcome.COMPLETED && result.getFailure() == null)
        {
            return answered == null ? DerivedDataState.UNOBSERVABLE : answered;
        }
        if (result.getFailure() != null || result.getOutcome() == BoundedJob.Outcome.NOT_RUN)
        {
            return DerivedDataState.UNOBSERVABLE;
        }
        return DerivedDataState.PENDING;
    }

    /**
     * {@link #awaitDerivedDataWithin} for a caller that must not give up while another wait is out: instead of
     * answering {@link DerivedDataState#PENDING} at once, it JOINS the project's outstanding wait for what is left of
     * its own budget and takes that wait's answer. A joined wait that ran out first ({@code PENDING}) is followed by a
     * new one with the rest of the budget. The caller is back by its deadline whatever the platform does.
     *
     * <p>The platform wait cannot be stopped, so its job ends only when the platform call returns. A new one is started
     * for a project only while no claim holds its slot (its own, apart from {@link #awaitDerivedDataWithin}): one
     * that has not come back holds it for three times the budget of the caller that started it ({@link #beginWait}),
     * then lapses, so a project is never shut out for good. So: at most one new platform wait per project per hold,
     * not one ever - a wedged pipeline adds one unreturned job per lapsed hold. A lapsed wait still answers only its
     * own joiners: it never touches the claim that replaced it.
     * Never call it on the UI thread or inside a BM transaction.
     *
     * @param project the project
     * @param timeoutMs the caller's deadline in milliseconds; not positive = {@link DerivedDataState#PENDING} at once
     * @return how the wait ended; never {@code null}
     */
    public static DerivedDataState awaitDerivedDataJoining(IProject project, long timeoutMs)
    {
        return derivedDataStateJoining(project == null ? "?" : project.getName(), //$NON-NLS-1$
            () -> resolveDerivedDataManager(project), timeoutMs);
    }

    /** {@link #awaitDerivedDataJoining} over any derived-data source; package-visible for tests. */
    static DerivedDataState derivedDataStateJoining(String projectName, Supplier<IDerivedDataManager> derivedData,
        long timeoutMs)
    {
        return derivedDataStateJoining(projectName, derivedData, timeoutMs, System::nanoTime);
    }

    /** {@link #derivedDataStateJoining} with the caller's deadline on {@code nanoTime}; a test steps it. */
    static DerivedDataState derivedDataStateJoining(String projectName, Supplier<IDerivedDataManager> derivedData,
        long timeoutMs, LongSupplier nanoTime)
    {
        if (timeoutMs <= 0)
        {
            return DerivedDataState.PENDING;
        }
        BoundedJob.Deadline deadline = new BoundedJob.Deadline(timeoutMs, nanoTime);
        for (long left = timeoutMs; left > 0; left = deadline.remainingMs())
        {
            if (Thread.currentThread().isInterrupted())
            {
                return DerivedDataState.UNOBSERVABLE;
            }
            JoinableWait wait = beginJoinableWait(DERIVED_DATA_SLOT_PREFIX + projectName, left);
            if (wait.owned())
            {
                return runJoinableWait(projectName, derivedData, left, deadline, wait);
            }
            derivedDataJoinObserver.get().accept(projectName);
            DerivedDataState joined;
            try
            {
                joined = wait.outcome.get(left, TimeUnit.MILLISECONDS);
            }
            catch (TimeoutException e)
            {
                return DerivedDataState.PENDING;
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                return DerivedDataState.UNOBSERVABLE;
            }
            catch (ExecutionException e)
            {
                return DerivedDataState.UNOBSERVABLE;
            }
            if (joined != DerivedDataState.PENDING)
            {
                return joined;
            }
        }
        return DerivedDataState.PENDING;
    }

    /** The owner's side of {@link #derivedDataStateJoining}: the platform wait in a job, its answer published. */
    private static DerivedDataState runJoinableWait(String projectName, Supplier<IDerivedDataManager> derivedData,
        long timeoutMs, BoundedJob.Deadline deadline, JoinableWait wait)
    {
        DerivedDataState[] answered = new DerivedDataState[1];
        BoundedJob.Result result = WorkHold.observing(
            () -> BoundedJob.runWithDeadline("Waiting for the derived data of " + projectName, //$NON-NLS-1$
            deadline,
            monitor -> {
                DerivedDataState state = DerivedDataState.UNOBSERVABLE;
                try
                {
                    state = derivedDataStateOf(projectName, derivedData, timeoutMs);
                    answered[0] = state;
                }
                finally
                {
                    wait.end(state);
                }
            },
            // The job ended without running the wait: nothing is out, a joiner starts its own.
            () -> wait.end(DerivedDataState.PENDING)));
        return derivedDataStateAfter(result, answered[0]);
    }

    /**
     * How a bounded {@link #waitForDiskExport} ended. Three states, not a boolean: a predicate
     * whose failure mode is indistinguishable from its negative answer cannot carry a verdict, so
     * "the queue did not drain" and "we could not even ask" must not collapse onto the same value.
     */
    public enum DiskExportState
    {
        /** The export queue drained within the deadline. See the caveat on {@link #waitForDiskExport}. */
        DRAINED,
        /** The queue did not drain within the deadline, so the files on disk may still be stale. */
        PENDING,
        /** The export state could not be observed at all (the project is not a DT project, or a
         *  required EDT service is unavailable). NOT evidence that anything is wrong. */
        UNOBSERVABLE
    }

    /**
     * Waits until the project's pending {@code .mdo} export has drained off the derived-data
     * pipeline, so what the caller reports about disk is true when it says it.
     * <p>
     * <b>Why this is needed at all.</b> {@link BmTransactions#forceExportToDisk} and the metadata
     * refactorings do not write files; they hand save tasks to the derived-data pipeline and
     * return. The platform's own synchronous save (its {@code saveNow}) differs from the
     * asynchronous one by exactly this wait, on exactly these two segments, so this is the same
     * barrier EDT uses on itself - not an approximation of one.
     * <p>
     * <b>What DRAINED does and does not prove.</b> It proves the export work finished. It does NOT
     * prove the bytes are correct: the platform's export task processor catches {@code Throwable}
     * around each file, logs it, and lets the computation complete normally, so a write that failed
     * (file locked, disk full, permissions) still drains. Treat DRAINED as "nothing is queued any
     * more", never as "the file is known good".
     * <p>
     * <b>Why the work is wrapped in a {@link BoundedJob}.</b> The platform's own timeout argument is
     * not a bound: its wait spends the full timeout draining accumulated contexts and only then
     * starts a FRESH deadline for the segment wait, and one leg of the context drain calls
     * {@code Object.wait()} with no argument at all. Passing a timeout therefore buys an advisory,
     * not a limit, and unattended safety needs a real one.
     * <p>
     * <b>What the deadline does NOT do.</b> {@code waitComputation} takes no progress monitor, so
     * cancelling the job cannot stop the wait - the deadline frees the CALLER, and the platform
     * call may still be running afterwards. That is why at most ONE export wait per project is
     * outstanding at a time: while a previous one has not come back, this returns
     * {@link DiskExportState#PENDING} immediately instead of scheduling a second unstoppable Job.
     * A wedged pipeline therefore costs one Job per project, not one per request.
     * <p>
     * That claim is itself bounded: a wait that never comes back would otherwise shut its project
     * out for the rest of the session, so the claim also lapses on its own deadline. The honest
     * statement is "at most one outstanding export wait per project at a time", not "ever".
     *
     * @param project the workspace project whose export queue to drain
     * @param timeoutMs the hard deadline in milliseconds
     * @return how the wait ended; never {@code null}
     */
    public static DiskExportState waitForDiskExport(IProject project, long timeoutMs)
    {
        return waitForDiskExport(project, timeoutMs, timeoutMs);
    }

    /**
     * {@link #waitForDiskExport(IProject, long)} with a caller deadline shorter than the export wait it
     * replaces: the project's export slot is held as if the wait had {@code holdBasisMs}
     * ({@link #beginExportWait(String, long, long)}), so the one-outstanding-wait limit keeps its pace.
     *
     * @param project the workspace project whose export queue to drain
     * @param timeoutMs the caller's hard deadline in milliseconds
     * @param holdBasisMs the deadline an unreturned wait holds the project's slot for, when longer
     * @return how the wait ended; never {@code null}
     */
    public static DiskExportState waitForDiskExport(IProject project, long timeoutMs, long holdBasisMs)
    {
        IDerivedDataManager ddManager;
        try
        {
            ddManager = resolveDerivedDataManager(project);
        }
        catch (RuntimeException e)
        {
            Log.error("Error resolving the derived data manager for disk export", e); //$NON-NLS-1$
            return DiskExportState.UNOBSERVABLE;
        }
        if (ddManager == null)
        {
            return DiskExportState.UNOBSERVABLE;
        }

        // One outstanding waiter per project, at most. The platform's waitComputation takes no
        // progress monitor, so the deadline below can free the CALLER but cannot stop the WAIT -
        // and this barrier runs after every successful metadata write, so a wedged pipeline would
        // otherwise get a fresh unkillable Job per call until the workbench ran out of them.
        // Pretending we can cancel it would be the dishonest fix; this is the honest limit.
        String key = project.getName();
        AtomicBoolean returned = beginExportWait(key, timeoutMs, holdBasisMs);
        if (returned == null)
        {
            Log.info("A previous .mdo export wait for " + key //$NON-NLS-1$
                + " has not returned yet; not starting another one"); //$NON-NLS-1$
            return DiskExportState.PENDING;
        }

        boolean[] drained = new boolean[1];
        BoundedJob.Result result =
            WorkHold.observing(() -> BoundedJob.run("Waiting for the .mdo export of " + key, timeoutMs, //$NON-NLS-1$
                monitor -> {
                    try
                    {
                        drained[0] = waitExportComputations(ddManager, timeoutMs);
                    }
                    finally
                    {
                        // Reopens the gate for this project. Set from the JOB thread, because the
                        // whole point is to know when the platform call came back - which, on the
                        // timeout path, is after the caller has already gone.
                        returned.set(true);
                    }
                }));
        if (result.getOutcome() == BoundedJob.Outcome.TIMED_OUT_BEFORE_START)
        {
            // The ONLY outcome that proves the work neither ran nor ever will: cancelling it is
            // what kept it from starting. Nothing is outstanding, so reopen at once.
            //
            // NOT_RUN deliberately does NOT join this: there the job left the queue without our
            // cancel, which happens with a SUSPENDED job manager - the job is still scheduled and
            // will run when the manager resumes, so reopening now would let a second one be
            // scheduled on top of it. INTERRUPTED is left closed for the same reason. Neither can
            // strand the slot, because the slot also reopens on its own deadline.
            returned.set(true);
        }

        if (result.getOutcome() == BoundedJob.Outcome.COMPLETED && result.getFailure() == null)
        {
            return drained[0] ? DiskExportState.DRAINED : DiskExportState.PENDING;
        }
        if (result.getFailure() != null)
        {
            // Includes an InterruptedException raised INSIDE the job: that interrupted the job's
            // own thread, not this one, so the caller's interrupt flag must be left alone. The one
            // outcome where the CALLER was interrupted is INTERRUPTED, and BoundedJob has already
            // restored the flag for it before returning.
            Log.error("Error waiting for the .mdo export of " + project.getName(), //$NON-NLS-1$
                result.getFailure());
        }
        Log.info("Disk export did not drain for " + project.getName() + " (" //$NON-NLS-1$ //$NON-NLS-2$
            + result.getOutcome() + " after " + result.getElapsedMs() + "ms)"); //$NON-NLS-1$ //$NON-NLS-2$
        if (result.getOutcome() == BoundedJob.Outcome.NOT_RUN)
        {
            // Something OTHER than our deadline kept the wait from ever running, so the pipeline
            // was never asked anything - and this can happen in milliseconds. That is "not
            // observed", not "still pending": refusing here would fail a healthy call while
            // claiming a 60s export timeout that never elapsed.
            //
            // TIMED_OUT_BEFORE_START deliberately does NOT join this branch. There the work also
            // never ran, but it was OUR deadline that elapsed - 60s passed and the export is still
            // unaccounted for, which is exactly the state the refusal exists to report.
            return DiskExportState.UNOBSERVABLE;
        }
        return DiskExportState.PENDING;
    }

    static boolean waitExportComputations(IDerivedDataManager manager, long timeoutMs) throws InterruptedException
    {
        // Object/blob exporters enqueue EXP_CL to remove their deleted files' empty directories.
        // Await it after its producers, within the same budget, before claiming disk completion.
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        if (!manager.waitComputation(timeoutMs, true, EXPORT_OBJECTS_SEGMENT, EXPORT_BLOBS_SEGMENT)) return false;
        long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
        return remaining > 0 && manager.waitComputation(remaining, true, "EXP_CL"); //$NON-NLS-1$
    }

    /** How a bounded {@link #waitForObjectValidation} ended. */
    public enum ValidationState
    {
        /** EDT confirmed the validation segments computed for every named object. */
        COMPLETE,
        /** Not confirmed within the deadline, or a previous wait for the project is still out. */
        PENDING,
        /**
         * Could not be asked or answered: no derived-data service, not a DT project, no registered
         * validation segment, a failed (broken) record, or the job never ran.
         */
        UNOBSERVABLE
    }

    /**
     * The derived-data calls one validation wait makes; a seam so the segment guard is testable
     * without a live pipeline.
     */
    interface ValidationPipeline
    {
        /**
         * @param segmentId a segment id
         * @return whether this project's pipeline registers it; {@code false} when unprovable
         */
        boolean registers(String segmentId);

        /**
         * {@code IDerivedDataManager.waitComputation(Map, long)}.
         *
         * @param scope per top-object id, registered segment ids only
         * @param timeoutMs the platform timeout, positive
         * @return the platform's answer
         * @throws InterruptedException when the waiting thread is interrupted
         */
        boolean waitComputation(Map<Long, Collection<String>> scope, long timeoutMs) throws InterruptedException;

        /**
         * {@code IDerivedDataManager.isComputed(long, Collection)}: none of the segments is still
         * pending on the object's record.
         *
         * @param topObjectId the BM top-object id
         * @param segmentIds registered segment ids, not empty
         * @return whether the object's record has none of them pending
         */
        boolean isComputed(long topObjectId, Collection<String> segmentIds);
    }

    /**
     * Waits until EDT has validated the given top objects - per object, not project-wide.
     * <p>
     * {@code IDerivedDataManager.waitComputation(Map, long)} first drains the accumulated change
     * contexts, then waits until none of the registered {@link #VALIDATION_SEGMENTS} is pending for
     * the named objects, raising their pipeline priority meanwhile. Its timeout is advisory (it
     * retries once), so it runs inside a {@link BoundedJob}, with at most one outstanding validation
     * wait per project, exactly like {@link #waitForDiskExport}. Must not be called inside a BM
     * transaction.
     *
     * @param project the workspace project owning the objects
     * @param topObjectIds BM ids of the top objects to wait for; empty yields UNOBSERVABLE
     * @param timeoutMs the hard deadline in milliseconds
     * @return how the wait ended; never {@code null}
     */
    public static ValidationState waitForObjectValidation(IProject project, Collection<Long> topObjectIds,
        long timeoutMs)
    {
        if (topObjectIds == null || topObjectIds.isEmpty())
        {
            // The platform rejects an empty scope; there is nothing to observe.
            return ValidationState.UNOBSERVABLE;
        }
        IDerivedDataManager ddManager;
        try
        {
            ddManager = resolveDerivedDataManager(project);
        }
        catch (RuntimeException e)
        {
            Log.warning("Could not resolve the derived data manager for validation: " + e); //$NON-NLS-1$
            return ValidationState.UNOBSERVABLE;
        }
        if (ddManager == null)
        {
            return ValidationState.UNOBSERVABLE;
        }
        return waitForObjectValidation(pipelineOf(ddManager), project.getName(), topObjectIds, timeoutMs);
    }

    /**
     * The bounded wait over a {@link ValidationPipeline}: slot, job, outcome mapping.
     *
     * @param pipeline the project's derived-data calls
     * @param key the project name, the slot key
     * @param topObjectIds BM ids of the top objects, not empty
     * @param timeoutMs the hard deadline in milliseconds
     * @return how the wait ended; never {@code null}
     */
    static ValidationState waitForObjectValidation(ValidationPipeline pipeline, String key,
        Collection<Long> topObjectIds, long timeoutMs)
    {
        long platformTimeoutMs = platformTimeoutMs(timeoutMs);
        AtomicBoolean returned = beginValidationWait(key, platformTimeoutMs);
        if (returned == null)
        {
            Log.info("A previous validation wait for " + key //$NON-NLS-1$
                + " has not returned yet; not starting another one"); //$NON-NLS-1$
            return ValidationState.PENDING;
        }

        ValidationState[] state = { ValidationState.PENDING };
        BoundedJob.Result result = WorkHold.observing(
            () -> BoundedJob.run("Waiting for the validation of written objects in " + key, //$NON-NLS-1$
            platformTimeoutMs, monitor -> {
                try
                {
                    state[0] = validate(pipeline, topObjectIds, platformTimeoutMs);
                }
                finally
                {
                    returned.set(true);
                }
            }));
        if (result.getOutcome() == BoundedJob.Outcome.TIMED_OUT_BEFORE_START)
        {
            // Never ran and never will: nothing outstanding, reopen at once (see waitForDiskExport).
            returned.set(true);
        }
        if (result.getOutcome() == BoundedJob.Outcome.COMPLETED && result.getFailure() == null)
        {
            if (state[0] == ValidationState.UNOBSERVABLE)
            {
                Log.info("Validation of the written objects in " + key //$NON-NLS-1$
                    + " is not observable: no registered validation segment, or a failed record"); //$NON-NLS-1$
            }
            return state[0];
        }
        if (result.getFailure() != null || result.getOutcome() == BoundedJob.Outcome.NOT_RUN)
        {
            // The pipeline was never successfully asked: unobserved, not pending. Not an ERROR -
            // it degrades a write's marker report, it does not fail the write.
            Log.warning("Validation wait for " + key + " was not observable (" //$NON-NLS-1$ //$NON-NLS-2$
                + result.getOutcome() + ", " + result.getFailure() + ")"); //$NON-NLS-1$ //$NON-NLS-2$
            return ValidationState.UNOBSERVABLE;
        }
        return ValidationState.PENDING;
    }

    /**
     * One wait, run inside the bounded job: registered segments only, then the platform wait, then
     * the record re-check.
     * <p>
     * An unregistered id must never reach the platform: on EDT 2026.2.1
     * {@code AsyncProcessingPipeline.increasePriority(Map)} queues it in the priority task queue
     * even without a segment group, and {@code PriorityTaskQueue.hasAllowedPriorityTasks} then
     * dereferences its missing dependency set on every scheduling pass.
     * <p>
     * {@code waitComputation} counts a BROKEN record (a validator failed three times) as done
     * while the failed segment stays unconfirmed on it, so a {@code true} is re-checked per object
     * with {@code isComputed(long, Collection)}, which ignores the broken flag.
     *
     * @param pipeline the project's derived-data calls
     * @param topObjectIds BM ids of the top objects, not empty
     * @param platformTimeoutMs the platform timeout, positive
     * @return how the wait ended
     * @throws InterruptedException when the job thread is interrupted
     */
    static ValidationState validate(ValidationPipeline pipeline, Collection<Long> topObjectIds,
        long platformTimeoutMs) throws InterruptedException
    {
        List<String> segments = registeredSegments(pipeline);
        if (segments.isEmpty())
        {
            return ValidationState.UNOBSERVABLE;
        }
        Map<Long, Collection<String>> scope = new LinkedHashMap<>();
        for (Long id : topObjectIds)
        {
            scope.put(id, segments);
        }
        if (!pipeline.waitComputation(scope, platformTimeoutMs))
        {
            return ValidationState.PENDING;
        }
        for (Long id : topObjectIds)
        {
            if (!pipeline.isComputed(id.longValue(), segments))
            {
                return ValidationState.UNOBSERVABLE;
            }
        }
        return ValidationState.COMPLETE;
    }

    /**
     * The {@link #VALIDATION_SEGMENTS} this project's pipeline registers.
     *
     * @param pipeline the project's derived-data calls
     * @return the registered ids, in list order; empty when none is provably registered
     */
    static List<String> registeredSegments(ValidationPipeline pipeline)
    {
        List<String> registered = new ArrayList<>();
        for (String segmentId : VALIDATION_SEGMENTS)
        {
            if (pipeline.registers(segmentId))
            {
                registered.add(segmentId);
            }
        }
        return registered;
    }

    /**
     * The production {@link ValidationPipeline}.
     * <p>
     * EDT has no API that lists a pipeline's segments. {@code IDerivedDataManager.isComputed(String...)}
     * reaches {@code AsyncProcessingPipeline.isSegmentComputed}, which asserts "Unsupported segment
     * is specified" on the same map whose entries are added together with the segment group and
     * the dependency set; so a probe that returns proves the id is registered, and a throw of any
     * kind counts as unregistered.
     */
    private static ValidationPipeline pipelineOf(IDerivedDataManager ddManager)
    {
        return new ValidationPipeline()
        {
            @Override
            public boolean registers(String segmentId)
            {
                try
                {
                    ddManager.isComputed(new String[] { segmentId });
                    return true;
                }
                catch (RuntimeException e)
                {
                    return false;
                }
            }

            @Override
            public boolean waitComputation(Map<Long, Collection<String>> scope, long timeoutMs)
                throws InterruptedException
            {
                return ddManager.waitComputation(scope, timeoutMs);
            }

            @Override
            public boolean isComputed(long topObjectId, Collection<String> segmentIds)
            {
                return ddManager.isComputed(topObjectId, segmentIds);
            }
        };
    }

    /**
     * The timeout handed to the platform: always positive, because EDT 2026.1.1 asserts
     * {@code timeout > 0} in {@code waitComputationExt}.
     *
     * @param timeoutMs the requested deadline
     * @return a deadline of at least one millisecond
     */
    static long platformTimeoutMs(long timeoutMs)
    {
        return Math.max(1L, timeoutMs);
    }

    /**
     * Claims the single export-wait slot for a project.
     * <p>
     * Package-visible so the accumulation limit can be pinned without a live pipeline: it is the
     * whole answer to "the deadline frees the caller but cannot stop the platform call", and a
     * limit nobody tests is a limit that quietly stops holding.
     *
     * @param projectName the project whose slot to claim
     * @param timeoutMs the wait's deadline, which also sizes how long an unreturned claim holds
     * @return the flag the wait must set when it returns, or {@code null} when a previous wait for
     *     this project has not come back yet and no new one may be started
     */
    static AtomicBoolean beginExportWait(String projectName, long timeoutMs)
    {
        return beginWait(projectName, timeoutMs);
    }

    /**
     * {@link #beginExportWait(String, long)} for a caller whose deadline is shorter than the wait it
     * stands in for: an unreturned claim holds as long as a {@code holdBasisMs} wait's would, so a short
     * caller deadline never lets a wedged pipeline collect unstoppable jobs faster.
     *
     * @param projectName the project whose slot to claim
     * @param timeoutMs the caller's deadline
     * @param holdBasisMs the deadline whose hold an unreturned claim keeps, when longer
     * @return the flag, or {@code null} when a previous wait has not come back yet
     */
    static AtomicBoolean beginExportWait(String projectName, long timeoutMs, long holdBasisMs)
    {
        return beginWait(projectName, Math.max(timeoutMs, holdBasisMs));
    }

    /**
     * Claims the single validation-wait slot for a project. A separate key from the export slot, so
     * the two waits of one write never block each other.
     *
     * @param projectName the project whose slot to claim
     * @param timeoutMs the wait's deadline, which also sizes how long an unreturned claim holds
     * @return the flag the wait must set when it returns, or {@code null} when a previous
     *     validation wait for this project has not come back yet
     */
    static AtomicBoolean beginValidationWait(String projectName, long timeoutMs)
    {
        return beginWait(VALIDATION_SLOT_PREFIX + projectName, timeoutMs);
    }

    /**
     * Claims the single bounded-marker-read slot for a project, so reads stuck behind a model
     * service operation do not pile up one job per write.
     *
     * @param projectName the project whose slot to claim
     * @param timeoutMs the read's deadline, which also sizes how long an unreturned claim holds
     * @return the flag the read must set when it returns, or {@code null} when a previous read for
     *     this project has not come back yet
     */
    static AtomicBoolean beginMarkerRead(String projectName, long timeoutMs)
    {
        return beginWait(MARKER_READ_SLOT_PREFIX + projectName, timeoutMs);
    }

    /**
     * Claims the single slot for the bounded top-object lookup and marker reads of a module write
     * ({@code write_module_source}), apart from {@link #beginMarkerRead}.
     *
     * @param projectName the project whose slot to claim
     * @param timeoutMs the job's deadline, which also sizes how long an unreturned claim holds
     * @return the flag the job must set when it returns, or {@code null} when a previous one for this project has
     *     not come back yet
     */
    static AtomicBoolean beginModuleMarkerRead(String projectName, long timeoutMs)
    {
        return beginWait(MODULE_MARKER_SLOT_PREFIX + projectName, timeoutMs);
    }

    /**
     * Claims the single slot for a bounded read of a project's files - a module's state line read back from a
     * {@code .mdo} (AdoptedModuleState), and each read of ExtensionRootBuilder's look at a new extension's root file and
     * at each file beside it, which share it: both read files under the project's location, and a file system that does
     * not answer one of them answers neither - so reads stuck in it do not pile up one job per write: a read its
     * deadline cut off keeps its job until the file system answers. A key of its own, so it never refuses - and is
     * never refused by - the export wait, the validation wait or the marker read.
     *
     * @param projectName the project whose slot to claim
     * @param timeoutMs sizes how long an unreturned claim holds: three times it
     * @return the flag to set when the read's job ends - the read returned, or the job ended without running it - or
     *     {@code null} when the job of a previous read for this project has not ended and its claim has not lapsed
     */
    static AtomicBoolean beginStateLineRead(String projectName, long timeoutMs)
    {
        return beginWait(STATE_LINE_READ_SLOT_PREFIX + projectName, timeoutMs);
    }

    /**
     * How much longer a project's claim for a state-line read holds while its job has not ended - so a test can pin
     * the size of the claim, which its caller chooses ({@link #beginStateLineRead}'s timeout), without waiting it out.
     * Counted on {@link #slotClock}, the clock the claim lapses on.
     *
     * @param projectName the project
     * @return the milliseconds until the claim lapses, rounded up - a claim with less than a millisecond left still
     *     holds - or 0 when the project holds no such claim: none taken, its job ended, or the claim lapsed
     */
    static long stateLineReadHoldLeftMs(String projectName)
    {
        ExportWaitSlot slot = EXPORT_WAIT_RETURNED.get(STATE_LINE_READ_SLOT_PREFIX + projectName);
        if (slot == null || slot.returned.get())
        {
            return 0L;
        }
        long leftNanos = slot.reopenAtNanos - slotClock.get().getAsLong();
        return leftNanos <= 0L ? 0L : (leftNanos - 1L) / NANOS_PER_MILLI + 1L;
    }

    /**
     * The one limiter behind every slot - the export wait, the validation wait, the marker read and the state-line
     * read, each on a key of its own. A key is refused while its last claim holds: its flag is not set, and its hold -
     * three times the holder's timeout ({@link #slotHoldMs}) - has not elapsed on {@link #slotClock} since the claim
     * was taken. That is elapsed time on a monotonic clock, so a claim holds exactly that long whatever the system
     * clock does; two readings are compared by their difference, as a monotonic reading's origin is arbitrary and the
     * reading may wrap.
     * <p>
     * When the flag is set is for the holder to decide. The export wait, the validation wait and the marker read set
     * it from their job's body when the platform call returns, and at once when their own cancel kept the job from
     * starting - so a job that something else cancelled before it ran holds their claim until it lapses. The
     * state-line read also sets it from the job's terminal notification - BoundedJob's completion callback, the job's
     * {@code done} event, which EDT sends as well when it ends a job that never ran (AdoptedModuleState.readBounded);
     * the same hook could serve the other three.
     *
     * @param slotKey the slot's key: its prefix, then the project's name
     * @param timeoutMs the holder's timeout, which sizes the hold
     * @return the new claim's flag, or {@code null} when the key's last claim still holds
     */
    private static AtomicBoolean beginWait(String slotKey, long timeoutMs)
    {
        ExportWaitSlot[] granted = new ExportWaitSlot[1];
        claimSlot(slotKey, timeoutMs, null, granted);
        return granted[0] == null ? null : granted[0].returned;
    }

    /**
     * {@link #beginWait} for a wait others may join: the new claim carries the future its answer is published on, and
     * a refused claim answers the future of the wait that holds the key.
     *
     * @param slotKey the slot's key: its prefix, then the project's name
     * @param timeoutMs the holder's timeout, which sizes the hold
     * @return the claim: owned, or the outcome of the wait to join
     */
    private static JoinableWait beginJoinableWait(String slotKey, long timeoutMs)
    {
        ExportWaitSlot[] granted = new ExportWaitSlot[1];
        ExportWaitSlot held = claimSlot(slotKey, timeoutMs, new CompletableFuture<>(), granted);
        if (granted[0] != null)
        {
            return new JoinableWait(granted[0].returned, granted[0].outcome);
        }
        // A key of its own: every holder carries a future.
        return new JoinableWait(null, held.outcome);
    }

    /**
     * The one claim decision behind every slot. Sets {@code granted[0]} to the new claim, or leaves it {@code null}
     * when the key's last claim still holds.
     *
     * @return the slot that holds the key after the decision
     */
    private static ExportWaitSlot claimSlot(String slotKey, long timeoutMs,
        CompletableFuture<DerivedDataState> outcome, ExportWaitSlot[] granted)
    {
        long holdNanos = TimeUnit.MILLISECONDS.toNanos(slotHoldMs(timeoutMs));
        // compute(), not get()+put(): the map holds the bin lock across the whole decision, so two
        // writes finishing together cannot both see a free slot and both schedule a Job. A
        // check-then-act here would have made the limit hold only when it was not needed.
        return EXPORT_WAIT_RETURNED.compute(slotKey, (name, prior) -> {
            long now = slotClock.get().getAsLong();
            if (prior != null && !prior.returned.get() && now - prior.reopenAtNanos < 0)
            {
                return prior;
            }
            granted[0] = new ExportWaitSlot(new AtomicBoolean(), now + holdNanos, outcome);
            return granted[0];
        });
    }

    /**
     * How long a slot stays claimed by a wait that never came back - elapsed on {@link #slotClock}, counted from the
     * moment the claim is taken.
     * <p>
     * A stuck waiter must not shut a project out for the rest of the session, so the claim expires
     * even when nothing ever sets the flag. The platform wait can legitimately outlive its own
     * timeout argument by roughly double (it spends the budget draining contexts and then starts a
     * fresh deadline), so the hold is three times the deadline: comfortably past any wait that is
     * merely slow, and still bounded for one that is wedged.
     *
     * @param timeoutMs the wait's deadline
     * @return the hold in milliseconds
     */
    private static long slotHoldMs(long timeoutMs)
    {
        return 3 * Math.max(1L, timeoutMs);
    }

    /**
     * A project's claim: the flag its holder sets, when, on {@link #slotClock}, the claim lapses anyway, and - for a
     * joinable wait only - the future its answer is published on.
     */
    private static final class ExportWaitSlot
    {
        private final AtomicBoolean returned;
        private final long reopenAtNanos;
        private final CompletableFuture<DerivedDataState> outcome;

        ExportWaitSlot(AtomicBoolean returned, long reopenAtNanos,
            CompletableFuture<DerivedDataState> outcome)
        {
            this.returned = returned;
            this.reopenAtNanos = reopenAtNanos;
            this.outcome = outcome;
        }
    }

    /**
     * A claim on a joinable wait ({@link #beginJoinableWait}): owned - the holder runs the wait and ends it - or the
     * outcome of the wait that holds the key, to join.
     */
    private record JoinableWait(AtomicBoolean returned, CompletableFuture<DerivedDataState> outcome)
    {
        boolean owned()
        {
            return returned != null;
        }

        /** Frees the key, then publishes the answer: a joiner woken by it can claim the key at once. */
        void end(DerivedDataState state)
        {
            returned.set(true);
            outcome.complete(state);
        }
    }

    /** Drops every recorded export-wait slot; for tests, which must not inherit each other's state. */
    static void forgetExportWaits()
    {
        EXPORT_WAIT_RETURNED.clear();
    }

    /**
     * Puts every slot on {@code clock} and answers the clock they were on - for a test, which steps time instead of
     * sleeping, and puts the original back afterwards.
     *
     * @param clock a monotonic reading in nanoseconds
     * @return the clock the slots were on
     */
    static LongSupplier useSlotClock(LongSupplier clock)
    {
        LongSupplier previous = slotClock.get();
        slotClock.set(clock);
        return previous;
    }

    /**
     * Has {@code observer} told the project's name each time a derived-data wait joins an outstanding one, and answers
     * the observer it replaces - for a test, which releases the outstanding wait only once the joiner is in.
     *
     * @param observer what to tell
     * @return the observer before
     */
    static Consumer<String> observeDerivedDataJoins(Consumer<String> observer)
    {
        return derivedDataJoinObserver.getAndSet(observer);
    }

    /**
     * Resolves the project's derived-data manager, logging which link of the chain was missing.
     *
     * @param project the workspace project
     * @return the manager, or {@code null} when the project or a service is unavailable
     */
    static IDerivedDataManager resolveDerivedDataManager(IProject project)
    {
        var services = EdtAccess.projects();
        if (project == null || services == null)
        {
            return null;
        }
        IDerivedDataManagerProvider ddProvider = services.getDerivedDataManagerProvider();
        if (ddProvider == null)
        {
            Log.info("IDerivedDataManagerProvider not available, skipping DD wait"); //$NON-NLS-1$
            return null;
        }

        IDtProjectManager dtProjectManager = services.getDtProjectManager();
        if (dtProjectManager == null)
        {
            Log.info("IDtProjectManager not available, skipping DD wait"); //$NON-NLS-1$
            return null;
        }

        IDtProject dtProject = dtProjectManager.getDtProject(project);
        if (dtProject == null)
        {
            Log.info("Not a DtProject, skipping DD wait: " + project.getName()); //$NON-NLS-1$
            return null;
        }

        IDerivedDataManager ddManager = ddProvider.get(dtProject);
        if (ddManager == null)
        {
            Log.info("IDerivedDataManager not available for project: " + project.getName()); //$NON-NLS-1$
        }
        return ddManager;
    }
}
