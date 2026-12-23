/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * The MCP sessions this server has issued.
 *
 * <p>{@code initialize} mints a session and its id travels back in {@code Mcp-Session-Id}; every
 * later request on that connection must carry the id back, and the transport
 * ({@code McpHttpHandler}) refuses one that does not. Before this registry existed the header was
 * generated fresh per {@code initialize} response and then never read again: an id the server had
 * never issued, an id from a terminated session, and no id at all were all accepted, and
 * {@code DELETE /mcp} answered 200 while terminating nothing.</p>
 *
 * <p>Each session also remembers the {@link ClientCapabilities} ITS client declared, because the
 * capabilities are per client and the server can hold more than one at a time (an IDE plus an
 * agent, or two editor windows). Keeping them in one server-wide slot meant the last
 * {@code initialize} decided how everyone else's {@code tools/call} was formatted - structured
 * content sent to a client that opted out of it, and the reverse. The {@link McpSession} is kept here for the
 * same reason, and goes away with the session.</p>
 *
 * <p>Deliberately the same shape as the proxy's {@code SessionManager}, down to the session cap
 * and the "unknown session is permissive" rule for capabilities: the two components implement the
 * same MCP session layer, and where they disagreed the client saw the difference.</p>
 *
 * <p>Thread-safe: every method holds the registry's monitor, briefly.</p>
 */
public final class McpSessionRegistry
{
    /**
     * Hard cap on concurrently open sessions. A client may go away without {@code DELETE /mcp}, so at
     * the cap a new session closes the least recently used one without a call under way. Sessions do
     * not survive a server stop/start: the registry belongs to the running listener, and a client
     * whose session vanished is told to initialize again.
     */
    public static final int MAX_SESSIONS = 10_000;

    /**
     * One open session.
     *
     * @param capabilities what its client declared at initialize
     * @param client what its client changed for itself since
     */
    private record Open(ClientCapabilities capabilities, McpSession client) { }

    /** Session id -> the open session; least recently used first. */
    private final Map<String, Open> sessions = new LinkedHashMap<>(16, 0.75f, true);

    /** Session id -> how many of its requests are being dispatched; absent at zero. */
    private final Map<String, Integer> entered = new HashMap<>();

    private final Predicate<String> busy;
    private final Runnable onFull;
    private boolean wasFull;

    /** A registry whose sessions never have a call under way. */
    public McpSessionRegistry()
    {
        this(sessionId -> false, () -> { });
    }

    /**
     * @param busy whether a session has a call under way, so it is not closed to make room; must not block
     * @param onFull run once, when the first session is closed to make room; must not block
     */
    public McpSessionRegistry(Predicate<String> busy, Runnable onFull)
    {
        this.busy = busy;
        this.onFull = onFull;
    }

    /**
     * Opens a session for a client that has just initialized.
     *
     * @param capabilities the capabilities the client declared; {@code null} is stored as
     *            {@link ClientCapabilities#ABSENT} (the permissive default)
     * @return the freshly issued random UUID session id, or {@code null} when {@link #MAX_SESSIONS}
     *         sessions are already open and each has a call under way
     */
    public String create(ClientCapabilities capabilities)
    {
        return create(capabilities, new McpSession());
    }

    /**
     * As {@link #create(ClientCapabilities)}, for a client whose own changes are kept in {@code client}.
     *
     * @param capabilities the capabilities the client declared
     * @param client a new one, or {@link McpSession#SHARED} for a client that uses several sessions as one
     * @return the freshly issued session id, or {@code null} when there is no room
     */
    public synchronized String create(ClientCapabilities capabilities, McpSession client)
    {
        if (sessions.size() >= MAX_SESSIONS && !closeLeastRecentlyUsed())
        {
            return null;
        }
        String sessionId = UUID.randomUUID().toString();
        sessions.put(sessionId, new Open(capabilities == null ? ClientCapabilities.ABSENT : capabilities, client));
        return sessionId;
    }

    private boolean closeLeastRecentlyUsed()
    {
        for (Iterator<String> ids = sessions.keySet().iterator(); ids.hasNext();)
        {
            String id = ids.next();
            // In this order: a request leaves only after its call is under way.
            if (!entered.containsKey(id) && !busy.test(id))
            {
                ids.remove();
                if (!wasFull)
                {
                    wasFull = true;
                    onFull.run();
                }
                return true;
            }
        }
        return false;
    }

    /**
     * Looks a session up ONCE, answering both "is it open?" and "what did its client declare?" -
     * so a concurrent {@code DELETE} cannot land between the two questions and turn a session that
     * opted out of a feature into a permissive unknown one. Counts as a use of the session.
     *
     * @param sessionId the id from the {@code Mcp-Session-Id} header (may be {@code null})
     * @return that session's capabilities, or {@code null} when the id is absent or unknown
     */
    public synchronized ClientCapabilities capabilitiesOf(String sessionId)
    {
        Open open = sessionId == null ? null : sessions.get(sessionId);
        return open == null ? null : open.capabilities();
    }

    /**
     * What the client of an open session changed for itself. Counts as a use of the session.
     *
     * @param sessionId the id from the {@code Mcp-Session-Id} header (may be {@code null})
     * @return that client's session, or {@code null} when the id is absent or unknown
     */
    public synchronized McpSession clientOf(String sessionId)
    {
        Open open = sessionId == null ? null : sessions.get(sessionId);
        return open == null ? null : open.client();
    }

    /**
     * As {@link #capabilitiesOf}, and keeps an open session from being closed to make room until {@link #leave}.
     *
     * @param sessionId the id from the {@code Mcp-Session-Id} header (may be {@code null})
     * @return that session's capabilities, or {@code null} - and nothing to leave - when the id is absent or unknown
     */
    public synchronized ClientCapabilities enter(String sessionId)
    {
        ClientCapabilities capabilities = capabilitiesOf(sessionId);
        if (capabilities != null)
        {
            entered.merge(sessionId, 1, Integer::sum);
        }
        return capabilities;
    }

    /**
     * Ends what {@link #enter} began. A call the request handed off must be known to the busy test by now.
     *
     * @param sessionId the session entered; one that was not is ignored
     */
    public synchronized void leave(String sessionId)
    {
        entered.computeIfPresent(sessionId, (id, count) -> count > 1 ? count - 1 : null);
    }

    /**
     * Checks whether a session id identifies an open session.
     *
     * @param sessionId the id from the {@code Mcp-Session-Id} header (may be {@code null})
     * @return {@code true} when the id belongs to an open session
     */
    public synchronized boolean isValid(String sessionId)
    {
        return sessionId != null && sessions.containsKey(sessionId);
    }

    /**
     * Closes a session. Unknown or {@code null} ids are ignored (closing is idempotent).
     *
     * @param sessionId the session id to close (may be {@code null})
     * @return {@code true} when a session was actually open and is now closed
     */
    public synchronized boolean close(String sessionId)
    {
        return sessionId != null && sessions.remove(sessionId) != null;
    }

    /**
     * The number of currently open sessions.
     *
     * @return the open session count
     */
    public synchronized int activeCount()
    {
        return sessions.size();
    }
}
