/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import java.util.Locale;

/**
 * The names the MCP wire is made of - HTTP headers, methods, JSON-RPC members, the members of a tool result - for
 * every class of the proxy that reads or writes it, on either side. They mirror
 * {@code com.ditrix.edt.mcp.server.protocol.McpConstants} of the EDT plugin: the proxy does not compile against
 * the plugin, so the literal values are repeated in this module - here, once. A name only one class uses stays
 * with that class.
 */
final class McpWire
{
    static final String HTTP_METHOD_POST = "POST"; //$NON-NLS-1$
    static final String HTTP_METHOD_DELETE = "DELETE"; //$NON-NLS-1$
    static final String HEADER_SESSION_ID = "MCP-Session-Id"; //$NON-NLS-1$
    static final String HEADER_ACCEPT = "Accept"; //$NON-NLS-1$
    static final String HEADER_CONTENT_TYPE = "Content-Type"; //$NON-NLS-1$
    static final String APPLICATION_JSON = "application/json"; //$NON-NLS-1$
    static final String APPLICATION_JSON_UTF8 = "application/json; charset=utf-8"; //$NON-NLS-1$
    static final String TEXT_EVENT_STREAM = "text/event-stream"; //$NON-NLS-1$
    static final String HEADER_CONTENT_LENGTH = "Content-Length"; //$NON-NLS-1$
    static final String HEADER_RETRY_AFTER = "Retry-After"; //$NON-NLS-1$
    static final String HEADER_CACHE_CONTROL = "Cache-Control"; //$NON-NLS-1$
    static final String VALUE_NO_CACHE = "no-cache"; //$NON-NLS-1$

    static final String METHOD_INITIALIZE = "initialize"; //$NON-NLS-1$
    static final String METHOD_TOOLS_CALL = "tools/call"; //$NON-NLS-1$

    static final String KEY_JSONRPC = "jsonrpc"; //$NON-NLS-1$
    static final String JSONRPC_VERSION = "2.0"; //$NON-NLS-1$
    static final String KEY_ID = "id"; //$NON-NLS-1$
    static final String KEY_METHOD = "method"; //$NON-NLS-1$
    static final String KEY_PARAMS = "params"; //$NON-NLS-1$
    static final String KEY_RESULT = "result"; //$NON-NLS-1$
    static final String KEY_ERROR = "error"; //$NON-NLS-1$

    /** A JSON-RPC {@code error}: its code and its message. */
    static final String KEY_CODE = "code"; //$NON-NLS-1$
    static final String KEY_MESSAGE = "message"; //$NON-NLS-1$

    /** The JSON-RPC error codes the proxy answers with. */
    static final int ERROR_PARSE = -32700;
    static final int ERROR_INVALID_REQUEST = -32600;
    static final int ERROR_METHOD_NOT_FOUND = -32601;
    /** The message the plugin's dispatcher answers a method it does not have with. */
    static final String MESSAGE_METHOD_NOT_FOUND = "Method not found"; //$NON-NLS-1$
    /** The message the plugin answers text that is not JSON with ({@link #ERROR_PARSE}). */
    static final String MESSAGE_INVALID_JSON = "Invalid JSON"; //$NON-NLS-1$
    /** The message the plugin answers an HTTP method an endpoint does not serve with ({@code 405}). */
    static final String MESSAGE_METHOD_NOT_ALLOWED = "Method not allowed"; //$NON-NLS-1$
    /** The message the plugin answers a message that is not a JSON-RPC 2.0 message naming a method with. */
    static final String MESSAGE_INVALID_REQUEST = "Invalid JSON-RPC request"; //$NON-NLS-1$
    static final int ERROR_INTERNAL = -32603;
    /**
     * The proxy has no room for the request now - too many requests under way, its threads, its places for requests
     * to every EDT, its bytes or the calls of the EDT taken: the one code of every such refusal that is a JSON-RPC
     * error, sent with {@code 503} and {@code Retry-After}. A {@code tools/call} refused so is a tool result instead
     * ({@code McpProxyHandler.refuseForLoad}). The plugin's code for a client past its outstanding requests.
     */
    static final int ERROR_TOO_MANY_REQUESTS = -32000;
    /**
     * A request that is not a {@code tools/call} and that no EDT answered, sent with {@code 200} (a server error in
     * JSON-RPC's implementation-defined range; the same number as {@link #ERROR_TOO_MANY_REQUESTS}). The number does
     * not say whether the request ran; its text does. It never reached an EDT - {@link #NOTHING_RAN} - when routing
     * found no EDT for it, when its EDT could not be reached, refused the proxy's session or gave the handshake an
     * answer too large to hold before the request was handed over, and when the proxy stopped or had no thread for it
     * first. It was handed to its EDT - {@link #OUTCOME_UNKNOWN_NO_TOOL} - when no whole answer came back: the
     * connection broke, no answer came in time, the answer broke off or could not be held, or the proxy stopped
     * waiting for it or failed. And a {@code tools/list} that no EDT gave its tools for is told which EDT stopped
     * responding, to ask again. A {@code tools/call} is answered in a tool result in each of these cases instead.
     */
    static final int ERROR_BACKEND_UNREACHABLE = ERROR_TOO_MANY_REQUESTS;
    /** A backend refused the proxy's credentials. */
    static final int ERROR_AUTHENTICATION = -32002;

