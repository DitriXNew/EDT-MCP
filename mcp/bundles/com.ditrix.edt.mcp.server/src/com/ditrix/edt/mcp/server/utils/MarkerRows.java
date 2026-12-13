/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.emf.common.util.URI;

import com._1c.g5.v8.dt.validation.marker.IExtraInfoMap;
import com._1c.g5.v8.dt.validation.marker.IMarkerManager;
import com._1c.g5.v8.dt.validation.marker.Marker;
import com._1c.g5.v8.dt.validation.marker.MarkerFilter;
import com._1c.g5.v8.dt.validation.marker.MarkerIndex;
import com._1c.g5.v8.dt.validation.marker.MarkerSeverity;
import com._1c.g5.v8.dt.validation.marker.StandardExtraInfo;
import com.e1c.g5.v8.dt.check.qfix.IFixRepository;
import com.e1c.g5.v8.dt.check.settings.CheckUid;
import com.e1c.g5.v8.dt.check.settings.ICheckRepository;

/**
 * Builds report rows from EDT validation markers: the symbolic check id, the quick-fix flag, the
 * object presentation (or a placeholder when it cannot be resolved) and the BSL module locator.
 * Shared by {@code get_project_errors} and the written-object marker report of the metadata writes.
 */
public final class MarkerRows
{
    /** Above this many module keys the raw-URI pretest is skipped: one parse and a set lookup cost less. */
    static final int RAW_URI_PRETEST_MAX_KEYS = 16;

    private MarkerRows()
    {
        // Utility class
    }

    /** One marker row. */
    public static class Row
    {
        /** Project that owns the marker, or {@code null}. */
        public String project;
        /** Short UID like "SU23". */
        public String checkCode;
        /** Symbolic ID like "bsl-legacy-check-expression-type", or {@code null}. */
        public String checkId;
        /** Check contributor, when the full UID could be resolved. */
        public String contributorId;
        /** The marker message. */
        public String message;
        /** Where the marker is, or a placeholder when it could not be resolved. */
        public String objectPresentation;
        /** Whether documentation exists for this check. */
        public boolean hasDocumentation;
        /** Source-folder-relative BSL module path, or {@code null}. */
        public String modulePath;
        /** 1-based line inside the module, or {@code null}. */
        public Integer line;
        /** Stored 0-based UTF-16 text offset, or {@code null}; never inferred from the line. */
        public Integer offset;
        /** Stored UTF-16 text length, or {@code null}; zero is a valid length. */
        public Integer length;
        /** Whether this check has an EDT auto-fix (apply via apply_quick_fix). */
        public boolean hasQuickFix;
    }

    /**
     * Applies the severity/checkId/objects filters to a single marker and, if it passes,
     * builds its row. Returns {@code null} when the marker is filtered out.
     *
     * <p>Must be called inside a BM read transaction so that
     * {@link Marker#getObjectPresentation()} can resolve. The symbolic check id is resolved
     * exactly once here and reused for both the checkId filter and the resulting row, avoiding a
     * second {@link ICheckRepository#getUidForShortUid} call. The filter order
     * (severity -> checkId -> objects) is preserved so the {@code unresolvedFilteredOut} counter
     * keeps the same semantics. {@code exactScope} selects segment-boundary vs substring matching -
     * see {@link #excludedByObjectsFilter(Set, boolean, String, int[], boolean)}.</p>
     *
     * @param <R> the row type
     * @param newRow creates the row to fill
     * @return the row, or {@code null} when filtered out
     */
    public static <R extends Row> R buildIfMatches(Marker marker, MarkerSeverity severityFilter, String checkId,
        Set<String> objects, ICheckRepository checkRepository, IFixRepository fixRepository,
        int[] unresolvedShown, int[] unresolvedFilteredOut, boolean exactScope, Supplier<R> newRow)
    {
        return buildIfMatches(marker, severityFilter, checkId, objects, Collections.<String> emptySet(),
            checkRepository, fixRepository, unresolvedShown, unresolvedFilteredOut, exactScope, newRow);
    }

    /**
     * As {@link #buildIfMatches(Marker, MarkerSeverity, String, Set, ICheckRepository, IFixRepository, int[],
     * int[], boolean, Supplier)}, plus the {@code modulePaths} filter: with non-empty
     * {@code modulePathKeys} (see {@link #modulePathKeys(Collection)}) only a marker whose BSL module
     * path is one of them is kept, and a marker without a module is excluded. The module path is a map
     * read on the marker, so the filter runs BEFORE the object presentation is resolved - an excluded
     * marker costs no model read and is counted in neither unresolved counter.
     *
     * @param modulePathKeys the module-path keys to keep; empty keeps every marker
     */
    public static <R extends Row> R buildIfMatches(Marker marker, MarkerSeverity severityFilter, String checkId,
        Set<String> objects, Set<String> modulePathKeys, ICheckRepository checkRepository,
        IFixRepository fixRepository, int[] unresolvedShown, int[] unresolvedFilteredOut, boolean exactScope,
        Supplier<R> newRow)
    {
        return buildIfMatches(marker, severityFilter, checkId, objects, modulePathKeys, checkRepository,
            fixRepository, unresolvedShown, unresolvedFilteredOut, exactScope, true, newRow);
    }

