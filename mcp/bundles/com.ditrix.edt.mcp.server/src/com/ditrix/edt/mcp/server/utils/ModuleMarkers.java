/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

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
 * {@code newMarkers} is a multiset difference by {@code checkId + message}: the line is NOT part of the key
 * because the edit itself shifts lines. A marker of the "before" snapshot cancels one marker of the same key
 * "after"; what is left is new. A message that names a line or a name the edit changed therefore reads as a
 * fixed marker plus a new one.
 * <p>
 * The wait happens outside any transaction and lock: the write has already returned. It is the workspace
 * build first (writing a file only SCHEDULES the build that makes EDT see the change), then the validation of
 * the module's top object, or - when that object cannot be resolved - the project's derived data.
 */
public final class ModuleMarkers
{
    /** At most this many rows per table, most severe first. */
    public static final int MAX_ROWS = 50;

    /** Below this a slice of the budget cannot observe a validation; not started. */
    private static final long MIN_USEFUL_WAIT_MS = 1_000L;

    /** The least a bounded BM lookup gets. */
    private static final long MIN_LOOKUP_MS = 2_000L;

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
        CHECKS_DISABLED("checksDisabled"); //$NON-NLS-1$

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
            this.severity = severity;
            this.checkId = checkId == null ? "" : checkId; //$NON-NLS-1$
            this.message = message == null ? "" : message; //$NON-NLS-1$
            this.line = line;
        }

        /** @return what identifies the marker across an edit: check id and message, never the line */
        String key()
        {
            return checkId + '\u0000' + message;
        }
    }

    /** The platform calls, behind a seam so the decision can be tested without a live EDT. */
    public interface Environment
    {
        /** @return whether Eclipse's automatic build is on */
        boolean autoBuilding();

        /**
         * Waits, bounded, for the workspace build the write scheduled.
         *
         * @param timeoutMs the deadline
         * @return how the wait ended
         */
        BuildUtils.BuildWait awaitBuild(long timeoutMs);

        /**
         * Resolves top-object FQNs to BM ids; an unresolved FQN is absent.
         *
         * @param projectName the project
         * @param fqns the candidate FQNs
         * @param timeoutMs the deadline
         * @return FQN to BM id
         */
        Map<String, Long> resolveTopObjects(String projectName, List<String> fqns, long timeoutMs);

        /**
         * Waits, outside any transaction, for EDT to validate the objects.
         *
         * @param projectName the project
         * @param topObjectIds the BM ids
         * @param timeoutMs the deadline
         * @return how the wait ended
         */
        BuildUtils.ValidationState awaitValidation(String projectName, Collection<Long> topObjectIds,
            long timeoutMs);

        /**
         * Waits for ALL the project's derived data: the fallback when the module's top object cannot be
         * resolved.
         *
         * @param projectName the project
         * @param timeoutMs the deadline
         * @return {@code true} only when the project's derived data completed
         */
        boolean awaitDerivedData(String projectName, long timeoutMs);

        /**
         * Reads the module's markers.
         *
         * @param projectName the project
         * @param modulePath the src/-relative module path
         * @return the markers; never {@code null}
         */
        List<Entry> read(String projectName, String modulePath);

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

        Report(String modulePath, Reason reason, List<Entry> markers, List<Entry> newMarkers, long budgetMs)
        {
            this.modulePath = modulePath;
            this.reason = reason;
            this.markers = markers;
            this.newMarkers = newMarkers;
            this.budgetMs = budgetMs;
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
     * The module's markers BEFORE a write; read without waiting, so it is free when the module was already
     * validated. A module that does not exist yet has none. Never throws.
     *
     * @param env the platform seam
     * @param projectName the project
     * @param modulePath the src/-relative module path
     * @param moduleExists whether the module file exists now
     * @return the snapshot, or {@code null} when it could not be read (then {@code newMarkers} is not offered)
     */
    public static List<Entry> baseline(Environment env, String projectName, String modulePath,
        boolean moduleExists)
    {
        if (!moduleExists)
        {
            return Collections.emptyList();
        }
        try
        {
            return env.read(projectName, modulePath);
        }
        catch (RuntimeException e)
        {
            Activator.logWarning("Could not read the markers of " + modulePath + " before the write: " + e); //$NON-NLS-1$ //$NON-NLS-2$
            return null;
        }
    }

    /**
     * Waits for EDT to validate the written module and reads its markers. Never throws: a failure becomes an
     * incomplete report.
     *
     * @param env the platform seam
     * @param projectName the project
     * @param modulePath the src/-relative module path
     * @param topObjectCandidates the BM top-object FQNs the module may have, best guess first; may be empty
     * @param before the snapshot of {@link #baseline}, or {@code null} when it is unknown
     * @param budgetMs the time to wait for the build and the validation together
     * @return the report
     */
    public static Report collect(Environment env, String projectName, String modulePath,
        List<String> topObjectCandidates, List<Entry> before, long budgetMs)
    {
        long deadlineAtMs = nowMs() + budgetMs;
        boolean pending = false;
        boolean unobservable = false;
        boolean readFailed = false;
        boolean autoBuildOff = !safeAutoBuilding(env);
        if (!autoBuildOff)
        {
            try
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
                if (!pending && !unobservable)
                {
                    BuildUtils.ValidationState state = awaitValidation(env, projectName, topObjectCandidates,
                        deadlineAtMs - nowMs());
                    pending = state == BuildUtils.ValidationState.PENDING;
                    unobservable = state == BuildUtils.ValidationState.UNOBSERVABLE;
                }
            }
            catch (RuntimeException e)
            {
                // A degraded report, not a failed write.
                unobservable = true;
                Activator.logWarning("Could not wait for the validation of " + modulePath + ": " + e); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        List<Entry> after = Collections.emptyList();
        try
        {
            after = env.read(projectName, modulePath);
        }
        catch (RuntimeException e)
        {
            readFailed = true;
            Activator.logWarning("Could not read the markers of " + modulePath + " after the write: " + e); //$NON-NLS-1$ //$NON-NLS-2$
        }
        Reason reason = reasonOf(readFailed, autoBuildOff, unobservable, pending, safeChecksDisabled(env));
        List<Entry> added = before == null || readFailed ? null : newEntries(before, after);
        Activator.logInfo("Module validation of " + modulePath + " in " + projectName + ": " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + (reason == null ? "complete" : reason.wire()) + ", " + after.size() + " marker(s) (budget " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + budgetMs + "ms)"); //$NON-NLS-1$
        return new Report(modulePath, reason, sorted(after), added == null ? null : sorted(added), budgetMs);
    }

    private static BuildUtils.ValidationState awaitValidation(Environment env, String projectName,
        List<String> candidates, long remainingMs)
    {
        if (remainingMs < MIN_USEFUL_WAIT_MS)
        {
            return BuildUtils.ValidationState.PENDING;
        }
        Map<String, Long> ids = Collections.emptyMap();
        if (candidates != null && !candidates.isEmpty())
        {
            try
            {
                ids = env.resolveTopObjects(projectName, candidates, Math.max(MIN_LOOKUP_MS, remainingMs));
            }
            catch (RuntimeException e)
            {
                // Not resolvable now: the project-wide wait below still answers honestly.
                Activator.logInfo("Module top object not resolved, waiting for the project's derived data: " + e); //$NON-NLS-1$
            }
        }
        if (!ids.isEmpty())
        {
            return env.awaitValidation(projectName, new ArrayList<>(ids.values()), remainingMs);
        }
        return env.awaitDerivedData(projectName, remainingMs) ? BuildUtils.ValidationState.COMPLETE
            : BuildUtils.ValidationState.PENDING;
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

    private static boolean safeAutoBuilding(Environment env)
    {
        try
        {
            return env.autoBuilding();
        }
        catch (RuntimeException e)
        {
            return true;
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
        String counts = report.markers.size() + " markers (" //$NON-NLS-1$
            + (report.newMarkers == null ? "new ones unknown: the markers before the write could not be read" //$NON-NLS-1$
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
     * (absent when the markers before the write were unknown).
     *
     * @param frontMatter the response frontmatter, mutated
     * @param report the report
     */
    public static void putFrontMatter(FrontMatter frontMatter, Report report)
    {
        frontMatter.put("markersIncomplete", report.incomplete()); //$NON-NLS-1$
        if (report.incomplete())
        {
            frontMatter.put("markersIncompleteReason", report.reason.wire()); //$NON-NLS-1$
        }
        frontMatter.put("markerCount", report.markers.size()); //$NON-NLS-1$
        if (report.newMarkers != null)
        {
            frontMatter.put("newMarkerCount", report.newMarkers.size()); //$NON-NLS-1$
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
            return BuildUtils.isAutoBuilding();
        }

        @Override
        public BuildUtils.BuildWait awaitBuild(long timeoutMs)
        {
            return BuildUtils.awaitWorkspaceBuild(timeoutMs);
        }

        @Override
        public Map<String, Long> resolveTopObjects(String projectName, List<String> fqns, long timeoutMs)
        {
            return WrittenObjectMarkers.PLATFORM.resolveTopObjects(projectName, fqns, timeoutMs);
        }

        @Override
        public BuildUtils.ValidationState awaitValidation(String projectName, Collection<Long> topObjectIds,
            long timeoutMs)
        {
            return WrittenObjectMarkers.PLATFORM.awaitValidation(projectName, topObjectIds, timeoutMs);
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
        public List<Entry> read(String projectName, String modulePath)
        {
            ProjectContext context = ProjectContext.of(projectName);
            IMarkerManager markerManager = Activator.getDefault().getMarkerManager();
            if (!context.exists() || markerManager == null)
            {
                throw new IllegalStateException("marker manager or project unavailable"); //$NON-NLS-1$
            }
            Set<String> moduleKeys = MarkerRows.modulePathKeys(List.of(modulePath));
            List<Entry> entries = new ArrayList<>();
            // Index query outside a transaction, then the module slice get_project_errors modulePaths uses; the
            // object presentation (the only model read of a row) is not requested.
            markerManager.markers(MarkerFilter.createProjectFilter(context.project())).forEach(marker -> {
                MarkerRows.Row row = MarkerRows.buildIfMatches(marker, null, null, Collections.<String> emptySet(),
                    moduleKeys, Activator.getDefault().getCheckRepository(), null, new int[1], new int[1], false,
                    false, MarkerRows.Row::new);
                if (row != null)
                {
                    String checkId = row.checkId != null && !row.checkId.isEmpty() ? row.checkId : row.checkCode;
                    entries.add(new Entry(marker.getSeverity(), checkId, row.message, row.line));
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

    /**
     * The BM top-object FQNs a module file may have, best guess first: the owner's FQN plus the file stem
     * ({@code CommonModule.Name.Module}, {@code Catalog.Name.ObjectModule}). Empty for a module that is not
     * held directly by a metadata object (a form's module); the project's derived data is then awaited instead.
     *
     * @param projectRelativePath the module file's project-relative path
     * @return the candidates
     */
    public static List<String> topObjectCandidates(String projectRelativePath)
    {
        AdoptedModuleState.ModuleAddress address = AdoptedModuleState.moduleAddress(projectRelativePath);
        if (address == null || address.isConfiguration())
        {
            return Collections.emptyList();
        }
        return List.of(address.ownerFqn + '.' + address.stem);
    }
}
