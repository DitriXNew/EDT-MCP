/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressEntry;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway.WorkmateResponse;

/** Renders the canonical Markdown snapshot shared by job starters and polling tools. */
public final class BackgroundJobRenderer
{
    /** Precedes the owning tool's own answer, which ends the report. */
    public static final String RESULT_HEADING = "\n## Result\n\n"; //$NON-NLS-1$

    /** Error-answer key of a polled FAILED job: its owner, status, elapsed time and progress journal. */
    public static final String KEY_JOB = "job"; //$NON-NLS-1$

    private BackgroundJobRenderer()
    {
        // Utility class
    }

    /**
     * What a poll answers: the Markdown snapshot, or for a FAILED job the error its owning tool answers inline
     * ({@link BackgroundJobPolling#failedAnswer}) with the snapshot facts under {@link #KEY_JOB}.
     *
     * @param job point-in-time snapshot
     * @return Markdown report or error result JSON
     */
    public static String pollAnswer(JobSnapshot job)
    {
        if (job.getStatus() != BackgroundJobs.Status.FAILED)
        {
            return render(job);
        }
        List<Map<String, String>> journal = new ArrayList<>();
        for (ProgressEntry entry : job.getProgress())
        {
            Map<String, String> line = new LinkedHashMap<>();
            line.put("at", Instant.ofEpochMilli(entry.getTimestampMs()).toString()); //$NON-NLS-1$
            line.put(McpKeys.MESSAGE, entry.getMessage());
            journal.add(line);
        }
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("owningTool", job.getOwningTool()); //$NON-NLS-1$
        facts.put("status", job.getStatus().value()); //$NON-NLS-1$
        facts.put("elapsed", formatElapsed(job.getElapsedMs())); //$NON-NLS-1$
        facts.put("progress", journal); //$NON-NLS-1$
        return ToolResult.parse(BackgroundJobPolling.failedAnswer(job)).put(KEY_JOB, facts).toJson();
    }

    /**
     * Renders state, ownership, timing, progress, and the terminal result of any background job.
     *
     * @param job point-in-time snapshot
     * @return Markdown report
     */
    public static String render(JobSnapshot job)
    {
        WorkmateResponse workmateResponse = job.getResult() instanceof WorkmateResponse
            ? (WorkmateResponse)job.getResult() : null;
        StringBuilder result = new StringBuilder("# Background job: ") //$NON-NLS-1$
            .append(job.getStatus().value()).append("\n\n"); //$NON-NLS-1$

        Map<String, String> summary = new LinkedHashMap<>();
        summary.put("jobId", job.getId()); //$NON-NLS-1$
        summary.put("owningTool", job.getOwningTool()); //$NON-NLS-1$
        summary.put("status", job.getStatus().value()); //$NON-NLS-1$
        summary.put("elapsed", formatElapsed(job.getElapsedMs())); //$NON-NLS-1$
        summary.put("startedAt", Instant.ofEpochMilli(job.getStartedAtMs()).toString()); //$NON-NLS-1$
        if (job.getCompletedAtMs() > 0)
        {
            summary.put("completedAt", //$NON-NLS-1$
                Instant.ofEpochMilli(job.getCompletedAtMs()).toString());
        }
        if (workmateResponse != null && workmateResponse.getAssistantMessageCount() != null)
        {
            summary.put("assistantMessages", //$NON-NLS-1$
                workmateResponse.getAssistantMessageCount().toString());
        }
        if (job.getStatus() == BackgroundJobs.Status.FAILED && job.getErrorMarker() != null)
        {
            // The same marker the owning tool's own error answer carries.
            summary.put(job.getErrorMarker(), "true"); //$NON-NLS-1$
        }
        result.append(MarkdownUtils.keyValueTable("Field", "Value", summary)); //$NON-NLS-1$ //$NON-NLS-2$

        result.append("\n## Progress\n\n"); //$NON-NLS-1$
        return appendProgress(job, workmateResponse, result);
    }

