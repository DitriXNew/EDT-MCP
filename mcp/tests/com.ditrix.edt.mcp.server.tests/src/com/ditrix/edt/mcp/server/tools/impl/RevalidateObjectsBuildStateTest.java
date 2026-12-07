// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameters;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.BuildUtils;
import com.ditrix.edt.mcp.server.utils.ProjectBuildWatchScript;
import com.ditrix.edt.mcp.server.utils.ProjectBuildWatchScript.Event;
import com.google.gson.JsonParser;

/** Exhaustive event words through length three cross Job identity, exit boundary and tool mode. */
@RunWith(Parameterized.class)
public class RevalidateObjectsBuildStateTest
{
    public enum Exit
    {
        NO_ENTRY, BEFORE_ERROR, BEFORE_DEADLINE, BEFORE_INTERRUPT,
        CONFIRMED_DEADLINE, CONFIRMED_INTERRUPT, CONFIRMED_CANCEL,
        AFTER_ERROR, AFTER_DEADLINE, AFTER_INTERRUPT, COMPLETE
    }

    @Parameters(name = "{index}: {0}, sameJob={1}, {2}, targeted={3}") //$NON-NLS-1$
    public static List<Object[]> cases()
    {
        List<List<Event>> words = new ArrayList<>();
        words.add(List.of());
        int start = 0;
        for (int length = 1; length <= 3; length++)
        {
            int end = words.size();
            for (int i = start; i < end; i++)
            {
                for (Event event : Event.values())
                {
                    List<Event> word = new ArrayList<>(words.get(i));
                    word.add(event);
                    words.add(List.copyOf(word));
                }
            }
            start = end;
        }
        List<Object[]> cases = new ArrayList<>();
        for (List<Event> word : words)
        {
            for (boolean sameJob : new boolean[] {false, true})
            {
                for (Exit exit : Exit.values())
                {
                    for (boolean targeted : new boolean[] {false, true})
                    {
                        cases.add(new Object[] {word, sameJob, exit, targeted});
                    }
                }
            }
        }
        return cases;
    }

    private final List<Event> word;
    private final boolean sameJob;
    private final Exit exit;
    private final boolean targeted;

    public RevalidateObjectsBuildStateTest(List<Event> word, boolean sameJob, Exit exit, boolean targeted)
    {
        this.word = word;
        this.sameJob = sameJob;
        this.exit = exit;
        this.targeted = targeted;
    }

