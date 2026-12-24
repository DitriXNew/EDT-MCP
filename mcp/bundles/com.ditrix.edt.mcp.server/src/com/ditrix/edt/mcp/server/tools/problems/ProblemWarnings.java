/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.problems;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.ProjectState;
import com.ditrix.edt.mcp.server.utils.SkippedChecks;

/** Renders scope and presentation warnings for project problem reports. */
public final class ProblemWarnings
{
    private static final String WARNING_LINE = "\n> ⚠️ "; //$NON-NLS-1$

    private ProblemWarnings()
    {
    }

    /** Appends the line for projects whose checks EDT skips, so an empty answer does not read as clean. */
    public static void appendSkippedChecks(StringBuilder md, SkippedChecks skipped)
    {
        if (skipped.any())
        {
            md.append(WARNING_LINE).append(skipped.problemsNote());
        }
    }

    /**
     * Appends the line naming the projects that are still building. Their markers are still being
     * computed, so an answer over every project, with no project named, can miss problems or read as
     * clean while a build runs. A named project is refused instead, before any marker is read.
     */
    public static void appendStillBuilding(StringBuilder md, List<String> building)
    {
        if (!building.isEmpty())
        {
            md.append(WARNING_LINE).append("Still building (markers may be incomplete): ") //$NON-NLS-1$
                .append(String.join(", ", building)) //$NON-NLS-1$
                .append(". Retry once the build ends."); //$NON-NLS-1$
        }
    }

    /** @return the names of the open projects of the workspace that EDT reports as building */
    public static List<String> stillBuilding()
    {
        return stillBuilding(ProjectContext.allProjects(),
            project -> ProjectStateChecker.checkProjectState(project).getState() == ProjectState.BUILDING);
    }

    static List<String> stillBuilding(IProject[] projects, Predicate<IProject> building)
    {
        List<String> names = new ArrayList<>();
        for (IProject project : projects)
        {
            if (project.isOpen() && building.test(project))
            {
                names.add(project.getName());
            }
        }
        return names;
    }

    /**
     * Appends the human-readable {@code objectsNotFound} block to {@code md} when at least one
     * requested {@code objectFqns} address was PROVEN to resolve to nothing (see
     * {@link AddressLookup#resolveAddresses}). The same list travels back
     * machine-readably in {@code structuredContent}; this block is the mirror for a human reader.
     * Nothing is appended for an empty list, so a report where every address resolved keeps its
     * shape exactly.
     *
     * @param md the Markdown builder to append to
     * @param objectsNotFound the requested addresses that resolve to nothing, may be
     *     {@code null}/empty
     */
    static void appendObjectsNotFoundWarning(StringBuilder md, List<String> objectsNotFound)
    {
        if (objectsNotFound == null || objectsNotFound.isEmpty())
        {
            return;
        }
        md.append("\n> ⚠️ objectsNotFound: ") //$NON-NLS-1$
          .append(String.join(", ", objectsNotFound)) //$NON-NLS-1$
          .append(" — these addresses match no object in the project(s), so they filtered nothing. ") //$NON-NLS-1$
          .append("Check the name/type token, or list objects with get_metadata_objects."); //$NON-NLS-1$
    }

    /**
     * Appends the PARTIAL-ANSWER warning: addresses that resolved while some project that could hold
     * them could not be consulted, so the rows below are not the whole story.
     *
     * <p>Without this the caller cannot tell a complete report from one missing a whole project's
     * problems - and "looks complete" is precisely the failure this input exists to remove.</p>
     *
     * @param md the Markdown builder to append to
     * @param incompleteFor address -&gt; the projects that could not be consulted about it
     */
    static void appendIncompleteScopeWarning(StringBuilder md, Map<String, Set<String>> incompleteFor)
    {
        if (incompleteFor == null || incompleteFor.isEmpty())
        {
            return;
        }
        for (Map.Entry<String, Set<String>> entry : incompleteFor.entrySet())
        {
            md.append("\n> ⚠️ Partial answer for ") //$NON-NLS-1$
              .append(entry.getKey())
              .append(": could not consult ") //$NON-NLS-1$
              .append(String.join(", ", entry.getValue())) //$NON-NLS-1$
              .append(" (closed, still indexing, or unreadable), so problems this address may have") //$NON-NLS-1$
              .append(" there are NOT in this report. Open/await that project, or name an indexed") //$NON-NLS-1$
              .append(" one with projectName, to get a complete answer."); //$NON-NLS-1$
        }
    }

    /**
     * Appends the human-readable {@code objectsUnsupported} block to {@code md} - the addresses
     * this filter cannot scope at all, each with the reason (see
     * {@link ProblemObjectScope#unsupportedAddressReason(String)}). Kept apart from {@code objectsNotFound} because
     * the two are different facts: "this member does not exist" versus "no marker can ever carry
     * this address". The same entries travel back machine-readably in {@code structuredContent}.
     *
     * @param md the Markdown builder to append to
     * @param objectsUnsupported the {@code fqn} / {@code reason} entries, may be {@code null}/empty
     */
    static void appendObjectsUnsupportedWarning(StringBuilder md,
        List<Map<String, String>> objectsUnsupported)
    {
        if (objectsUnsupported == null || objectsUnsupported.isEmpty())
        {
            return;
        }
        for (Map<String, String> entry : objectsUnsupported)
        {
            md.append("\n> ⚠️ objectsUnsupported: ") //$NON-NLS-1$
              .append(entry.get("fqn")) //$NON-NLS-1$
              .append(" — ") //$NON-NLS-1$
              .append(entry.get("reason")); //$NON-NLS-1$
        }
    }

    /**
     * Surfaces unresolved markers explicitly instead of silently dropping them, appending the
     * two distinct warning blocks to {@code md} when their counters are positive. They are
     * reported separately so each warning matches reality.
     *
     * @param md the Markdown builder to append to
     * @param unresolvedShown count of markers reported with a placeholder location
     * @param unresolvedFilteredOut count of markers excluded by an active object filter
     */
    static void appendUnresolvedWarnings(StringBuilder md, int[] unresolvedShown,
        int[] unresolvedFilteredOut)
    {
        if (unresolvedShown[0] > 0)
        {
            md.append(WARNING_LINE).append(unresolvedShown[0])
              .append(" marker(s) could not be resolved and are shown with a placeholder location. ") //$NON-NLS-1$
              .append("Run clean_project / revalidate_objects to refresh them."); //$NON-NLS-1$
        }
        if (unresolvedFilteredOut[0] > 0)
        {
            md.append(WARNING_LINE).append(unresolvedFilteredOut[0])
              .append(" marker(s) were excluded from the object filter because their location could not be resolved. ") //$NON-NLS-1$
              .append("Run clean_project / revalidate_objects, or drop the object filter, to include them."); //$NON-NLS-1$
        }
    }
}