    /**
     * As {@link #buildIfMatches(Marker, MarkerSeverity, String, Set, Set, ICheckRepository, IFixRepository,
     * int[], int[], boolean, Supplier)}, with an explicit choice whether the object presentation is read.
     * With {@code resolvePresentation == false} {@link Marker#getObjectPresentation()} - the one model read of
     * a row - is never called: the row's {@code objectPresentation} stays {@code null} and neither unresolved
     * counter moves, so a caller that never shows the location needs no BM read boundary for it. The objects
     * filter compares against the presentation, so it cannot be combined with skipping it.
     *
     * @param resolvePresentation whether to read the object presentation
     * @throws IllegalArgumentException when {@code resolvePresentation} is {@code false} and {@code objects}
     *     is not empty
     */
    public static <R extends Row> R buildIfMatches(Marker marker, MarkerSeverity severityFilter, String checkId,
        Set<String> objects, Set<String> modulePathKeys, ICheckRepository checkRepository,
        IFixRepository fixRepository, int[] unresolvedShown, int[] unresolvedFilteredOut, boolean exactScope,
        boolean resolvePresentation, Supplier<R> newRow)
    {
        Match match = match(marker, severityFilter, checkId, objects, modulePathKeys, checkRepository,
            unresolvedFilteredOut, exactScope, resolvePresentation);
        return match == null ? null
            : buildRow(marker, match, checkRepository, fixRepository, unresolvedShown, resolvePresentation, newRow);
    }

    /**
     * Builds the row of a marker that ALREADY matched ({@link #matchOf}), reusing everything that decision
     * learnt - the check UID and the object presentation - instead of running the filters again. A second
     * filter pass could disagree with the first (the presentation and the check-repository lookup are
     * best-effort and may fail independently from one call to the next), and a caller that already counted
     * the marker and gave it a page position would then lose it while a later marker took its place. This
     * never returns {@code null}: what could not be resolved now is shown as such (the unresolved location
     * placeholder, no symbolic id), exactly as for a marker that never had it.
     *
     * <p>The object presentation is read here only when {@code resolvePresentation} asks for it and the
     * match did not already read it (a match without an objects filter skips that model read). Call inside
     * the marker's BM read boundary when it may be read.</p>
     *
     * @param match the decision of {@link #matchOf} for this marker
     * @param checkRepository resolves the check UID when the match did not need it, may be {@code null}
     * @param fixRepository answers whether the check has a registered fix, may be {@code null}
     * @param unresolvedShown out-counter of rows shown with a placeholder location
     * @param resolvePresentation whether the row shows the object presentation
     * @param newRow creates the row to fill
     * @return the row (never {@code null})
     */
    public static <R extends Row> R buildRow(Marker marker, Match match, ICheckRepository checkRepository,
        IFixRepository fixRepository, int[] unresolvedShown, boolean resolvePresentation, Supplier<R> newRow)
    {
        // Resolve the check UID once; reused for the symbolic check id (display) AND for the
        // hasQuickFix flag (does this check have a registered EDT auto-fix?). The checkId filter
        // already resolved it when it needed it.
        CheckUid checkUid = match.checkUidResolved ? match.checkUid
            : resolveCheckUid(marker, match.shortUid, checkRepository);
        String symbolicCheckId = checkUid != null ? checkUid.getCheckId() : null;
        // Best-effort, like the object-presentation resolution: a repository hiccup on ONE
        // marker (stale registration, transient service state) must not abort the whole listing -
        // just leave this row's flag unset.
        boolean hasQuickFix = false;
        if (checkUid != null && fixRepository != null)
        {
            try
            {
                hasQuickFix = fixRepository.hasFixes(checkUid);
            }
            catch (Exception e)
            {
                hasQuickFix = false;
            }
        }
        if (resolvePresentation && !match.presentationRead)
        {
            readPresentation(marker, match);
        }

        // Build the row, reusing the already resolved symbolic check id and presentation.
        R error = newRow.get();
        IProject project = marker.getProject();
        error.project = project != null ? project.getName() : null;
        error.checkCode = match.shortUid;
        error.checkId = symbolicCheckId;
        error.contributorId = checkUid != null ? checkUid.getContributorId() : null;
        error.hasDocumentation = symbolicCheckId != null && !symbolicCheckId.isEmpty()
            && CheckDescriptionLoader.has(symbolicCheckId);
        error.hasQuickFix = hasQuickFix;
        error.message = marker.getMessage() != null ? marker.getMessage() : ""; //$NON-NLS-1$

        // Copy saved text coordinates inside the same read boundary as the rest of the row.
        populateModuleLocation(marker, error);
        if (match.presentationResolved)
        {
            error.objectPresentation = match.objectPresentation;
        }
        else
        {
            // No objects filter excluded it (otherwise there would be no match): keep the marker with a
            // placeholder location instead of dropping it, and count it.
            unresolvedShown[0]++;
            error.objectPresentation = unresolvedPlaceholder(marker);
        }
        return error;
    }

    /**
     * Whether one marker passes the severity / module-path / checkId / objects filters - the SAME
     * decision {@link #buildIfMatches} makes, without building the row. See {@link #matchOf}.
     *
     * @param modulePathKeys the module-path keys to keep; empty keeps every marker
     * @return {@code true} when the marker matches every filter
     */
    public static boolean matches(Marker marker, MarkerSeverity severityFilter, String checkId,
        Set<String> objects, Set<String> modulePathKeys, ICheckRepository checkRepository,
        int[] unresolvedFilteredOut, boolean exactScope)
    {
        return matchOf(marker, severityFilter, checkId, objects, modulePathKeys, checkRepository,
            unresolvedFilteredOut, exactScope) != null;
    }

