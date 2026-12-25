/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.MetadataCascadeBudget;
import com.ditrix.edt.mcp.server.utils.ProjectMarkerDiff;

/** Collects post-confirmation handler and marker reports within one budget. */
public final class RenameReports
{
    public RenameReports(HandlerNote handlerNote)
    {
        this.handlerNote = handlerNote;
    }

    /** Names the handlers of a renamed form element that still carry the old name; empty for none. */
    final HandlerNote handlerNote;

    /** Seam for the "Handlers named after the old name" section. */
    @FunctionalInterface
    public interface HandlerNote
    {
        String of(String projectName, String objectFqn, String newName);
    }

    /** The rename an answer reports on: its project, the renamed object and the new name. */
    public record RenamedObject(String projectName, String objectFqn, String newName)
    {
    }

    /** What an executed rename's Markdown starts with. */
    static final String EXECUTED_PREFIX = "---\naction: executed\n"; //$NON-NLS-1$

    /**
     * Appends what follows a rename that APPLIED: the handlers of a renamed form element that still carry the old
     * name, and the markers the rename added. After the bounded rename returned, so the waiting spends none of its
     * timeout; any failure of the report leaves the rename's answer as it is.
     */
    public String appendConfirmReports(String result, String projectName, String objectFqn, String newName,
        boolean awaitMarkers, boolean uiThread, ProjectMarkerDiff.Observation markers)
    {
        return appendConfirmReports(result, new RenamedObject(projectName, objectFqn, newName), awaitMarkers, uiThread,
            markers, MetadataCascadeBudget.RENAME_REPORT_WAIT_MS);
    }

    /**
     * {@link #appendConfirmReports(String, String, String, String, boolean, boolean, ProjectMarkerDiff.Observation)}
     * with the time everything after the rename may add. ONE deadline for the steps together: the handler note
     * runs first and the marker report gets only what it left, so a stalled handler lookup cannot be followed by
     * a second full wait.
     *
     * @param renamed the rename the answer reports on
     * @param budgetMs the time the handler note and the marker report may add together
     */
    public String appendConfirmReports(String result, RenamedObject renamed, boolean awaitMarkers, boolean uiThread,
        ProjectMarkerDiff.Observation markers, long budgetMs)
    {
        if (result == null || !result.startsWith(EXECUTED_PREFIX))
        {
            return result;
        }
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMs);
        String answer = result;
        try
        {
            // awaitMarkers=false promises an immediate answer: no handler lookup either.
            String note = awaitMarkers ? boundedHandlerNote(renamed.projectName(), renamed.objectFqn(),
                renamed.newName(), uiThread, remainingMillis(deadlineNanos)) : null;
            answer = withNote(answer, note);
        }
        catch (RuntimeException e)
        {
            Log.warning("Could not list the handlers of the renamed form element: " + e); //$NON-NLS-1$
        }
        try
        {
            ProjectMarkerDiff.Report report = markerReport(renamed.projectName(), awaitMarkers, uiThread, markers,
                deadlineNanos, budgetMs);
            answer = RenameLeftovers.flag(withMarkerReport(answer, report), renamed, report);
        }
        catch (RuntimeException e)
        {
            Log.warning("Could not build the marker report of the rename: " + e); //$NON-NLS-1$
        }
        return answer;
    }

    /** The answer with {@code note} as its last paragraph; unchanged without one. */
    static String withNote(String answer, String note)
    {
        return note == null || note.isEmpty() ? answer
            : answer.stripTrailing() + "\n\n" + note + "\n"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static ProjectMarkerDiff.Report markerReport(String projectName, boolean awaitMarkers, boolean uiThread,
        ProjectMarkerDiff.Observation markers, long deadlineNanos, long budgetMs)
    {
        if (!awaitMarkers)
        {
            return ProjectMarkerDiff.Report.skipped(projectName);
        }
        else if (uiThread)
        {
            return ProjectMarkerDiff.Report.uiThread(projectName);
        }
        else
        {
            // What the handler note left of the shared deadline; the sentence still names the whole budget.
            return markers.report(remainingMillis(deadlineNanos), budgetMs);
        }
    }

    /** Milliseconds left before a {@code nanoTime} deadline, never below zero. */
    private static long remainingMillis(long deadlineNanos)
    {
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
    }

    /**
     * The handler note under a deadline. Skipped on the SWT thread (the lookup opens a model read there);
     * on a worker it runs as a bounded job, so a stalled read cannot hold back an already completed rename.
     * Not started when less than a useful slice ({@link ProjectMarkerDiff#MIN_USEFUL_WAIT_MS}) is left of the budget.
     *
     * @return the note, or {@code null} when it was skipped, did not finish in time or failed
     */
    public String boundedHandlerNote(String projectName, String objectFqn, String newName, boolean uiThread,
        long budgetMs)
    {
        if (uiThread)
        {
            return null;
        }
        if (budgetMs < ProjectMarkerDiff.MIN_USEFUL_WAIT_MS)
        {
            Log.warning("The handler note of the rename was not started: under a second left for it; " //$NON-NLS-1$
                + "the rename is reported without it"); //$NON-NLS-1$
            return null;
        }
        AtomicReference<String> note = new AtomicReference<>();
        BoundedJob.Result result = BoundedJob.run(RenameOptions.NAME + ": handler note " + objectFqn, //$NON-NLS-1$
            budgetMs, monitor -> note.set(handlerNote.of(projectName, objectFqn, newName)));
        if (result.getOutcome() != BoundedJob.Outcome.COMPLETED || result.getFailure() != null)
        {
            Log.warning("The handler note of the rename did not complete (" + result.getOutcome() //$NON-NLS-1$
                + (result.getFailure() != null ? ": " + result.getFailure() : "") + "); the rename is reported without it"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            return null;
        }
        return note.get();
    }

    /**
     * Adds the marker facts to an executed rename's answer: the frontmatter keys before its closing fence and the
     * {@code ## Validation} section at the end. Anything that is not an executed report (a JSON error, a payload
     * whose frontmatter is not recognised) gets only the section, or nothing.
     *
     * @param result the rename's answer
     * @param report the marker report
     * @return the answer with the report
     */
    public static String withMarkerReport(String result, ProjectMarkerDiff.Report report)
    {
        if (result == null || !result.startsWith(EXECUTED_PREFIX))
        {
            return result;
        }
        String body = "\n\n## Validation\n\n" + ProjectMarkerDiff.markdown(report) + "\n"; //$NON-NLS-1$ //$NON-NLS-2$
        int close = result.indexOf("\n---\n", 3); //$NON-NLS-1$
        if (close < 0)
        {
            return result.stripTrailing() + body;
        }
        String front = result.substring(0, close + 1);
        String rest = result.substring(close + 1);
        return front + ProjectMarkerDiff.frontMatterLines(report) + rest.stripTrailing() + body;
    }
}
