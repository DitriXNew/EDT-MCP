/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

import com._1c.g5.v8.dt.validation.marker.MarkerSeverity;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.ModuleMarkers.Entry;
import com.ditrix.edt.mcp.server.utils.ModuleMarkers.Reason;

/**
 * The EDT validation markers a cascading change (a rename, #1067 part C) added to a WHOLE PROJECT: the markers
 * the project has after the change that it did not have before it.
 * <p>
 * It is a report and nothing else: it never changes the model or the outcome of the call. The attribution is
 * deliberately loose - "before" is one snapshot taken right after the call's own pre-flight settle, "after" is one
 * snapshot taken once EDT's validation of the project is confirmed finished (or the budget is spent) - so a marker
 * a parallel edit adds in between is reported as new too, and the report says so. What it guarantees is the
 * honesty of the list: a snapshot that could not be read, a validation that was not confirmed finished, a build
 * that could not be observed, or a call on the SWT thread give an INCOMPLETE report with the reason, never a
 * silent "0 new".
 * <p>
 * The key of the comparison is the module path (of a BSL marker; the paths of BOTH snapshots are translated to the
 * names after the change through the supplied function, because EDT keeps a renamed module's existing markers on
 * the OLD path until it revalidates the module), the short check UID and the message, as a multiset: a
 * marker of the "before" snapshot cancels one marker of the same key "after". A message that names a renamed
 * object therefore reads as a fixed marker plus a new one. The rows of the report carry the path after the change,
 * where the module now is. Every wait and read happens outside any transaction and
 * lock, on the worker thread; the SWT thread observes nothing ({@link Report#uiThread}).
 */
public final class ProjectMarkerDiff
{
    private static final String MARKERS_OF = "Markers of "; //$NON-NLS-1$

    /** At most this many rows in the table, most severe first. */
    public static final int MAX_ROWS = ModuleMarkers.MAX_ROWS;

    /** Closing passes at most: each one waits for the validation again after the markers moved. */
    private static final int MAX_PASSES = 3;

    /**
     * Below this a slice of the budget cannot observe a validation (nor finish a bounded model read); not
     * started. Shared with the handler note of {@code rename_metadata_object}, which runs under the same deadline.
     */
    public static final long MIN_USEFUL_WAIT_MS = 1_000L;

    /** What a rename (or another cascading change) reports about the project's markers. */
    public static final class Report
    {
        final String projectName;
        final Reason reason;
        /** {@code null} when the markers before the change, or after it, were not available. */
        final List<Entry> newMarkers;
        final long budgetMs;
        /** The caller asked not to wait for or read the markers. */
        final boolean skipped;
        /** The markers were not read at all (skipped, or the call came on the SWT thread). */
        final boolean unread;
        /** The report's share of the budget was spent before it began: nothing was waited for or read. */
        final boolean notAwaited;
        /** Where EDT skips its checks; with any, an absent new marker proves nothing. */
        final SkippedChecks skippedChecks;

        private Report(String projectName, Reason reason, List<Entry> newMarkers, long budgetMs, boolean skipped,
            boolean unread)
        {
            this(projectName, reason, newMarkers, budgetMs, skipped, unread, false, SkippedChecks.NONE);
        }

        private Report(String projectName, Reason reason, List<Entry> newMarkers, long budgetMs, boolean skipped, // NOSONAR the report's facts
            boolean unread, boolean notAwaited, SkippedChecks skippedChecks)
        {
            this.skippedChecks = skippedChecks;
            this.projectName = projectName;
            this.reason = reason;
            this.newMarkers = newMarkers;
            this.budgetMs = budgetMs;
            this.skipped = skipped;
            this.unread = unread;
            this.notAwaited = notAwaited;
        }

        /**
         * @param projectName the project
         * @return the report of a call with {@code awaitMarkers=false}: nothing was waited for or read
         */
        public static Report skipped(String projectName)
        {
            return new Report(projectName, null, null, 0L, true, true);
        }

