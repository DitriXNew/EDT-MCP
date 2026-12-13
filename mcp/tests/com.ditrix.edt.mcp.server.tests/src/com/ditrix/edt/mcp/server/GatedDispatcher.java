/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server;

import static org.junit.Assert.assertFalse;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;

import com.ditrix.edt.mcp.server.host.HeadlessLifetime;
import com.ditrix.edt.mcp.server.protocol.ClientCapabilities;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.dispatch.McpProtocolHandler;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;

/**
 * A dispatcher whose tool calls wait for the test: each takes a permit of {@link #release}, or of the gate of its
 * id prefix, before it runs and answers. Everything that is not a tool call is answered by the real dispatcher.
 */
public final class GatedDispatcher extends McpProtocolHandler
{
    /** How long a blocked operation of a test waits to be released before it fails the test. */
    public static final long RELEASE_TIMEOUT_S = 30;

    private static final int RELEASE_ALL = 10_000;

    public final Semaphore release = new Semaphore(0);

    public final AtomicInteger entered = new AtomicInteger();

    public final AtomicInteger finished = new AtomicInteger();

    /** The operations that found their thread interrupted, while they waited or once released. */
    public final AtomicInteger interrupted = new AtomicInteger();

    /** Thrown by the next operation after it was released, once. */
    final AtomicReference<Throwable> failWith = new AtomicReference<>();

    /** What the operation of the call with this id does once released. */
    final Map<String, Runnable> operations = new ConcurrentHashMap<>();

    /** The first thing an operation threw; the transport turns it into an error response, the test must see it. */
    final AtomicReference<Throwable> operationFailure = new AtomicReference<>();

    public final List<Thread> workers = new CopyOnWriteArrayList<>();

    /** The ids of the operations, in the order they started. */
    final List<String> order = new CopyOnWriteArrayList<>();

    private final Map<String, Semaphore> gates = new ConcurrentHashMap<>();

    /**
     * @param idPrefix the start of the ids that wait for this gate rather than for {@link #release}
     * @return the gate, created closed
     */
    public Semaphore gate(String idPrefix)
    {
        return gates.computeIfAbsent(idPrefix, prefix -> new Semaphore(0));
    }

    /**
     * Takes every free slot of a lane: starts one call per slot, each id the prefix and its number, and waits until
     * all of them run here.
     *
     * @param prefix the start of the ids
     * @param slots how many slots to take
     * @param start starts the call with the given id
     * @return what {@code start} returned for each call, in the order of their ids
     */
    <T> List<T> fillSlots(String prefix, int slots, Function<String, T> start) throws InterruptedException
    {
        int before = entered.get();
        List<T> calls = new ArrayList<>();
        for (int i = 1; i <= slots; i++)
        {
            calls.add(start.apply(prefix + i));
        }
        Poller.waitUntil("all " + slots + " calls " + prefix + "* started", () -> entered.get() == before + slots);
        return calls;
    }

    /**
     * @param prefix the prefix {@link #fillSlots} was given
     * @param slots the slots it took
     * @return the id of the call after them, the first that finds every slot taken
     */
    static String afterSlots(String prefix, int slots)
    {
        return prefix + (slots + 1);
    }

    /** Lets every operation that waits now or later through. */
    public void releaseAll()
    {
        release.release(RELEASE_ALL);
        gates.values().forEach(gate -> gate.release(RELEASE_ALL));
    }

    private Semaphore gateOf(String id)
    {
        return gates.entrySet().stream().filter(e -> id.startsWith(e.getKey())).map(Map.Entry::getValue).findFirst()
            .orElse(release);
    }

    @Override
    public String processRequest(String requestBody, JsonRpcRequest request, long startNanos,
        ClientCapabilities sessionCapabilities, Consumer<String> completion, HeadlessLifetime.Lease execution)
    {
        if (request == null || !request.isValid() || !McpConstants.METHOD_TOOLS_CALL.equals(request.getMethod()))
        {
            return super.processRequest(requestBody, request, startNanos, sessionCapabilities, completion, execution);
        }
        String id = String.valueOf(request.getId());
        workers.add(Thread.currentThread());
        order.add(id);
        entered.incrementAndGet();
        try
        {
            if (!gateOf(id).tryAcquire(RELEASE_TIMEOUT_S, TimeUnit.SECONDS))
            {
                throw new AssertionError("the test never released the operation");
            }
            if (Thread.currentThread().isInterrupted())
            {
                interrupted.incrementAndGet();
            }
        }
        catch (InterruptedException e)
        {
            interrupted.incrementAndGet();
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
        Runnable operation = operations.get(id);
        if (operation != null)
        {
            try
            {
                operation.run();
            }
            catch (RuntimeException | Error e)
            {
                operationFailure.compareAndSet(null, e);
                throw e;
            }
        }
        Throwable failure = failWith.getAndSet(null);
        if (failure instanceof RuntimeException runtime)
        {
            throw runtime;
        }
        if (failure instanceof Error error)
        {
            throw error;
        }
        String response = resultOf(id);
        if (completion != null)
        {
            completion.accept(response);
        }
        finished.incrementAndGet();
        return response;
    }

    /**
     * @param id the id of a call, as its text
     * @return the answer the dispatcher gives a released call
     */
    public static String resultOf(String id)
    {
        return TestFrames.result(TestFrames.quoted(id), "{\"content\":[{\"type\":\"text\",\"text\":\"done\"}]}");
    }

    /** Waits until every worker that entered has left - its finally and its delivery included. */
    public void awaitWorkersGone() throws InterruptedException
    {
        awaitEnded(workers);
    }

    /**
     * Waits for each thread to end, and fails the test for one that does not within {@link Poller#PATIENCE_MS}.
     *
     * @param threads the threads
     */
    public static void awaitEnded(Iterable<Thread> threads) throws InterruptedException
    {
        for (Thread thread : threads)
        {
            thread.join(Poller.PATIENCE_MS);
            assertFalse("thread " + thread.getName() + " did not end", thread.isAlive());
        }
    }
}
