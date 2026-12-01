/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

import com._1c.g5.v8.dt.validation.marker.IMarkerManager;
import com._1c.g5.v8.dt.validation.marker.MarkerFilter;
import com._1c.g5.v8.dt.validation.marker.MarkerSeverity;
import com.ditrix.edt.mcp.server.Activator;

/**
 * The EDT validation markers of ONE BSL module around a write to it (issue #1067): the markers the module
 * has after the write, the ones the write added ({@code newMarkers}), and an honest
 * {@code markersIncomplete} when EDT's validation was not confirmed finished within the budget.
 * <p>
 * Unlike {@link WrittenObjectMarkers}, which slices by BM top object, a module's markers are sliced by the
 * module itself: a BSL marker carries the URI of its problem ({@code TEXT_URI_TO_PROBLEM}), and the slice is
 * the project's markers whose module path is the written one - the same {@link MarkerRows} reading
 * {@code get_project_errors modulePaths} uses, so the two always agree. That reading is a handful of map
 * reads per marker and needs no BM transaction (the object presentation is not read).
 * <p>
 * {@code newMarkers} is a multiset difference by {@code short check UID + message}: the line is NOT part of the key
 * because the edit itself shifts lines. A marker of the "before" snapshot cancels one marker of the same key
 * "after"; what is left is new. A message that names a line or a name the edit changed therefore reads as a
 * fixed marker plus a new one.
 * <p>
 * Both marker lists - the one before the write, the base of {@code newMarkers}, and the one after it - belong to
 * ONE {@link Observation} of the workspace build, open for the whole call. Its javadoc is the contract: what a
 * known baseline and a complete report guarantee, and what the platform does not let anyone see.
 * <p>
 * The wait happens outside any transaction and lock: the write has already returned. It is the workspace
 * build first (writing a file only SCHEDULES the build that makes EDT see the change), then ALL the project's
 * derived data. The per-object validation wait ({@code BuildUtils.waitForObjectValidation}) is deliberately not
 * used: it covers only the BM-keyed check segments and excludes the BSL language checks, whose markers are keyed
 * by the module URI - exactly the markers of a module - so it could return while they are still pending.
 * <p>
 * The marker read is always a complete pass over the project's markers filtered by the module path; it is the
 * only slice that cannot miss a marker, so a complete report is published only after it.
 */
public final class ModuleMarkers
{
    /** At most this many rows per table, most severe first: the same cap as the metadata writes' markers. */
    public static final int MAX_ROWS = WrittenObjectMarkers.MAX_ROWS;

    /** Frontmatter key: the markers the write added. */
    public static final String KEY_NEW_COUNT = "newMarkerCount"; //$NON-NLS-1$

    /** Frontmatter key: the caller asked not to wait for or read the markers ({@code awaitMarkers=false}). */
    public static final String KEY_SKIPPED = "markersSkipped"; //$NON-NLS-1$

    /**
     * The most {@link Observation#open} waits for a build or validation still ahead of the baseline: half of the
     * marker budget, so the closing wait after the write keeps its own full budget.
     */
    private static final long BASELINE_SETTLE_MS = WrittenObjectMarkers.VALIDATION_BUDGET_MS / 2;

    /** Below this a slice of the budget cannot observe a validation; not started. */
    private static final long MIN_USEFUL_WAIT_MS = 1_000L;

    /** The least a bounded marker read gets, so a spent budget still reads the snapshot. */
    private static final long MIN_READ_MS = WrittenObjectMarkers.MIN_READ_MS;

    /** Why the list is incomplete. Declaration order is the precedence when several apply. */
    public enum Reason
    {
        /** The marker read threw. */
        READ_FAILED("readFailed"), //$NON-NLS-1$
        /** Eclipse's automatic build is off: the write schedules no build, so EDT has not seen it. */
        AUTO_BUILD_DISABLED("autoBuildDisabled"), //$NON-NLS-1$
        /** The build or validation state could not be observed. */
        VALIDATION_UNOBSERVABLE("validationUnobservable"), //$NON-NLS-1$
        /** The build or validation was not confirmed finished within the budget. */
        VALIDATION_PENDING("validationPending"), //$NON-NLS-1$
        /** EDT runs with {@code -DdisableProjectChecks=true}. */
        CHECKS_DISABLED("checksDisabled"), //$NON-NLS-1$
        /** The call came on the SWT thread: waiting there could stall EDT, so nothing was waited for or read. */
        UI_THREAD("uiThread"); //$NON-NLS-1$

        private final String wire;

        Reason(String wire)
        {
            this.wire = wire;
        }

        /** @return the value published in {@code markersIncompleteReason} */
        public String wire()
        {
            return wire;
        }
    }

    /** One marker of the module. */
    public static final class Entry
    {
        final MarkerSeverity severity;
        final String checkId;
        /** The marker's own short check UID: stable, unlike the symbolic id the check repository may fail to resolve. */
        final String checkUid;
        final String message;
        final Integer line;

        /**
         * @param severity the severity, may be {@code null}
         * @param checkId the symbolic check id, else the short UID; may be {@code null}
         * @param message the marker message; {@code null} reads as empty
         * @param line the 1-based line, or {@code null}
         */
        public Entry(MarkerSeverity severity, String checkId, String message, Integer line)
        {
            this(severity, checkId, null, message, line);
        }

