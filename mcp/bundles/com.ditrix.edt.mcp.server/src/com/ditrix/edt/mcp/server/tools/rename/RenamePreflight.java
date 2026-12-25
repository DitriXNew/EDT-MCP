/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.utils.BslIndexBuild;
import com.ditrix.edt.mcp.server.utils.BuildUtils;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ProjectLifecycle;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.SkippedChecks;

/** Waits for a stable project and reports build state. */
public final class RenamePreflight
{
    private static final String NOTHING_RENAMED = "Nothing was renamed."; //$NON-NLS-1$

    private RenamePreflight()
    {
    }

    /** Derived-data settle seam, used inside the preview and the confirm jobs. */
    @FunctionalInterface
    public interface CascadeSettler
    {
        String settle(String projectName, long timeoutMs);
    }

    /** Bounded update of the BSL index; the seam {@link #indexedThenSettled} composes. */
    @FunctionalInterface
    public interface BuildWaiter
    {
        BuildUtils.BuildWait await(long timeoutMs);
    }

    /**
     * The settle the production tool runs before every preview and confirm: the BSL index first, then the
     * derived-data and BM-model settle.
     */
    public static CascadeSettler productionSettler()
    {
        return lifecycleFirst(projectName -> ProjectLifecycle.writeRefusalOrNull(projectName, RenameOptions.NAME),
            indexedThenSettled(BslIndexBuild::bringUpToDate,
                (projectName, timeoutMs) -> ProjectStateChecker.settleBeforeCascadeOrError(projectName,
                    timeoutMs, RenameOptions.NAME, NOTHING_RENAMED)));
    }

    /**
     * Puts the lifecycle pre-gate (#1106) in front of a settle: a project EDT is known to be restarting or
     * starting is refused at once, without the build wait and the cascade settle that would otherwise spend
     * the whole pre-flight budget on it.
     *
     * @param lifecycle the refusal for a project, or {@code null} to go on
     * @param next the settle to run otherwise
     * @return the composed settler
     */
    public static CascadeSettler lifecycleFirst(java.util.function.UnaryOperator<String> lifecycle, CascadeSettler next)
    {
        return (projectName, timeoutMs) -> {
            String refusal = lifecycle.apply(projectName);
            return refusal != null ? refusal : next.settle(projectName, timeoutMs);
        };
    }

    /**
     * Composes the pre-flight of a rename: bring the BSL index up to date, then run {@code cascade}, which waits
     * for the checks that complete the index, with what is left of the SAME budget.
     * <p>
     * EDT's rename reads the callers from that index. A module written just before the rename (#935), or rewritten
     * by an earlier rename whose build Eclipse skipped (#1617), would keep the old name while the rename answers
     * {@code executed}. When the index cannot be brought up to date the rename is refused.
     *
     * @param build brings the index up to date
     * @param cascade the derived-data / BM-model settle run after it
     * @return the composed settler
     */
    public static CascadeSettler indexedThenSettled(BuildWaiter build, CascadeSettler cascade)
    {
        return (projectName, timeoutMs) -> BslIndexBuild.beforeCascade(timeoutMs, build::await,
            left -> cascade.settle(projectName, left), "the rename", NOTHING_RENAMED); //$NON-NLS-1$
    }

    /**
     * Appends a note to a rename's Markdown result when EDT skips its checks: the index then never gets the
     * references only a check adds, and no wait can bring them. A JSON error payload is left as it is.
     *
     * @param result the rename's result
     * @param skippedChecks reads where EDT skips its checks
     * @return the result, with the note when checks are skipped
     */
    public static String withSkippedChecksNote(String result, Supplier<SkippedChecks> skippedChecks)
    {
        if (result == null || result.startsWith("{")) //$NON-NLS-1$
        {
            return result;
        }
        String note = skippedChecks.get().referencesNote();
        return note.isEmpty() ? result : result + "\n\n> **Note:** " + note + "\n"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Where EDT skips its checks among the project and the extensions that take part in its renames. */
    static SkippedChecks skippedChecks(String projectName)
    {
        IProject project = ProjectContext.of(projectName).project();
        List<IProject> scope = new ArrayList<>(ProjectStateChecker.cascadeParticipants(project));
        scope.add(project);
        return SkippedChecks.in(scope);
    }
}
