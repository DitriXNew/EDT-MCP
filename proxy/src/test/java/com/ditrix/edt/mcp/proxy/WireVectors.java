/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
// Mirrors com.ditrix.edt.mcp.server.WireVectors of the EDT plugin's tests, which this module does not compile against.
// Everything but this note and the package line is identical to it; MirroredSourcesTest compares the two files.
package com.ditrix.edt.mcp.proxy;

/**
 * Input and the exact bytes of the answer, for the wire forms the EDT plugin and the multi-EDT proxy both write
 * themselves. Each module checks its own builder against these rows, and the proxy's MirroredSourcesTest keeps the
 * two copies of this file identical: the two builders are pinned to the same bytes, though neither module compiles
 * against the other. A form both write gets its rows here, as literals - a row built by a helper pins the helper,
 * not the bytes.
 */
public final class WireVectors
{
    /** One SSE {@code message} event: its event id, the JSON-RPC message it carries, and the frame. */
    public static final long SSE_EVENT_ID = 7L;
    public static final String SSE_EVENT_MESSAGE = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}"; //$NON-NLS-1$
    public static final String SSE_EVENT =
        "event: message\nid: 7\ndata: {\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}\n\n"; //$NON-NLS-1$

    /** The answer to an invalid request whose id cannot be told: a row of {@link #ERROR_ENVELOPES}. */
    public static final String INVALID_REQUEST_NULL_ID =
        "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32600,\"message\":\"Invalid JSON-RPC request\"}}"; //$NON-NLS-1$

    /** The answer to an invalid request whose id, 7, can be told: a row of {@link #ERROR_ENVELOPES}. */
    public static final String INVALID_REQUEST_ID_7 =
        "{\"jsonrpc\":\"2.0\",\"id\":7,\"error\":{\"code\":-32600,\"message\":\"Invalid JSON-RPC request\"}}"; //$NON-NLS-1$

    /** The answer to a request, with the id 7, for a method that does not exist: a row of {@link #ERROR_ENVELOPES}. */
    public static final String METHOD_NOT_FOUND_ID_7 =
        "{\"jsonrpc\":\"2.0\",\"id\":7,\"error\":{\"code\":-32601,\"message\":\"Method not found\"}}"; //$NON-NLS-1$

    /**
     * A JSON-RPC error: the id it echoes (a String, a Number or {@code null}), its code, its message ({@code null}
     * for none), and the envelope. The members go jsonrpc, id, error, and nothing is escaped that JSON does not
     * require - an id is echoed exactly as written. The refusal tables of both modules name the envelopes they share
     * with these rows by their constants.
     */
    public static final Object[][] ERROR_ENVELOPES = {
        { null, -32600, "Invalid JSON-RPC request", INVALID_REQUEST_NULL_ID }, //$NON-NLS-1$
        { 7L, -32600, "Invalid JSON-RPC request", INVALID_REQUEST_ID_7 }, //$NON-NLS-1$
        { 7L, -32601, "Method not found", METHOD_NOT_FOUND_ID_7 }, //$NON-NLS-1$
        { "a", -32603, null, //$NON-NLS-1$
            "{\"jsonrpc\":\"2.0\",\"id\":\"a\",\"error\":{\"code\":-32603,\"message\":\"Unknown error\"}}" }, //$NON-NLS-1$
        { "a'b=c<d>&", -32600, "Unknown or expired session 'a'b=c<d>&' - call initialize again.", //$NON-NLS-1$ //$NON-NLS-2$
            "{\"jsonrpc\":\"2.0\",\"id\":\"a'b=c<d>&\",\"error\":{\"code\":-32600," //$NON-NLS-1$
                + "\"message\":\"Unknown or expired session 'a'b=c<d>&' - call initialize again.\"}}" }, //$NON-NLS-1$
    };

    /**
     * A {@code tools/call} ended without its tool's result - nothing ran, or its outcome is unknown: the id it
     * echoes, what the agent reads, and the response. The message is the only text, the result is flagged
     * {@code isError}, and there is no {@code structuredContent}, whatever the tool and whatever the client accepts.
     */
    public static final Object[][] TOOL_REFUSALS = {
        { 7L, "Refused.", //$NON-NLS-1$
            "{\"jsonrpc\":\"2.0\",\"id\":7,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"Refused.\"}]," //$NON-NLS-1$
                + "\"isError\":true}}" }, //$NON-NLS-1$
        { "a'b=c<d>&", "Its \"outcome\" <is> unknown & 'see'\n\u0418\u0441\u0442\u043e\u0440\u0438\u044f", //$NON-NLS-1$ //$NON-NLS-2$
            "{\"jsonrpc\":\"2.0\",\"id\":\"a'b=c<d>&\",\"result\":{\"content\":[{\"type\":\"text\"," //$NON-NLS-1$
                + "\"text\":\"Its \\\"outcome\\\" <is> unknown & 'see'\\n\u0418\u0441\u0442\u043e\u0440\u0438\u044f\"}]," //$NON-NLS-1$
                + "\"isError\":true}}" }, //$NON-NLS-1$
    };

    private WireVectors()
    {
        // Vectors only
    }
}
