// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.Locale;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.MarkedFailure;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.TimeoutMessages;

/**
 * The job mode of the LanguageTool tools, {@code translate_configuration} and {@code generate_translation_strings}
 * (#1080). Their refusals answer before the job; the LanguageTool call and the derived-data wait after it run as a
 * project job. A call that ends within {@code waitSeconds} answers exactly as the inline tool did; otherwise the
 * answer is the {@code jobId} and {@code get_job_status} delivers the same answer. {@code cancel_job} wins only
 * before LanguageTool is called.
 */
public final class LanguageToolJobs
{
    /** The per-call wait parameter. */
    public static final String WAIT_SECONDS = "waitSeconds"; //$NON-NLS-1$

    /** The default per-call wait, in seconds. */
    public static final int DEFAULT_WAIT_SECONDS = 20;

    /** The largest per-call wait, in seconds. */
    public static final int MAX_WAIT_SECONDS = 45;

    /** The job budget; once LanguageTool is called the job reports its own outcome even past it. */
    static final long BUDGET_MS = TimeUnit.MINUTES.toMillis(30);

    /** The bound of the derived-data wait after a LanguageTool call. */
    public static final long DERIVED_DATA_MS = TimeUnit.MINUTES.toMillis(5);

    private static final String ACCEPTED = "Accepted. cancel_job stops it only before LanguageTool is called."; //$NON-NLS-1$

    private LanguageToolJobs()
    {
    }

    /** The reflective LanguageTool call. */
    @FunctionalInterface
    public interface Call
    {
        /**
         * Calls LanguageTool.
         *
         * @throws Exception what the reflective call throws
         */
        void invoke() throws Exception; // NOSONAR reflection throws unrelated checked exceptions
    }

    /**
     * One job's work.
     *
     * @param tool the owning tool
     * @param action the action, as the inline errors name it (e.g. "Translate configuration")
     * @param projectName the project the job holds
     * @param call the LanguageTool call
     * @param afterCall the bounded wait after a call that returned
     * @param success the answer of a finished job
     */
    public record Work(String tool, String action, String projectName, Call call, Runnable afterCall,
        Supplier<String> success)
    {
    }

    /**
     * @param tool the owning tool
     * @return the tool's admission over the shared registry
     */
    public static BackgroundJobAdmission admission(String tool)
    {
        return BackgroundJobAdmission.shared(tool, ACCEPTED, BUDGET_MS, timeoutMessages(tool));
    }

    /** The tool's admission over a given registry; package-visible for tests. */
    static BackgroundJobAdmission admission(BackgroundJobs jobs, String tool)
    {
        return new BackgroundJobAdmission(jobs, tool, ACCEPTED, BUDGET_MS, timeoutMessages(tool));
    }

    /**
     * Starts the work as a project job and waits up to {@code waitSeconds} for it.
     *
     * @param owner the admission
     * @param waitSeconds the validated per-call wait
     * @param work the work
     * @return the job's answer, or the running Markdown with the {@code jobId}
     */
    public static String run(BackgroundJobAdmission owner, int waitSeconds, Work work)
    {
        BackgroundJobAdmission.Submission submission;
        try
        {
            submission = owner.startProject(work.projectName(), null, progress -> runCommitted(work, progress));
        }
        catch (RejectedExecutionException e)
        {
            return ToolResult.error(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, work.tool(),
                PlatformFailures.describe(e)) + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson(); //$NON-NLS-1$
        }
        String jobId = submission.job().getId();
        if (!submission.admitted())
        {
            return ToolResult.error("Project '" + work.projectName() + "' already has an active project job. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Poll get_job_status with this jobId; no second " + work.tool() + " was started.") //$NON-NLS-1$ //$NON-NLS-2$
                .put(BackgroundJobPolling.KEY_JOB_ID, jobId).toJson();
        }
        return render(work.tool(), owner.await(jobId, waitSeconds));
    }

    /** The job's work: the commit handshake, then the LanguageTool call and what follows it. */
    static Object runCommitted(Work work, ProgressReporter progress) throws MarkedFailure
    {
        if (!progress.tryCommit())
        {
            // Cancelled or expired first: the registry has already answered, and LanguageTool is never called.
            return null;
        }
        boolean returned = false;
        try
        {
            progress.add("Calling LanguageTool."); //$NON-NLS-1$
            work.call().invoke();
            returned = true;
            progress.add("Waiting for derived data."); //$NON-NLS-1$
            work.afterCall().run();
            return work.success().get();
        }
        catch (Exception e)
        {
            String error = CliReflectionErrors.toErrorJson(e, work.action(), "LanguageTool"); //$NON-NLS-1$
            String answer = CliReflectionErrors.withLanguageToolOutcome(error, e, true, returned);
            String marker = returned ? ToolResult.KEY_MUTATION_COMMITTED
                : answer.equals(error) ? null : ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN;
            throw new MarkedFailure(answer, marker);
        }
    }

    /** The answer of a job snapshot; package-visible for tests. */
    static String render(String tool, JobSnapshot latest)
    {
        if (latest == null)
        {
            return ToolResult.errorWithUnknownMutationOutcome(tool + " job is no longer available. " //$NON-NLS-1$
                + McpConstants.OUTCOME_UNKNOWN_NO_TOOL + " Inspect the project before retrying.").toJson(); //$NON-NLS-1$
        }
        switch (latest.getStatus())
        {
        case DONE:
            return String.valueOf(latest.getResult());
        case FAILED:
            // The tool's own error answer, byte for byte as the inline tool gave it; its marker is on the job too.
            String error = latest.getErrorMessage();
            return ToolResult.isErrorPayload(error) ? error : BackgroundJobPolling.failedAnswer(latest);
        case CANCELLED:
            return ToolResult.error(tool + " was cancelled before LanguageTool was called. " //$NON-NLS-1$
                + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).put(BackgroundJobPolling.KEY_JOB_ID, latest.getId())
                .toJson();
        default:
            return FrontMatter.create().put("tool", tool).put("status", "running") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                .put(BackgroundJobPolling.KEY_JOB_ID, latest.getId())
                .wrapContent("Not finished yet. Poll get_job_status with this jobId for the final answer; do not " //$NON-NLS-1$
                    + "repeat the call while it runs. cancel_job stops it only before LanguageTool is called.\n\n" //$NON-NLS-1$
                    + BackgroundJobRenderer.render(latest));
        }
    }

    private static TimeoutMessages timeoutMessages(String tool)
    {
        String budget = BUDGET_MS / 1000L + " s"; //$NON-NLS-1$
        return new TimeoutMessages(
            ToolResult.error(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, tool,
                "the job budget of " + budget + " expired before LanguageTool was called") //$NON-NLS-1$ //$NON-NLS-2$
                + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE).toJson(), //$NON-NLS-1$
            "The job budget of " + budget + " expired after LanguageTool was called; the job reports its outcome " //$NON-NLS-1$ //$NON-NLS-2$
                + "when the call ends. Poll get_job_status; do not repeat the call."); //$NON-NLS-1$
    }
}
