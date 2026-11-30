/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import com.ditrix.edt.mcp.server.history.McpCallHistory.CallCapture;
import com.ditrix.edt.mcp.server.transport.ToolCallResponder;

import com.sun.net.httpserver.HttpExchange;

/**
 * One tool call as the transport sees it: the single decision of how it ends, and the delivery of
 * that decision. The EDT operation behind it may outlive the decision and keep running in the
 * background.
 *
 * <p>Several paths can end a call - the tool's result, a UI signal, a client cancellation, a deadline,
 * the transport going away, a worker that could not start. Each of them first {@link #select selects} an
 * {@link Outcome}; exactly one selection wins. Selection performs no I/O: it records the history row
 * and nothing else, so it is safe on a dispatch thread, under a lock, or on the UI thread. The winner
 * then calls {@link #deliver}, which writes (or closes) the transport exactly once, on whatever thread
 * the winner chose. A losing path does nothing.
 *
 * <p>"Selected" ({@link #hasResponded}) and "delivered" ({@link #isResponseDelivered}) are kept apart: a
 * selected response may still be in flight, or its write may fail.
 */
public class ActiveToolCall
{
    /** How a call ended. Only the first selection counts. */
    public enum Outcome
    {
        /** The operation returned and its response (or error) is sent. */
        RESULT(false),
        /** A UI signal handed control back to the agent while the operation keeps running. */
        SIGNAL(true),
        /** The client cancelled; MCP forbids a response. */
        CANCELLED(true),
        /** The call outlived the transport's deadline; an error result says the outcome is unknown. */
        TIMED_OUT(true),
        /** The transport went away (server stop, connection closed); nothing can be sent. */
        ABORTED(true),
        /** The worker could not be started; an internal error is sent. */
        FAILED_HANDOFF(false),
        /**
         * The call never got an execution permit - it waited too long, or the wait queue was full; a tool error
         * result says it was not started, so retrying is safe.
         */
        NOT_STARTED(false);

        private final boolean interrupted;

        Outcome(boolean interrupted)
        {
            this.interrupted = interrupted;
        }

        /**
         * @return whether the history row of this outcome is marked interrupted: the client got no
         *         result of the operation
         */
        public boolean isInterrupted()
        {
            return interrupted;
        }
    }

    private record Selection(Outcome outcome, String response) { }

    private final ToolCallResponder responder;
    private final String toolName;
    private final Object requestId;
    private final long startTime;
    private final CallCapture historyCapture;
    private final AtomicReference<UserSignal> userSignal = new AtomicReference<>();
    /** The winning outcome together with what it sends; set once. */
    private final AtomicReference<Selection> selection = new AtomicReference<>();
    private final AtomicBoolean delivering = new AtomicBoolean();
    /** Set once a response was actually written to the transport; read without any lock. */
    private volatile boolean delivered;
    /** Runs once, after delivery: the transport's cleanup (registration, deadline, delivery lease). */
    private volatile Runnable onFinished;

    /** Queues a signal only for this invocation. */
    public void setUserSignal(UserSignal signal) { userSignal.set(signal); }

    /** Consumes this invocation's signal exactly once. */
    public UserSignal consumeUserSignal() { return userSignal.getAndSet(null); }

    /**
     * Creates a new active tool call.
     *
     * @param exchange the HTTP exchange
     * @param toolName the tool being executed
     * @param requestId the JSON-RPC request ID
     */
    public ActiveToolCall(HttpExchange exchange, String toolName, Object requestId)
    {
        this(exchange, toolName, requestId, null);
    }

    public ActiveToolCall(HttpExchange exchange, String toolName, Object requestId, CallCapture historyCapture)
    { this(new ToolCallResponder.Http(exchange), toolName, requestId, historyCapture); }

    public ActiveToolCall(ToolCallResponder responder, String toolName, Object requestId, CallCapture historyCapture)
    {
        this.responder = responder;
        this.toolName = toolName;
        this.requestId = requestId;
        this.startTime = System.currentTimeMillis();
        this.historyCapture = historyCapture;
    }