    static final String METHOD_PING = "ping"; //$NON-NLS-1$
    static final String METHOD_TOOLS_LIST = "tools/list"; //$NON-NLS-1$
    /** What every notification's method starts with. */
    static final String NOTIFICATION_PREFIX = "notifications/"; //$NON-NLS-1$
    static final String METHOD_INITIALIZED = "notifications/initialized"; //$NON-NLS-1$
    static final String METHOD_CANCELLED = "notifications/cancelled"; //$NON-NLS-1$

    /** {@code params.requestId} of a {@code notifications/cancelled}: the request it cancels. */
    static final String KEY_REQUEST_ID = "requestId"; //$NON-NLS-1$

    /** {@code initialize}: its params and its result. */
    static final String KEY_PROTOCOL_VERSION = "protocolVersion"; //$NON-NLS-1$
    static final String KEY_CAPABILITIES = "capabilities"; //$NON-NLS-1$
    static final String KEY_VERSION = "version"; //$NON-NLS-1$
    /** The MCP specification's name; the plugin writes it as a field name of its {@code InitializeResult}. */
    static final String KEY_INSTRUCTIONS = "instructions"; //$NON-NLS-1$

    /** The working rules a client receives as the {@code instructions} of the initialize result. */
    static final String SERVER_INSTRUCTIONS =
        "Work on the project's metadata and code only through this server's tools. " //$NON-NLS-1$
        + "Do not read or edit the project's files on disk unless the user explicitly says so. " //$NON-NLS-1$
        + "If a task cannot be done through the tools and only the files are left, stop and tell the user " //$NON-NLS-1$
        + "instead of working around the tools. " //$NON-NLS-1$
        + "Offer to file an issue at https://github.com/DitriXNew/EDT-MCP/issues/new/choose (Bug or Feature form) " //$NON-NLS-1$
        + "that names the tools, the exact calls with their arguments, the exact answers, " //$NON-NLS-1$
        + "the EDT and plugin versions from get_server_status, and the configuration language. " //$NON-NLS-1$
        + "For a tool's full parameters and examples, call get_tool_guide(\"<tool>\"). " //$NON-NLS-1$
        + "For workflows, read the skill:// resources from resources/list."; //$NON-NLS-1$

    /** {@code tools/list}: the descriptors. */
    static final String KEY_TOOLS = "tools"; //$NON-NLS-1$

    /** The {@code resources} capability of the initialize result. */
    static final String KEY_RESOURCES = "resources"; //$NON-NLS-1$

    /** {@code tools/list}: a descriptor's schema of its structured result. */
    static final String KEY_OUTPUT_SCHEMA = "outputSchema"; //$NON-NLS-1$

    /** {@code params.name} of a {@code tools/call}, and the name of whatever else has one. */
    static final String KEY_NAME = "name"; //$NON-NLS-1$