        /**
         * @param severity the severity, may be {@code null}
         * @param checkId the symbolic check id (display), else the short UID; may be {@code null}
         * @param checkUid the marker's short check UID (comparison identity); {@code null} when unknown
         * @param message the marker message; {@code null} reads as empty
         * @param line the 1-based line, or {@code null}
         */
        public Entry(MarkerSeverity severity, String checkId, String checkUid, String message, Integer line)
        {
            this.severity = severity;
            this.checkId = checkId == null ? "" : checkId; //$NON-NLS-1$
            this.checkUid = checkUid == null ? "" : checkUid; //$NON-NLS-1$
            this.message = message == null ? "" : message; //$NON-NLS-1$
            this.line = line;
        }

        /**
         * @return what identifies the marker across an edit: the short check UID (the symbolic id only when the
         *         marker has none) and the message, never the line
         */
        String key()
        {
            return (checkUid.isEmpty() ? checkId : checkUid) + '\u0000' + message;
        }
    }

    /** The platform calls, behind a seam so the decision can be tested without a live EDT. */
    public interface Environment
    {
        /**
         * @return whether Eclipse's automatic build is on
         * @throws RuntimeException when the setting cannot be read (the state is then unknown, not "on")
         */
        boolean autoBuilding();

        /**
         * A non-blocking probe: whether EDT has finished validating what it has seen of the project, so a marker
         * read now is the validated state of the module and not a half-computed one. It is not so while a workspace
         * build is queued or running either: derived data stays idle until a scheduled build runs.
         *
         * @param projectName the project
         * @return {@link BuildUtils.Validation#VALIDATED} only when no workspace build is pending and the project's
         *         derived data is idle and fully computed; {@link BuildUtils.Validation#UNKNOWN} when that could
         *         not be asked - an implementation that throws instead is read the same way
         */
        BuildUtils.Validation validation(String projectName);

        /**
         * Opens the watch on the workspace build that an {@link Observation} keeps for the whole call.
         *
         * @return the open watch; the caller closes it
         */
        BuildUtils.BuildWatch watchBuilds();

        /**
         * Waits, bounded, for the workspace build the write scheduled.
         *
         * @param timeoutMs the deadline
         * @return how the wait ended
         */
        BuildUtils.BuildWait awaitBuild(long timeoutMs);

        /**
         * Waits for ALL the project's derived data, outside any transaction: the barrier that also covers the
         * BSL checks keyed by module URI.
         *
         * @param projectName the project
         * @param timeoutMs the deadline
         * @return {@code true} only when the project's derived data completed
         */
        boolean awaitDerivedData(String projectName, long timeoutMs);

        /**
         * Waits, bounded, until no workspace build is pending and the project's derived data is complete: the
         * state a baseline can be taken in. One budget covers both waits; reuses {@link #awaitBuild} and
         * {@link #awaitDerivedData}.
         *
         * @param projectName the project
         * @param timeoutMs the deadline for both waits together
         * @return {@code true} only when the build drained and the derived data completed within the deadline
         */
        default boolean awaitQuiet(String projectName, long timeoutMs)
        {
            long deadlineAtMs = nowMs() + timeoutMs;
            if (awaitBuild(timeoutMs) != BuildUtils.BuildWait.DRAINED)
            {
                return false;
            }
            long remainingMs = deadlineAtMs - nowMs();
            return remainingMs >= MIN_USEFUL_WAIT_MS && awaitDerivedData(projectName, remainingMs);
        }

        /**
         * Reads the module's markers, bounded: a complete pass over the project's markers, filtered by the
         * module path.
         *
         * @param projectName the project
         * @param modulePath the src/-relative module path
         * @param timeoutMs the deadline
         * @return the markers; never {@code null}
         * @throws WrittenObjectMarkers.ReadTimedOut when the deadline elapsed or a previous read is still out
         */
        List<Entry> read(String projectName, String modulePath, long timeoutMs);

        /** @return whether the check framework is disabled globally */
        boolean checksDisabled();
    }

    /** What a module write reports about the module's markers. */
    public static final class Report
    {
        final String modulePath;
        final Reason reason;
        final List<Entry> markers;
        /** {@code null} when the markers before the write were not available. */
        final List<Entry> newMarkers;
        final long budgetMs;
        /** The caller asked not to wait for or read the markers. */
        final boolean skipped;
        /** The markers were not read at all (skipped, or the call came on the SWT thread). */
        final boolean unread;

        Report(String modulePath, Reason reason, List<Entry> markers, List<Entry> newMarkers, long budgetMs)
        {
            this(modulePath, reason, markers, newMarkers, budgetMs, false, false);
        }

        private Report(String modulePath, Reason reason, List<Entry> markers, List<Entry> newMarkers, long budgetMs,
            boolean skipped, boolean unread)
        {
            this.unread = unread;
            this.modulePath = modulePath;
            this.reason = reason;
            this.markers = markers;
            this.newMarkers = newMarkers;
            this.budgetMs = budgetMs;
            this.skipped = skipped;
        }

        /**
         * The report of a write whose caller passed {@code awaitMarkers=false}: nothing was waited for or read.
         *
         * @param modulePath the src/-relative module path
         * @return the report
         */
        public static Report skipped(String modulePath)
        {
            return new Report(modulePath, null, Collections.<Entry> emptyList(), null, 0L, true, true);
        }

        /**
         * The report of a write that came on the SWT thread: waiting for the build and validation there could
         * stall EDT, so nothing was waited for or read.
         *
         * @param modulePath the src/-relative module path
         * @return the report, incomplete with reason {@code uiThread}
         */
        public static Report uiThread(String modulePath)
        {
            return new Report(modulePath, Reason.UI_THREAD, Collections.<Entry> emptyList(), null, 0L, false, true);
        }

