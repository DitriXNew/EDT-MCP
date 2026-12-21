/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.ipc;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.McpRevision;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcRequest;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcResponse;

/**
 * The MCP handshake of one connection, the same for a peer of EDT's IPC listener and for the stdio bridge's client.
 * Modern peers supply metadata per request. Legacy peers may only initialize once and ping until initialized.
 * One reader admits messages. Other threads observe the resulting mode during attach and notification delivery.
 */
public final class Handshake
{
    /**
     * What becomes of a message at the gate.
     *
     * @param passes whether it goes on to the connection
     * @param answer what it is answered with here when it stops, or null when it gets no answer
     */
    public record Admission(boolean passes, String answer)
    {
        private static final Admission ADMITTED = new Admission(true, null);
        private static final Admission UNANSWERED = new Admission(false, null);

        private static Admission refused(JsonRpcRequest message, String refusal)
        {
            return new Admission(false,
                JsonRpcResponse.errorEnvelope(message.idToken(), McpConstants.ERROR_INVALID_REQUEST, refusal));
        }
    }

    private volatile boolean modern;
    private boolean initializeReceived;
    private volatile boolean initialized;

    public boolean modern() { return modern; }

    /**
     * @param message a message {@link JsonRpcRequest#answerBeforeDispatch} let through
     * @return admission under per-request metadata or the legacy handshake and any immediate answer
     */
    public Admission admit(JsonRpcRequest message)
    {
        String method = message.getMethod();
        if (!initializeReceived && !message.isNotification())
        {
            Admission perRequest = admitPerRequest(message, method);
            if (perRequest != null)
            {
                return perRequest;
            }
        }
        if (modern && message.isNotification())
        {
            return McpConstants.METHOD_CANCELLED.equals(method) ? Admission.ADMITTED : Admission.UNANSWERED;
        }
        return admitLegacy(message, method);
    }

    /** @return the admission under the legacy initialize/initialized handshake */
    private Admission admitLegacy(JsonRpcRequest message, String method)
    {
        if (McpConstants.METHOD_INITIALIZE.equals(method))
        {
            if (initializeReceived)
            {
                return Admission.refused(message, McpConstants.REFUSAL_ALREADY_INITIALIZED);
            }
            initializeReceived = true;
            return Admission.ADMITTED;
        }
        if (McpConstants.METHOD_INITIALIZED.equals(method))
        {
            initialized = initializeReceived;
            return Admission.UNANSWERED;
        }
        if (initialized || McpConstants.METHOD_PING.equals(method))
        {
            return Admission.ADMITTED;
        }
        return message.isNotification() ? Admission.UNANSWERED
            : Admission.refused(message, McpConstants.REFUSAL_NOT_INITIALIZED);
    }

    /** @return the admission under per-request metadata, or {@code null} when the message takes the legacy path */
    private Admission admitPerRequest(JsonRpcRequest message, String method)
    {
        var meta = McpRevision.metadata(message);
        boolean legacyInit = McpConstants.METHOD_INITIALIZE.equals(method)
            && !McpRevision.VERSION.equals(meta.get(McpRevision.PROTOCOL));
        if (modern || !legacyInit && (meta.containsKey(McpRevision.PROTOCOL)
            || meta.containsKey(McpRevision.CAPABILITIES)))
        {
            String refusal = McpRevision.admit(message, version -> true, null);
            if (refusal != null) { return new Admission(false, refusal); }
            modern = true;
            return Admission.ADMITTED;
        }
        return null;
    }

    /** @return whether the client completed the handshake */
    public boolean initialized()
    {
        return initialized;
    }
}
