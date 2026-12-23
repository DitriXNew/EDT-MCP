/**
 * Copyright (c) 2025 DitriX
 */
package com.ditrix.edt.mcp.server.protocol;

import java.util.Set;

import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.Version;

/**
 * MCP protocol constants.
 * Implements MCP 2025-11-25 specification.
 */
public final class McpConstants
{
    /** Maximum user-authored signal text retained in a tool result, including the ellipsis. */
    public static final int MAX_USER_SIGNAL_MESSAGE_CHARS = 512;

    /**
     * Maximum serialized growth when {@code userSignal} is added to a non-empty JSON object.
     * The fixed member {@code ,"userSignal":{"type":"BACKGROUND","message":""}} is 48
     * characters (BACKGROUND is the longest enum token), and any one of the 512 retained UTF-16
     * characters may require a six-character JSON Unicode escape: {@code 48 + 512 * 6 = 3120}.
     * XML paging reserves exactly this amount before the protocol can append the member.
     */
    public static final int MAX_USER_SIGNAL_JSON_AUGMENTATION_CHARS =
        48 + MAX_USER_SIGNAL_MESSAGE_CHARS * 6;

    /**
     * Maximum Markdown growth after tool execution: the fixed
     * {@code \n\n---\n**USER SIGNAL:** } banner is 23 characters and the retained message is at
     * most 512, so {@code 23 + 512 = 535}. DCS Markdown paging reserves this exact headroom.
     */
    public static final int MAX_MARKDOWN_USER_SIGNAL_AUGMENTATION_CHARS =
        23 + MAX_USER_SIGNAL_MESSAGE_CHARS;

    /** JSON-RPC version */
    public static final String JSONRPC_VERSION = "2.0"; //$NON-NLS-1$

    /** MCP protocol version - updated to 2025-11-25 */
    public static final String PROTOCOL_VERSION = "2025-11-25"; //$NON-NLS-1$

    /**
     * MCP protocol versions this server is compatible with, latest first.
     * Per the MCP spec, during {@code initialize} the server echoes the client's
     * requested version only when it is one of these; for an unsupported (e.g.
     * future) version the server responds with its latest supported version
     * ({@link #PROTOCOL_VERSION}, the first entry). The ordering reflects
     * newest-to-oldest. Backed by an insertion-ordered, unmodifiable set.
     */
    public static final Set<String> SUPPORTED_VERSIONS = McpVersions.LEGACY;

    /**
     * Returns {@code true} when {@code version} is a protocol version this server
     * supports (see {@link #SUPPORTED_VERSIONS}).
     *
     * @param version the client-requested protocol version (may be {@code null})
     * @return whether the version is supported
     */
    public static boolean isSupportedVersion(String version)
    {
        return version != null && SUPPORTED_VERSIONS.contains(version);
    }
    
    /** Server name */
    public static final String SERVER_NAME = "edt-mcp-server"; //$NON-NLS-1$
    
    /** The {@code clientInfo.name} the Multi-EDT proxy initializes each of its sessions with. */
    public static final String PROXY_CLIENT_NAME = "edt-mcp-proxy"; //$NON-NLS-1$

    /** Plugin author */
    public static final String AUTHOR = "DitriX, Diversus23, Jimmo910"; //$NON-NLS-1$
    
    /** Plugin version - read from Bundle-Version at runtime, set by tycho-versions-plugin */
    public static final String PLUGIN_VERSION;