    /**
     * Sets the transport cleanup that {@link #deliver} runs once, after the winning outcome was
     * delivered (or the delivery failed). Set before the call is published to any other thread.
     *
     * @param cleanup the cleanup, or {@code null} for none
     */
    public void onFinished(Runnable cleanup)
    {
        this.onFinished = cleanup;
    }

    /**
     * Selects how this call ends, if nothing was selected yet, and records the call's one history row.
     * Performs no I/O: the caller that wins delivers with {@link #deliver}.
     *
     * @param selected the outcome
     * @param response what the outcome sends, or {@code null} to send nothing
     * @return true if this selection won
     */
    public boolean select(Outcome selected, String response)
    {
        if (!selection.compareAndSet(null, new Selection(selected, response)))
        {
            return false;
        }
        recordResponse(response, selected.isInterrupted());
        return true;
    }

    /**
     * Selects {@link Outcome#SIGNAL} with the response that hands control back to the agent.
     *
     * @param signal the user signal
     * @return true if the signal won
     */
    public boolean selectSignal(UserSignal signal)
    {
        return selection.get() == null && select(Outcome.SIGNAL, buildSignalResponse(signal));
    }

    /**
     * Selects {@link Outcome#TIMED_OUT} with an error result saying the outcome is unknown.
     *
     * @param seconds the deadline that passed
     * @return true if the deadline won
     */
    public boolean selectTimeout(long seconds)
    {
        return selection.get() == null && select(Outcome.TIMED_OUT, buildTimeoutResponse(seconds));
    }

    /** @return the selected outcome, or {@code null} while the call is still undecided */
    public Outcome getOutcome()
    {
        Selection selected = selection.get();
        return selected == null ? null : selected.outcome();
    }

    /**
     * Writes the selected outcome to the transport and runs the cleanup - once, whoever calls it. A
     * response is written only for an outcome that carries one; {@link Outcome#RESULT} without a response
     * (a request with no id) is acknowledged; the others close the transport without a response. A failed
     * write is not retried: after the headers went out there is no second response to give.
     */
    public void deliver()
    {
        Selection chosen = selection.get();
        if (chosen == null || !delivering.compareAndSet(false, true))
        {
            return;
        }
        Outcome selected = chosen.outcome();
        try
        {
            String response = chosen.response();
            if (response != null)
            {
                if (selected == Outcome.RESULT)
                {
                    responder.send(response);
                }
                else
                {
                    responder.sendImmediate(response);
                }
                delivered = true;
                if (selected == Outcome.SIGNAL)
                {
                    Activator.logInfo("User signal response sent for tool: " + toolName); //$NON-NLS-1$
                }
            }
            else if (selected == Outcome.RESULT)
            {
                responder.acknowledge();
                delivered = true;
            }
            else
            {
                responder.abandon();
                if (selected == Outcome.CANCELLED)
                {
                    Activator.logInfo("Client cancelled tool call: " + toolName); //$NON-NLS-1$
                }
            }
        }
        catch (IOException | RuntimeException e)
        {
            // The client is gone or the write broke midway. Nothing else can be sent on this
            // exchange; the history row was recorded at selection.
            Activator.logInfo("Could not deliver the " + selected + " response of tool " + toolName //$NON-NLS-1$ //$NON-NLS-2$
                + ": " + e.getMessage()); //$NON-NLS-1$
        }
        finally
        {
            try
            {
                responder.close();
            }
            finally
            {
                Runnable cleanup = onFinished;
                if (cleanup != null)
                {
                    cleanup.run();
                }
            }
        }
    }

    /**
     * Selects the signal and delivers it on the calling thread.
     *
     * @param signal the user signal
     * @return true if the signal won and was written successfully
     */
    public boolean sendSignalResponse(UserSignal signal)
    {
        if (!selectSignal(signal))
        {
            return false;
        }
        deliver();
        return delivered;
    }

