/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.launch;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.junit.After;
import org.junit.Test;

import com.ditrix.edt.mcp.server.execution.ActiveToolCall;
import com.ditrix.edt.mcp.server.execution.ServerAccess;
import com.ditrix.edt.mcp.server.execution.ServerRuntime;
import com.ditrix.edt.mcp.server.execution.ToolCallResponder;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.Status;

/** Only the call that started a YAXUnit job cancels it when the client cancels; an attached call does not. */
public class YaxunitAttachCancellationTest
{
    private static final long BUDGET_MS = 30_000L;
    private final ThreadLocal<ActiveToolCall> executing = new ThreadLocal<>();
    private Supplier<? extends ServerRuntime> previous;

    /** Puts the host's provider back: the plugin's live server is what every later test reads. */
    @After
    public void uninstall()
    {
        if (previous != null)
        {
            ServerAccess.install(previous);
        }
    }

    private void installServer()
    {
        ServerRuntime server = mock(ServerRuntime.class);
        when(server.getExecutingToolCall()).thenAnswer(invocation -> executing.get());
        previous = ServerAccess.install(() -> server);
    }

    private static ActiveToolCall call(boolean cancelled)
    {
        ActiveToolCall call = new ActiveToolCall(mock(ToolCallResponder.class), RunYaxunitTestsTool.NAME, 1, null);
        if (cancelled)
        {
            call.select(ActiveToolCall.Outcome.CANCELLED, null);
        }
        return call;
    }

    private static String jobId(String markdown)
    {
        String marker = "| jobId | "; //$NON-NLS-1$
        int start = markdown.indexOf(marker);
        assertTrue(markdown, start >= 0);
        int valueStart = start + marker.length();
        return markdown.substring(valueStart, markdown.indexOf(" |", valueStart)).trim(); //$NON-NLS-1$
    }

    @Test
    public void aCancelledAttachedCallLeavesTheOriginalJobRunningAndTheOwnersCancellationStillCancels()
        throws Exception
    {
        installServer();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (BackgroundJobs jobs = new BackgroundJobs(20, 2))
        {
            YaxunitJobSubmission tool = new YaxunitJobSubmission(jobs);
            YaxunitJobSubmission.NamedJobWork blocked = (id, progress) -> {
                entered.countDown();
                release.await();
                return "# Finished report"; //$NON-NLS-1$
            };
            executing.set(call(false));
            String owner = tool.startOrAttachJob("attach-key", 0, blocked); //$NON-NLS-1$
            String id = jobId(owner);
            assertTrue(entered.await(5, TimeUnit.SECONDS));

            executing.set(call(true));
            String attached = tool.startOrAttachJob("attach-key", 1, blocked); //$NON-NLS-1$
            assertEquals("the second call attached to the running job", id, jobId(attached)); //$NON-NLS-1$
            assertEquals("the attached call's cancellation leaves the original job running", Status.RUNNING, //$NON-NLS-1$
                jobs.get(id).getStatus());

            ActiveToolCall ownerCall = call(false);
            executing.set(ownerCall);
            AtomicReference<String> ownJob = new AtomicReference<>();
            tool.startOrAttachJob("owner-key", 25, (jobId, progress) -> { //$NON-NLS-1$
                ownJob.set(jobId);
                // The client cancels the owner's call while it waits inline.
                ownerCall.select(ActiveToolCall.Outcome.CANCELLED, null);
                new CountDownLatch(1).await();
                return "unreachable"; //$NON-NLS-1$
            });
            assertEquals("the owner's cancellation cancels its own job", Status.CANCELLED, //$NON-NLS-1$
                jobs.await(ownJob.get(), BUDGET_MS).getStatus());

            release.countDown();
            assertEquals(Status.DONE, jobs.await(id, BUDGET_MS).getStatus());
        }
        finally
        {
            release.countDown();
            executing.remove();
        }
    }
}
