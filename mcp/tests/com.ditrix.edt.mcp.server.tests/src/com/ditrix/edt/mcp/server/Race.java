/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server;

import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.ditrix.edt.mcp.server.utils.DaemonThreads;

/**
 * The two-thread race of the tests: two steps that start together, released by one barrier, as often as
 * {@link #RACES} says, so each order and each interleaving between them has its chance.
 */
public final class Race
{
    /** How many rounds a race test runs. */
    public static final int RACES = 20_000;

    /**
     * The threads the steps run on, of their own: in the common pool a task another test left blocked takes a thread
     * the second step then waits for, and the round fails at its barrier.
     */
    public static final ExecutorService STEPS = Executors.newCachedThreadPool(DaemonThreads.numbered("test-race")); //$NON-NLS-1$

    private Race()
    {
        // Utility class
    }

    /** What the two steps of one round returned. */
    public record Both<A, B>(A first, B second)
    {
    }

    /**
     * Runs one round: both steps at once, each on a thread of its own.
     *
     * @param first one step
     * @param second the other step
     * @return what each returned
     */
    public static <A, B> Both<A, B> run(Callable<A> first, Callable<B> second) throws Exception
    {
        CyclicBarrier go = new CyclicBarrier(2);
        CompletableFuture<A> a = CompletableFuture.supplyAsync(() -> step(go, first), STEPS);
        CompletableFuture<B> b = CompletableFuture.supplyAsync(() -> step(go, second), STEPS);
        return new Both<>(a.get(5, TimeUnit.SECONDS), b.get(5, TimeUnit.SECONDS));
    }

    private static <T> T step(CyclicBarrier go, Callable<T> step)
    {
        try
        {
            go.await(5, TimeUnit.SECONDS);
            return step.call();
        }
        catch (Exception e)
        {
            throw new AssertionError(e);
        }
    }
}