    private void recordResponse(String response, boolean interrupted)
    {
        if (historyCapture != null)
        {
            historyCapture.recordResponse(response, interrupted);
        }
    }

    /**
     * Gets the tool name.
     *
     * @return tool name
     */
    public String getToolName()
    {
        return toolName;
    }

    /**
     * Gets the request ID.
     *
     * @return request ID
     */
    public Object getRequestId()
    {
        return requestId;
    }

    /**
     * Gets the elapsed time in seconds.
     *
     * @return elapsed seconds
     */
    public long getElapsedSeconds()
    {
        return (System.currentTimeMillis() - startTime) / 1000;
    }

    /**
     * Whether an outcome has been selected. Turns true at selection, before the response is written.
     *
     * @return true if responded
     */
    public boolean hasResponded()
    {
        return selection.get() != null;
    }

    /**
     * Whether a response was written to the client. Unlike {@link #hasResponded}, which turns true when
     * a response is selected, this stays false while that write is in progress and when it fails.
     *
     * @return true once a normal or signal response was sent successfully
     */
    public boolean isResponseDelivered()
    {
        return delivered;
    }

    private String buildSignalResponse(UserSignal signal)
    {
        String messageText = String.format(
            "USER SIGNAL: %s%n%nSignal Type: %s%nTool: %s%nElapsed: %ds%n%nNote: The EDT operation may still be running in background.", //$NON-NLS-1$
            signal.getMessage(),
            signal.getType().name(),
            toolName,
            getElapsedSeconds()
        );
        return buildErrorResult(messageText);
    }

    private String buildTimeoutResponse(long seconds)
    {
        return buildErrorResult(String.format(
            "The EDT operation '%s' did not finish within %d s, so this response ends the wait. Its outcome is " //$NON-NLS-1$
                + "unknown: it may still be running, and its result will be attached to this call in " //$NON-NLS-1$
                + "get_mcp_history. Check get_mcp_history before repeating a tool that writes.", //$NON-NLS-1$
            toolName, seconds));
    }

    /**
     * Selects {@link Outcome#NOT_STARTED}: a tool error result with {@code text}, which tells the agent the call
     * was never started.
     *
     * @param text what the agent reads
     * @return true if this selection won
     */
    public boolean selectNotStarted(String text)
    {
        return select(Outcome.NOT_STARTED, buildErrorResult(text));
    }

    private String buildErrorResult(String messageText)
    {
        com.google.gson.JsonObject response = new com.google.gson.JsonObject();
        response.addProperty("jsonrpc", "2.0"); //$NON-NLS-1$ //$NON-NLS-2$

        com.google.gson.JsonObject result = new com.google.gson.JsonObject();
        com.google.gson.JsonArray content = new com.google.gson.JsonArray();
        com.google.gson.JsonObject textContent = new com.google.gson.JsonObject();
        textContent.addProperty("type", "text"); //$NON-NLS-1$ //$NON-NLS-2$
        textContent.addProperty("text", messageText); //$NON-NLS-1$
        content.add(textContent);
        result.add("content", content); //$NON-NLS-1$
        // isError, for two reasons that point the same way. It is TRUE: the call was interrupted
        // and never produced the tool's result, so reporting success would tell the agent the
        // opposite of what happened. And it is what keeps the interrupt working at all - this
        // response carries no structuredContent, while tools/list may have advertised the tool's
        // outputSchema, and MCP exempts an error result from that obligation. Without the flag a
        // client that enforces it (Cursor: -32600) discards the very response whose job is to hand
        // control back to the agent (#574).
        result.addProperty("isError", true); //$NON-NLS-1$
        response.add("result", result); //$NON-NLS-1$

        // Handle request ID (can be string or number)
        if (requestId instanceof String)
        {
            response.addProperty("id", (String) requestId); //$NON-NLS-1$
        }
        else if (requestId instanceof Number)
        {
            response.addProperty("id", (Number) requestId); //$NON-NLS-1$
        }

        return new com.google.gson.Gson().toJson(response);
    }
}