    /**
     * The filter decision for one marker - the SAME decision {@link #buildIfMatches} makes - without building
     * the row; {@code null} when the marker is filtered out. A caller that COUNTS the matching markers (a total
     * next to a page of rows) uses this, and builds the rows of its page from the returned decision with
     * {@link #buildRow}, so the count and the rows can never disagree about what matches.
     *
     * <p>The object presentation - the one model read of a marker - is read only when an objects
     * filter needs it; without one this is a handful of map reads. Call inside the marker's BM
     * read boundary when {@code objects} is not empty. A marker excluded because its location
     * could not be resolved advances {@code unresolvedFilteredOut}, as in {@link #buildIfMatches}.</p>
     *
     * @param modulePathKeys the module-path keys to keep; empty keeps every marker
     * @return the decision, or {@code null} when the marker does not match
     */
    public static Match matchOf(Marker marker, MarkerSeverity severityFilter, String checkId,
        Set<String> objects, Set<String> modulePathKeys, ICheckRepository checkRepository,
        int[] unresolvedFilteredOut, boolean exactScope)
    {
        boolean needsPresentation = objects != null && !objects.isEmpty();
        return match(marker, severityFilter, checkId, objects, modulePathKeys, checkRepository,
            unresolvedFilteredOut, exactScope, needsPresentation);
    }

    /**
     * Appends the note for a {@code severity} filter that left NOTHING while the same scope holds problems
     * at other severities, so an empty answer cannot read like a clean scope (#918): it names the count per
     * severity and says that the filter keeps one exact level - {@code NONE} being the level EDT gives a
     * marker without a severity, not "all levels". Nothing is appended when no other severity matches
     * either: then the scope really is clean for these filters.
     *
     * @param md the Markdown builder to append to
     * @param severityFilter the severity the call asked for
     * @param otherSeverities severity -&gt; count of the problems the severity filter alone excluded
     */
    public static void appendOtherSeveritiesNote(StringBuilder md, MarkerSeverity severityFilter,
        Map<MarkerSeverity, Integer> otherSeverities)
    {
        if (severityFilter == null || otherSeverities == null || otherSeverities.isEmpty())
        {
            return;
        }
        int total = 0;
        List<String> parts = new ArrayList<>();
        for (MarkerSeverity severity : MarkerSeverity.values())
        {
            Integer count = otherSeverities.get(severity);
            if (count != null && count > 0)
            {
                total += count;
                parts.add(severity.name() + " " + count); //$NON-NLS-1$
            }
        }
        if (total == 0)
        {
            return;
        }
        md.append("\n> ⚠️ Nothing has severity ").append(severityFilter.name()) //$NON-NLS-1$
            .append(", but ").append(total).append(" problem(s) here match every other filter at another severity: ") //$NON-NLS-1$ //$NON-NLS-2$
            .append(String.join(", ", parts)) //$NON-NLS-1$
            .append(". severity keeps one exact level (NONE is the level of a marker EDT stores without a") //$NON-NLS-1$
            .append(" severity, not 'all levels'); omit severity to list every level.\n"); //$NON-NLS-1$
    }

    /**
     * What the filters learnt about a marker that passed them ({@link #matchOf}), handed back to
     * {@link #buildRow} so the row is built from the same decision instead of a second filter pass.
     */
    public static final class Match
    {
        private String shortUid;
        /** Whether {@link #checkUid} was looked up (only the checkId filter needs it). */
        private boolean checkUidResolved;
        private CheckUid checkUid;
        /** Whether the object presentation was read (only the objects filter needs it before the row). */
        private boolean presentationRead;
        private String objectPresentation;
        private boolean presentationResolved;

        private Match()
        {
        }
    }

    /** Reads the object presentation into {@code match}; a failure is recorded, never thrown. */
    private static void readPresentation(Marker marker, Match match)
    {
        match.presentationRead = true;
        try
        {
            String p = marker.getObjectPresentation();
            match.objectPresentation = p != null ? p : ""; //$NON-NLS-1$
            match.presentationResolved = true;
        }
        catch (Exception e)
        {
            match.presentationResolved = false;
        }
    }

    /**
     * The one filter decision shared by {@link #buildIfMatches} and {@link #matchOf}: severity,
     * then module paths, then checkId, then objects - the order the {@code unresolvedFilteredOut}
     * counter depends on. Returns {@code null} when the marker is filtered out.
     */
    private static Match match(Marker marker, MarkerSeverity severityFilter, String checkId,
        Set<String> objects, Set<String> modulePathKeys, ICheckRepository checkRepository,
        int[] unresolvedFilteredOut, boolean exactScope, boolean resolvePresentation)
    {
        if (!resolvePresentation && objects != null && !objects.isEmpty())
        {
            throw new IllegalArgumentException("The objects filter needs the object presentation"); //$NON-NLS-1$
        }

        // Severity filter
        if (severityFilter != null && marker.getSeverity() != severityFilter)
        {
            return null;
        }

        // modulePaths filter: a map read on the marker, decided before any repository or model read.
        if (modulePathKeys != null && !modulePathKeys.isEmpty()
            && !moduleLocationMatches(marker, modulePathKeys))
        {
            return null;
        }

        Match match = new Match();
        match.shortUid = marker.getCheckId() != null ? marker.getCheckId() : ""; //$NON-NLS-1$

        // checkId filter: match either the short UID (e.g. "SU23") or the symbolic id
        // (e.g. "semicolon-missing"). The short UID alone is rarely what callers type.
        if (checkId != null && !checkId.isEmpty())
        {
            match.checkUid = resolveCheckUid(marker, match.shortUid, checkRepository);
            match.checkUidResolved = true;
            String symbolicCheckId = match.checkUid != null ? match.checkUid.getCheckId() : null;
            if (!checkIdMatches(match.shortUid, symbolicCheckId, checkId))
            {
                return null;
            }
        }

        // Resolve the object presentation once; reused for the objects filter and the row.
        // Failure handling differs by context (see buildRow), so we only record the outcome here.
        if (resolvePresentation)
        {
            readPresentation(marker, match);
        }
        else
        {
            // Not asked for (yet): no model read, no placeholder, no unresolved count.
            match.presentationResolved = true;
        }

        // Objects filter (FQN matching against the resolved object presentation)
        if (excludedByObjectsFilter(objects != null ? objects : Collections.<String> emptySet(),
            match.presentationResolved, match.objectPresentation, unresolvedFilteredOut, exactScope))
        {
            return null;
        }
        return match;
    }