        /**
         * @param projectName the project
         * @return the report of a call that came on the SWT thread: waiting there could stall EDT, so nothing was
         *         waited for or read
         */
        public static Report uiThread(String projectName)
        {
            return new Report(projectName, Reason.UI_THREAD, null, 0L, false, true);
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

        /** @return whether the markers were deliberately not read ({@code awaitMarkers=false}) */
        public boolean isSkipped()
        {
            return skipped;
        }

        /** @return the number of markers the change added, or -1 when it is not known */
        public int newMarkerCount()
        {
            return newMarkers == null ? -1 : newMarkers.size();
        }

        /**
         * @param identifier a 1C identifier
         * @return how many of the new errors name it as a whole word, in any letter case
         */
        public int newErrorsNaming(String identifier)
        {
            if (unread || newMarkers == null)
            {
                return 0;
            }
            Pattern word = Pattern.compile("(?<!\\w)" + Pattern.quote(identifier) + "(?!\\w)", //$NON-NLS-1$ //$NON-NLS-2$
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);
            return (int)newMarkers.stream()
                .filter(entry -> entry.severity == MarkerSeverity.ERRORS && word.matcher(entry.message).find())
                .count();
        }
    }

    /**
     * One observation of a project around a cascading change: the snapshot before, then (after the change) the
     * wait and the snapshot after. Not thread-safe; one call, one worker thread.
     */
    public static final class Observation
    {
        private final ModuleMarkers.Environment env;
        private String projectName;
        /** Listens to the workspace build from {@link #takeBaseline} until {@link #close}; {@code null} if none. */
        private BuildUtils.BuildWatch watch;
        private List<Entry> baseline;
        /** Why {@link #baseline} is unknown; meaningful only when it is {@code null}. */
        private Reason baselineFailure = Reason.READ_FAILED;
        /**
         * Translates a module path before the change to the path after it; applied to every snapshot that is
         * compared, the closing one included.
         */
        private UnaryOperator<String> pathMap = UnaryOperator.identity();

        private Observation(ModuleMarkers.Environment env)
        {
            this.env = env;
        }

        /** @return an observation that observes nothing (the call is not observed: SWT thread, skipped, preview) */
        public static Observation unobserved()
        {
            return new Observation(null);
        }

        /**
         * @param env the platform calls
         * @return an observation over the environment
         */
        public static Observation of(ModuleMarkers.Environment env)
        {
            return new Observation(env);
        }

        /** Stops the build watch; call it on every path that does not end in {@link #report}. Idempotent. */
        public void close()
        {
            BuildUtils.BuildWatch open = watch;
            watch = null;
            if (open != null)
            {
                try
                {
                    open.close();
                }
                catch (RuntimeException e)
                {
                    Log.warning("Could not close the workspace build watch: " + e); //$NON-NLS-1$
                }
            }
        }

        /** One snapshot of the build watch; {@code null} when there is no watch or it could not be read. */
        private BuildUtils.BuildWatch.Snapshot watchNow()
        {
            try
            {
                return watch == null ? null : watch.snapshot();
            }
            catch (RuntimeException e)
            {
                Log.warning("Could not read the workspace build watch: " + e); //$NON-NLS-1$
                return null;
            }
        }