        /** @return whether the markers were not read at all (skipped, or the SWT thread) */
        public boolean isUnread()
        {
            return unread;
        }

        /** @return whether the markers were deliberately not read ({@code awaitMarkers=false}) */
        public boolean isSkipped()
        {
            return skipped;
        }

        /** @return whether the list is not confirmed complete */
        public boolean incomplete()
        {
            return reason != null;
        }

        /** @return the reason, or {@code null} when complete */
        public Reason reason()
        {
            return reason;
        }

        /** @return the number of markers the module has after the write */
        public int markerCount()
        {
            return markers.size();
        }

        /** @return the number of markers the write added, or -1 when the markers before it were unknown */
        public int newMarkerCount()
        {
            return newMarkers == null ? -1 : newMarkers.size();
        }
    }

    private ModuleMarkers()
    {
        // Utility class
    }

    /**
     * ONE observation of the workspace build around ONE module write: opened before the first probe of the call,
     * closed after the final marker read. Every statement the report makes about build and validation state is
     * taken from it; there is no second mechanism beside it.
     * <p>
     * <b>What is observed.</b> A {@link BuildUtils.BuildWatch} counts every state change of a workspace build job
     * for the whole call (Eclipse schedules one at the end of EVERY top-level workspace operation, so every
     * completed save shows), remembers a build that ended canceled or failed, and knows of a build it saw moving
     * whether its end has been notified. On top of it the validated state of the project is PROVEN the same way
     * before the write and after it:
     * <ol>
     * <li>take the watch's event count - the mark;
     * <li>probe, without waiting, that no build is pending and the derived data is idle and fully computed. Only
     * {@link BuildUtils.Validation#VALIDATED} counts; a probe that could not be asked is
     * {@link BuildUtils.Validation#UNKNOWN} and is never waited on and asked again;
     * <li>read the module's markers completely;
     * <li>probe once more, and find the event count still at the mark, no build with its end still to be notified,
     * and no failed build on record.
     * </ol>
     * A build that is not in the queue at step 2 has to be scheduled before it can start, and the job manager
     * delivers that notification before it lets the job start (see {@link BuildUtils#watchWorkspaceBuild}): an
     * unchanged count at step 4 means no build ran around the read.
     * <p>
     * <b>The intervals of the call</b>, by what a build event in each of them means:
     * <ol>
     * <li><i>From the opening to the baseline mark.</i> When the first probe finds the project validated, the mark
     * was taken right at the opening and this interval is empty. Otherwise it is the bounded wait for the build
     * and validation an earlier save left behind: events are expected, the wait has to end successfully, and the
     * proof starts after it.
     * <li><i>From the baseline mark to the write</i> ({@link #confirmBaseline}, under the modify rule, right before
     * the file is written). Any event, a build that failed or whose end is still to be notified, a module file
     * that changed or is out of sync with the disk, or a probe other than {@code VALIDATED} makes the baseline
     * unknown: {@code newMarkers} is not offered.
     * <li><i>From the write to the closing mark</i> (the mark of the last closing pass). The build this write
     * requested: events are expected.
     * <li><i>From the closing mark to the end of the final marker read.</i> Any event, or EDT found busy again,
     * means the list just read may predate a build. The pass (wait, mark, probe, read, probe) is repeated while
     * passes and budget are left; when they run out the report is {@code markersIncomplete} with
     * {@code validationPending}. A failed build on record, a probe that could not be asked and a module that no
     * longer holds the written text make it {@code markersIncomplete} with {@code validationUnobservable}.
     * </ol>
     * <b>What is guaranteed.</b> A known baseline and a complete report are each a marker list read while the
     * project was proven validated, with no build job moving around the read. Between the two proofs the module
     * file was changed by this write only (its modification stamp up to the write, its content hash after). No
     * build that ended canceled or failed while the observation was open stands behind either list. Whatever could
     * not be established - an exception, a timeout, a missing service - is an unknown baseline or an incomplete
     * report, never "no markers".
     * <p>
     * <b>What is not guaranteed, and why the platform gives no more.</b>
     * <ul>
     * <li>A build that had left the queue BEFORE the observation opened and ended canceled or failed: a finished
     * job leaves nothing in the queue, and {@code AutoBuildJob} keeps its "build still needed" flag private. Every
     * build that moves while the observation is open is on its record, with its outcome.
     * <li>Whose change a build validates. Every save ends in the same workspace auto-build job, so the save of
     * ANOTHER file is validated together with this write when its workspace operation is still in flight at the
     * write (it has changed its file but requests its build only after it released its rule, in
     * {@code Workspace.endOperation}), or when it lands between the write and the closing mark. A marker such a
     * save puts on this module is counted in {@code newMarkers}. The same holds for a save of this module whose
     * thread stalls between changing the file and requesting the build for as long as the baseline takes.
     * <li>The order of job notifications when Eclipse gives it up: the job manager delivers a job's notifications
     * in order and before the job's next state change only until a listener has blocked it for 3 s, and logs when
     * it stops doing so.
     * <li>A change of the model that reaches the derived data without a workspace operation (another tool's or an
     * editor's BM transaction). No build job moves for it; only the two probes around the read can see it.
     * <li>The hand-over from a finished build to the derived data it feeds: "idle and fully computed" is taken as
     * "validated what the builds fed it". It is internal to EDT and not exposed by its API.
     * <li>A change made outside Eclipse, with no workspace operation and no build: only the module file itself is
     * checked for being in sync with the disk.
     * </ul>
     * Under the modify rule nothing waits: {@link #confirmBaseline} asks the watch, the file's revision and the
     * probe, and neither joins a job nor reads markers, so a save of the file is never held up by this report.
     */
    public static final class Observation implements AutoCloseable
    {
        /**
         * The most closing passes of one report: the build of this write, then two more for builds other saves
         * queued behind it.
         */
        static final int MAX_CLOSING_PASSES = 3;