    /**
     * Decides whether the marker is excluded by an explicit objects filter, matching the resolved
     * object presentation against the FQN variants. Returns {@code false} when no objects filter
     * is active. As a side effect, increments {@code unresolvedFilteredOut} for a marker whose
     * presentation could not be resolved while a filter is active (the marker is excluded but
     * counted separately so the caller can warn about it).
     * <p>
     * When {@code exactScope} is {@code false} (the default get_project_errors behavior) a variant
     * matches by SUBSTRING ({@code contains}) - loose on purpose, so a caller filtering by
     * {@code Catalog.Order} also sees markers on its members. When {@code true} a variant matches
     * only at a SEGMENT BOUNDARY: the presentation must EQUAL the variant or start with
     * {@code variant + "."} (the object itself or a member strictly under it) - so
     * {@code XDTOPackage.P} no longer matches {@code XDTOPackage.P2}'s markers. Used by
     * validate_xdto_package, which needs exact per-package scoping (a substring match across
     * prefix-sharing package names is a false failure).
     */
    public static boolean excludedByObjectsFilter(Set<String> objects, boolean presentationResolved,
        String objectPresentation, int[] unresolvedFilteredOut, boolean exactScope)
    {
        if (objects.isEmpty())
        {
            return false;
        }
        if (!presentationResolved)
        {
            // Cannot resolve the location, so we cannot decide membership for an
            // explicit object filter. The marker is excluded from the result; count it
            // separately so the caller is warned that it was filtered out, not shown.
            unresolvedFilteredOut[0]++;
            return true;
        }
        if (objectPresentation.isEmpty())
        {
            return true;
        }

        String presentationLower = objectPresentation.toLowerCase(Locale.ROOT);
        for (String fqnVariant : objects)
        {
            boolean matches = exactScope
                ? presentationLower.equals(fqnVariant) || presentationLower.startsWith(fqnVariant + ".") //$NON-NLS-1$
                : presentationLower.contains(fqnVariant);
            if (matches)
            {
                return false;
            }
        }
        return true;
    }

    /**
     * Resolves a marker's full {@link CheckUid} (e.g. {@code semicolon-missing}) from its short UID
     * (e.g. {@code SU23}) via the check repository, or {@code null} when it cannot be resolved. The
     * UID is the key both for the symbolic check id (display) and for {@code IFixRepository.hasFixes}
     * (the quick-fix flag), so it is resolved once and reused.
     */
    public static CheckUid resolveCheckUid(Marker marker, String shortUid, ICheckRepository checkRepository)
    {
        if (checkRepository == null || shortUid == null || shortUid.isEmpty() || marker.getProject() == null)
        {
            return null;
        }
        try
        {
            return checkRepository.getUidForShortUid(shortUid, marker.getProject());
        }
        catch (Exception e)
        {
            // Ignore - caller falls back to the short UID / no fix flag
            return null;
        }
    }

    /**
     * Returns true when the user supplied checkId substring matches either the marker
     * short UID or its already resolved symbolic check id.
     */
    public static boolean checkIdMatches(String shortUid, String symbolicCheckId, String checkId)
    {
        String needle = checkId.toLowerCase(Locale.ROOT);
        if (shortUid != null && shortUid.toLowerCase(Locale.ROOT).contains(needle))
        {
            return true;
        }
        return symbolicCheckId != null && symbolicCheckId.toLowerCase(Locale.ROOT).contains(needle);
    }