        /**
         * Reads the project's markers before the change. Call it once the call's own settle has returned, on the
         * worker thread, outside the modify rule and any transaction. A failure leaves the baseline unknown (the
         * report is then incomplete), it never throws.
         *
         * @param projectName the project
         * @param baselinePathMap translates a module path of the markers before the change to the path after it
         *        (an identity when no module moves, and for a path that is already the one after the change); it
         *        is applied to the closing snapshot too, whose markers of a renamed module may still be on the
         *        old path
         */
        public void takeBaseline(String projectName, UnaryOperator<String> baselinePathMap)
        {
            if (env == null)
            {
                return;
            }
            this.projectName = projectName;
            baseline = null;
            pathMap = baselinePathMap == null ? UnaryOperator.identity() : baselinePathMap;
            // First of all: a build that fails or runs during the rename is on record only for a watch that was
            // already listening when it did; the closing read is judged against this watch.
            close();
            try
            {
                watch = env.watchBuilds();
            }
            catch (RuntimeException e)
            {
                Log.warning("Could not watch the workspace build around the rename: " + e); //$NON-NLS-1$
            }
            try
            {
                // I2: an inner wait of the rename's operation phase, clamped to its live remainder minus slack.
                baseline = canonical(env.readProject(projectName, false,
                    ToolWaitBudget.innerWaitMs(ModuleMarkers.PROJECT_READ_MS)));
            }
            catch (WrittenObjectMarkers.ReadTimedOut e)
            {
                baselineFailure = Reason.VALIDATION_PENDING;
                Log.info(MARKERS_OF + projectName + " before the change not read in time: " //$NON-NLS-1$
                    + e.getMessage());
            }
            catch (RuntimeException e)
            {
                baselineFailure = Reason.READ_FAILED;
                Log.warning("Could not read the markers of " + projectName + " before the change: " + e); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }

        /**
         * The entries with their module paths as they are after the change. Both sides of the diff go through it:
         * the baseline (read before the change, all on old paths) and the closing snapshot (EDT leaves a renamed
         * module's existing markers on the old path until it revalidates the module, so that snapshot may hold
         * old paths, new ones, or both). An entry whose path does not change is kept as it is.
         */
        private List<Entry> canonical(List<Entry> entries)
        {
            List<Entry> translated = new ArrayList<>(entries.size());
            for (Entry entry : entries)
            {
                String path = entry.modulePath;
                String mapped = path == null ? null : pathMap.apply(path);
                translated.add(path == null || path.equals(mapped) ? entry : entry.withModulePath(mapped));
            }
            return translated;
        }

        /** @return whether the markers before the change are known */
        public boolean hasBaseline()
        {
            return baseline != null;
        }

        /**
         * Waits for the validation of the project, reads its markers and diffs them against the baseline. Never
         * throws: any failure is an incomplete report.
         *
         * @param budgetMs how long to wait for the validation
         * @return the report
         */
        public Report report(long budgetMs)
        {
            return report(budgetMs, budgetMs);
        }

        /**
         * The report of a caller whose steps share ONE deadline: this step gets only what the earlier ones left.
         * Everything here - the validation wait and the bounded reads - ends by that deadline; a bounded read
         * that starts with less than {@link WrittenObjectMarkers#MIN_READ_MS} left gets that floor (the closing
         * read, and the naming of the shown rows), like the reads of {@link WrittenObjectMarkers#collect}. With
         * less than a useful wait left nothing is started: the report is {@link Reason#VALIDATION_PENDING} with
         * the new markers unknown.
         *
         * @param remainingMs what is left of the budget for this report, may be zero or negative
         * @param budgetMs the whole budget, the one the sentence names
         * @return the report
         */
        public Report report(long remainingMs, long budgetMs)
        {
            if (env == null)
            {
                return Report.uiThread(projectName);
            }
            if (projectName == null)
            {
                // The baseline was never taken: nothing to compare with.
                return new Report(null, Reason.READ_FAILED, null, budgetMs, false, false);
            }
            try
            {
                return collect(remainingMs, budgetMs);
            }
            catch (RuntimeException e)
            {
                Log.warning("Could not build the marker report of " + projectName + ": " + e); //$NON-NLS-1$ //$NON-NLS-2$
                return new Report(projectName, Reason.READ_FAILED, null, budgetMs, false, false);
            }
            finally
            {
                close();
            }
        }

        private Report collect(long remainingMs, long budgetMs)
        {
            if (remainingMs < MIN_USEFUL_WAIT_MS)
            {
                // The earlier steps of the caller's deadline spent the budget: no wait and no read is started.
                Log.info("Project validation of " + projectName + ": not awaited, " + remainingMs //$NON-NLS-1$ //$NON-NLS-2$
                    + "ms left of the budget " + budgetMs + "ms"); //$NON-NLS-1$ //$NON-NLS-2$
                return new Report(projectName, Reason.VALIDATION_PENDING, null, budgetMs, false, false, true,
                    SkippedChecks.NONE);
            }
            long deadlineAtMs = nowMs() + remainingMs;
            boolean autoBuildOff = false;
            PassState state = new PassState();
            state.pending = baseline == null && baselineFailure == Reason.VALIDATION_PENDING;
            state.readFailed = baseline == null && baselineFailure == Reason.READ_FAILED;
            try
            {
                autoBuildOff = !env.autoBuilding();
            }
            catch (RuntimeException e)
            {
                // Fail closed: an unreadable setting is neither "on" nor "off".
                state.unobservable = true;
                Log.warning("Could not read the auto-build setting: " + e); //$NON-NLS-1$
            }
            int passes = 0;
            boolean closed = false;
            while (!closed && passes < MAX_PASSES)
            {
                passes++;
                closed = closingPass(state, autoBuildOff, passes, deadlineAtMs);
            }
            SkippedChecks skippedChecks = SkippedChecks.NONE;
            try
            {
                skippedChecks = env.skippedChecks(projectName);
            }
            catch (RuntimeException e)
            {
                state.unobservable = true;
                Log.warning("Could not read whether project checks are disabled: " + e); //$NON-NLS-1$
            }
            Reason reason = ModuleMarkers.reasonOf(state.readFailed, autoBuildOff, state.unobservable, state.pending,
                skippedChecks.any());
            List<Entry> added = null;
            if (baseline != null && state.after != null)
            {
                // The closing snapshot on the same paths as the baseline: a marker EDT still keeps on the renamed
                // module's old path is the baseline's marker, not a new one. The rows show the path after the change.
                added = ModuleMarkers.knownNew(
                    describeShown(sorted(ModuleMarkers.newEntries(baseline, canonical(state.after))), deadlineAtMs),
                    skippedChecks);
            }
            Log.info("Project validation of " + projectName + ": " //$NON-NLS-1$ //$NON-NLS-2$
                + (reason == null ? "complete" : reason.wire()) //$NON-NLS-1$
                + (added == null ? ", new markers unknown" : ", " + added.size() + " new marker(s)") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + " (budget " + budgetMs + "ms, " + remainingMs + "ms of it for this report)"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            return new Report(projectName, reason, added, budgetMs, false, false, false, skippedChecks);
        }

        /**
         * One closing pass, the same as ModuleMarkers.closingPass: wait, mark, probe, read, probe, one snapshot.
         *
         * @return whether the passes are closed
         */
        private boolean closingPass(PassState state, boolean autoBuildOff, int passes, long deadlineAtMs)
        {
            ValidationWait stopped =
                autoBuildOff || state.unobservable ? ValidationWait.SKIPPED : awaitValidation(deadlineAtMs);
            BuildUtils.BuildWatch.Snapshot mark =
                autoBuildOff || state.unobservable || stopped != ValidationWait.DONE ? null : watchNow();
            BuildUtils.Validation before = mark == null ? BuildUtils.Validation.UNKNOWN : probe();
            // A read that failed closes the passes, and so does a pass with nothing to wait for.
            boolean closed = readAfter(state, autoBuildOff, deadlineAtMs);
            if (!closed && (stopped == ValidationWait.BUDGET_ENDED || stopped == ValidationWait.NOT_MADE))
            {
                // A wait that ended early: the budget ran out, or it could not be made. A failed
                // build on record (or no watch to say) turns the budget exit into "unobservable": more time
                // would not have made the list complete.
                waitEndedEarly(state, stopped);
                closed = true;
            }
            else if (!closed)
            {
                PassEnd end = passEnd(mark, before, passes, deadlineAtMs);
                state.unobservable |= end == PassEnd.UNOBSERVABLE;
                state.pending |= end == PassEnd.PENDING;
                closed = end != PassEnd.AGAIN;
            }
            return closed;
        }

        /**
         * The read of a closing pass into {@code state.after}; a failed read is recorded and closes the passes.
         *
         * @return whether the passes are closed
         */
        private boolean readAfter(PassState state, boolean autoBuildOff, long deadlineAtMs)
        {
            try
            {
                state.after = env.readProject(projectName, true, readTimeoutMs(deadlineAtMs));
                return autoBuildOff || state.unobservable;
            }
            catch (WrittenObjectMarkers.ReadTimedOut e)
            {
                state.pending = true;
                state.after = null;
                Log.info(MARKERS_OF + projectName + " not read in time: " + e.getMessage()); //$NON-NLS-1$
                return true;
            }
            catch (RuntimeException e)
            {
                state.readFailed = true;
                state.after = null;
                Log.warning("Could not read the markers of " + projectName + " after the change: " + e); //$NON-NLS-1$ //$NON-NLS-2$
                return true;
            }
        }

        /** Records a wait that ended early: pending on the budget; unobservable if not made or a build failed. */
        private void waitEndedEarly(PassState state, ValidationWait stopped)
        {
            state.pending |= stopped == ValidationWait.BUDGET_ENDED;
            state.unobservable |= stopped == ValidationWait.NOT_MADE;
            BuildUtils.BuildWatch.Snapshot last = watchNow();
            if (last == null || last.failed() && !last.unfinished())
            {
                state.unobservable = true;
            }
        }

        /** What the closing passes of one report have found so far. */
        private static final class PassState
        {
            private boolean pending;
            private boolean readFailed;
            private boolean unobservable;
            private List<Entry> after;
        }

        /** How the wait that opens a closing pass ended. */
        private enum ValidationWait
        {
            /** No wait was made: auto-build is off or its setting is unreadable. */
            SKIPPED,
            /** The build and the derived data are done. */
            DONE,
            /** The budget ended first. */
            BUDGET_ENDED,
            /** The wait could not be made. */
            NOT_MADE
        }

        /** How a closing pass whose waits both ended is judged after its read. */
        private enum PassEnd
        {
            /** Validated around the read: the markers read are current. */
            PROVEN,
            /** EDT was not validated, or a build moved, around the read: another pass may prove it. */
            AGAIN,
            /** As {@link #AGAIN}, but the passes or the budget ran out. */
            PENDING,
            /** The markers cannot be proven current. */
            UNOBSERVABLE
        }

        /** The probe and the snapshot that close a pass whose waits both ended, and what they prove. */
        private PassEnd passEnd(BuildUtils.BuildWatch.Snapshot mark, BuildUtils.Validation before, int passes,
            long deadlineAtMs)
        {
            BuildUtils.Validation state = before == BuildUtils.Validation.VALIDATED ? probe() : before;
            BuildUtils.BuildWatch.Snapshot now = watchNow();
            if (mark == null || now == null || before == BuildUtils.Validation.UNKNOWN
                || state == BuildUtils.Validation.UNKNOWN || mark.failed() || now.failed())
            {
                // No watch, an unreadable probe, or a build that ended canceled or with an error since the
                // rename began (what it should have validated was not): the markers cannot be proven current.
                return PassEnd.UNOBSERVABLE;
            }
            if (before == BuildUtils.Validation.VALIDATED && state == BuildUtils.Validation.VALIDATED
                && !now.unfinished() && now.events() == mark.events())
            {
                return PassEnd.PROVEN;
            }
            // PENDING or a build moved around the read: another pass while the budget lasts.
            return passes == MAX_PASSES || deadlineAtMs - nowMs() < MIN_USEFUL_WAIT_MS ? PassEnd.PENDING : PassEnd.AGAIN;
        }

        /** The deadline of one bounded read: what is left of the budget, but at least the floor of a read. */
        private static long readTimeoutMs(long deadlineAtMs)
        {
            return WrittenObjectMarkers.readTimeoutMs(deadlineAtMs - nowMs());
        }

        /**
         * @return {@code DONE} when the build and the derived data are done, {@code BUDGET_ENDED} when the budget
         *         ended first, {@code NOT_MADE} when the wait could not be made
         */
        private ValidationWait awaitValidation(long deadlineAtMs)
        {
            try
            {
                BuildUtils.BuildWait built = env.awaitBuild(Math.max(0L, deadlineAtMs - nowMs()));
                if (built == BuildUtils.BuildWait.TIMED_OUT)
                {
                    return ValidationWait.BUDGET_ENDED;
                }
                if (built != BuildUtils.BuildWait.DRAINED)
                {
                    return ValidationWait.NOT_MADE;
                }
                long remainingMs = deadlineAtMs - nowMs();
                if (remainingMs < MIN_USEFUL_WAIT_MS)
                {
                    return ValidationWait.BUDGET_ENDED;
                }
                BuildUtils.DerivedDataState computed = env.awaitDerivedData(projectName, remainingMs);
                if (computed == BuildUtils.DerivedDataState.COMPUTED)
                {
                    return ValidationWait.DONE;
                }
                return computed == BuildUtils.DerivedDataState.PENDING ? ValidationWait.BUDGET_ENDED : ValidationWait.NOT_MADE;
            }
            catch (RuntimeException e)
            {
                Log.warning("Could not wait for the validation of " + projectName + ": " + e); //$NON-NLS-1$ //$NON-NLS-2$
                return ValidationWait.NOT_MADE;
            }
        }

        private BuildUtils.Validation probe()
        {
            try
            {
                BuildUtils.Validation state = env.validation(projectName);
                return state == null ? BuildUtils.Validation.UNKNOWN : state;
            }
            catch (RuntimeException e)
            {
                Log.warning("Could not probe the validation of " + projectName + ": " + e); //$NON-NLS-1$ //$NON-NLS-2$
                return BuildUtils.Validation.UNKNOWN;
            }
        }

        /** Names where the shown rows are; a failure leaves them unnamed (a caption, not data). */
        private List<Entry> describeShown(List<Entry> sortedEntries, long deadlineAtMs)
        {
            int shown = Math.min(MAX_ROWS, sortedEntries.size());
            List<Entry> head = new ArrayList<>(sortedEntries.subList(0, shown));
            boolean needsName = false;
            for (Entry entry : head)
            {
                needsName |= entry.modulePath == null && entry.handle != null;
            }
            if (needsName)
            {
                try
                {
                    List<Entry> described = env.describe(projectName, head, readTimeoutMs(deadlineAtMs));
                    if (described != null && described.size() == shown)
                    {
                        head = described;
                    }
                }
                catch (RuntimeException e)
                {
                    Log.info(MARKERS_OF + projectName + " not described: " + e.getMessage()); //$NON-NLS-1$
                }
            }
            List<Entry> all = new ArrayList<>(sortedEntries);
            for (int i = 0; i < shown; i++)
            {
                all.set(i, head.get(i));
            }
            return all;
        }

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
    }

    private ProjectMarkerDiff()
    {
        // Utility class
    }

    private static final Comparator<Entry> ENTRY_ORDER = Comparator
        .comparingInt((Entry e) -> e.severity == null ? Integer.MAX_VALUE : e.severity.ordinal())
        .thenComparing(e -> e.modulePath == null ? "" : e.modulePath) //$NON-NLS-1$
        .thenComparingInt(e -> e.line == null ? Integer.MAX_VALUE : e.line.intValue())
        .thenComparing(e -> e.checkId)
        .thenComparing(e -> e.message);

    /**
     * The sentence the agent reads.
     *
     * @param report the report
     * @return the sentence, ending with a period
     */
    public static String sentence(Report report)
    {
        String project = report.projectName;
        String recheck = "get_project_errors projectName=" + project; //$NON-NLS-1$
        if (report.skipped)
        {
            return "Markers of project " + project + " after the rename were not read (awaitMarkers=false); " //$NON-NLS-1$ //$NON-NLS-2$
                + "check them with " + recheck + '.'; //$NON-NLS-1$
        }
        if (report.unread)
        {
            return "Markers of project " + project + " after the rename were not read: the call came on the EDT " //$NON-NLS-1$ //$NON-NLS-2$
                + "UI thread, where waiting for validation could stall EDT; do not treat the project as clean - " //$NON-NLS-1$
                + "check it with " + recheck + '.'; //$NON-NLS-1$
        }
        if (report.notAwaited)
        {
            return "EDT validation after the rename was not waited for: the " //$NON-NLS-1$
                + Math.max(1L, report.budgetMs / 1000) + "s of the report were spent before it could start, so " //$NON-NLS-1$
                + "the markers were not read and new markers are unknown - do not treat the project as clean; " //$NON-NLS-1$
                + "check it with " + recheck + '.'; //$NON-NLS-1$
        }
        String counts;
        if (report.newMarkers != null)
        {
            counts = report.newMarkers.size() + " new marker(s) in project " + project; //$NON-NLS-1$
        }
        else
        {
            String why = report.skippedChecks.any() ? "" //$NON-NLS-1$
                : ": the markers before the rename or after it could not be read"; //$NON-NLS-1$
            counts = "new markers unknown" + why; //$NON-NLS-1$
        }
        String scope = " New markers are the ones that appeared in the project since the rename began; they may " //$NON-NLS-1$
            + "include markers of parallel edits."; //$NON-NLS-1$
        if (!report.incomplete())
        {
            return "EDT validation after the rename finished: " + counts + '.' + scope; //$NON-NLS-1$
        }
        if (report.reason == Reason.CHECKS_DISABLED)
        {
            return report.skippedChecks.changeNote("what the rename changed") + " Seen so far: " + counts + '.' //$NON-NLS-1$ //$NON-NLS-2$
                + scope;
        }
        return "EDT validation after the rename " + ModuleMarkers.whyIncomplete(report.reason, report.budgetMs) //$NON-NLS-1$
            + ", so the new-marker list may be stale or incomplete - do not treat it as clean; re-check with " //$NON-NLS-1$
            + recheck + ". Seen so far: " + counts + '.' + scope; //$NON-NLS-1$
    }

    /**
     * The frontmatter lines of a report, without the {@code ---} fences: {@code markersIncomplete},
     * {@code markersIncompleteReason} (when incomplete) and {@code newMarkerCount} (when known); for a skipped
     * report only {@code markersSkipped: true}. Each line ends with a newline.
     *
     * @param report the report
     * @return the lines
     */
    public static String frontMatterLines(Report report)
    {
        FrontMatter frontMatter = FrontMatter.create();
        if (report.skipped)
        {
            frontMatter.put(ModuleMarkers.KEY_SKIPPED, true);
        }
        else
        {
            frontMatter.put(WrittenObjectMarkers.KEY_INCOMPLETE, report.incomplete());
            if (report.incomplete())
            {
                frontMatter.put(WrittenObjectMarkers.KEY_REASON, report.reason.wire());
            }
            if (report.newMarkers != null)
            {
                frontMatter.put(ModuleMarkers.KEY_NEW_COUNT, report.newMarkers.size());
            }
        }
        String block = frontMatter.build();
        // "---\n" ... "---\n"
        return block.substring(4, block.length() - 4);
    }

    /**
     * The report as Markdown for the response body: the sentence, then the {@code New markers} table, most
     * severe first, capped at {@link #MAX_ROWS}.
     *
     * @param report the report
     * @return the section, without a leading or trailing blank line
     */
    public static String markdown(Report report)
    {
        StringBuilder md = new StringBuilder(sentence(report));
        List<Entry> entries = report.unread || report.newMarkers == null ? Collections.<Entry> emptyList()
            : report.newMarkers;
        if (entries.isEmpty())
        {
            return md.toString();
        }
        md.append("\n\n**New markers (").append(entries.size()).append(")**"); //$NON-NLS-1$ //$NON-NLS-2$
        if (entries.size() > MAX_ROWS)
        {
            md.append(" - showing ").append(MAX_ROWS).append(", most severe first"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        md.append("\n\n").append(MarkdownUtils.tableHeader("Severity", "Check", "Location", "Line", "Message")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        int shown = 0;
        for (Entry entry : entries)
        {
            if (shown++ == MAX_ROWS)
            {
                break;
            }
            md.append(MarkdownUtils.tableRow(entry.severity == null ? "" : entry.severity.name(), //$NON-NLS-1$
                entry.checkId, entry.modulePath != null
                    ? ModuleAddressAnswer.ofPath(BslModuleUtils.SOURCE_FOLDER + '/' + entry.modulePath).label()
                    : entry.location,
                entry.line == null ? "" : entry.line.toString(), entry.message)); //$NON-NLS-1$
        }
        return md.toString().stripTrailing();
    }
}