        /** How one closing pass ended. */
        private enum Pass
        {
            /** The project was proven validated around the marker read. */
            PROVEN,
            /** A build job moved, or EDT was not validated, around the read: another pass may prove it. */
            MOVED,
            /** The build or the derived data did not finish within the budget. */
            PENDING,
            /** A build failed, or the state could not be asked. */
            UNOBSERVABLE
        }

        /** One marker read after the write: the list, or why there is none. */
        private static final class Reading
        {
            final List<Entry> entries;
            /** The read completed. */
            final boolean known;
            /** The read threw; when it neither completed nor threw, it timed out. */
            final boolean failed;

            Reading(List<Entry> entries, boolean known, boolean failed)
            {
                this.entries = entries;
                this.known = known;
                this.failed = failed;
            }
        }

        private final Environment env;
        private final String projectName;
        private final String modulePath;
        private final LongSupplier revision;
        /** The one build watch of the call, open from {@link #open} until {@link #close}. */
        private BuildUtils.BuildWatch watch;
        /** The watch's event count taken before the probe that proved the state the baseline was read in. */
        private long baselineMark;
        private long revisionAtRead;
        /** {@code null}: unknown. */
        private List<Entry> baseline;
        /** Whether the baseline read still has to pass {@link #confirmBaseline}; until then it is not offered. */
        private boolean unconfirmed;
        /** The marker read of the latest closing pass. */
        private Reading closingRead;

        private Observation(Environment env, String projectName, String modulePath, LongSupplier revision)
        {
            this.env = env;
            this.projectName = projectName;
            this.modulePath = modulePath;
            this.revision = revision;
        }

        /**
         * The observation of a write that reports no markers (the caller opted out, or the call came on the SWT
         * thread): nothing is watched, probed, waited for or read, and {@link #report} is not asked of it.
         *
         * @return an observation with an unknown baseline
         */
        public static Observation unobserved()
        {
            return new Observation(null, null, null, null);
        }

        /**
         * Opens the build watch - first of all, before anything is probed - and takes the baseline: lets a build or
         * validation an earlier save left behind finish (at most half of the marker budget), then reads the
         * module's markers (one bounded read). Call it BEFORE the write's modify rule is taken: a build needs the
         * workspace lock, and the read joins a job. A module that does not exist yet has no markers and needs none
         * of it. Never throws.
         *
         * @param env the platform seam
         * @param projectName the project
         * @param modulePath the src/-relative module path
         * @param moduleExists whether the module file exists now
         * @param revision a non-blocking probe of the module file's revision as the workspace knows it (its
         *        modification stamp); negative when it cannot vouch for the text on disk (the file is out of
         *        sync with it)
         * @return the open observation; the caller closes it on every path that does not end in {@link #report}.
         *         The baseline of an existing module stays unknown until {@link #confirmBaseline} passes
         */
        public static Observation open(Environment env, String projectName, String modulePath, boolean moduleExists,
            LongSupplier revision)
        {
            Observation observation = new Observation(env, projectName, modulePath, revision);
            try
            {
                observation.watch = env.watchBuilds();
                observation.baseline = moduleExists ? observation.settleAndRead() : Collections.<Entry> emptyList();
            }
            catch (RuntimeException e)
            {
                Activator.logWarning("Could not read the markers of " + modulePath + " before the write: " + e); //$NON-NLS-1$ //$NON-NLS-2$
            }
            observation.unconfirmed = moduleExists && observation.baseline != null;
            return observation;
        }

        /** The baseline's settle, proof and read; {@code null} when one of them was not established. */
        private List<Entry> settleAndRead()
        {
            if (!env.autoBuilding())
            {
                return unknownBecause("Eclipse automatic build is off, so earlier saves were not validated"); //$NON-NLS-1$
            }
            // The mark precedes the probe that vouches for it, so a build that is scheduled and has finished between
            // the two is counted. One that failed before the mark is on the watch's record, checked below.
            baselineMark = watch.events();
            BuildUtils.Validation state = probe();
            if (state == BuildUtils.Validation.PENDING)
            {
                if (!env.awaitQuiet(projectName, BASELINE_SETTLE_MS))
                {
                    // Not probed again: a build that failed has left the queue, and the derived data it never fed
                    // still reads idle and fully computed.
                    return unknownBecause("the build or validation of an earlier save did not finish successfully"); //$NON-NLS-1$
                }
                // The events of the wait belong to the earlier save: the proof starts after them.
                baselineMark = watch.events();
                state = probe();
            }
            if (state != BuildUtils.Validation.VALIDATED)
            {
                // UNKNOWN is final: waiting and asking again could turn a state nobody saw into a known baseline.
                return unknownBecause(state == BuildUtils.Validation.PENDING ? "EDT is still validating the project" //$NON-NLS-1$
                    : "the validation state could not be asked"); //$NON-NLS-1$
            }
            // In this order: the watch records an outcome before it takes the build off its unfinished ones.
            if (watch.buildUnfinished() || watch.buildFailed())
            {
                return unknownBecause("a workspace build ended canceled or failed during the call, or its end " //$NON-NLS-1$
                    + "was not notified yet"); //$NON-NLS-1$
            }
            revisionAtRead = revision.getAsLong();
            if (revisionAtRead < 0)
            {
                return unknownBecause("the module file is out of sync with the disk"); //$NON-NLS-1$
            }
            return env.read(projectName, modulePath, MIN_READ_MS);
        }

