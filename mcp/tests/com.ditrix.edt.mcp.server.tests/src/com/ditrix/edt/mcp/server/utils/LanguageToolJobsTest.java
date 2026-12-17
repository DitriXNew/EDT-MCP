// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.After;
import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationOutcome;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;

/** The job mode of translate_configuration and generate_translation_strings (#1080). */
public class LanguageToolJobsTest
{
    private static final String TOOL = "translate_configuration"; //$NON-NLS-1$
    private static final String ANSWER = "---\ntool: translate_configuration\nstatus: success\n---\nDone."; //$NON-NLS-1$
    private static final Pattern JOB_ID = Pattern.compile("jobId: \"?([0-9a-f-]{36})"); //$NON-NLS-1$

    private final List<BackgroundJobs> registries = new ArrayList<>();

    @After
    public void closeRegistries()
    {
        registries.forEach(BackgroundJobs::close);
    }

    private BackgroundJobs jobs(int workers)
    {
        BackgroundJobs jobs = new BackgroundJobs(10, workers);
        registries.add(jobs);
        return jobs;
    }

    private static LanguageToolJobs.Work work(String project, LanguageToolJobs.Call call, Runnable afterCall)
    {
        return work(project, call, () -> {
            afterCall.run();
            return BuildUtils.DerivedDataState.COMPUTED;
        });
    }

    private static LanguageToolJobs.Work work(String project, LanguageToolJobs.Call call,
        java.util.function.Supplier<BuildUtils.DerivedDataState> afterCall)
    {
        return new LanguageToolJobs.Work(TOOL, "Translate configuration", project, call, afterCall, //$NON-NLS-1$
            () -> ANSWER);
    }

    private static String jobId(String pending)
    {
        Matcher id = JOB_ID.matcher(pending);
        assertTrue(pending, id.find());
        return id.group(1);
    }