    /**
     * Placeholder location for a marker whose {@link Marker#getObjectPresentation()} could not
     * be resolved, so the marker is reported instead of being dropped.
     */
    public static String unresolvedPlaceholder(Marker marker)
    {
        IProject project = marker.getProject();
        return "<unresolved: " + (project != null ? project.getName() : "?") + ">"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * Copies saved text coordinates and the structural BSL locator into the detached row.
     *
     * <p>The locator is read straight from the marker's {@link Marker#getExtraInfo()} map —
     * {@link StandardExtraInfo#TEXT_URI_TO_PROBLEM} (the EMF platform URI of the problem) and
     * {@link StandardExtraInfo#TEXT_LINE} (1-based line), {@link StandardExtraInfo#TEXT_OFFSET}
     * and {@link StandardExtraInfo#TEXT_LENGTH}. Call inside the marker's BM read boundary.
     * Coordinates are independent optional values; no source read, normalization or bounds
     * correction is performed. Missing, malformed or negative values remain {@code null}.</p>
     *
     * <p>The module path is only set when the URI genuinely resolves to a {@code .bsl} module
     * under the source folder, so it matches the {@code modulePath} shape accepted by
     * {@code read_module_source} / {@code set_breakpoint}. The line is only set when the path
     * is set, so a caller never gets a line without a module to apply it to.</p>
     */
    public static void populateModuleLocation(Marker marker, Row error)
    {
        IExtraInfoMap extraInfo = marker.getExtraInfo();
        if (extraInfo == null)
        {
            return;
        }

        error.offset = nonNegativeTextCoordinate(extraInfo, StandardExtraInfo.TEXT_OFFSET);
        error.length = nonNegativeTextCoordinate(extraInfo, StandardExtraInfo.TEXT_LENGTH);

        String uriToProblem = extraInfo.get(StandardExtraInfo.TEXT_URI_TO_PROBLEM);
        String modulePath = resolveBslModulePath(uriToProblem);
        if (modulePath == null)
        {
            // No BSL module location: leave both null rather than inventing a path.
            return;
        }
        error.modulePath = modulePath;

        Integer line = extraInfo.get(StandardExtraInfo.TEXT_LINE);
        if (line != null && line.intValue() >= 1)
        {
            error.line = line;
        }
    }

    private static Integer nonNegativeTextCoordinate(IExtraInfoMap extraInfo, StandardExtraInfo key)
    {
        try
        {
            Integer value = extraInfo.get(key);
            return value != null && value.intValue() >= 0 ? value : null;
        }
        catch (NumberFormatException e)
        {
            // A malformed optional coordinate must not discard the marker or the report.
            return null;
        }
    }

    /**
     * Derives a source-folder-relative BSL module path (the shape
     * {@code read_module_source} / {@code set_breakpoint} accept, e.g.
     * {@code "CommonModules/MyModule/Module.bsl"}) from an EMF problem URI string, or
     * {@code null} when the URI is absent, unparseable, or does not point at a {@code .bsl}
     * module under the source folder.
     *
     * <p>The URI is a platform resource URI like
     * {@code platform:/resource/<Project>/src/<modulePath>.bsl#<fragment>}. The fragment is
     * trimmed and the {@code <Project>/src/} prefix is stripped via
     * {@link BslModuleFiles#extractModulePath(String)} (the single source of truth for the
     * {@code /src/} assumption). A URI whose platform path contains no {@code /src/} segment,
     * or whose file extension is not {@code bsl}, yields {@code null} — never a guessed path.</p>
     */
    public static String resolveBslModulePath(String uriToProblem)
    {
        if (uriToProblem == null || uriToProblem.isEmpty())
        {
            return null;
        }
        try
        {
            URI uri = URI.createURI(uriToProblem).trimFragment();
            // Only BSL module problems carry a path read_module_source/set_breakpoint can use.
            if (!"bsl".equalsIgnoreCase(uri.fileExtension())) //$NON-NLS-1$
            {
                return null;
            }
            // platform:/resource/<Project>/src/<modulePath>.bsl -> <Project>/src/<modulePath>.bsl
            String platformString = uri.isPlatformResource() ? uri.toPlatformString(true) : null;
            if (platformString == null || platformString.isEmpty())
            {
                return null;
            }
            // extractModulePath returns the part after "/src/"; require the segment to be
            // present so we never hand back a project-relative or unrelated path.
            String marker = "/" + BslModuleUtils.SOURCE_FOLDER + "/"; //$NON-NLS-1$ //$NON-NLS-2$
            if (!platformString.contains(marker))
            {
                return null;
            }
            String modulePath = BslModuleFiles.extractModulePath(platformString);
            return modulePath != null && !modulePath.isEmpty() ? modulePath : null;
        }
        catch (Exception e)
        {
            // A malformed URI is not actionable as a locator; fall back to no location.
            return null;
        }
    }

    /**
     * Whether a marker's BSL module, read from its extra info exactly as
     * {@link #populateModuleLocation(Marker, Row)} does, passes the {@code modulePaths} filter. The
     * raw problem URI is compared with the keys first ({@link #rawUriMayHoldModule}), and only a URI
     * that may hold one of them is parsed.
     *
     * @param marker the marker
     * @param modulePathKeys the keys from {@link #modulePathKeys(Collection)}
     * @return {@code modulePathMatches(resolveBslModulePath(uri), modulePathKeys)}
     */
    static boolean moduleLocationMatches(Marker marker, Set<String> modulePathKeys)
    {
        IExtraInfoMap extraInfo = marker.getExtraInfo();
        String uriToProblem = extraInfo != null ? extraInfo.get(StandardExtraInfo.TEXT_URI_TO_PROBLEM) : null;
        return rawUriMayHoldModule(uriToProblem, modulePathKeys)
            && modulePathMatches(resolveBslModulePath(uriToProblem), modulePathKeys);
    }

    /**
     * A necessary condition of {@code modulePathMatches(resolveBslModulePath(uriToProblem), modulePathKeys)}
     * read off the raw string. The resolved path is a decoded piece of the URI, and its key is that piece
     * normalised and lower-cased, so the key is a substring of the decoded URI lower-cased with {@code \}
     * read as {@code /}. A URI that holds none of the keys therefore cannot match.
     *
     * @param uriToProblem the raw {@link StandardExtraInfo#TEXT_URI_TO_PROBLEM}, may be {@code null}
     * @param modulePathKeys the keys from {@link #modulePathKeys(Collection)}
     * @return {@code false} only when the URI cannot match; {@code true} for no keys, and for more than
     *         {@link #RAW_URI_PRETEST_MAX_KEYS} keys, whose substring scan would cost more than the parse
     */
    static boolean rawUriMayHoldModule(String uriToProblem, Set<String> modulePathKeys)
    {
        if (modulePathKeys == null || modulePathKeys.isEmpty() || modulePathKeys.size() > RAW_URI_PRETEST_MAX_KEYS)
        {
            return true;
        }
        if (uriToProblem == null || uriToProblem.isEmpty())
        {
            return false;
        }
        // URI.decode leaves a malformed escape as it is instead of throwing.
        String decoded = uriToProblem.indexOf('%') < 0 ? uriToProblem : URI.decode(uriToProblem);
        String haystack = decoded.toLowerCase(Locale.ROOT).replace('\\', '/');
        for (String key : modulePathKeys)
        {
            if (haystack.contains(key))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Normalises a caller's module path to the shape of the {@code Module path} column: trimmed,
     * {@code \} turned into {@code /}, a leading {@code /} and a leading {@code src/} (any case)
     * dropped. The case of the programmatic names is kept; matching is case-insensitive through
     * {@link #modulePathKeys(Collection)}. No other rewriting - in particular no ё/е fallback: a module
     * path names a file, and a file name is matched as written.
     *
     * @param modulePath the caller's path, may be {@code null}
     * @return the normalised path, or {@code null} when nothing is left
     */
    public static String normalizeModulePath(String modulePath)
    {
        if (modulePath == null)
        {
            return null;
        }
        String path = modulePath.trim().replace('\\', '/');
        while (path.startsWith("/")) //$NON-NLS-1$
        {
            path = path.substring(1);
        }
        String sourcePrefix = BslModuleUtils.SOURCE_FOLDER + "/"; //$NON-NLS-1$
        if (path.regionMatches(true, 0, sourcePrefix, 0, sourcePrefix.length()))
        {
            path = path.substring(sourcePrefix.length());
        }
        return path.isEmpty() ? null : path;
    }

    /**
     * The refusal for {@code modulePaths} entries that are not blank but normalise to nothing
     * ({@code "src/"}, {@code "/"}, {@code "\\"}): such an entry names no module, and dropping it silently
     * would turn a list made only of them into "no filter" - the whole project instead of the asked scope.
     * Blank entries are not reported: they stay ignored, as an empty array means no filter.
     *
     * @param modulePaths the caller's raw entries, may be {@code null}
     * @return the error text naming each such entry and the expected form, or {@code null} when there is none
     */
    public static String unusableModulePathsError(Collection<String> modulePaths)
    {
        List<String> unusable = new ArrayList<>();
        if (modulePaths != null)
        {
            for (String path : modulePaths)
            {
                if (path != null && !path.trim().isEmpty() && normalizeModulePath(path) == null)
                {
                    unusable.add("'" + path + "'"); //$NON-NLS-1$ //$NON-NLS-2$
                }
            }
        }
        if (unusable.isEmpty())
        {
            return null;
        }
        return "modulePaths entries name no module: " + String.join(", ", unusable) //$NON-NLS-1$ //$NON-NLS-2$
            + ". Give a module path under the source folder, e.g. 'CommonModules/X/Module.bsl' (copy it from " //$NON-NLS-1$
            + "the Module path column of get_project_errors), or omit modulePaths for every module."; //$NON-NLS-1$
    }

    /**
     * The match keys of the requested module paths: each normalised ({@link #normalizeModulePath})
     * and lower-cased with {@link Locale#ROOT}; blank entries are dropped.
     *
     * @param modulePaths the requested paths, may be {@code null}
     * @return the keys in request order (never {@code null}; empty means "no filter")
     */
    public static Set<String> modulePathKeys(Collection<String> modulePaths)
    {
        Set<String> keys = new LinkedHashSet<>();
        if (modulePaths != null)
        {
            for (String path : modulePaths)
            {
                String normalized = normalizeModulePath(path);
                if (normalized != null)
                {
                    keys.add(normalized.toLowerCase(Locale.ROOT));
                }
            }
        }
        return keys;
    }

    /**
     * Whether a row's module path passes the {@code modulePaths} filter. Empty keys keep everything;
     * with keys, a row without a module never matches.
     *
     * @param modulePath the row's module path, may be {@code null}
     * @param modulePathKeys the keys from {@link #modulePathKeys(Collection)}
     * @return {@code true} when the row is kept
     */
    public static boolean modulePathMatches(String modulePath, Set<String> modulePathKeys)
    {
        if (modulePathKeys == null || modulePathKeys.isEmpty())
        {
            return true;
        }
        String normalized = normalizeModulePath(modulePath);
        return normalized != null && modulePathKeys.contains(normalized.toLowerCase(Locale.ROOT));
    }

    /**
     * The {@link MarkerIndex#OBJECT_ID} values of the requested modules' markers, so that EDT reads only
     * those. EDT keys the problems of a BSL module by the module file's workspace path
     * ({@code /<project>/src/<modulePath>}), the file their {@link StandardExtraInfo#TEXT_URI_TO_PROBLEM}
     * points into - which is what {@link #moduleLocationMatches} compares. Every path must name an existing
     * module of the project's source folder that this check would match; otherwise nothing is returned and
     * the walk is not narrowed by module, so a path the index cannot express loses no marker.
     *
     * @param project the project the paths are about, or {@code null} (no narrowing)
     * @param modulePaths the requested paths, may be {@code null}
     * @return the index values, or an empty set for no narrowing
     */
    public static Set<String> moduleObjectIds(IProject project, Collection<String> modulePaths)
    {
        Set<String> ids = new LinkedHashSet<>();
        if (project == null || modulePaths == null)
        {
            return ids;
        }
        for (String path : modulePaths)
        {
            String normalized = normalizeModulePath(path);
            if (normalized == null)
            {
                continue;
            }
            IFile file;
            try
            {
                file = BslModuleFiles.resolveModuleFile(project, normalized);
            }
            catch (IllegalArgumentException | IllegalStateException e)
            {
                return new LinkedHashSet<>();
            }
            if (file == null || !file.exists()
                || !BslModuleUtils.SOURCE_FOLDER.equals(file.getProjectRelativePath().segment(0))
                || !modulePathMatches(BslModuleFiles.sourceRelativePath(file), modulePathKeys(List.of(normalized))))
            {
                return new LinkedHashSet<>();
            }
            ids.add(file.getFullPath().toString());
        }
        return ids;
    }

    /**
     * The markers of the asked project and severity, narrowed by EDT's own marker index. Both
     * filters are exact, as the per-marker checks of the callers are, so the stream holds every
     * marker those checks keep (and the checks stay the final word). A project that is not open
     * gives no markers, as the unfiltered walk reads open projects only.
     *
     * @param markerManager the marker manager supplying the markers
     * @param project the project, or {@code null} for every open project
     * @param severity the exact severity, or {@code null} for every severity
     * @return the markers, in EDT's order
     */
    public static Stream<Marker> indexedMarkers(IMarkerManager markerManager, IProject project,
        MarkerSeverity severity)
    {
        return indexedMarkers(markerManager, project, severity, Collections.<String> emptySet());
    }

    /**
     * {@link #indexedMarkers(IMarkerManager, IProject, MarkerSeverity)} also narrowed to the markers whose
     * {@link MarkerIndex#OBJECT_ID} is one of {@code objectIds} - the module files of {@link #moduleObjectIds}.
     * Used only with a project, whose files the values name.
     *
     * @param objectIds the index values to keep; empty for no such narrowing
     * @return the markers, in EDT's order
     */
    public static Stream<Marker> indexedMarkers(IMarkerManager markerManager, IProject project,
        MarkerSeverity severity, Set<String> objectIds)
    {
        List<MarkerFilter> filters = new ArrayList<>(3);
        if (project != null)
        {
            if (!project.isOpen())
            {
                return Stream.empty();
            }
            filters.add(MarkerFilter.createProjectFilter(project));
            if (objectIds != null && !objectIds.isEmpty())
            {
                // Values of one index are ORed by EDT.
                MarkerFilter objects = new MarkerFilter();
                objectIds.forEach(id -> objects.addValue(MarkerIndex.OBJECT_ID, id));
                filters.add(objects);
            }
        }
        if (severity != null)
        {
            filters.add(MarkerFilter.createSeverityFilter(severity));
        }
        // Several filters are ANDed by EDT; none reads every open project.
        return filters.isEmpty() ? markerManager.markers()
            : markerManager.markers(filters.toArray(new MarkerFilter[0]));
    }

    /**
     * Groups the markers by their owning project in a single pass, honoring an optional
     * {@code projectName} filter. {@link Marker#getProject()} does not touch
     * {@code resolvedDataCache}, so this is safe outside a BM transaction. Grouping once avoids
     * re-streaming all markers per project (previously O(markers x projects)). Marker
     * presentation must still be resolved inside a BM read transaction bound to a single
     * project's model, so the subsequent processing stays project by project. A marker whose
     * project is gone ({@code !exists()}, asked once per project) or unknown is skipped.
     *
     * @param markerManager the marker manager supplying the markers
     * @param projectName the project name filter, may be {@code null}/empty for all projects
     * @return markers grouped by project, in encounter order
     */
    public static Map<IProject, List<Marker>> groupMarkersByProject(IMarkerManager markerManager,
        String projectName)
    {
        return groupMarkersByProject(markerManager, projectName, null);
    }

    /**
     * {@link #groupMarkersByProject(IMarkerManager, String)} narrowed to one exact severity by
     * EDT's index. A caller that reports the OTHER severities on an empty answer takes them from
     * {@link #otherSeveritiesScope}, not from this grouping.
     *
     * @param markerManager the marker manager supplying the markers
     * @param projectName the project name filter, may be {@code null}/empty for all projects
     * @param severity the exact severity, or {@code null} for every severity
     * @return markers grouped by project, in encounter order
     */
    public static Map<IProject, List<Marker>> groupMarkersByProject(IMarkerManager markerManager,
        String projectName, MarkerSeverity severity)
    {
        return groupMarkersByProject(markerManager, projectName, indexProject(projectName), severity);
    }

    /**
     * The grouping with the project handle already resolved.
     *
     * @param markerManager the marker manager supplying the markers
     * @param projectName the project name filter, may be {@code null}/empty for all projects
     * @param project the handle of {@code projectName} for EDT's index, or {@code null} to read every open project
     * @param severity the exact severity, or {@code null} for every severity
     * @return markers grouped by project, in encounter order
     */
    public static Map<IProject, List<Marker>> groupMarkersByProject(IMarkerManager markerManager,
        String projectName, IProject project, MarkerSeverity severity)
    {
        return groupMarkersByProject(markerManager, projectName, project, severity, Collections.<String> emptySet());
    }

    /**
     * {@link #groupMarkersByProject(IMarkerManager, String, IProject, MarkerSeverity)} also narrowed by EDT's
     * index to the markers of {@code objectIds} ({@link #moduleObjectIds}).
     *
     * @param objectIds the {@link MarkerIndex#OBJECT_ID} values to keep; empty for no such narrowing
     * @return markers grouped by project, in encounter order
     */
    public static Map<IProject, List<Marker>> groupMarkersByProject(IMarkerManager markerManager,
        String projectName, IProject project, MarkerSeverity severity, Set<String> objectIds)
    {
        Map<IProject, List<Marker>> markersByProject = new LinkedHashMap<>();
        Map<IProject, Boolean> existing = new HashMap<>();
        indexedMarkers(markerManager, project, severity, objectIds).forEach(marker -> {
            IProject markerProject = marker.getProject();
            if (markerProject == null || !existing.computeIfAbsent(markerProject, IProject::exists))
            {
                return;
            }
            if (projectName != null && !projectName.isEmpty()
                && !projectName.equals(markerProject.getName()))
            {
                return;
            }
            markersByProject.computeIfAbsent(markerProject, k -> new ArrayList<>()).add(marker);
        });
        return markersByProject;
    }

    /**
     * The markers the "other severities" note of an empty answer counts. A grouping narrowed to
     * one severity holds no marker of another, so with a severity it groups again without it;
     * without one the grouping already holds every severity and is returned as is.
     *
     * @param markerManager the marker manager supplying the markers
     * @param projectName the project name filter, may be {@code null}/empty for all projects
     * @param severity the severity the grouping was narrowed to, or {@code null}
     * @param grouped the grouping of {@link #groupMarkersByProject(IMarkerManager, String, MarkerSeverity)}
     * @return markers of every severity grouped by project
     */
    public static Map<IProject, List<Marker>> otherSeveritiesScope(IMarkerManager markerManager,
        String projectName, MarkerSeverity severity, Map<IProject, List<Marker>> grouped)
    {
        return severity == null ? grouped
            : otherSeveritiesScope(markerManager, projectName, indexProject(projectName), severity, grouped);
    }

    /**
     * {@link #otherSeveritiesScope(IMarkerManager, String, MarkerSeverity, Map)} with the project handle
     * already resolved, as {@link #groupMarkersByProject(IMarkerManager, String, IProject, MarkerSeverity)}.
     *
     * @param markerManager the marker manager supplying the markers
     * @param projectName the project name filter, may be {@code null}/empty for all projects
     * @param project the handle of {@code projectName} for EDT's index, or {@code null} to read every open project
     * @param severity the severity the grouping was narrowed to, or {@code null}
     * @param grouped the grouping narrowed to {@code severity}
     * @return markers of every severity grouped by project
     */
    public static Map<IProject, List<Marker>> otherSeveritiesScope(IMarkerManager markerManager,
        String projectName, IProject project, MarkerSeverity severity, Map<IProject, List<Marker>> grouped)
    {
        return otherSeveritiesScope(markerManager, projectName, project, severity, grouped,
            Collections.<String> emptySet());
    }

    /**
     * {@link #otherSeveritiesScope(IMarkerManager, String, IProject, MarkerSeverity, Map)} for a grouping also
     * narrowed to the markers of {@code objectIds} ({@link #moduleObjectIds}): the regrouping keeps that
     * narrowing, as the note counts only the markers the module filter keeps.
     *
     * @param objectIds the {@link MarkerIndex#OBJECT_ID} values the grouping was narrowed to; empty for none
     * @return markers of every severity grouped by project
     */
    public static Map<IProject, List<Marker>> otherSeveritiesScope(IMarkerManager markerManager,
        String projectName, IProject project, MarkerSeverity severity, Map<IProject, List<Marker>> grouped,
        Set<String> objectIds)
    {
        return severity == null ? grouped
            : groupMarkersByProject(markerManager, projectName, project, null, objectIds);
    }

    /**
     * The workspace handle of a named project for EDT's index.
     *
     * @param projectName the project name filter, may be {@code null}/empty
     * @return the handle, or {@code null} for every project
     */
    public static IProject indexProject(String projectName)
    {
        return projectName == null || projectName.isEmpty() ? null : ProjectContext.of(projectName).project();
    }

    /**
     * The requested module paths that name no module file in {@code project}, resolved with the shared
     * {@link BslModuleFiles#resolveModuleFile(IProject, String)}. A path whose lookup cannot be decided
     * (an ambiguous case-insensitive match, an unreadable resource tree) is NOT reported: only a proven
     * miss is.
     *
     * @param project the project the paths are about
     * @param modulePaths the normalised requested paths ({@link #normalizeModulePath})
     * @return the paths with no module file, in request order (never {@code null})
     */
    public static List<String> missingModulePaths(IProject project, List<String> modulePaths)
    {
        List<String> missing = new ArrayList<>();
        if (project == null || modulePaths == null)
        {
            return missing;
        }
        for (String path : modulePaths)
        {
            try
            {
                IFile file = BslModuleFiles.resolveModuleFile(project, path);
                if (file == null || !file.exists())
                {
                    missing.add(path);
                }
            }
            catch (IllegalArgumentException | IllegalStateException e)
            {
                // Ambiguous or unreadable: not proven missing, so say nothing.
            }
        }
        return missing;
    }

    /**
     * Appends the note that some requested module paths name no module in the project, so they matched
     * nothing - without it an unknown path reads exactly like a clean module. Nothing is appended for an
     * empty list.
     *
     * @param md the Markdown builder
     * @param projectName the project the paths were looked up in
     * @param missing the paths with no module file
     */
    public static void appendModulePathsNotFoundWarning(StringBuilder md, String projectName, List<String> missing)
    {
        if (missing == null || missing.isEmpty())
        {
            return;
        }
        md.append("\n> ⚠️ modulePaths not found in ").append(projectName).append(": ") //$NON-NLS-1$ //$NON-NLS-2$
            .append(String.join(", ", missing)) //$NON-NLS-1$
            .append(" - no such module file, so they matched nothing. Copy the path from the Module path ") //$NON-NLS-1$
            .append("column of get_project_errors, or list modules with list_modules."); //$NON-NLS-1$
    }
}