        /**
         * Closes the proof of the baseline, under the write's modify rule, after the write's final plan has passed
         * and immediately before the file is written: the rule excludes other workspace writers, so nothing can
         * land between this and the write. Non-blocking: it asks the file's revision, the validation probe and the
         * build watch, and never waits, joins a job or reads markers. When anything moved since the baseline mark
         * the baseline becomes unknown. A baseline that is already final (unknown, or of a new module) is left as
         * it is. Never throws.
         */
        public void confirmBaseline()
        {
            if (!unconfirmed)
            {
                return;
            }
            unconfirmed = false;
            boolean unmoved = false;
            try
            {
                unmoved = revision.getAsLong() == revisionAtRead && probe() == BuildUtils.Validation.VALIDATED
                    && quietSince(baselineMark);
            }
            catch (RuntimeException e)
            {
                Activator.logWarning("Could not confirm the markers of " + modulePath + " before the write: " + e); //$NON-NLS-1$ //$NON-NLS-2$
            }
            if (!unmoved)
            {
                baseline = unknownBecause("the module or the workspace changed after they were read"); //$NON-NLS-1$
            }
        }

        /**
         * @return the markers before the write, or {@code null} when they are unknown - also while an existing
         *         module's baseline has not passed {@link #confirmBaseline} (then {@code newMarkers} is not offered)
         */
        public List<Entry> baseline()
        {
            return unconfirmed ? null : baseline;
        }

        /**
         * After the write: waits for EDT to validate the written module, reads its markers and closes the
         * observation. Never throws: a failure becomes an incomplete report.
         * <p>
         * One budget covers everything: the build wait takes what it needs, the derived-data wait what is left,
         * and the closing read gets what is left but never less than 2 s, so the whole call stays within the budget
         * plus one bounded read. A pass is repeated - at most three passes in all, and only while
         * the budget lasts - when a build job moved around its read.
         *
         * @param budgetMs the time to wait for the build and the validation together
         * @param stillWritten asked after the closing read: whether the module still holds the written revision;
         *        when it does not (another save landed), the markers may belong to that save, so the report is
         *        incomplete and names no new markers
         * @return the report
         */
        public Report report(long budgetMs, BooleanSupplier stillWritten)
        {
            try
            {
                return collect(budgetMs, stillWritten);
            }
            finally
            {
                close();
            }
        }