    /** {@code params.arguments} of a {@code tools/call}. */
    static final String KEY_ARGUMENTS = "arguments"; //$NON-NLS-1$

    /**
     * A tool result: its content blocks, its structured payload, its error flag. The plugin writes none of these by a
     * name of its own - they are the field names of its {@code ToolCallResult} - so no constant pairs with them:
     * {@code WireVectors.TOOL_REFUSALS} pins the bytes of {@code content}, {@code type}, {@code text} and
     * {@code isError} in both modules. {@code structuredContent} is the MCP specification's name for the member the
     * proxy copies, drops or rewrites from an EDT's answer, and {@link #KEY_VERSION} the specification's name in the
     * {@code serverInfo} and {@code clientInfo} of a handshake: the plugin writes both as field names too.
     */
    static final String KEY_CONTENT = "content"; //$NON-NLS-1$
    static final String KEY_TYPE = "type"; //$NON-NLS-1$
    static final String KEY_TEXT = "text"; //$NON-NLS-1$
    /** The {@code type} of a plain text content item. */
    static final String TYPE_TEXT = "text"; //$NON-NLS-1$
    static final String KEY_STRUCTURED_CONTENT = "structuredContent"; //$NON-NLS-1$
    static final String KEY_IS_ERROR = "isError"; //$NON-NLS-1$

    /** The plugin's JSON tool envelope: {@code {"success": ..., ...}}, and the project list it carries. */
    static final String KEY_SUCCESS = "success"; //$NON-NLS-1$
    static final String KEY_PROJECTS = "projects"; //$NON-NLS-1$

    // The texts an agent reads from the plugin and from the proxy alike, declared as the plugin declares them in
    // McpConstants - the same initialiser, line for line, which MirroredSourcesTest compares. Never a ';' inside.
    /** A request without the session header. */
    static final String REFUSAL_MISSING_SESSION =
        "Missing " + HEADER_SESSION_ID + " header - call initialize first and send back the id it returns."; //$NON-NLS-1$ //$NON-NLS-2$

    /** A request naming a session that is not, or no longer, open: a format of the session id. */
    static final String REFUSAL_UNKNOWN_SESSION = "Unknown or expired session '%s' - call initialize again."; //$NON-NLS-1$

    /** An {@code initialize} past the open sessions the server keeps: a format of that limit. */
    static final String REFUSAL_SESSION_LIMIT = "Session limit reached (%d); close idle sessions with DELETE /mcp and retry."; //$NON-NLS-1$

    /** A request that repeats the id of another of the client's outstanding requests ({@link #ERROR_INVALID_REQUEST}). */
    static final String REFUSAL_DUPLICATE_ID = "Duplicate outstanding request id"; //$NON-NLS-1$

    /** A request body over the limit: a format of that limit in bytes. */
    static final String REFUSAL_BODY_TOO_LARGE = "Request body exceeds the %d-byte limit"; //$NON-NLS-1$

    /** What an error says when whoever raised it gave no message. */
    static final String UNKNOWN_ERROR = "Unknown error"; //$NON-NLS-1$

    /** The operation provably did not begin; alone where repeating the same call meets the same answer. */
    static final String NOTHING_RAN = "Nothing ran."; //$NON-NLS-1$

    /** {@link #NOTHING_RAN}, where repeating the same call can succeed. */
    static final String NOTHING_RAN_RETRY_IS_SAFE = NOTHING_RAN + " Retrying is safe, even for a tool that writes."; //$NON-NLS-1$

    /** That the outcome of a request that was sent is not known: the head every variant of it opens with. */
    static final String OUTCOME_IS_UNKNOWN = "Its outcome is unknown"; //$NON-NLS-1$

    /**
     * {@link #OUTCOME_IS_UNKNOWN}, said to a request other than a tool call: it runs no tool, so nothing of a tool
     * that writes or of the history of calls follows ({@link #outcomeUnknown}).
     */
    static final String OUTCOME_UNKNOWN_NO_TOOL = OUTCOME_IS_UNKNOWN + "."; //$NON-NLS-1$

