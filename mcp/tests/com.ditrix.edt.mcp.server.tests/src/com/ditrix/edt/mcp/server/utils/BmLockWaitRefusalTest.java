/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.eclipse.core.runtime.IStatus;
import org.junit.Test;

import com._1c.g5.v8.bm.core.BmLockWaitTimeoutException;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmGlobalEditingContext;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** A BM write that times out on a model lock (#1343): recognised by type, rolled back, answered without over-claiming. */
public class BmLockWaitRefusalTest
{
    private static final String PLATFORM = "Transaction \"main\" failed to lock resource #1 (\"Configuration\") "
        + "for writing held by \"derived_data_executor_2\" (reading)";

    private final AtomicInteger bodyRuns = new AtomicInteger();

    /** A model whose execute runs the task body, as the reactor does, and rethrows what it throws. */
    private static IBmModel model()
    {
        IBmModel model = mock(IBmModel.class);
        IBmTransaction tx = mock(IBmTransaction.class);
        when(model.execute(any())).thenAnswer(inv -> ((IBmTask<?>)inv.getArgument(0)).execute(tx, null));
        return model;
    }

    private RuntimeException failingWrite(IBmModel model, Supplier<RuntimeException> thrown)
    {
        try
        {
            BmTransactions.write(model, "Locked", (tx, pm) -> {
                bodyRuns.incrementAndGet();
                throw thrown.get();
            });
        }
        catch (RuntimeException e)
        {
            return e;
        }
        fail("the write must fail");
        return null;
    }

    private RuntimeException inScope(WriteScope scope, Supplier<RuntimeException> work)
    {
        RuntimeException[] out = new RuntimeException[1];
        WriteScope.runWithScope(scope, () -> out[0] = work.get());
        return out[0];
    }

    @Test
    public void aLockTimeoutInACallThatWroteNothingSaysNothingWasWrittenAndRetryIsSafe()
    {
        WriteScope scope = new WriteScope();
        RuntimeException e = inScope(scope,
            () -> failingWrite(model(), () -> new BmLockWaitTimeoutException(PLATFORM)));

        assertTrue(e.getClass().getName(), e instanceof BmLockWaitRefusal);
        assertTrue("the platform type stays catchable", e instanceof BmLockWaitTimeoutException);
        assertTrue(e.getMessage(), e.getMessage().contains(McpConstants.NOTHING_WRITTEN_RETRY_IS_SAFE));
        assertTrue("the holders stay visible: " + e.getMessage(), e.getMessage().contains(PLATFORM));
        assertTrue(e.getMessage(), e.getMessage().contains(McpConstants.RETRY_SAME_CALL_LATER));
        assertNull("no cause a message unwrapper would prefer over the answer", e.getCause());
        String answer = scope.markErrorAfterRecordedWrite(ToolResult.error(e.getMessage()).toJson());
        assertFalse(answer, answer.contains("mutationCommitted"));
        assertFalse(answer, answer.contains("mutationOutcomeUnknown"));
    }

    @Test
    public void aLockTimeoutCarriedAsACauseIsRecognisedByType()
    {
        RuntimeException e = inScope(new WriteScope(), () -> failingWrite(model(),
            () -> new IllegalStateException("role write failed", new BmLockWaitTimeoutException(PLATFORM))));
        assertTrue(e.getClass().getName(), e instanceof BmLockWaitRefusal);
        assertTrue(e.getMessage(), e.getMessage().contains(McpConstants.NOTHING_WRITTEN_RETRY_IS_SAFE));
        assertEquals("the original is kept for a site that logs a stack", 1, e.getSuppressed().length);
    }

    @Test
    public void aDifferentFailureIsNotReclassified()
    {
        IllegalStateException other = new IllegalStateException(PLATFORM);
        RuntimeException e = inScope(new WriteScope(), () -> failingWrite(model(), () -> other));
        assertSame("message text alone must not classify", other, e);
    }

    @Test
    public void aLockTimeoutAfterAnEarlierCommitOfTheSameCallKeepsThePartialOutcome()
    {
        IBmModel model = model();
        WriteScope scope = new WriteScope();
        RuntimeException e = inScope(scope, () -> {
            BmTransactions.write(model, "First", (tx, pm) -> "committed");
            return failingWrite(model, () -> new BmLockWaitTimeoutException(PLATFORM));
        });
        assertTrue(e instanceof BmLockWaitRefusal);
        assertFalse(e.getMessage(), e.getMessage().contains(McpConstants.NOTHING_WRITTEN));
        assertTrue(e.getMessage(), e.getMessage().contains("earlier write of this call had already committed"));
        String answer = scope.markErrorAfterRecordedWrite(ToolResult.error(e.getMessage()).toJson());
        assertTrue(answer, answer.contains("\"mutationCommitted\":true"));
    }

    @Test
    public void aLockTimeoutAfterAnExportOrACascadeIsNotNothingWritten()
    {
        WriteScope exported = new WriteScope();
        exported.submittedExport("P");
        WriteScope cascaded = new WriteScope();
        cascaded.cascadedInto("P");
        WriteScope opaque = new WriteScope();
        opaque.undeterminable("quick fix", java.util.List.of("P"));
        for (WriteScope scope : new WriteScope[] { exported, cascaded, opaque })
        {
            RuntimeException e = inScope(scope,
                () -> failingWrite(model(), () -> new BmLockWaitTimeoutException(PLATFORM)));
            assertFalse(e.getMessage(), e.getMessage().contains(McpConstants.NOTHING_WRITTEN));
        }
    }

    @Test
    public void aLockTimeoutWithNoWriteCallBoundClaimsNothingAboutEarlierWrites()
    {
        RuntimeException e = failingWrite(model(), () -> new BmLockWaitTimeoutException(PLATFORM));
        assertTrue(e instanceof BmLockWaitRefusal);
        assertFalse(e.getMessage(), e.getMessage().contains(McpConstants.NOTHING_WRITTEN));
        assertTrue(e.getMessage(), e.getMessage().contains("is not known"));
    }

    @Test
    public void theGlobalContextWriteIsClassifiedToo()
    {
        IBmModel model = mock(IBmModel.class);
        IBmGlobalEditingContext global = mock(IBmGlobalEditingContext.class);
        when(model.getGlobalContext()).thenReturn(global);
        IBmTransaction tx = mock(IBmTransaction.class);
        when(global.execute(any())).thenAnswer(inv -> ((IBmTask<?>)inv.getArgument(0)).execute(tx, null));
        RuntimeException e = inScope(new WriteScope(), () -> {
            try
            {
                BmTransactions.writeInGlobalContext(model, "Locked", (t, pm) -> {
                    throw new BmLockWaitTimeoutException(PLATFORM);
                });
                return null;
            }
            catch (RuntimeException failure)
            {
                return failure;
            }
        });
        assertTrue(String.valueOf(e), e instanceof BmLockWaitRefusal);
    }

    @Test
    public void theWriteIsNotRepeatedByTheHelperAndARetryAfterReleaseSucceeds()
    {
        // No automatic retry: each lock wait blocks the UI thread for the platform's wait limit.
        boolean[] locked = { true };
        IBmModel model = model();
        WriteScope.runWithScope(new WriteScope(), () -> {
            try
            {
                BmTransactions.write(model, "Write", (tx, pm) -> {
                    bodyRuns.incrementAndGet();
                    if (locked[0])
                    {
                        throw new BmLockWaitTimeoutException(PLATFORM);
                    }
                    return "done";
                });
                fail("the held lock must fail the write");
            }
            catch (BmLockWaitRefusal expected)
            {
                // the answer tells the caller to retry later
            }
        });
        assertEquals(1, bodyRuns.get());
        locked[0] = false;
        String[] result = new String[1];
        WriteScope.runWithScope(new WriteScope(), () -> result[0] = BmTransactions.write(model, "Write", (tx, pm) -> {
            bodyRuns.incrementAndGet();
            return "done";
        }));
        assertEquals("done", result[0]);
    }

    @Test
    public void theRefusalIsLoggedAtInfoWithoutAStack()
    {
        RuntimeException e = inScope(new WriteScope(),
            () -> failingWrite(model(), () -> new BmLockWaitTimeoutException(PLATFORM)));
        IStatus status = Refusals.statusFor("Error creating metadata object", e);
        assertEquals(IStatus.INFO, status.getSeverity());
        assertNull(status.getException());
        assertTrue(status.getMessage(), status.getMessage().contains(PLATFORM));
        assertEquals("an unclassified platform timeout stays loud", IStatus.ERROR,
            Refusals.statusFor("x", new BmLockWaitTimeoutException(PLATFORM)).getSeverity());
    }
}
