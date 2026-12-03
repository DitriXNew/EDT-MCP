// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static com.ditrix.edt.mcp.server.utils.CloneCallEvidenceTest.*;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRunnable;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameters;

import com._1c.g5.v8.derived.IDerivedDataManager;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.core.event.BmEvent;
import com._1c.g5.v8.bm.integration.IBmGlobalEditingContext;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com._1c.g5.v8.bm.integration.event.IBmSyncEventListener;
import com.ditrix.edt.mcp.server.tools.base.WriteScope;
import com.ditrix.edt.mcp.server.tools.impl.CloneMetadataObjectTool;
import com.ditrix.edt.mcp.server.tools.impl.CloneMetadataSetTool;
import com.google.gson.JsonObject;

/** Real clone completion, BM helper and workspace wrapper, with only platform edges controlled. */
@RunWith(Parameterized.class)
public class CloneBoundedExitTest
{
    enum Boundary { BEFORE_ENTRY, IN_TRANSACTION, COMMIT_BEFORE_RETURN, BEFORE_ON_COMMITTED, AFTER_PUBLICATION }

    @Parameters(name = "set={0}, {1}, {2}")
    public static Collection<Object[]> cases()
    {
        List<Object[]> cases = new ArrayList<>();
        for (boolean set : List.of(false, true))
            for (Boundary boundary : Boundary.values())
                for (BoundedJob.Outcome outcome : List.of(BoundedJob.Outcome.TIMED_OUT, BoundedJob.Outcome.INTERRUPTED))
                    cases.add(new Object[] {set, boundary, outcome});
        return cases;
    }

    private final boolean set;
    private final Boundary boundary;
    private final BoundedJob.Outcome outcome;
    private final CountDownLatch reached = new CountDownLatch(1);
    private final CountDownLatch resume = new CountDownLatch(1);
    private final AtomicInteger copies = new AtomicInteger();
    private final AtomicReference<Throwable> failure = new AtomicReference<>();
    private final WriteScope scope = new WriteScope();
    private static final Map<String, String> PARAMS = Map.of("projectName", "Source", "confirm", "true");

    public CloneBoundedExitTest(boolean set, Boundary boundary, BoundedJob.Outcome outcome)
    {
        this.set = set;
        this.boundary = boundary;
        this.outcome = outcome;
    }

    private void pause(Boundary at)
    {
        if (boundary == at)
        {
            reached.countDown();
            await(resume);
        }
    }

    private String execute(CloneCallEvidence evidence) throws Exception
    {
        IWorkspace workspace = mock(IWorkspace.class);
        IDerivedDataManager manager = mock(IDerivedDataManager.class);
        IBmModel model = mock(IBmModel.class);
        IBmGlobalEditingContext global = mock(IBmGlobalEditingContext.class);
        IBmTransaction transaction = mock(IBmTransaction.class);
        AtomicReference<IBmSyncEventListener> listener = new AtomicReference<>();
        when(model.getGlobalContext()).thenReturn(global);
        doAnswer(call -> {
            listener.set(call.getArgument(0));
            return null;
        }).when(model).addSyncEventListener(any());
        when(global.execute(any())).thenAnswer(call -> {
            IBmTask<?> task = call.getArgument(0);
            Object value = task.execute(transaction, null);
            listener.get().handleSyncEvent(new BmEvent(1L, task.getId(), null, null, null, null, null));
            pause(Boundary.COMMIT_BEFORE_RETURN);
            return value;
        });
        doAnswer(call -> {
            ((IWorkspaceRunnable)call.getArgument(0)).run(null);
            return null;
        }).when(workspace).run(any(IWorkspaceRunnable.class), nullable(ISchedulingRule.class), anyInt(),
            nullable(IProgressMonitor.class));
        // BEFORE_ON_COMMITTED is inside the supplier, after evidence.write returned, before the wrapper callback.
        return WorkspaceModelWrite.run(workspace, manager, "clone", () -> {
            String committed = evidence.write(() -> BmTransactions.writeInGlobalContext(model, "clone", (tx, pm) -> {
                pause(Boundary.BEFORE_ENTRY);
                plan(evidence, set);
                pause(Boundary.IN_TRANSACTION);
                copies.incrementAndGet();
                return set ? SET : OBJECT;
            }, event -> evidence.committed()));
            pause(Boundary.BEFORE_ON_COMMITTED);
            return committed;
        }, committed -> pause(Boundary.AFTER_PUBLICATION));
    }