    private static String appendProgress(JobSnapshot job, WorkmateResponse workmateResponse, StringBuilder result)
    {
        for (ProgressEntry entry : job.getProgress())
        {
            result.append("- `") //$NON-NLS-1$
                .append(Instant.ofEpochMilli(entry.getTimestampMs()).toString())
                .append("` — ") //$NON-NLS-1$
                .append(MarkdownUtils.escapeMarkdown(entry.getMessage()))
                .append('\n');
        }

        if (job.getStatus() == BackgroundJobs.Status.DONE)
        {
            appendResult(result, job.getResult(), workmateResponse);
        }
        else if (job.getStatus() == BackgroundJobs.Status.FAILED)
        {
            result.append("\n## Error\n\n") //$NON-NLS-1$
                .append(job.getErrorMessage());
        }
        else if (job.getStatus() == BackgroundJobs.Status.CANCELLED)
        {
            result.append("\n## Cancellation\n\n").append(cancellationMessage(job)); //$NON-NLS-1$
        }
        return result.toString();
    }

    private static Object cancellationMessage(JobSnapshot job)
    {
        if (job.getResult() != null)
        {
            return job.getResult();
        }
        // Only started validators are published. No result means a late result is discarded,
        // not that the work failed to start.
        if (QueryValidationJobs.TOOL.equals(job.getOwningTool()))
        {
            return "The native EDT validation worker exited after cancellation was requested. " //$NON-NLS-1$
                + "No validation result was retained."; //$NON-NLS-1$
        }
        return "The job was cancelled before its owning tool handed the work over."; //$NON-NLS-1$
    }

    private static void appendResult(StringBuilder target, Object rawResult,
        WorkmateResponse workmateResponse)
    {
        if (workmateResponse != null)
        {
            // Said BEFORE the answer, not after it: whether Workmate declared itself finished
            // changes how the text should be read, and a note under a long answer is missed.
            if (!workmateResponse.isDeclaredFinal())
            {
                target.append("\n> **Completion not confirmed.** ") //$NON-NLS-1$
                    // What was MEASURED, not what was inferred: this plugin sees only the calls
                    // Workmate makes back into it, so "no sign of work" is honest where
                    // "stopped answering" would claim knowledge of Workmate's own internals.
                    .append(workmateResponse.wentQuiet()
                        ? "Workmate showed no sign of work for two minutes - this plugin sees " //$NON-NLS-1$
                            + "only the calls Workmate makes back into it - so the conversation " //$NON-NLS-1$
                            + "was wound up without its end-of-answer marker" //$NON-NLS-1$
                        : "Workmate never sent its end-of-answer marker") //$NON-NLS-1$
                    .append(", so this is the last text it produced rather than an answer " //$NON-NLS-1$
                        + "it called complete. It may be partial: use it only after checking " //$NON-NLS-1$
                        + "what it claims against the project, and ask a narrower question " //$NON-NLS-1$
                        + "rather than repeating this one.\n"); //$NON-NLS-1$
                if (!workmateResponse.isAnswerAccepted())
                {
                    // Stronger than "may be partial": nothing here was ever accepted as an
                    // answer. Saying only "not confirmed" would let a plan be read as a result -
                    // the very behaviour issue #427 reported.
                    target.append("> **Not an answer.** What follows is what Workmate said it " //$NON-NLS-1$
                        + "was GOING to do; it never produced a result. Whatever it announced " //$NON-NLS-1$
                        + "may have been half-done, so inspect the project before asking " //$NON-NLS-1$
                        + "again.\n"); //$NON-NLS-1$
                }
            }
            target.append("\n## Answer\n\n").append(trimToNull(workmateResponse.getText())); //$NON-NLS-1$
            String reasoning = trimToNull(workmateResponse.getReasoning());
            if (reasoning != null)
            {
                target.append("\n\n## Reasoning\n\n").append(reasoning); //$NON-NLS-1$
            }
            return;
        }

        target.append(RESULT_HEADING);
        if (rawResult == null)
        {
            target.append("(no result)"); //$NON-NLS-1$
        }
        else if (rawResult instanceof CharSequence)
        {
            target.append(rawResult);
        }
        else
        {
            target.append("```json\n") //$NON-NLS-1$
                .append(GsonProvider.toJson(rawResult))
                .append("\n```"); //$NON-NLS-1$
        }
    }

    private static String formatElapsed(long elapsedMs)
    {
        if (elapsedMs < 1000L)
        {
            return elapsedMs + " ms"; //$NON-NLS-1$
        }
        long seconds = elapsedMs / 1000L;
        long millis = elapsedMs % 1000L;
        return seconds + "." + String.format("%03d", Long.valueOf(millis)) + " s"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String trimToNull(String value)
    {
        if (value == null)
        {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