    @Test
    public void resultFollowsLatestTargetEventAndObservedSettlement() throws Exception
    {
        AtomicLong budget = new AtomicLong(1000);
        try (ScriptedSupport f = new ScriptedSupport(budget))
        {
            String result = RevalidateObjectsJobTest.run(f,
                targeted ? List.of("Catalog.Products") : List.of(), new ProgressReporter() //$NON-NLS-1$
                {
                    @Override public void add(String message) { }
                    @Override public boolean tryCommit() { return true; }
                    @Override public boolean isCancellationRequested() { return false; }
                    @Override public long remainingMillis() { return budget.get(); }
                });
            boolean failed = false;
            for (Event event : word)
            {
                if (event == Event.TARGET_FAILED) { failed = true; }
                if (event == Event.TARGET_SUCCEEDED) { failed = false; }
            }
            if (exit == Exit.NO_ENTRY)
            {
                assertTrue(result, result.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
                assertEquals(0, f.delivered);
                assertFalse(result, result.contains("mutationOutcomeUnknown")); //$NON-NLS-1$
                assertFalse(result, result.contains("projectBuildFailed")); //$NON-NLS-1$
                return;
            }
            assertEquals(word.size(), f.delivered);
            assertEquals(failed, f.script.watch.snapshot().failed());
            boolean unsettled = exit == Exit.BEFORE_ERROR || exit == Exit.BEFORE_DEADLINE
                || exit == Exit.BEFORE_INTERRUPT;
            if (!unsettled && !failed)
            {
                assertTrue(result, result.contains("status: success")); //$NON-NLS-1$
            }
            else
            {
                assertTrue(result, ToolResult.isErrorPayload(result));
                var error = JsonParser.parseString(result).getAsJsonObject();
                assertFalse(result, error.get("success").getAsBoolean()); //$NON-NLS-1$
                assertEquals(result, unsettled, error.has("mutationOutcomeUnknown")); //$NON-NLS-1$
                assertEquals(result, failed, error.has("projectBuildFailed")); //$NON-NLS-1$
                assertEquals("DRAINED", error.get("buildWait").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
                assertEquals("VALIDATED", error.get("validation").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            }
            if (exit == Exit.BEFORE_INTERRUPT || exit == Exit.CONFIRMED_INTERRUPT || exit == Exit.AFTER_INTERRUPT)
            {
                assertTrue(Thread.currentThread().isInterrupted());
            }
        }
        finally
        {
            Thread.interrupted();
        }
    }

    private final class ScriptedSupport extends RevalidateObjectsJobTest.Fixture
    {
        private final AtomicLong budget;
        private ProjectBuildWatchScript script;
        private int delivered;
        private int passSnapshots;
        private boolean finalPass;
        private IProgressMonitor monitor;

        ScriptedSupport(AtomicLong budget) throws Exception
        {
            this.budget = budget;
            doAnswer(inv -> { monitor = inv.getArgument(1); return null; })
                .when(project).refreshLocal(anyInt(), any());
        }

        @Override
        BoundedJob.Result runBounded(String name, long timeoutMs, BoundedJob.IBoundedWork work,
            Runnable beforeCancellation, Runnable completion)
        {
            if (exit != Exit.NO_ENTRY)
            {
                try { work.run(null); }
                catch (Exception e) { throw new AssertionError(e); }
            }
            if (exit == Exit.AFTER_ERROR) { throw new IllegalStateException("late failure"); } //$NON-NLS-1$
            if (exit == Exit.AFTER_DEADLINE) { budget.set(0); beforeCancellation.run(); }
            if (exit == Exit.AFTER_INTERRUPT) { Thread.currentThread().interrupt(); beforeCancellation.run(); }
            try
            {
                var constructor = BoundedJob.Result.class.getDeclaredConstructor(
                    BoundedJob.Outcome.class, long.class, Throwable.class);
                constructor.setAccessible(true);
                return constructor.newInstance(BoundedJob.Outcome.COMPLETED, 0L, null);
            }
            catch (ReflectiveOperationException e) { throw new AssertionError(e); }
        }

        @Override
        BuildUtils.BuildWatch watchBuild(IProject project)
        {
            script = new ProjectBuildWatchScript(project);
            return new BuildUtils.BuildWatch()
            {
                @Override public Snapshot snapshot()
                {
                    Snapshot observed = script.watch.snapshot();
                    if (finalPass && ++passSnapshots == 3)
                    {
                        if (exit == Exit.CONFIRMED_DEADLINE) { budget.set(0); }
                        if (exit == Exit.CONFIRMED_INTERRUPT) { Thread.currentThread().interrupt(); }
                        if (exit == Exit.CONFIRMED_CANCEL) { monitor.setCanceled(true); }
                    }
                    return observed;
                }
                @Override public void close() { script.watch.close(); }
            };
        }

        @Override
        BuildUtils.BuildWait awaitBuild(IProject project, long timeoutMs)
        {
            passSnapshots = 0;
            finalPass = delivered == word.size();
            if (!finalPass)
            {
                Event event = word.get(delivered++);
                script.complete(event, sameJob);
                return event == Event.TARGET_FAILED ? BuildUtils.BuildWait.FAILED : BuildUtils.BuildWait.DRAINED;
            }
            return BuildUtils.BuildWait.DRAINED;
        }

        @Override
        BuildUtils.Validation validation(IProject project) { return BuildUtils.Validation.VALIDATED; }

        @Override
        boolean buildPending()
        {
            if (!finalPass) { return true; }
            if (exit == Exit.BEFORE_ERROR) { throw new IllegalStateException("queue failed"); } //$NON-NLS-1$
            if (exit == Exit.BEFORE_DEADLINE) { budget.set(0); }
            if (exit == Exit.BEFORE_INTERRUPT)
            {
                Thread.currentThread().interrupt();
                throw new IllegalStateException();
            }
            return false;
        }
    }
}