    private String drive(Function<Runnable, String> finish,
        java.util.concurrent.Callable<String> execute) throws Exception
    {
        Thread worker = new Thread(() -> {
            WriteScope.runWithScope(scope, () -> {
                try { execute.call(); }
                catch (Throwable e) { failure.set(e); }
            });
        }, "clone-ui");
        worker.start();
        try
        {
            await(reached);
            return finish.apply(() -> {
                if (outcome == BoundedJob.Outcome.INTERRUPTED) Thread.currentThread().interrupt();
            });
        }
        finally
        {
            resume.countDown();
            boolean interrupted = Thread.interrupted();
            try { join(worker); }
            finally { if (interrupted) Thread.currentThread().interrupt(); }
        }
    }

    private String call() throws Exception
    {
        class ObjectTool extends CloneMetadataObjectTool
        {
            @Override protected String executeClone(Map<String, String> params, CloneCallEvidence evidence)
                throws Exception { return CloneBoundedExitTest.this.execute(evidence); }
            String bounded() throws Exception
            {
                var invocation = invocation();
                var evidence = invocation.callEvidence();
                return drive(interrupt -> invocation.complete(scope, () -> {
                    interrupt.run();
                    return boundedOutcomeError(PARAMS, 1, outcome, scope, evidence);
                }), () -> invocation.execute(PARAMS, evidence));
            }
        }
        class SetTool extends CloneMetadataSetTool
        {
            @Override protected String executeClone(Map<String, String> params, CloneCallEvidence evidence)
                throws Exception { return CloneBoundedExitTest.this.execute(evidence); }
            String bounded() throws Exception
            {
                var invocation = invocation();
                var evidence = invocation.callEvidence();
                return drive(interrupt -> invocation.complete(scope, () -> {
                    interrupt.run();
                    return boundedOutcomeError(PARAMS, 1, outcome, scope, evidence);
                }), () -> invocation.execute(PARAMS, evidence));
            }
        }
        return set ? new SetTool().bounded() : new ObjectTool().bounded();
    }

    @Test
    public void boundedExitUsesTransactionEvidenceAndPreventsLateUnreportedWrites() throws Exception
    {
        JsonObject result;
        try
        {
            result = json(call());
            assertEquals(outcome == BoundedJob.Outcome.INTERRUPTED, Thread.currentThread().isInterrupted());
        }
        finally { Thread.interrupted(); }
        assertFalse(result.toString(), result.get("success").getAsBoolean());
        if (boundary == Boundary.BEFORE_ENTRY)
        {
            assertEquals(0, copies.get());
            assertNotNull("late transaction was refused", failure.get());
            assertTrue(failure.get().getMessage().contains("revoked before model entry"));
            assertFalse(result.has("mutationCommitted"));
            assertFalse(result.has("mutationOutcomeUnknown"));
            assertFalse(result.has("fqn"));
            assertFalse(result.has("fqns"));
        }
        else
        {
            assertNull(failure.get());
            assertEquals(1, copies.get());
            if (boundary == Boundary.IN_TRANSACTION)
            {
                assertTrue(result.toString(), result.get("mutationOutcomeUnknown").getAsBoolean());
                assertFalse(result.has("mutationCommitted"));
                assertFalse(result.has("resources"));
            }
            else committed(result, set, boundary == Boundary.COMMIT_BEFORE_RETURN);
        }
    }
}