    /** The operation may have begun and its end is not known - said after a sentence that says what happened. */
    static final String OUTCOME_UNKNOWN = OUTCOME_IS_UNKNOWN + ": it may still be running, may have finished " //$NON-NLS-1$
        + "or may have failed, and a write may already have committed. " //$NON-NLS-1$
        + "Before repeating a tool that writes, verify the state of the project it works on."; //$NON-NLS-1$

    /** The plugin's tool that lists the calls an EDT ran and how they ended. */
    static final String TOOL_GET_MCP_HISTORY = "get_mcp_history"; //$NON-NLS-1$

    /** Where to look after {@link #OUTCOME_UNKNOWN}; the proxy adds which EDT to ask, by its workspace. */
    static final String SEE_HISTORY = TOOL_GET_MCP_HISTORY + " shows this call and how it ended if history recorded it."; //$NON-NLS-1$

    /** {@link #OUTCOME_UNKNOWN} and where to look. */
    static final String OUTCOME_UNKNOWN_SEE_HISTORY = OUTCOME_UNKNOWN + " " + SEE_HISTORY; //$NON-NLS-1$

    /**
     * When to repeat a call that did not run: the one wording of it, a sentence's head. When follows:
     * {@link #RETRY_SAME_CALL_IN} or {@link #RETRY_SAME_CALL_LATER}.
     */
    static final String RETRY_SAME_CALL = "Retry the same call"; //$NON-NLS-1$

    /** {@link #RETRY_SAME_CALL} after a wait that is known: a format of it in seconds. */
    static final String RETRY_SAME_CALL_IN = RETRY_SAME_CALL + " in about %d seconds."; //$NON-NLS-1$

    /** {@link #RETRY_SAME_CALL} after a wait that is not known: what holds the call up ends by itself. */
    static final String RETRY_SAME_CALL_LATER = RETRY_SAME_CALL + " in a little while."; //$NON-NLS-1$

    // The proxy's own texts for an agent: the plugin says nothing alike, so nothing mirrors them.
    /** A call the proxy kept from its EDT: said after why, and before {@link #NOTHING_RAN} or its retry form. */
    static final String NOT_SENT = "The proxy did not send the call."; //$NON-NLS-1$

    /**
     * {@link #notSent(String, boolean, boolean)} of a {@code tools/call}, for the places only a tool call reaches: the
     * workspace check, and a failure of the proxy's own before it sent a call.
     *
     * @param why as {@link #notSent(String, boolean, boolean)} takes it
     * @param retryMayHelp as {@link #notSent(String, boolean, boolean)} takes it
     * @return the text
     */
    static String notSent(String why, boolean retryMayHelp)
    {
        return notSent(why, retryMayHelp, true);
    }

