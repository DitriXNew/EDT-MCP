/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.git;

import java.util.List;
import java.util.concurrent.TimeUnit;

import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.git.GitCheckoutSupport.CheckoutOutcome;

/** Waits for EDT model reload and reports any pending projects. */
public final class GitCheckoutNotes
{
    private GitCheckoutNotes()
    {
    }

    /**
     * How long a successful checkout waits for EDT to load the checked-out files into the refreshed projects'
     * models before it answers (#922) - the export barrier's own budget ({@code WriteExportBarrier.DEADLINE_MS}).
     */
    public static final long MODEL_RELOAD_WAIT_SECONDS = 60;

    /**
     * After a successful checkout: waits, bounded by {@link #MODEL_RELOAD_WAIT_SECONDS}, until EDT has loaded the
     * checked-out files into the model of every refreshed project ({@link ProjectStateChecker#awaitModelReload}),
     * and words what is still loading.
     * <p>
     * Issue #922: the checkout returned while Eclipse's automatic refresh was still taking up the rewritten files -
     * EDT registers their import inside that refresh, and imports them after it - so a metadata write sent right
     * after the switch landed in the previous branch's model, answered {@code persisted: true}, and its export wrote
     * that model back over the checked-out file. The write gate now refuses until the import is done; this wait
     * makes the switch itself answer only once the new branch is in the model, or say plainly that it is not yet.
     * Runs outside {@link com.ditrix.edt.mcp.server.utils.BranchBindingLock}.
     *
     * @param outcome the checkout outcome ({@link CheckoutOutcome#refreshedProjects()} names the projects)
     * @return a short note naming the projects still loading, or {@code null} when every project settled
     */
    public static String awaitModelReload(CheckoutOutcome outcome)
    {
        return modelReloadNote(ProjectStateChecker.awaitModelReload(outcome.refreshedProjects(),
            TimeUnit.SECONDS.toMillis(MODEL_RELOAD_WAIT_SECONDS)));
    }

    /**
     * The note for projects whose model had not taken in the checkout when the wait ended.
     *
     * @param stillLoading the names of those projects
     * @return the note, or {@code null} when there are none
     */
    static String modelReloadNote(List<String> stillLoading)
    {
        if (stillLoading == null || stillLoading.isEmpty())
        {
            return null;
        }
        return "EDT had not finished loading the checked-out files into the model of " //$NON-NLS-1$
            + String.join(", ", stillLoading) + " within " + MODEL_RELOAD_WAIT_SECONDS //$NON-NLS-1$ //$NON-NLS-2$
            + " seconds: until it has, reads may still show the previous branch and metadata writes are " //$NON-NLS-1$
            + "refused as 'Project is building'. Retry when list_projects shows the project ready."; //$NON-NLS-1$
    }

    /**
     * Joins two optional notes with a space.
     *
     * @return {@code null} when both are {@code null}
     */
    public static String joinNotes(String first, String second)
    {
        if (first == null)
        {
            return second;
        }
        return second == null ? first : first + " " + second; //$NON-NLS-1$
    }
}