    static
    {
        org.osgi.framework.Bundle bundle = FrameworkUtil.getBundle(McpConstants.class);
        if (bundle != null)
        {
            Version v = bundle.getVersion();
            PLUGIN_VERSION = v.getMajor() + "." + v.getMinor() + "." + v.getMicro(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        else
        {
            PLUGIN_VERSION = "unknown"; //$NON-NLS-1$
        }
    }
    
    // JSON-RPC error codes
    /** Parse error */
    public static final int ERROR_PARSE = -32700;
    
    /** Invalid request */
    public static final int ERROR_INVALID_REQUEST = -32600;
    
    /** Method not found */
    public static final int ERROR_METHOD_NOT_FOUND = -32601;
    
    /** Invalid params */
    public static final int ERROR_INVALID_PARAMS = -32602;
    
    /** Internal error */
    public static final int ERROR_INTERNAL = -32603;

    /** The stdio bridge cannot serve a request without an attached EDT, or lost EDT while it was outstanding. */
    public static final int ERROR_NOT_ATTACHED = -32002;

    /**
     * A client has as many requests outstanding as it may have: a request that is not a {@code tools/call} refused
     * so, before anything of it ran. A {@code tools/call} refused so is answered with a tool result instead
     * ({@code JsonRpcResponse.toolRefusal}).
     */
    public static final int ERROR_TOO_MANY_REQUESTS = -32000;
    
    // HTTP Headers
    /** MCP Protocol Version header */
    public static final String HEADER_PROTOCOL_VERSION = "MCP-Protocol-Version"; //$NON-NLS-1$
    
    /** The id of the last event an SSE client received, sent when it opens the stream again */
    public static final String HEADER_LAST_EVENT_ID = "Last-Event-ID"; //$NON-NLS-1$

    /** MCP Session ID header */
    public static final String HEADER_SESSION_ID = "MCP-Session-Id"; //$NON-NLS-1$
    
    // MCP methods
    /** Initialize method */
    public static final String METHOD_INITIALIZE = "initialize"; //$NON-NLS-1$
    
    /**
     * What the name of every MCP notification starts with. A message of such a method that carries an id is a
     * request for a method this server does not have.
     */
    public static final String NOTIFICATION_PREFIX = "notifications/"; //$NON-NLS-1$

    /** Initialized notification */
    public static final String METHOD_INITIALIZED = "notifications/initialized"; //$NON-NLS-1$

    /**
     * The client stopped waiting for one of its requests ({@code params.requestId}). A notification:
     * nothing is sent back, neither for it nor for the cancelled request.
     */
    public static final String METHOD_CANCELLED = "notifications/cancelled"; //$NON-NLS-1$

    /**
     * Client-requested host shutdown. A plugin extension to MCP, not a protocol method: it is
     * accepted only by a host that armed a shutdown channel ({@code StdioHostApplication}), and it
     * is answered with {@link #METHOD_HOST_SHUTDOWN_ACCEPTED} or {@link #METHOD_HOST_SHUTDOWN_REFUSED}
     * before the host starts closing, so a caller can tell "this host is going down" from "this host
     * will not go down" instead of guessing from a timeout.
     */
    public static final String METHOD_HOST_SHUTDOWN = "notifications/host_shutdown"; //$NON-NLS-1$

    /**
     * The host accepted {@link #METHOD_HOST_SHUTDOWN} and is draining. Sent immediately, before any
     * cleanup, so a caller can wait for the process exit with a full budget instead of racing it.
     */
    public static final String METHOD_HOST_SHUTDOWN_ACCEPTED = "notifications/host_shutdown_accepted"; //$NON-NLS-1$

    /**
     * The host will not shut down - an interactive EDT has no shutdown channel, or the request
     * could not be resolved. The host keeps running and must never be force-killed on this answer.
     */
    public static final String METHOD_HOST_SHUTDOWN_REFUSED = "notifications/host_shutdown_refused"; //$NON-NLS-1$

    /** The host finished its cleanup; carries the boolean {@code success} of the full save. */
    public static final String METHOD_HOST_SHUTDOWN_COMPLETE = "notifications/host_shutdown_complete"; //$NON-NLS-1$
    
    /** Tools list method */
    public static final String METHOD_TOOLS_LIST = "tools/list"; //$NON-NLS-1$
    
    /** Tools call method */
    public static final String METHOD_TOOLS_CALL = "tools/call"; //$NON-NLS-1$

    /** Resources list method (serves the per-tool guide:// documents) */
    public static final String METHOD_RESOURCES_LIST = "resources/list"; //$NON-NLS-1$

    /** Resources read method (returns the Markdown body of one guide:// document) */
    public static final String METHOD_RESOURCES_READ = "resources/read"; //$NON-NLS-1$

    public static final String POST_DISCONNECTED = "POST response stream disconnected."; //$NON-NLS-1$

    /** Ping utility method (MCP basic utilities): respond promptly with an empty result {}. */
    public static final String METHOD_PING = "ping"; //$NON-NLS-1$

    /** The server's tool list changed: a client reads it again with {@link #METHOD_TOOLS_LIST}. */
    public static final String METHOD_TOOLS_LIST_CHANGED = "notifications/tools/list_changed"; //$NON-NLS-1$

    // Refusals of a connection's messages, the same text on every transport. Compile-time constants: the stdio
    // bridge runs without this class and gets them inlined.
    /** A frame that is not JSON ({@link #ERROR_PARSE}). */
    public static final String REFUSAL_INVALID_JSON = "Invalid JSON"; //$NON-NLS-1$

    /** The message an HTTP method an endpoint does not serve is answered with ({@code 405}). */
    public static final String REFUSAL_METHOD_NOT_ALLOWED = "Method not allowed"; //$NON-NLS-1$

    /** A message that is not a JSON-RPC 2.0 message naming a method ({@link #ERROR_INVALID_REQUEST}). */
    public static final String REFUSAL_INVALID_REQUEST = "Invalid JSON-RPC request"; //$NON-NLS-1$

    /** A request for a method this server does not have ({@link #ERROR_METHOD_NOT_FOUND}). */
    public static final String REFUSAL_METHOD_NOT_FOUND = "Method not found"; //$NON-NLS-1$

    /** A second {@code initialize} on one connection. */
    public static final String REFUSAL_ALREADY_INITIALIZED = "Already initialized"; //$NON-NLS-1$

    /** A request before the connection completed its handshake. */
    public static final String REFUSAL_NOT_INITIALIZED = "Initialize this MCP connection first"; //$NON-NLS-1$

    /** A request without the session header, on an HTTP transport that issues sessions. */
    public static final String REFUSAL_MISSING_SESSION =
        "Missing " + HEADER_SESSION_ID + " header - call initialize first and send back the id it returns."; //$NON-NLS-1$ //$NON-NLS-2$

    /** A request naming a session that is not, or no longer, open: a format of the session id. */
    public static final String REFUSAL_UNKNOWN_SESSION = "Unknown or expired session '%s' - call initialize again."; //$NON-NLS-1$

    /** A request body over the transport's limit: a format of that limit in bytes. */
    public static final String REFUSAL_BODY_TOO_LARGE = "Request body exceeds the %d-byte limit"; //$NON-NLS-1$

    /** A new session past the registry's limit ({@link #ERROR_INTERNAL}): a format of that limit. */
    public static final String REFUSAL_SESSION_LIMIT = "Session limit reached (%d); close idle sessions with DELETE /mcp and retry."; //$NON-NLS-1$

    /** A {@code tools/call} without a tool name ({@link #ERROR_INVALID_PARAMS}). */
    public static final String REFUSAL_NO_TOOL_NAME = "Invalid params.name: provide a non-blank tool name from tools/list."; //$NON-NLS-1$

    /** A {@code tools/call} of a tool this server does not have ({@link #ERROR_METHOD_NOT_FOUND}): a format of its name. */
    public static final String REFUSAL_TOOL_NOT_FOUND = "Tool not found: %s"; //$NON-NLS-1$

    /** A request that repeats the id of another of the client's outstanding requests ({@link #ERROR_INVALID_REQUEST}). */
    public static final String REFUSAL_DUPLICATE_ID = "Duplicate outstanding request id"; //$NON-NLS-1$

    /** A request past the most a client of the stdio bridge may have outstanding; what that means for a call follows. */
    public static final String REFUSAL_TOO_MANY_OUTSTANDING = "Too many outstanding EDT requests."; //$NON-NLS-1$

    /** A request other than a tool call while the stdio bridge has no EDT attached ({@link #ERROR_NOT_ATTACHED}). */
    public static final String REFUSAL_NOT_ATTACHED = "EDT is not attached. Call a tool to start or attach EDT."; //$NON-NLS-1$

    /** What an error says when whoever raised it gave no message. */
    public static final String UNKNOWN_ERROR = "Unknown error"; //$NON-NLS-1$

    // What a call is told about its operation: the same words on every transport and, through McpWire, from the
    // proxy. Each variant is built from a core above it, so no second wording of one fact exists. Compile-time
    // constants (the stdio bridge gets them inlined), and without a ';' (MirroredSourcesTest reads up to the first).
    /** The operation provably did not begin; alone where repeating the same call meets the same answer. */
    public static final String NOTHING_RAN = "Nothing ran."; //$NON-NLS-1$

    /** {@link #NOTHING_RAN}, where repeating the same call can succeed. */
    public static final String NOTHING_RAN_RETRY_IS_SAFE = NOTHING_RAN + " Retrying is safe, even for a tool that writes."; //$NON-NLS-1$

    /** The write began and was rolled back, and nothing else of the call committed. */
    public static final String NOTHING_WRITTEN = "Nothing was written."; //$NON-NLS-1$

    /** {@link #NOTHING_WRITTEN} where repeating the same call can succeed; ends as {@link #NOTHING_RAN_RETRY_IS_SAFE}. */
    public static final String NOTHING_WRITTEN_RETRY_IS_SAFE = NOTHING_WRITTEN
        + " Retrying is safe, even for a tool that writes."; //$NON-NLS-1$

    /** That the outcome of a request that was sent is not known: the head every variant of it opens with. */
    public static final String OUTCOME_IS_UNKNOWN = "Its outcome is unknown"; //$NON-NLS-1$

    /**
     * {@link #OUTCOME_IS_UNKNOWN}, said to a request other than a tool call: it runs no tool, so nothing of a tool
     * that writes or of the history of calls follows ({@link AgentTexts#outcomeUnknown}).
     */
    public static final String OUTCOME_UNKNOWN_NO_TOOL = OUTCOME_IS_UNKNOWN + "."; //$NON-NLS-1$

    /**
     * The operation may have begun and its end is not known - said after a sentence that says what happened. It
     * may still run after the answer on every transport: losing the connection to EDT does not stop it.
     */
    public static final String OUTCOME_UNKNOWN = OUTCOME_IS_UNKNOWN + ": it may still be running, may have finished " //$NON-NLS-1$
        + "or may have failed, and a write may already have committed. " //$NON-NLS-1$
        + "Before repeating a tool that writes, verify the state of the project it works on."; //$NON-NLS-1$

    public static final String TOOL_GET_PROJECT_ERRORS = "get_project_errors"; //$NON-NLS-1$

    /** The tool that lists the calls an EDT ran and how they ended. */
    public static final String TOOL_GET_MCP_HISTORY = "get_mcp_history"; //$NON-NLS-1$

    /** The tool that tells busy work from a jammed BM gate; named in the hint of a refusal made while it waits. */
    public static final String TOOL_GET_BM_ACTIVITY = "get_bm_activity"; //$NON-NLS-1$

    /** Where to look after {@link #OUTCOME_UNKNOWN}; the proxy adds which EDT to ask. */
    public static final String SEE_HISTORY = TOOL_GET_MCP_HISTORY + " shows this call and how it ended if history recorded it."; //$NON-NLS-1$

    /** {@link #OUTCOME_UNKNOWN} and where to look. */
    public static final String OUTCOME_UNKNOWN_SEE_HISTORY = OUTCOME_UNKNOWN + " " + SEE_HISTORY; //$NON-NLS-1$

    /**
     * What a call is told when its operation failed after it began - the tool threw, or its answer could not be built:
     * it may have changed something, so nothing here invites a blind retry. The failure's own message may follow.
     */
    public static final String EXECUTION_FAILED = "EDT tool execution failed. " + OUTCOME_UNKNOWN_SEE_HISTORY; //$NON-NLS-1$

    /**
     * Why a call whose operation may still run is answered now: the tail of the sentence that says what happened,
     * before {@link #OUTCOME_UNKNOWN}.
     */
    public static final String ENDS_THE_WAIT = ", so this response ends the wait."; //$NON-NLS-1$

    /**
     * When to repeat a call that did not run: the one wording of it, a sentence's head. When follows:
     * {@link #RETRY_SAME_CALL_IN}, {@link #RETRY_SAME_CALL_LATER}, {@link #ASK_USER_THEN_RETRY}, or words of the site.
     */
    public static final String RETRY_SAME_CALL = "Retry the same call"; //$NON-NLS-1$

    /** {@link #RETRY_SAME_CALL} after a wait that is known: a format of it in seconds. */
    public static final String RETRY_SAME_CALL_IN = RETRY_SAME_CALL + " in about %d seconds."; //$NON-NLS-1$

    /** {@link #RETRY_SAME_CALL} after a wait that is not known: what holds the call up ends by itself. */
    public static final String RETRY_SAME_CALL_LATER = RETRY_SAME_CALL + " in a little while."; //$NON-NLS-1$

    /** {@link #RETRY_SAME_CALL} once the user has done something: a format of what to ask the user to do. */
    public static final String ASK_USER_THEN_RETRY = "Ask the user to %s. " + RETRY_SAME_CALL + " once that is done."; //$NON-NLS-1$ //$NON-NLS-2$

    /** An uncertain EDT process state; the tool call did not run, but another launch could duplicate EDT. */
    public static final String EDT_STARTUP_UNCERTAIN = "EDT may already have started. " //$NON-NLS-1$
        + OUTCOME_UNKNOWN_NO_TOOL + " " + RETRY_SAME_CALL_IN //$NON-NLS-1$
        + " Do not start EDT manually until you have confirmed" //$NON-NLS-1$
        + " that it is not running for this workspace."; //$NON-NLS-1$

    /** The stdio bridge is attaching to a live EDT: the fact, before when to retry and what that means for the call. */
    public static final String EDT_CONNECTING = "EDT is connecting."; //$NON-NLS-1$

    /** A draining headless EDT admits no new operation: the fact, before what it means for the call. */
    public static final String HOST_SHUTTING_DOWN = "Headless EDT is shutting down."; //$NON-NLS-1$

    /**
     * EDT's MCP server is stopping its listener - in the windowed IDE as much as in a headless EDT, so not
     * {@link #HOST_SHUTTING_DOWN}: what a request it can no longer serve is told.
     */
    public static final String SERVER_STOPPING = "EDT's MCP server is stopping."; //$NON-NLS-1$

    /**
     * {@link #SERVER_STOPPING}, said of a call it ended: why {@link #EDT_DID_NOT_START} the call's operation, or the
     * head of {@link #SERVER_STOPPED_WHILE_RUNNING}.
     */
    public static final String SERVER_STOPPED = "EDT's MCP server stopped"; //$NON-NLS-1$

    /**
     * {@link #SERVER_STOPPED} while the call's operation ran: a format of the tool's name, the sentence that says so;
     * {@link #OUTCOME_UNKNOWN} follows.
     */
    public static final String SERVER_STOPPED_WHILE_RUNNING = SERVER_STOPPED + " while the EDT operation '%s' was running" //$NON-NLS-1$
        + ENDS_THE_WAIT;

    /**
     * EDT did not begin a call's operation: a format of which call and why. What that means for the call follows -
     * {@link #NOTHING_RAN_RETRY_IS_SAFE} - and, where slots were taken, what holds them.
     */
    public static final String EDT_DID_NOT_START = "EDT did not start %s: %s."; //$NON-NLS-1$

    /** Staged export cancellation differs from an unbounded native export to the final destination. */
    public static final String EXPORT_CANCELLATION_GUIDANCE =
        "After commit, cancel_job returns alreadyCommitted. Owner deadline prevents new retry/publication; " //$NON-NLS-1$
            + "an in-flight native call may continue, then its unpublished staging is discarded. " //$NON-NLS-1$
            + "Publication already in flight may complete; published output is not rolled back."; //$NON-NLS-1$

    /** A per-call wait is independent of the staged export owner's total budget. */
    public static final String EXPORT_ACCEPTED =
        "Accepted export. Poll get_job_status until terminal; per-call wait expiry does not cancel export. " //$NON-NLS-1$
            + "Before commit, cancel_job can prevent export handoff. " + EXPORT_CANCELLATION_GUIDANCE; //$NON-NLS-1$

    /** The build owner waits for the native build to end; a stop between objects is never offered to callers. */
    public static final String BUILD_EXTERNAL_OBJECTS_ACCEPTED =
        "Accepted external object build. Poll get_job_status until terminal; per-call wait expiry does not cancel " //$NON-NLS-1$
            + "the build. Before commit, cancel_job can prevent the build; after commit cancel_job returns " //$NON-NLS-1$
            + "alreadyCommitted and the job reports only after the native build has ended."; //$NON-NLS-1$

    /** Only the native invocation or publication already in flight can outlive the revoked export owner. */
    public static final String EXPORT_COMPLETION_UNOBSERVABLE =
        "Export completion is unobservable%s. An in-flight native call may continue; " //$NON-NLS-1$
            + "once it returns, unpublished staging is discarded. Revoked work cannot begin retry or publication. " //$NON-NLS-1$
            + "Filesystem publication already in flight may complete; published output is not rolled back. " //$NON-NLS-1$
            + "The project and destination remain reserved until the platform job ends. " //$NON-NLS-1$
            + "Wait for EDT to settle, inspect outputPath and the EDT Error Log before retrying " //$NON-NLS-1$
            + "export_configuration_to_xml into a fresh directory."; //$NON-NLS-1$

    /**
     * EDT refuses every XML export while it lists a project whose start was abandoned: a format of the unstarted
     * projects and of EDT's failure. Nothing of the export ran.
     */
    public static final String EXPORT_BLOCKED_BY_UNSTARTED_PROJECT =
        "The export did not start: EDT failed before it wrote anything, and it lists a temporary comparison project " //$NON-NLS-1$
            + "that is not started: %s. EDT's failure: %s. EDT locks every project it lists before an XML export, and " //$NON-NLS-1$
            + "a project whose start was abandoned cannot be locked. Nothing is in flight and " //$NON-NLS-1$
            + "outputPath is unchanged. If a comparison is being opened right now, retry when it is up. Otherwise the " //$NON-NLS-1$
            + "project was left behind by a comparison stopped while it was starting, and every XML export fails " //$NON-NLS-1$
            + "until EDT is restarted: restart EDT, then retry."; //$NON-NLS-1$

    /**
     * A destination whose whole-directory replacement would destroy the workspace, a project or the home directory: a
     * format of outputPath and the location it overlaps.
     */
    public static final String EXPORT_PROTECTED_DESTINATION =
        "outputPath '%s' overlaps a protected location ('%s'): it is or contains the EDT workspace or an EDT " //$NON-NLS-1$
            + "project, lies inside the workspace .metadata, or is the user home directory. Pass a separate " //$NON-NLS-1$
            + "directory (a subfolder inside the workspace or a project is allowed)."; //$NON-NLS-1$

    /**
     * The existing destination holds entries a new export would not rewrite: a format of outputPath and the entries.
     * Publication replaces the directory as a whole, so it never removes content that is not part of an export.
     */
    public static final String EXPORT_FOREIGN_DESTINATION =
        "outputPath '%s' holds entries that are not part of a 1C XML export: %s. " //$NON-NLS-1$
            + "Export replaces the whole directory, so it publishes only over an empty directory or a previous XML " //$NON-NLS-1$
            + "export. Use an empty or new directory."; //$NON-NLS-1$

    /**
     * The existing destination holds top-level links (symbolic links, junctions or other reparse points): a format of
     * outputPath and the entries. Replacing it could reach content outside the directory, so it is never replaced.
     */
    public static final String EXPORT_LINKED_DESTINATION =
        "outputPath '%s' holds links (symbolic links, junctions or reparse points): %s. " //$NON-NLS-1$
            + "Export never replaces a directory with links in it. Use an empty or new directory."; //$NON-NLS-1$

    /**
     * The existing destination has export-like entries but no regular top-level Configuration.xml, so nothing proves it
     * is a previous export: a format of outputPath.
     */
    public static final String EXPORT_NOT_PREVIOUS_EXPORT =
        "outputPath '%s' is not empty and has no regular top-level Configuration.xml, so it is not a previous 1C XML " //$NON-NLS-1$
            + "export. Export replaces the whole directory, so it publishes only over an empty directory or a " //$NON-NLS-1$
            + "previous XML export. Use an empty or new directory."; //$NON-NLS-1$

    /** Prefixes a destination refusal found after the old output was renamed aside and then restored. */
    public static final String EXPORT_DESTINATION_CHANGED_RESTORED =
        "outputPath changed while it was being replaced; previous output was restored. "; //$NON-NLS-1$

    /** Follows a publication failure whose filesystem state is fully known: nothing of the new export is visible. */
    public static final String EXPORT_NOT_PUBLISHED =
        "The new export was not published: staged files are discarded and outputPath keeps its previous content."; //$NON-NLS-1$

    /** Publication is known even when removing the retired output fails. */
    public static final String EXPORT_RETIRED_CLEANUP_WARNING =
        "Warning: export is published; previous-output cleanup is incomplete at '%s'. " //$NON-NLS-1$
            + "Inspect the published export before removing that retired directory."; //$NON-NLS-1$

    /** The owner may return while retirement cleanup still holds the platform reference. */
    public static final String EXPORT_RETIRED_CLEANUP_PENDING =
        "Export is published; previous-output cleanup is pending at '%s'."; //$NON-NLS-1$

    /**
     * A call's deadline passed before its operation ended: a format of the tool's name and the deadline in s, a
     * sentence's head; {@link #ENDS_THE_WAIT} and {@link #OUTCOME_UNKNOWN} follow.
     */
    public static final String OPERATION_DID_NOT_FINISH = "The EDT operation '%s' did not finish within %d s"; //$NON-NLS-1$

    /**
     * After {@link #OPERATION_DID_NOT_FINISH} and {@link #ENDS_THE_WAIT}: the operation's deadline closed before it was
     * admitted to change anything. Admission to a change and the deadline are one atomic check, so a closed deadline
     * also keeps the change from beginning after this answer.
     */
    public static final String CHANGED_NOTHING = "It had not begun to change anything, " //$NON-NLS-1$
        + "and its closed deadline keeps it from beginning now: nothing was changed. " //$NON-NLS-1$
        + "Read-only work it started may still finish in EDT. " //$NON-NLS-1$
        + "Retrying is safe."; //$NON-NLS-1$

    /** The stdio bridge lost its connection to EDT: a sentence's head, followed by when, or by its end. */
    public static final String EDT_DISCONNECTED = "EDT disconnected"; //$NON-NLS-1$

    /**
     * What a call of the stdio bridge is told while the connection it would use has dropped and no attach has ended
     * since: repeating the call attaches again, so it is worth repeating, not only safe.
     */
    public static final String DISCONNECTED = EDT_DISCONNECTED + ". " + RETRY_SAME_CALL + " to reconnect. " //$NON-NLS-1$ //$NON-NLS-2$
        + NOTHING_RAN_RETRY_IS_SAFE;

    /**
     * What a request the stdio bridge sent to EDT is told when the connection drops before EDT answers it: it is never
     * sent again. What that means for its outcome follows ({@link AgentTexts#outcomeUnknown}).
     */
    public static final String DISCONNECTED_NOT_REPLAYED = EDT_DISCONNECTED
        + " during the request, and the bridge has not replayed it."; //$NON-NLS-1$

    /** URI scheme prefix for a per-tool how-to guide resource ({@code guide://<toolName>}) */
    public static final String GUIDE_URI_SCHEME = "guide://"; //$NON-NLS-1$

    /**
     * Name of the on-demand tool-guide tool. Lives here (not only on the tool impl) so
     * the protocol layer can reference it without depending on {@code tools.impl}.
     */
    public static final String TOOL_GET_TOOL_GUIDE = "get_tool_guide"; //$NON-NLS-1$

    /**
     * The working rules every client receives as the {@code instructions} of the initialize result. The proxy sends the
     * same text ({@code McpWire.SERVER_INSTRUCTIONS}, compared by {@code MirroredSourcesTest}).
     */
    public static final String SERVER_INSTRUCTIONS =
        "Work on the project's metadata and code only through this server's tools. " //$NON-NLS-1$
        + "Do not read or edit the project's files on disk unless the user explicitly says so. " //$NON-NLS-1$
        + "If a task cannot be done through the tools and only the files are left, stop and tell the user " //$NON-NLS-1$
        + "instead of working around the tools. " //$NON-NLS-1$
        + "Offer to file an issue at https://github.com/DitriXNew/EDT-MCP/issues/new/choose (Bug or Feature form) " //$NON-NLS-1$
        + "that names the tools, the exact calls with their arguments, the exact answers, " //$NON-NLS-1$
        + "the EDT and plugin versions from get_server_status, and the configuration language. " //$NON-NLS-1$
        + "For a tool's full parameters and examples, call get_tool_guide(\"<tool>\"). " //$NON-NLS-1$
        + "For workflows, read the skill:// resources from resources/list."; //$NON-NLS-1$

    /** Name of the server-status tool: the protocol layer sends it no notice of a modal dialog (see above). */
    public static final String TOOL_GET_SERVER_STATUS = "get_server_status"; //$NON-NLS-1$

    /** Name of the tool that answers EDT's modal dialogs: the protocol layer sends it no notice of one (see above). */
    public static final String TOOL_EDT_DIALOG = "edt_dialog"; //$NON-NLS-1$

    /** The largest frame of the IPC connection and the stdio bridge, in mebibytes: the unit it is stated in. */
    private static final int FRAME_LIMIT_MIB = 16;

    /** The largest frame of the IPC connection and the stdio bridge, in bytes, its newline not counted. */
    public static final int FRAME_LIMIT_BYTES = FRAME_LIMIT_MIB * 1024 * 1024;

    /** {@link #FRAME_LIMIT_BYTES} as it is written for people. */
    public static final String FRAME_LIMIT = FRAME_LIMIT_MIB + " MiB"; //$NON-NLS-1$

    /** The one wording of the frame-limit fact; what exceeds the limit is said before it. */
    private static final String EXCEEDS_FRAME_LIMIT = "exceeds the " + FRAME_LIMIT + " frame limit"; //$NON-NLS-1$ //$NON-NLS-2$

    /** What reading or writing a frame past {@link #FRAME_LIMIT_BYTES} fails with, on either side of a connection. */
    public static final String FRAME_EXCEEDS_FRAME_LIMIT = "The frame " + EXCEEDS_FRAME_LIMIT + "."; //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * The fact a request of the stdio bridge is told when the answer it would get does not fit a frame
     * ({@link #ERROR_INTERNAL}); the bridge follows it with what became of the request. A compile-time constant, like
     * the refusals above.
     */
    public static final String ANSWER_EXCEEDS_FRAME_LIMIT = "The answer to this request " + EXCEEDS_FRAME_LIMIT + "."; //$NON-NLS-1$ //$NON-NLS-2$

    /** What a tool call that is too large to send to EDT under the stdio bridge's own request id is told. */
    public static final String NOT_SENT_TOO_LARGE = "The bridge could not send this call to EDT: with the bridge's own " //$NON-NLS-1$
        + "request id its frame " + EXCEEDS_FRAME_LIMIT + ". " + NOTHING_RAN + " Send less data in one call."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    /** The longest {@code reason} of a client's cancellation that is passed on to EDT. */
    public static final int MAX_RELAYED_REASON_CHARS = 1024;

    private McpConstants()
    {
        // Utility class
    }
}