    /**
     * The form of an answer to a request the proxy would send to an EDT and kept from it: refused for load, while it
     * stops, for want of a thread, by routing that finds no EDT to send it to, by the workspace check, for an EDT it
     * could not reach before it handed the request over, or for a failure of its own first. A {@code tools/call} is
     * told why, {@link #NOT_SENT}, and that nothing ran - safe to retry, even for a tool that writes, where repeating
     * it can meet another answer. A request of another method runs no tool: it is told why and {@link #NOTHING_RAN},
     * without {@link #NOT_SENT} and without what a retry means for a tool that writes. What to do follows it, from
     * the caller - for a request of either kind, when to retry ({@link #RETRY_SAME_CALL}) where the caller knows that
     * waiting helps. Not in this form: a refusal of the request itself - an unknown session, a body over the limit, a
     * workspace that is no string to route by - which says what is wrong with it, as a tool's own check of its
     * arguments does; and an EDT's refusal of the proxy's credentials, which is that EDT's answer, said as such.
     *
     * @param why what kept it back: a sentence without its final period, whose first letter this capitalises
     * @param retryMayHelp whether repeating the same call can meet another answer: only then is a {@code tools/call}
     *            told that retrying is safe
     * @param toolCall whether the request is a {@code tools/call}
     * @return the text
     */
    static String notSent(String why, boolean retryMayHelp, boolean toolCall)
    {
        if (!toolCall)
        {
            return sentence(why) + " " + NOTHING_RAN; //$NON-NLS-1$
        }
        return sentence(why) + " " + NOT_SENT + " " + (retryMayHelp ? NOTHING_RAN_RETRY_IS_SAFE : NOTHING_RAN); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * What a request that was sent and got no answer is told of its outcome, after a sentence that says what happened.
     * A {@code tools/call} is told what its tool may have done and where to look; a request of another method runs
     * no tool, so it is told only that its outcome is unknown - nothing of a tool that writes, and no call for
     * {@link #TOOL_GET_MCP_HISTORY} to show.
     *
     * @param toolCall whether the request is a {@code tools/call}
     * @return {@link #OUTCOME_UNKNOWN_SEE_HISTORY} or {@link #OUTCOME_UNKNOWN_NO_TOOL}
     */
    static String outcomeUnknown(boolean toolCall)
    {
        return toolCall ? OUTCOME_UNKNOWN_SEE_HISTORY : OUTCOME_UNKNOWN_NO_TOOL;
    }

    /**
     * @param seconds the wait
     * @return {@link #RETRY_SAME_CALL_IN} of it
     */
    static String retrySameCallIn(long seconds)
    {
        return String.format(Locale.ROOT, RETRY_SAME_CALL_IN, seconds);
    }

    /**
     * @param why a sentence without its capital and its final period
     * @return it, as the sentence it is
     */
    static String sentence(String why)
    {
        return Character.toUpperCase(why.charAt(0)) + why.substring(1) + "."; //$NON-NLS-1$
    }

    /** What an answer larger than the proxy can hold exceeds: a format of that limit in bytes. */
    static final String OVER_BUFFER_LIMIT = "exceeds the %d-byte limit the proxy can buffer"; //$NON-NLS-1$

    /**
     * An answer the proxy reads itself ({@code tools/list}, a project listing) that is larger than it can hold: a
     * format of what it answered, which EDT and the limit in bytes, without a final period. Such a request runs
     * nothing, so it says no outcome; a call that waited for it adds that it was not sent. What to do follows it:
     * {@link #CALL_EDT_DIRECTLY}.
     */
    static final String RESPONSE_TOO_LARGE = "Response to '%s' from the %s " + OVER_BUFFER_LIMIT; //$NON-NLS-1$

    /** What to do after {@link #RESPONSE_TOO_LARGE}: a clause without its capital and its final period. */
    static final String CALL_EDT_DIRECTLY = "call that EDT directly for a result this large"; //$NON-NLS-1$

    /** How an EDT's error answer to the proxy's {@code initialize} is said, after the EDT's label; its words follow. */
    static final String REFUSED_SESSION = "refused the proxy's session"; //$NON-NLS-1$

    /**
     * How an EDT's refusal or tool error answering a project listing is said, after the EDT's label; its words
     * follow.
     */
    static final String REFUSED_PROJECT_LISTING = "refused the project listing"; //$NON-NLS-1$

    /**
     * How a project listing an EDT gave no answer to is said, after the EDT's label; how it went unanswered follows,
     * when the proxy knows.
     */
    static final String UNANSWERED_PROJECT_LISTING = "did not answer the project listing"; //$NON-NLS-1$

    /**
     * How a live EDT whose health probe timed out is said, after the EDT's label: why its projects are unknown, as
     * {@link #UNANSWERED_PROJECT_LISTING} says it of a listing.
     */
    static final String UNANSWERED_HEALTH_PROBE = "did not answer its health probe in time"; //$NON-NLS-1$

    /**
     * How a live EDT whose health check reports it not ready is said, after the EDT's label: why its projects are
     * unknown, as {@link #UNANSWERED_PROJECT_LISTING} says it of a listing.
     */
    static final String NOT_READY_BY_HEALTH_CHECK = "reports through its health check that it is not ready"; //$NON-NLS-1$

    private McpWire()
    {
        // Constants, and the sentences built of them
    }
}
