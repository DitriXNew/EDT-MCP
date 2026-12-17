// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.core.runtime.jobs.Job;
import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The UI-thread hand-off that holds a workspace rule from before the BM transaction (#1352): the rule is taken
 * before the hand-off and bounded, and a job's commit handshake is asked under it. Another holder keeps the rule until
 * the test lets it go, so every wait here ends by the bound alone.
 */
public class WriteHandOffRuleTest
{
    private static final String TOOL = "template_content"; //$NON-NLS-1$

    private static ISchedulingRule selfConflictingRule()
    {
        return new ISchedulingRule()
        {
            @Override
            public boolean contains(ISchedulingRule other)
            {
                return other == this;
            }

            @Override
            public boolean isConflicting(ISchedulingRule other)
            {
                return other == this;
            }

            @Override
            public String toString()
            {
                return "/P/src/Template.txt"; //$NON-NLS-1$
            }
        };
    }

    private static AbstractMetadataWriteTool.WriteRun run(boolean handOff, boolean cancelled)
    {
        return new AbstractMetadataWriteTool.WriteRun(0L, () -> handOff, () -> cancelled, () -> null);
    }

    @Test
    public void aRuleHeldPastTheBoundRefusesAndTheWorkNeverRuns() throws Exception
    {
        ISchedulingRule rule = selfConflictingRule();
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Job holder = Job.create("Test build holding the template", monitor -> { //$NON-NLS-1$
            holding.countDown();
            try
            {
                release.await(30, TimeUnit.SECONDS);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
            return Status.OK_STATUS;
        });
        holder.setRule(rule);
        holder.setSystem(true);
        holder.schedule();
        AtomicBoolean ran = new AtomicBoolean();
        String refusal;
        try
        {
            assertTrue(holding.await(30, TimeUnit.SECONDS));
            // A 1 ms bound: the holder keeps the rule past it, so the wait can end only by the bound.
            refusal = AbstractMetadataWriteTool.handOffUnderRule(TOOL, rule, run(true, false), 1L,
                () -> ran.set(true));
        }
        finally
        {
            release.countDown();
            holder.join(30_000L, new NullProgressMonitor());
        }
        assertFalse("the work that gave up never runs after the rule is released", ran.get()); //$NON-NLS-1$
        JsonObject json = JsonParser.parseString(refusal).getAsJsonObject();
        assertFalse(json.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("workspaceBusy", json.get("reason").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        String message = json.get("error").getAsString(); //$NON-NLS-1$
        assertTrue(message, message.startsWith("EDT did not start template_content: the workspace lock on " //$NON-NLS-1$
            + "/P/src/Template.txt was not free within 1 s; EDT is busy with: Test build holding the template")); //$NON-NLS-1$
        assertTrue(message, message.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
        assertFalse(refusal, refusal.contains(ToolResult.KEY_MUTATION_COMMITTED));
        assertNull(Job.getJobManager().currentRule());
    }

    @Test
    public void theWorkRunsUnderTheRuleWhenItIsFree()
    {
        ISchedulingRule rule = selfConflictingRule();
        AtomicReference<ISchedulingRule> during = new AtomicReference<>();

        assertNull(AbstractMetadataWriteTool.handOffUnderRule(TOOL, rule, run(true, false), 30_000L,
            () -> during.set(Job.getJobManager().currentRule())));

        assertSame(rule, during.get());
        assertNull(Job.getJobManager().currentRule());
    }

    @Test
    public void aJobThatMayNotCommitAnyMoreIsRefusedUnderTheRuleWithoutRunning()
    {
        // The job's tryCommit is asked under the rule, right before the work; a refusal there runs nothing.
        AtomicBoolean ran = new AtomicBoolean();

        String refusal = AbstractMetadataWriteTool.handOffUnderRule(TOOL, selfConflictingRule(), run(false, false),
            30_000L, () -> ran.set(true));

        assertFalse(ran.get());
        assertTrue(refusal, refusal.contains("was cancelled or ran out of its job budget before the write")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
        assertFalse(refusal, refusal.contains("workspaceBusy")); //$NON-NLS-1$
    }

    @Test
    public void aCancelledJobIsNotReportedAsABusyWorkspace()
    {
        AtomicBoolean ran = new AtomicBoolean();

        String refusal = AbstractMetadataWriteTool.handOffUnderRule(TOOL, selfConflictingRule(), run(true, true),
            30_000L, () -> ran.set(true));

        assertFalse(ran.get());
        assertTrue(refusal, refusal.contains("was cancelled or ran out of its job budget before the write")); //$NON-NLS-1$
    }
}
