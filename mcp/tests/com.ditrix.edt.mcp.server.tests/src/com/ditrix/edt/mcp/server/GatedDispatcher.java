/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server;

import static org.junit.Assert.assertFalse;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import com.ditrix.edt.mcp.server.protocol.ClientCapabilities;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpProtocolHandler;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * A dispatcher whose tool calls wait for the test: each takes a permit of {@link #release}, or of the gate of its
 * id prefix, before it runs and answers. Everything that is not a tool call is answered by the real dispatcher.
 */
final class GatedDispatcher extends McpProtocolHandler
{
    private static final int RELEASE_ALL = 10_000;

    final Semaphore release = new Semaphore(0);

    final AtomicInteger entered = new AtomicInteger();

    final AtomicInteger finished = new AtomicInteger();

    /** Thrown by the next operation after it was released, once. */
    final AtomicReference<Throwable> failWith = new AtomicReference<>();

    /** What the operation of the call with this id does once released. */
    final Map<String, Runnable> operations = new ConcurrentHashMap<>();

    /** The first thing an operation threw; the transport turns it into an error response, the test must see it. */
    final AtomicReference<Throwable> operationFailure = new AtomicReference<>();

    final List<Thread> workers = new CopyOnWriteArrayList<>();

    /** The ids of the operations, in the order they started. */
    final List<String> order = new CopyOnWriteArrayList<>();

    private final Map<String, Semaphore> gates = new ConcurrentHashMap<>();

    /**
     * @param idPrefix the start of the ids that wait for this gate rather than for {@link #release}
     * @return the gate, created closed
     */
    Semaphore gate(String idPrefix)
    {
        return gates.computeIfAbsent(idPrefix, prefix -> new Semaphore(0));
    }

    /** Lets every operation that waits now or later through. */
    void releaseAll()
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
            if (!gateOf(id).tryAcquire(30, TimeUnit.SECONDS))
            {
                throw new AssertionError("the test never released the operation");
            }
        }
        catch (InterruptedException e)
        {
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
        String response = result(id);
        if (completion != null)
        {
            completion.accept(response);
        }
        finished.incrementAndGet();
        return response;
    }

    private static String result(String id)
    {
        JsonObject text = new JsonObject();
        text.addProperty("type", "text");
        text.addProperty("text", "done");
        JsonArray content = new JsonArray();
        content.add(text);
        JsonObject result = new JsonObject();
        result.add("content", content);
        JsonObject envelope = new JsonObject();
        envelope.addProperty("jsonrpc", "2.0");
        envelope.addProperty("id", id);
        envelope.add("result", result);
        return envelope.toString();
    }

    /** Waits until every worker that entered has left - its finally and its delivery included. */
    void awaitWorkersGone() throws InterruptedException
    {
        awaitEnded(workers);
    }

    /**
     * Waits for each thread to end, and fails the test for one that does not within 5 s.
     *
     * @param threads the threads
     */
    static void awaitEnded(Iterable<Thread> threads) throws InterruptedException
    {
        for (Thread thread : threads)
        {
            thread.join(5000);
            assertFalse("worker " + thread.getName() + " did not end", thread.isAlive());
        }
    }
}
