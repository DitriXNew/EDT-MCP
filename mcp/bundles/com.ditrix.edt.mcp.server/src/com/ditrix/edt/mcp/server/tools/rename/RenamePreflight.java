/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.concurrent.TimeUnit;

import com.ditrix.edt.mcp.server.utils.BuildUtils;
import com.ditrix.edt.mcp.server.utils.ProjectLifecycle;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;

/** Waits for a stable project and reports build state. */
public final class RenamePreflight
{
    private RenamePreflight()
    {
    }

    /** Derived-data settle seam, used inside a preview job and synchronously for confirm. */
    @FunctionalInterface
    public interface CascadeSettler
    {
        String settle(String projectName, long timeoutMs);
    }

    /** Bounded wait for the workspace build; the seam {@link #indexedThenSettled} composes. */
    @FunctionalInterface
    public interface BuildWaiter
    {
        BuildUtils.BuildWait await(long timeoutMs);
    }

    /**
     * The settle the production tool runs before every preview and confirm: the workspace build
     * first, then the derived-data and BM-model settle. Package-visible so a test can prove the
     * production wiring waits for a pending build.
     */
    public static CascadeSettler productionSettler()
    {
        return lifecycleFirst(projectName -> ProjectLifecycle.writeRefusalOrNull(projectName, RenameOptions.NAME),
            indexedThenSettled(BuildUtils::awaitWorkspaceBuild,
                (projectName, timeoutMs) -> ProjectStateChecker.settleBeforeCascadeOrError(projectName,
                    timeoutMs, RenameOptions.NAME, "Nothing was renamed."))); //$NON-NLS-1$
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
    public static CascadeSettler lifecycleFirst(java.util.function.Function<String, String> lifecycle, CascadeSettler next)
    {
        return (projectName, timeoutMs) -> {
            String refusal = lifecycle.apply(projectName);
            return refusal != null ? refusal : next.settle(projectName, timeoutMs);
        };
    }

    /**
     * Composes the pre-flight of a rename (#935): wait for the workspace build, then run
     * {@code cascade} with what is left of the SAME budget.
     * <p>
     * The build comes first because it is what makes a just-written module visible to the rename at
     * all: {@code write_module_source} answers once the file is written, the workspace build that
     * indexes it starts up to a second later, and the reference finder of EDT's rename reads that
     * index. Without this wait a rename issued right after the write collected its change points
     * from the index of the OLD module text and answered {@code executed} with the new reference
     * still naming the old element. The derived-data settle cannot see that window: the pipeline is
     * idle until the build has run, so it is asked only afterwards. A build that is still pending,
     * cannot start, or ended canceled or failed refuses the rename - running it could leave
     * references behind.
     *
     * @param build the bounded build wait
     * @param cascade the derived-data / BM-model settle run after it
     * @return the composed settler
     */
    public static CascadeSettler indexedThenSettled(BuildWaiter build, CascadeSettler cascade)
    {
        return (projectName, timeoutMs) -> {
            long start = System.nanoTime();
            BuildUtils.BuildWait outcome = build.await(timeoutMs);
            if (outcome != BuildUtils.BuildWait.DRAINED)
            {
                return buildRefusal(outcome, timeoutMs);
            }
            long spent = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            return cascade.settle(projectName, Math.max(0L, timeoutMs - spent));
        };
    }

    /** The retryable refusal for a workspace build that did not leave the BSL index current. */
    public static String buildRefusal(BuildUtils.BuildWait outcome, long timeoutMs)
    {
        String why;
        String advice = "Please wait and retry."; //$NON-NLS-1$
        switch (outcome)
        {
        case SUSPENDED:
            why = "is pending, but EDT's job manager is suspended (EDT is still starting), so it " //$NON-NLS-1$
                + "cannot run"; //$NON-NLS-1$
            break;
        case FAILED:
            why = "ended canceled or with an error"; //$NON-NLS-1$
            advice = "Build the project (Project > Build Project, or clean_project), then retry."; //$NON-NLS-1$
            break;
        case INTERRUPTED:
            why = "could not be waited for: the call was interrupted"; //$NON-NLS-1$
            break;
        default:
            why = "did not finish within " + (timeoutMs / 1000) + "s"; //$NON-NLS-1$ //$NON-NLS-2$
            break;
        }
        return "Project is building: the workspace build that indexes the BSL modules " + why //$NON-NLS-1$
            + ", so references written since the last build (for example by write_module_source) " //$NON-NLS-1$
            + "would be missed by the rename. Nothing was renamed. " + advice; //$NON-NLS-1$
    }

    /**
     * Appends the automatic-build note to a rename's Markdown result (#935). With Eclipse's
     * "Build Automatically" off, a module write schedules no build, so the rename reads the index
     * of the user's LAST build: nothing pending can be waited for, and refusing would refuse every
     * rename of a user who builds by hand, whether or not anything changed since. EDT's own rename
     * reads the same index. The honest answer is to say so. A JSON error payload is left as it is.
     *
     * @param result the rename's result
     * @param autoBuilding whether the workspace builds automatically
     * @return the result, with the note when automatic building is off
     */
    public static String withAutoBuildNote(String result, boolean autoBuilding)
    {
        if (autoBuilding || result == null || result.startsWith("{")) //$NON-NLS-1$
        {
            return result;
        }
        return result + "\n\n> **Note:** automatic building is off in this workspace, so the rename " //$NON-NLS-1$
            + "searched the BSL index of the last build. A reference written since then (for example by " //$NON-NLS-1$
            + "write_module_source) may be missing from the change points. Build the project and check " //$NON-NLS-1$
            + "the modules you changed.\n"; //$NON-NLS-1$
    }
}