        private Report collect(long budgetMs, BooleanSupplier stillWritten)
        {
            long deadlineAtMs = nowMs() + budgetMs;
            boolean autoBuildOff = false;
            Pass outcome = null;
            try
            {
                autoBuildOff = !env.autoBuilding();
            }
            catch (RuntimeException e)
            {
                // Fail closed: an unreadable setting is neither "on" nor "off"; nothing established that this write
                // scheduled a validation.
                outcome = Pass.UNOBSERVABLE;
                Activator.logWarning("Could not read the auto-build setting: " + e); //$NON-NLS-1$
            }
            if (autoBuildOff || outcome != null)
            {
                // Nothing to wait for: the write scheduled no build, or nothing established that it did.
                closingRead = read(deadlineAtMs);
            }
            else
            {
                int passes = 0;
                do
                {
                    passes++;
                    outcome = closingPass(deadlineAtMs);
                }
                while (outcome == Pass.MOVED && passes < MAX_CLOSING_PASSES
                    && deadlineAtMs - nowMs() >= MIN_USEFUL_WAIT_MS);
            }
            Reading reading = closingRead;
            // A read that timed out: the model is busy, the list is not known, not "empty". Builds that kept
            // moving until the passes or the budget ran out were not confirmed finished either.
            boolean pending = outcome == Pass.PENDING || outcome == Pass.MOVED || !reading.known && !reading.failed;
            boolean unobservable = outcome == Pass.UNOBSERVABLE;
            boolean sameRevision = reading.known && safeStillWritten(stillWritten);
            if (reading.known && !sameRevision)
            {
                // Another save landed after the write: the markers read may be that save's.
                unobservable = true;
                Activator.logInfo("The module " + modulePath + " changed after the write: markers not attributed"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            Reason reason = reasonOf(reading.failed, autoBuildOff, unobservable, pending, safeChecksDisabled(env));
            List<Entry> before = baseline();
            List<Entry> added =
                before == null || !reading.known || !sameRevision ? null : newEntries(before, reading.entries);
            Activator.logInfo("Module validation of " + modulePath + " in " + projectName + ": " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + (reason == null ? "complete" : reason.wire()) + ", " + reading.entries.size() //$NON-NLS-1$ //$NON-NLS-2$
                + " marker(s) (budget " + budgetMs + "ms)"); //$NON-NLS-1$ //$NON-NLS-2$
            return new Report(modulePath, reason, sorted(reading.entries), added == null ? null : sorted(added),
                budgetMs);
        }

        /**
         * One closing pass: the two bounded waits, then the proof - the mark, the probe, the marker read, the
         * probe again and the watch. The markers are read on every path, so an unfinished validation still reports
         * what is seen so far.
         */
        private Pass closingPass(long deadlineAtMs)
        {
            Pass stopped = awaitBuildAndDerivedData(deadlineAtMs);
            if (stopped != null || watch == null)
            {
                closingRead = read(deadlineAtMs);
                return stopped != null ? stopped : Pass.UNOBSERVABLE;
            }
            long mark = watch.events();
            BuildUtils.Validation before = probe();
            closingRead = read(deadlineAtMs);
            BuildUtils.Validation after = before == BuildUtils.Validation.VALIDATED ? probe() : before;
            if (before == BuildUtils.Validation.UNKNOWN || after == BuildUtils.Validation.UNKNOWN)
            {
                return Pass.UNOBSERVABLE;
            }
            // A build whose end is still to be notified counts as moving: its outcome is not on record yet. The
            // unfinished mark is read BEFORE the count: the watch counts a completion before clearing that mark, so
            // a build ending between the two reads is seen by one of them.
            boolean moved = watch.buildUnfinished() || watch.events() != mark;
            if (!moved && watch.buildFailed())
            {
                // The build that failed is not coming back by itself: nothing has moved since the mark.
                return Pass.UNOBSERVABLE;
            }
            return !moved && before == BuildUtils.Validation.VALIDATED && after == BuildUtils.Validation.VALIDATED
                ? Pass.PROVEN : Pass.MOVED;
        }

        /** The two bounded waits of a closing pass; {@code null} when both ended successfully. */
        private Pass awaitBuildAndDerivedData(long deadlineAtMs)
        {
            try
            {
                BuildUtils.BuildWait built = env.awaitBuild(Math.max(0L, deadlineAtMs - nowMs()));
                if (built == BuildUtils.BuildWait.FAILED)
                {
                    return Pass.UNOBSERVABLE;
                }
                if (built != BuildUtils.BuildWait.DRAINED)
                {
                    return Pass.PENDING;
                }
                long remainingMs = deadlineAtMs - nowMs();
                return remainingMs < MIN_USEFUL_WAIT_MS || !env.awaitDerivedData(projectName, remainingMs)
                    ? Pass.PENDING : null;
            }
            catch (RuntimeException e)
            {
                // A degraded report, not a failed write.
                Activator.logWarning("Could not wait for the validation of " + modulePath + ": " + e); //$NON-NLS-1$ //$NON-NLS-2$
                return Pass.UNOBSERVABLE;
            }
        }

        private Reading read(long deadlineAtMs)
        {
            try
            {
                return new Reading(env.read(projectName, modulePath, Math.max(MIN_READ_MS, deadlineAtMs - nowMs())),
                    true, false);
            }
            catch (WrittenObjectMarkers.ReadTimedOut e)
            {
                Activator.logInfo("Markers of " + modulePath + " not read in time: " + e.getMessage()); //$NON-NLS-1$ //$NON-NLS-2$
                return new Reading(Collections.<Entry> emptyList(), false, false);
            }
            catch (RuntimeException e)
            {
                Activator.logWarning("Could not read the markers of " + modulePath + " after the write: " + e); //$NON-NLS-1$ //$NON-NLS-2$
                return new Reading(Collections.<Entry> emptyList(), false, true);
            }
        }

        /** The validation probe; one that throws, or answers nothing, could not be asked. */
        private BuildUtils.Validation probe()
        {
            try
            {
                BuildUtils.Validation state = env.validation(projectName);
                return state == null ? BuildUtils.Validation.UNKNOWN : state;
            }
            catch (RuntimeException e)
            {
                Activator.logWarning("Could not probe the validation of " + projectName + ": " + e); //$NON-NLS-1$ //$NON-NLS-2$
                return BuildUtils.Validation.UNKNOWN;
            }
        }

        /**
         * Whether no build job changed state since the mark, none has its end still to be notified and none has
         * failed. Never waits.
         */
        private boolean quietSince(long mark)
        {
            // Unfinished and failed are read before the count (the watch's write order makes this race-free).
            return watch != null && !watch.buildUnfinished() && !watch.buildFailed() && watch.events() == mark;
        }

        /** Stops the build watch; needed on every path that does not end in {@link #report}. Idempotent. */
        @Override
        public void close()
        {
            if (watch != null)
            {
                watch.close();
                watch = null;
            }
        }

        private List<Entry> unknownBecause(String why)
        {
            Activator.logInfo("Markers of " + modulePath + " before the write are unknown: " + why); //$NON-NLS-1$ //$NON-NLS-2$
            return null;
        }
    }

    /**
     * The markers of {@code after} the write added: a multiset difference by {@code checkId + message}.
     * Every marker of {@code before} cancels at most one marker of {@code after} with the same key, whatever
     * its line, so a marker the edit only moved is not new, a marker the edit fixed is in neither list, and a
     * repeated message counts by multiplicity.
     *
     * @param before the markers before the write
     * @param after the markers after it
     * @return the added markers, in the order of {@code after}
     */
    static List<Entry> newEntries(List<Entry> before, List<Entry> after)
    {
        Map<String, Integer> remaining = new HashMap<>();
        for (Entry entry : before)
        {
            remaining.merge(entry.key(), Integer.valueOf(1), Integer::sum);
        }
        List<Entry> added = new ArrayList<>();
        for (Entry entry : after)
        {
            Integer left = remaining.get(entry.key());
            if (left != null && left.intValue() > 0)
            {
                remaining.put(entry.key(), Integer.valueOf(left.intValue() - 1));
            }
            else
            {
                added.add(entry);
            }
        }
        return added;
    }

    /**
     * The first applicable reason in precedence order, or {@code null} when the list is complete.
     */
    static Reason reasonOf(boolean readFailed, boolean autoBuildOff, boolean unobservable, boolean pending,
        boolean checksDisabled)
    {
        if (readFailed)
        {
            return Reason.READ_FAILED;
        }
        if (autoBuildOff)
        {
            return Reason.AUTO_BUILD_DISABLED;
        }
        if (unobservable)
        {
            return Reason.VALIDATION_UNOBSERVABLE;
        }
        if (pending)
        {
            return Reason.VALIDATION_PENDING;
        }
        return checksDisabled ? Reason.CHECKS_DISABLED : null;
    }

    /** Most severe first (unknown severity last), then line, then check, then message. */
    private static final Comparator<Entry> ENTRY_ORDER = Comparator
        .comparingInt((Entry e) -> e.severity == null ? Integer.MAX_VALUE : e.severity.ordinal())
        .thenComparingInt(e -> e.line == null ? Integer.MAX_VALUE : e.line.intValue())
        .thenComparing(e -> e.checkId)
        .thenComparing(e -> e.message);

    private static List<Entry> sorted(List<Entry> entries)
    {
        List<Entry> copy = new ArrayList<>(entries);
        copy.sort(ENTRY_ORDER);
        return copy;
    }

    private static long nowMs()
    {
        return System.nanoTime() / 1_000_000L;
    }

    private static boolean safeStillWritten(BooleanSupplier stillWritten)
    {
        try
        {
            return stillWritten.getAsBoolean();
        }
        catch (RuntimeException e)
        {
            return false;
        }
    }

    private static boolean safeChecksDisabled(Environment env)
    {
        try
        {
            return env.checksDisabled();
        }
        catch (RuntimeException e)
        {
            return false;
        }
    }

    /**
     * The sentence the agent reads: finished with counts, or not confirmed with the re-check to run.
     *
     * @param report the report
     * @return the sentence, ending with a period
     */
    public static String sentence(Report report)
    {
        if (report.skipped)
        {
            return "Markers of the written module were not read (awaitMarkers=false); check them with " //$NON-NLS-1$
                + "get_project_errors modulePaths=[\"" + report.modulePath + "\"]."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (report.unread)
        {
            return "Markers of the written module were not read: the call came on the EDT UI thread, where " //$NON-NLS-1$
                + "waiting for validation could stall EDT; do not treat the module as clean - check it with " //$NON-NLS-1$
                + "get_project_errors modulePaths=[\"" + report.modulePath + "\"]."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        String counts = report.markers.size() + " markers (" //$NON-NLS-1$
            + (report.newMarkers == null ? "new ones unknown: the markers before the write are not known" //$NON-NLS-1$
                : report.newMarkers.size() + " new") //$NON-NLS-1$
            + ')';
        if (!report.incomplete())
        {
            return "EDT validation of the written module finished: " + counts + '.'; //$NON-NLS-1$
        }
        return "EDT validation of the written module " + whyIncomplete(report) + ", so this marker list may be " //$NON-NLS-1$ //$NON-NLS-2$
            + "stale or incomplete - do not treat it as clean; re-check with get_project_errors modulePaths=[\"" //$NON-NLS-1$
            + report.modulePath + "\"]. Seen so far: " + counts + '.'; //$NON-NLS-1$
    }

    private static String whyIncomplete(Report report)
    {
        switch (report.reason)
        {
        case VALIDATION_PENDING:
            return "had not finished within " + Math.max(1L, report.budgetMs / 1000) + "s"; //$NON-NLS-1$ //$NON-NLS-2$
        case VALIDATION_UNOBSERVABLE:
            return "could not be observed"; //$NON-NLS-1$
        case AUTO_BUILD_DISABLED:
            return "was not run: Eclipse automatic build is off, so EDT sees the write only after the next build"; //$NON-NLS-1$
        case UI_THREAD:
            return "was not waited for on the UI thread"; //$NON-NLS-1$
        case CHECKS_DISABLED:
            return "ran with project checks disabled (-DdisableProjectChecks)"; //$NON-NLS-1$
        case READ_FAILED:
        default:
            return "could not be read"; //$NON-NLS-1$
        }
    }

    /**
     * Adds the marker facts to a write response's frontmatter: {@code markersIncomplete},
     * {@code markersIncompleteReason} (when incomplete), {@code markerCount} and {@code newMarkerCount}
     * (absent when the markers before the write were unknown); for a skipped report only
     * {@code markersSkipped: true}.
     *
     * @param frontMatter the response frontmatter, mutated
     * @param report the report
     */
    public static void putFrontMatter(FrontMatter frontMatter, Report report)
    {
        if (report.skipped)
        {
            frontMatter.put(KEY_SKIPPED, true);
            return;
        }
        frontMatter.put(WrittenObjectMarkers.KEY_INCOMPLETE, report.incomplete());
        if (report.incomplete())
        {
            frontMatter.put(WrittenObjectMarkers.KEY_REASON, report.reason.wire());
        }
        if (report.unread)
        {
            return;
        }
        frontMatter.put(WrittenObjectMarkers.KEY_COUNT, report.markers.size());
        if (report.newMarkers != null)
        {
            frontMatter.put(KEY_NEW_COUNT, report.newMarkers.size());
        }
    }

    /**
     * The report as Markdown for the response body: the sentence, then the {@code Markers} table (all the
     * module's markers after the write) and the {@code New markers} table (what the write added), each most
     * severe first and capped at {@link #MAX_ROWS}.
     *
     * @param report the report
     * @return the section, without a leading or trailing blank line
     */
    public static String markdown(Report report)
    {
        StringBuilder md = new StringBuilder(sentence(report));
        if (report.unread)
        {
            return md.toString();
        }
        appendTable(md, "New markers", report.newMarkers); //$NON-NLS-1$
        appendTable(md, "Markers", report.markers); //$NON-NLS-1$
        return md.toString().stripTrailing();
    }

    private static void appendTable(StringBuilder md, String title, List<Entry> entries)
    {
        if (entries == null || entries.isEmpty())
        {
            return;
        }
        md.append("\n\n**").append(title).append(" (").append(entries.size()).append(")**"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        if (entries.size() > MAX_ROWS)
        {
            md.append(" - showing ").append(MAX_ROWS).append(", most severe first"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        md.append("\n\n").append(MarkdownUtils.tableHeader("Severity", "Check", "Line", "Message")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        int shown = 0;
        for (Entry entry : entries)
        {
            if (shown++ == MAX_ROWS)
            {
                break;
            }
            md.append(MarkdownUtils.tableRow(entry.severity == null ? "" : entry.severity.name(), //$NON-NLS-1$
                entry.checkId, entry.line == null ? "" : entry.line.toString(), entry.message)); //$NON-NLS-1$
        }
    }

    /** The production environment. */
    public static final Environment PLATFORM = new Environment()
    {
        @Override
        public boolean autoBuilding()
        {
            return BuildUtils.isAutoBuildingOrThrow();
        }

        @Override
        public BuildUtils.Validation validation(String projectName)
        {
            // A build still queued or running (an editor save's auto-build is asleep for up to a second) is not
            // seen by the derived data, which stays idle until it runs: a marker read now would predate it. The
            // probe asks both and reports a failure as UNKNOWN - it never reads as "not yet".
            return BuildUtils.probeValidation(ProjectContext.of(projectName).project());
        }

        @Override
        public BuildUtils.BuildWatch watchBuilds()
        {
            return BuildUtils.watchWorkspaceBuild();
        }

        @Override
        public BuildUtils.BuildWait awaitBuild(long timeoutMs)
        {
            return BuildUtils.awaitWorkspaceBuild(timeoutMs);
        }

        @Override
        public boolean awaitDerivedData(String projectName, long timeoutMs)
        {
            ProjectContext context = ProjectContext.of(projectName);
            if (!context.exists())
            {
                return false;
            }
            // The same single-slot discipline as the per-object wait: one outstanding wait per project.
            AtomicBoolean returned = BuildUtils.beginValidationWait(projectName, timeoutMs);
            if (returned == null)
            {
                return false;
            }
            boolean[] completed = new boolean[1];
            BoundedJob.Result result = BoundedJob.run("Waiting for derived data after a module write in " //$NON-NLS-1$
                + projectName, timeoutMs, monitor -> {
                    try
                    {
                        completed[0] = BuildUtils.awaitDerivedData(context.project(), timeoutMs);
                    }
                    finally
                    {
                        returned.set(true);
                    }
                });
            if (result.getOutcome() == BoundedJob.Outcome.TIMED_OUT_BEFORE_START)
            {
                returned.set(true);
            }
            return result.getOutcome() == BoundedJob.Outcome.COMPLETED && result.getFailure() == null
                && completed[0];
        }

        @Override
        public List<Entry> read(String projectName, String modulePath, long timeoutMs)
        {
            return WrittenObjectMarkers.bounded(projectName, "Reading the markers of the written module", timeoutMs, //$NON-NLS-1$
                () -> readNow(projectName, modulePath), BuildUtils::beginModuleMarkerRead);
        }

        private List<Entry> readNow(String projectName, String modulePath)
        {
            ProjectContext context = ProjectContext.of(projectName);
            IMarkerManager markerManager = Activator.getDefault().getMarkerManager();
            if (!context.exists() || markerManager == null)
            {
                throw new IllegalStateException("marker manager or project unavailable"); //$NON-NLS-1$
            }
            Set<String> moduleKeys = MarkerRows.modulePathKeys(List.of(modulePath));
            List<Entry> entries = new ArrayList<>();
            // One complete pass over the project's markers filtered by the module path (the slice
            // get_project_errors modulePaths uses): no TOP_OBJECT_ID shortcut, which could miss a marker of the
            // module indexed under another object. Outside a transaction; the object presentation (the only
            // model read of a row) is not requested.
            markerManager.markers(MarkerFilter.createProjectFilter(context.project())).forEach(marker -> {
                MarkerRows.Row row = MarkerRows.buildIfMatches(marker, null, null, Collections.<String> emptySet(),
                    moduleKeys, Activator.getDefault().getCheckRepository(), null, new int[1], new int[1], false,
                    false, MarkerRows.Row::new);
                if (row != null)
                {
                    String checkId = row.checkId != null && !row.checkId.isEmpty() ? row.checkId : row.checkCode;
                    entries.add(new Entry(marker.getSeverity(), checkId, row.checkCode, row.message, row.line));
                }
            });
            return entries;
        }

        @Override
        public boolean checksDisabled()
        {
            return WrittenObjectMarkers.PLATFORM.checksDisabled();
        }
    };
}