    private static void await(CountDownLatch latch)
    {
        try
        {
            assertTrue(latch.await(30, TimeUnit.SECONDS));
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    @Test
    public void aRunThatEndsInTimeAnswersExactlyTheToolsAnswer()
    {
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger waits = new AtomicInteger();
        BackgroundJobAdmission admission = LanguageToolJobs.admission(jobs(2), TOOL);

        String answer = LanguageToolJobs.run(admission, 30, work("A", calls::incrementAndGet, //$NON-NLS-1$
            waits::incrementAndGet));

        assertEquals(ANSWER, answer);
        assertEquals(1, calls.get());
        assertEquals(1, waits.get());
    }

    @Test
    public void aLongRunAnswersTheJobIdAndGetJobStatusDeliversTheFullAnswer()
    {
        BackgroundJobs jobs = jobs(2);
        CountDownLatch finish = new CountDownLatch(1);
        BackgroundJobAdmission admission = LanguageToolJobs.admission(jobs, TOOL);

        String pending = LanguageToolJobs.run(admission, 0, work("B", () -> await(finish), () -> { })); //$NON-NLS-1$

        assertTrue(pending, pending.contains("status: running")); //$NON-NLS-1$
        assertTrue(pending, pending.contains("do not repeat the call")); //$NON-NLS-1$
        String id = jobId(pending);
        // A second call on the same project is not admitted while the first runs.
        String second = LanguageToolJobs.run(admission, 0, work("B", () -> { }, () -> { })); //$NON-NLS-1$
        assertTrue(second, ToolResult.isErrorPayload(second));
        assertTrue(second, second.contains(id));
        finish.countDown();
        JobSnapshot done = BackgroundJobPolling.await(jobs, id, 30);
        assertEquals(BackgroundJobs.Status.DONE, done.getStatus());
        assertEquals(ANSWER, done.getResult());
        assertTrue(BackgroundJobRenderer.render(done).endsWith(ANSWER));
        assertEquals(ANSWER, LanguageToolJobs.render(TOOL, done));
    }

    @Test
    public void aFailedCallKeepsItsOutcomeMarkerInTheJobAndInTheAnswer()
    {
        BackgroundJobs jobs = jobs(2);
        BackgroundJobAdmission admission = LanguageToolJobs.admission(jobs, TOOL);

        // The call into LanguageTool failed: its outcome is unknown.
        String unknown = LanguageToolJobs.run(admission, 30, work("C", () -> { //$NON-NLS-1$
            throw new InvocationTargetException(new IllegalStateException("storage locked")); //$NON-NLS-1$
        }, () -> { }));
        assertTrue(unknown, ToolResult.isErrorPayload(unknown));
        assertTrue(unknown, unknown.contains("\"" + ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN + "\":true")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(unknown, unknown.contains("Translate configuration")); //$NON-NLS-1$

        // LanguageTool returned and a later step failed: its changes are in.
        CountDownLatch finish = new CountDownLatch(1);
        String pending = LanguageToolJobs.run(admission, 0, work("D", () -> await(finish), () -> { //$NON-NLS-1$
            throw new IllegalStateException("derived data"); //$NON-NLS-1$
        }));
        String id = jobId(pending);
        finish.countDown();
        JobSnapshot failed = BackgroundJobPolling.await(jobs, id, 30);
        assertEquals(BackgroundJobs.Status.FAILED, failed.getStatus());
        assertEquals(ToolResult.KEY_MUTATION_COMMITTED, failed.getErrorMarker());
        String answer = LanguageToolJobs.render(TOOL, failed);
        assertTrue(answer, answer.contains("\"" + ToolResult.KEY_MUTATION_COMMITTED + "\":true")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(BackgroundJobRenderer.render(failed),
            BackgroundJobRenderer.render(failed).contains("| " + ToolResult.KEY_MUTATION_COMMITTED + " | true |")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void cancelJobBeforeLanguageToolIsCalledRunsNothing()
    {
        BackgroundJobs jobs = jobs(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch filled = new CountDownLatch(1);
        jobs.start("pool_filler", 120_000L, "filler", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
            filled.countDown();
            await(release);
            return null;
        });
        await(filled);
        AtomicInteger calls = new AtomicInteger();
        BackgroundJobAdmission admission = LanguageToolJobs.admission(jobs, TOOL);

        String id = jobId(LanguageToolJobs.run(admission, 0, work("E", calls::incrementAndGet, () -> { }))); //$NON-NLS-1$
        assertEquals(CancellationOutcome.CANCELLED, jobs.cancel(id).getOutcome());
        release.countDown();

        JobSnapshot cancelled = BackgroundJobPolling.await(jobs, id, 30);
        assertEquals(BackgroundJobs.Status.CANCELLED, cancelled.getStatus());
        String answer = LanguageToolJobs.render(TOOL, cancelled);
        assertTrue(answer, answer.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
        // The single worker runs in order: once a later job has run, the cancelled one never will.
        String probe = jobs.start("probe", 120_000L, "probe", progress -> "ran").getId(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("ran", BackgroundJobPolling.await(jobs, probe, 30).getResult()); //$NON-NLS-1$
        assertEquals(0, calls.get());
    }

    @Test
    public void cancelJobAfterLanguageToolIsCalledIsRefusedAndTheOutcomeLands()
    {
        BackgroundJobs jobs = jobs(2);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        BackgroundJobAdmission admission = LanguageToolJobs.admission(jobs, TOOL);

        String id = jobId(LanguageToolJobs.run(admission, 0, work("F", () -> { //$NON-NLS-1$
            entered.countDown();
            await(finish);
        }, () -> { })));
        await(entered);
        assertEquals(CancellationOutcome.ALREADY_COMMITTED, jobs.cancel(id).getOutcome());
        finish.countDown();

        JobSnapshot done = BackgroundJobPolling.await(jobs, id, 30);
        assertEquals(BackgroundJobs.Status.DONE, done.getStatus());
        assertEquals(ANSWER, done.getResult());
    }

    @Test
    public void aVanishedJobIsAnUnknownOutcome()
    {
        String answer = LanguageToolJobs.render(TOOL, null);
        assertTrue(answer, answer.contains(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN));
        assertFalse(answer, answer.contains(McpConstants.NOTHING_RAN));
    }

    @Test
    public void derivedDataThatDidNotSettleIsNotASuccess() throws Exception
    {
        for (BuildUtils.DerivedDataState state : new BuildUtils.DerivedDataState[] {
            BuildUtils.DerivedDataState.PENDING, BuildUtils.DerivedDataState.UNOBSERVABLE })
        {
            try
            {
                LanguageToolJobs.runCommitted(work("P", () -> { }, () -> state), new BackgroundJobs.ProgressReporter() //$NON-NLS-1$
                {
                    @Override
                    public void add(String message)
                    {
                        // not needed
                    }
                });
                org.junit.Assert.fail("not a success: " + state); //$NON-NLS-1$
            }
            catch (BackgroundJobs.MarkedFailure failure)
            {
                String answer = failure.getMessage();
                org.junit.Assert.assertTrue(answer, answer.contains("\"mutationCommitted\":true")); //$NON-NLS-1$
                org.junit.Assert.assertTrue(answer, answer.contains("do not repeat the call")); //$NON-NLS-1$
                org.junit.Assert.assertFalse(answer, answer.contains("Nothing ran")); //$NON-NLS-1$
            }
        }
    }
}
