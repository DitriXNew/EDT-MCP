/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import com.ditrix.edt.mcp.server.transport.ToolCallResponder;

/** Records what a call asks of its transport, in order, with the responses and the threads that asked. */
public class RecordingResponder implements ToolCallResponder
{
    public static final String SEND = "send"; //$NON-NLS-1$

    public static final String SEND_IMMEDIATE = "sendImmediate"; //$NON-NLS-1$

    public static final String ACKNOWLEDGE = "acknowledge"; //$NON-NLS-1$

    public static final String ABANDON = "abandon"; //$NON-NLS-1$

    public static final String CLOSE = "close"; //$NON-NLS-1$

    /** Every action, the close included, in the order they were asked for. */
    public final List<String> actions = new CopyOnWriteArrayList<>();

    /** The responses written, by either send. */
    public final List<String> responses = new CopyOnWriteArrayList<>();

    /** The thread of every action. */
    public final List<Thread> threads = new CopyOnWriteArrayList<>();

    public final AtomicInteger closes = new AtomicInteger();

    public volatile String lastResponse;

    @Override
    public void send(String response) throws java.io.IOException
    {
        note(SEND, response);
    }

    @Override
    public void sendImmediate(String response) throws java.io.IOException
    {
        note(SEND_IMMEDIATE, response);
    }

    @Override
    public void acknowledge() throws java.io.IOException
    {
        note(ACKNOWLEDGE, null);
    }

    @Override
    public void abandon()
    {
        note(ABANDON, null);
    }

    @Override
    public void close()
    {
        threads.add(Thread.currentThread());
        actions.add(CLOSE);
        closes.incrementAndGet();
    }

    /** @return the actions that wrote to the transport or ended the request: all but the close */
    public List<String> writes()
    {
        return actions.stream().filter(action -> !CLOSE.equals(action)).toList();
    }

    private void note(String action, String response)
    {
        threads.add(Thread.currentThread());
        if (response != null)
        {
            lastResponse = response;
            responses.add(response);
        }
        actions.add(action);
    }
}
