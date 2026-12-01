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
 * The markers before the write, the base of {@code newMarkers}, are a {@link Baseline}: known only when proven
 * to describe the text the write starts from, otherwise unknown and {@code newMarkers} is not offered.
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
     * The most {@link Baseline#take} waits for a build or validation still ahead of the baseline: half of the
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
         * @return {@code true} only when no workspace build is pending and the project's derived data is idle and
         *         fully computed
         */
        boolean validated(String projectName);

        /**
         * Opens a watch on the workspace build: with a {@link #validated} probe taken after it, it proves that no
         * build ran, and no workspace operation completed, up to a later {@link BuildUtils.BuildWatch#sawBuild}.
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
     * The markers a module has BEFORE a write - the base of {@code newMarkers} - or the fact that they are not
     * known. They are known only when ALL of this was established:
     * <ol>
     * <li>Eclipse's automatic build is on, so every earlier save was handed to a build;
     * <li>no workspace build is pending and the project's derived data is idle and fully computed. When that was
     * not so, the bounded wait for it must have ended successfully: a build that ended canceled or failed, a wait
     * that timed out or threw leaves the base unknown for good, whatever a later probe sees - the failed job has
     * left the queue while its save was never validated;
     * <li>the markers were read completely;
     * <li>from before that read until the write nothing moved: no workspace build job was scheduled, woken, run
     * or finished (Eclipse schedules one when any workspace operation completes), the module file kept its
     * modification stamp and is in sync with the disk, and EDT is still validated.
     * </ol>
     * Steps 1-3 can wait, so {@link #take} does them BEFORE the write's modify rule is taken. Step 4 is
     * {@link #confirm}, the only step under the rule: three non-blocking probes - no job is joined, nothing is
     * waited for and no markers are read there, so a save of the file is never held up by this report. Anything
     * that cannot be established, an exception included, is "unknown", never "no markers".
     * <p>
     * Out of reach of the platform API: a build that ended canceled or failed before the call began (a finished
     * job leaves nothing to observe), and a save whose workspace operation is still in flight at the write. Such
     * an operation has changed its file but requests its build only after it has released its rule
     * ({@code Workspace.endOperation}), so nothing shows it yet: a save of another module, or one of this module
     * whose thread stalls between those two steps for as long as the write needs to take the rule and plan.
     */
    public static final class Baseline implements AutoCloseable
    {
        private final Environment env;
        private final String projectName;
        private final String modulePath;
        private final LongSupplier revision;
        /** Open from before the read until {@link #confirm} or {@link #close}. */
        private BuildUtils.BuildWatch watch;
        private long revisionAtRead;
        /** {@code null}: unknown. */
        private List<Entry> entries;
        /** Whether the entries read still have to pass {@link #confirm}; until then they are not offered. */
        private boolean unconfirmed;

        private Baseline(Environment env, String projectName, String modulePath, LongSupplier revision)
        {
            this.env = env;
            this.projectName = projectName;
            this.modulePath = modulePath;
            this.revision = revision;
        }

        /**
         * The baseline of a write that reports no markers (the caller opted out, or the call came on the SWT
         * thread): nothing is probed, waited for or read.
         *
         * @return an unknown baseline
         */
        public static Baseline unknown()
        {
            return new Baseline(null, null, null, null);
        }

        /**
         * Steps 1-3: lets a build or validation an earlier save left behind finish (at most half of the marker
         * budget), then reads the module's markers (one bounded read). Call it BEFORE the write's modify rule is
         * taken: a build needs the workspace lock, and the read joins a job. A module that does not exist yet has
         * no markers and needs none of it. Never throws.
         *
         * @param env the platform seam
         * @param projectName the project
         * @param modulePath the src/-relative module path
         * @param moduleExists whether the module file exists now
         * @param revision a non-blocking probe of the module file's revision as the workspace knows it (its
         *        modification stamp); negative when it cannot vouch for the text on disk (the file is out of
         *        sync with it)
         * @return the baseline; for an existing module it stays unknown until {@link #confirm} passes
         */
        public static Baseline take(Environment env, String projectName, String modulePath, boolean moduleExists,
            LongSupplier revision)
        {
            Baseline baseline = new Baseline(env, projectName, modulePath, revision);
            if (!moduleExists)
            {
                baseline.entries = Collections.emptyList();
                return baseline;
            }
            try
            {
                baseline.entries = baseline.settleAndRead();
            }
            catch (RuntimeException e)
            {
                Activator.logWarning("Could not read the markers of " + modulePath + " before the write: " + e); //$NON-NLS-1$ //$NON-NLS-2$
            }
            baseline.unconfirmed = baseline.entries != null;
            if (!baseline.unconfirmed)
            {
                baseline.close();
            }
            return baseline;
        }

        /** Steps 1-3; {@code null} when one of them was not established. */
        private List<Entry> settleAndRead()
        {
            if (!env.autoBuilding())
            {
                return unknownBecause("Eclipse automatic build is off, so earlier saves were not validated"); //$NON-NLS-1$
            }
            if (!env.validated(projectName) && !env.awaitQuiet(projectName, BASELINE_SETTLE_MS))
            {
                // Not probed again: a build that failed has left the queue, and the derived data it never fed
                // still reads idle and fully computed.
                return unknownBecause("the build or validation of an earlier save did not finish successfully"); //$NON-NLS-1$
            }
            watch = env.watchBuilds();
            revisionAtRead = revision.getAsLong();
            if (revisionAtRead < 0)
            {
                return unknownBecause("the module file is out of sync with the disk"); //$NON-NLS-1$
            }
            if (!env.validated(projectName))
            {
                return unknownBecause("EDT is still validating the project"); //$NON-NLS-1$
            }
            return env.read(projectName, modulePath, MIN_READ_MS);
        }

        /**
         * Step 4, under the write's modify rule, after the write's final plan has passed and immediately before
         * the file is written: the rule excludes other workspace writers, so nothing can land between this and
         * the write. Non-blocking: it asks the build watch, the file's revision and the validation probe, and
         * never waits, joins a job or reads markers. When anything moved since the read the baseline becomes
         * unknown. A baseline that is already final (unknown, or of a new module) is left as it is. Never throws.
         */
        public void confirm()
        {
            if (!unconfirmed)
            {
                return;
            }
            unconfirmed = false;
            boolean unmoved = false;
            try
            {
                unmoved = !watch.sawBuild() && revision.getAsLong() == revisionAtRead && env.validated(projectName);
            }
            catch (RuntimeException e)
            {
                Activator.logWarning("Could not confirm the markers of " + modulePath + " before the write: " + e); //$NON-NLS-1$ //$NON-NLS-2$
            }
            finally
            {
                close();
            }
            if (!unmoved)
            {
                entries = unknownBecause("the module or the workspace changed after they were read"); //$NON-NLS-1$
            }
        }

        /**
         * @return the markers before the write, or {@code null} when they are unknown - also while an existing
         *         module's baseline has not passed {@link #confirm} (then {@code newMarkers} is not offered)
         */
        public List<Entry> entries()
        {
            return unconfirmed ? null : entries;
        }

        /** Stops the build watch; needed only when {@link #confirm} is never reached. Idempotent. */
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
     * Waits for EDT to validate the written module and reads its markers. Never throws: a failure becomes an
     * incomplete report.
     * <p>
     * One budget covers everything: the build wait takes what it needs, the derived-data wait what is left,
     * and the closing read gets what is left but never less than 2 s, so the whole call stays within the budget
     * plus one bounded read.
     *
     * @param env the platform seam
     * @param projectName the project
     * @param modulePath the src/-relative module path
     * @param before the {@link Baseline#entries}, or {@code null} when they are unknown
     * @param budgetMs the time to wait for the build and the validation together
     * @return the report
     */
    public static Report collect(Environment env, String projectName, String modulePath, List<Entry> before,
        long budgetMs)
    {
        return collect(env, projectName, modulePath, before, budgetMs, false, () -> true);
    }

    /**
     * {@link #collect(Environment, String, String, List, long)} with the two facts only the writer knows.
     *
     * @param env the platform seam
     * @param projectName the project
     * @param modulePath the src/-relative module path
     * @param before the {@link Baseline#entries}, or {@code null} when they are unknown
     * @param budgetMs the time to wait for the build and the validation together
     * @param buildMayBeHidden whether a step between the write and this call (the adopted-module export) ran long
     *        enough that a failed build completed meanwhile could no longer be seen: the report is then incomplete
     * @param stillWritten asked after the closing read: whether the module still holds the written revision; when
     *        it does not (another save landed), the markers may belong to that save, so the report is incomplete
     *        and names no new markers
     * @return the report
     */
    public static Report collect(Environment env, String projectName, String modulePath, List<Entry> before,
        long budgetMs, boolean buildMayBeHidden, BooleanSupplier stillWritten)
    {
        long deadlineAtMs = nowMs() + budgetMs;
        boolean pending = false;
        boolean unobservable = buildMayBeHidden;
        boolean readFailed = false;
        boolean autoBuildOff = false;
        boolean autoBuildUnknown = false;
        try
        {
            autoBuildOff = !env.autoBuilding();
        }
        catch (RuntimeException e)
        {
            // Fail closed: an unreadable setting is neither "on" nor "off"; nothing established that this write
            // scheduled a validation.
            unobservable = true;
            autoBuildUnknown = true;
            Activator.logWarning("Could not read the auto-build setting: " + e); //$NON-NLS-1$
        }
        try
        {
            if (!autoBuildOff && !autoBuildUnknown)
            {
                BuildUtils.BuildWait built = env.awaitBuild(budgetMs);
                if (built == BuildUtils.BuildWait.FAILED)
                {
                    unobservable = true;
                }
                else if (built != BuildUtils.BuildWait.DRAINED)
                {
                    pending = true;
                }
            }
            if (!autoBuildOff && !autoBuildUnknown && !pending && !unobservable)
            {
                long remainingMs = deadlineAtMs - nowMs();
                pending = remainingMs < MIN_USEFUL_WAIT_MS || !env.awaitDerivedData(projectName, remainingMs);
            }
        }
        catch (RuntimeException e)
        {
            // A degraded report, not a failed write.
            unobservable = true;
            Activator.logWarning("Could not wait for the validation of " + modulePath + ": " + e); //$NON-NLS-1$ //$NON-NLS-2$
        }
        List<Entry> after = Collections.emptyList();
        boolean afterKnown = true;
        try
        {
            after = env.read(projectName, modulePath, Math.max(MIN_READ_MS, deadlineAtMs - nowMs()));
        }
        catch (WrittenObjectMarkers.ReadTimedOut e)
        {
            // The model is busy: the list is not known, not "empty".
            pending = true;
            afterKnown = false;
            Activator.logInfo("Markers of " + modulePath + " not read in time: " + e.getMessage()); //$NON-NLS-1$ //$NON-NLS-2$
        }
        catch (RuntimeException e)
        {
            readFailed = true;
            afterKnown = false;
            Activator.logWarning("Could not read the markers of " + modulePath + " after the write: " + e); //$NON-NLS-1$ //$NON-NLS-2$
        }
        boolean sameRevision = afterKnown && safeStillWritten(stillWritten);
        if (afterKnown && !sameRevision)
        {
            // Another save landed after the write: the markers read may be that save's.
            unobservable = true;
            Activator.logInfo("The module " + modulePath + " changed after the write: markers not attributed"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        Reason reason = reasonOf(readFailed, autoBuildOff, unobservable, pending, safeChecksDisabled(env));
        List<Entry> added = before == null || !afterKnown || !sameRevision ? null : newEntries(before, after);
        Activator.logInfo("Module validation of " + modulePath + " in " + projectName + ": " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + (reason == null ? "complete" : reason.wire()) + ", " + after.size() + " marker(s) (budget " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + budgetMs + "ms)"); //$NON-NLS-1$
        return new Report(modulePath, reason, sorted(after), added == null ? null : sorted(added), budgetMs);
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
        public boolean validated(String projectName)
        {
            // A build still queued or running (an editor save's auto-build is asleep for up to a second) is not
            // seen by the derived data, which stays idle until it runs: a marker read now would predate it.
            return !BuildUtils.isWorkspaceBuildPending()
                && BuildUtils.isProjectValidated(ProjectContext.of(projectName).project());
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
