/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.Test;

import com.google.gson.JsonParser;

/** Controlled-clock tests for native work outside explicit event/operation waits. */
public class ToolWaitBudgetTest
{
    @Test
    public void preflightTimeoutPreventsEntryAfterALateLookup() throws Exception
    {
        nativePhaseExpires(false);
    }

    @Test
    public void postWorkTimeoutReleasesCallerWithoutClaimingRollback() throws Exception
    {
        nativePhaseExpires(true);
    }

    private void nativePhaseExpires(boolean mayMutate) throws Exception
    {
        AtomicLong nanos = new AtomicLong();
        BoundedJob.Deadline deadline = new BoundedJob.Deadline(10_000L, nanos::get);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch ended = new CountDownLatch(1);
        AtomicBoolean lateAction = new AtomicBoolean();
        CompletableFuture<String> answer = CompletableFuture.supplyAsync(() ->
            ToolWaitBudget.call("native phase", 10_000L, () -> { //$NON-NLS-1$
                try
                {
                    entered.countDown();
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                    ToolWaitBudget.checkActive();
                    lateAction.set(true);
                    return "done"; //$NON-NLS-1$
                }
                catch (InterruptedException e)
                {
                    throw new AssertionError(e);
                }
                finally
                {
                    ended.countDown();
                }
            }, mayMutate, deadline));
        try
        {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            nanos.set(TimeUnit.SECONDS.toNanos(10));
            assertEquals(0L, deadline.remainingMs());
            String result = answer.get(5, TimeUnit.SECONDS);
            var json = JsonParser.parseString(result).getAsJsonObject();
            assertFalse(result, json.get("success").getAsBoolean()); //$NON-NLS-1$
            assertEquals(mayMutate, json.has("mutationOutcomeUnknown")); //$NON-NLS-1$
            assertFalse(lateAction.get());
            assertEquals(1L, ended.getCount());
        }
        finally
        {
            release.countDown();
            assertTrue(ended.await(5, TimeUnit.SECONDS));
            answer.get(5, TimeUnit.SECONDS);
        }
        ToolWaitBudget.checkActive(); // no leaked binding
    }

    @Test
    public void serializationIsInsideTheBudgetAndCannotPublishALateSuccess()
    {
        AtomicLong nanos = new AtomicLong();
        String result = ToolWaitBudget.call("snapshot serialization", 10_000L, () -> { //$NON-NLS-1$
            nanos.set(TimeUnit.SECONDS.toNanos(10));
            return "late success"; //$NON-NLS-1$
        }, false, nanos::get);
        assertTrue(result, JsonParser.parseString(result).getAsJsonObject().has("error")); //$NON-NLS-1$
    }
}
