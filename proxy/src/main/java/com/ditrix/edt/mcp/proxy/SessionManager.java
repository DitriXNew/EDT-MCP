/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.proxy;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.HashMap;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.time.Duration;

/**
 * Tracks the proxy's OWN client-facing MCP sessions.
 *
 * <p>The proxy terminates the MCP session layer itself: an {@code initialize} request is
 * answered by the proxy with a fresh proxy-issued {@code Mcp-Session-Id}, independent of any
 * backend session (each {@code Backend} maintains its own handshake with its EDT instance).
 * This mirrors the plugin's transport, where the session id is minted by
 * {@code McpHttpHandler} on initialize.</p>
 *
 * <p>Each session also remembers whether ITS client accepts {@code structuredContent}. The proxy
 * answers {@code initialize} itself, so the backends never see that capability and cannot apply
 * their own gate - and because several clients can be connected to one proxy at once, the answer
 * must be per session rather than per server.</p>
 *
 * <p>Admission and activity updates share a monitor. At capacity, reclaim sessions idle
 * for an hour before refusing a new connection, and tell {@link #onReclaim} of each one outside the monitor.
 * A session with a request in flight ({@link #enter}/{@link #leave}) is not idle, however long that request runs.
 * No sweep is needed below capacity.</p>
 */
public final class SessionManager
{
    private static final Logger LOG = Logger.getLogger(SessionManager.class.getName());

    /** Hard cap on concurrently open sessions; {@link #create()} returns {@code null} past it. */
    static final int MAX_SESSIONS = 10_000;

    /** Session id -> whether that client accepts {@code structuredContent}. */
    private final Map<String, Session> sessions = new HashMap<>();
    private final LongSupplier clock;
    private static final long IDLE = Duration.ofHours(1).toNanos();

    private record Session(boolean structured, DeliveryMode mode, long touched) {}

    /** Session id -> how many of its requests are in flight; absent at zero. */
    private final Map<String, Integer> inFlight = new HashMap<>();

    /** Told of each session reclaimed as idle: its id and endpoint. */
    private volatile BiConsumer<String, DeliveryMode> reclaimed = (id, mode) -> {
        // nobody holds anything for it
    };

    /** What a {@code DELETE} found for its session id. */
    enum Closure
    {
        /** Open on this endpoint, and closed now. */
        CLOSED,
        /** Open on the other endpoint, and kept. */
        OTHER_ENDPOINT,
        /** Open nowhere: never issued, closed before, or reclaimed as idle - on either endpoint. */
        UNKNOWN
    }

    public SessionManager()
    {
        this(System::nanoTime);
    }

    SessionManager(LongSupplier clock)
    {
        this.clock = clock;
    }

    /**
     * Sets who ends what the proxy holds for a session reclaimed as idle. It is called on the admitting thread,
     * outside this manager's monitor, and must not block; what it throws is logged.
     *
     * @param listener told of each reclaimed session's id and endpoint
     */
    void onReclaim(BiConsumer<String, DeliveryMode> listener)
    {
        reclaimed = listener;
    }

    /**
     * Creates a new client session, unless the proxy already holds {@value #MAX_SESSIONS} open
     * sessions.
     *
     * @return the freshly issued random UUID session id, or {@code null} when the session cap
     *         ({@value #MAX_SESSIONS}) has been reached
     */
    public String create()
    {
        return create(true);
    }

    /**
     * As {@link #create(boolean, DeliveryMode)}, on the {@code /mcp} endpoint.
     *
     * @param allowsStructuredContent whether this client accepts {@code structuredContent}
     * @return the session id, or {@code null} at the session cap
     */
    public String create(boolean allowsStructuredContent)
    {
        return create(allowsStructuredContent, DeliveryMode.STRUCTURED);
    }

    /**
     * Creates a new client session that remembers the client's {@code structuredContent}
     * capability, unless the proxy already holds {@value #MAX_SESSIONS} open sessions.
     *
     * @param allowsStructuredContent whether this client accepts {@code structuredContent}
     * @param mode the endpoint the session is opened on: it is known there only
     * @return the freshly issued random UUID session id, or {@code null} when the session cap
     *         ({@value #MAX_SESSIONS}) has been reached
     */
    String create(boolean allowsStructuredContent, DeliveryMode mode)
    {
        List<Map.Entry<String, DeliveryMode>> idle = new ArrayList<>();
        String sessionId = admit(allowsStructuredContent, mode, idle);
        BiConsumer<String, DeliveryMode> listener = reclaimed;
        for (Map.Entry<String, DeliveryMode> session : idle)
        {
            try
            {
                listener.accept(session.getKey(), session.getValue());
            }
            catch (RuntimeException e)
            {
                LOG.log(Level.WARNING, "Could not close the backend sessions of a client session reclaimed as idle", e); //$NON-NLS-1$
            }
        }
        return sessionId;
    }

    /** Admits a session under the monitor, collecting the idle ones reclaimed to make room. */
    private synchronized String admit(boolean allowsStructuredContent, DeliveryMode mode,
        List<Map.Entry<String, DeliveryMode>> idle)
    {
        long now = clock.getAsLong();
        if (sessions.size() >= MAX_SESSIONS)
        {
            for (Iterator<Map.Entry<String, Session>> it = sessions.entrySet().iterator(); it.hasNext();)
            {
                Map.Entry<String, Session> session = it.next();
                if (now - session.getValue().touched() >= IDLE && !inFlight.containsKey(session.getKey()))
                {
                    it.remove();
                    idle.add(Map.entry(session.getKey(), session.getValue().mode()));
                }
            }
        }
        if (sessions.size() >= MAX_SESSIONS)
        {
            return null;
        }
        String sessionId = UUID.randomUUID().toString();
        sessions.put(sessionId, new Session(allowsStructuredContent, mode, now));
        return sessionId;
    }

    /**
     * Whether the client behind a session accepts {@code structuredContent}. An unknown or
     * {@code null} session answers {@code true}: only an EXPLICIT opt-out at {@code initialize}
     * suppresses the field, so anything else keeps the long-standing permissive behaviour.
     *
     * @param sessionId the session id from the {@code Mcp-Session-Id} header (may be {@code null})
     * @return {@code false} only when that session's client explicitly opted out
     */
    public boolean allowsStructuredContent(String sessionId)
    {
        return !Boolean.FALSE.equals(capabilityOf(sessionId));
    }

    /**
     * Looks a session up ONCE, answering both "is it open?" and "does its client accept
     * {@code structuredContent}?" - so a concurrent {@code DELETE} cannot land between the two
     * questions and turn an opted-out session into a permissive unknown one.
     *
     * @param sessionId the session id from the {@code Mcp-Session-Id} header (may be {@code null})
     * @return {@code TRUE}/{@code FALSE} for an open session, or {@code null} when the id is unknown
     */
    public Boolean capabilityOf(String sessionId)
    {
        return capabilityOf(sessionId, DeliveryMode.STRUCTURED);
    }

    /**
     * As {@link #capabilityOf(String)}, on one endpoint: a session opened on the other one is unknown here, as the
     * plugin's endpoints each know only their own sessions.
     *
     * @param sessionId the session id from the {@code Mcp-Session-Id} header (may be {@code null})
     * @param mode the endpoint the request came on
     * @return {@code TRUE}/{@code FALSE} for a session open on that endpoint, or {@code null} otherwise
     */
    synchronized Boolean capabilityOf(String sessionId, DeliveryMode mode)
    {
        Session session = sessionId == null ? null : sessions.get(sessionId);
        if (session == null || session.mode() != mode)
        {
            return null;
        }
        sessions.put(sessionId, new Session(session.structured(), mode, clock.getAsLong()));
        return session.structured();
    }

    /**
     * As {@link #capabilityOf(String, DeliveryMode)}, and counts a request of the session in flight until
     * {@link #leave}: such a session is not reclaimed as idle.
     *
     * @param sessionId the session id from the {@code Mcp-Session-Id} header (may be {@code null})
     * @param mode the endpoint the request came on
     * @return the capability of a session open on that endpoint, or {@code null} - and nothing counted - otherwise
     */
    synchronized Boolean enter(String sessionId, DeliveryMode mode)
    {
        Boolean capability = capabilityOf(sessionId, mode);
        if (capability != null)
        {
            inFlight.merge(sessionId, 1, Integer::sum);
        }
        return capability;
    }

    /**
     * Ends a request counted by {@link #enter}; the session's idle time starts again from here.
     *
     * @param sessionId the session the request was counted for
     */
    synchronized void leave(String sessionId)
    {
        inFlight.computeIfPresent(sessionId, (id, count) -> count > 1 ? count - 1 : null);
        Session session = sessions.get(sessionId);
        if (session != null)
        {
            sessions.put(sessionId, new Session(session.structured(), session.mode(), clock.getAsLong()));
        }
    }

    /**
     * Checks whether a session id identifies an open session.
     *
     * @param sessionId the session id from the {@code Mcp-Session-Id} header (may be {@code null})
     * @return {@code true} when the id belongs to an open session
     */
    public boolean isValid(String sessionId)
    {
        return isValid(sessionId, DeliveryMode.STRUCTURED);
    }

    /**
     * @param sessionId the session id (may be {@code null})
     * @param mode the endpoint the request came on
     * @return {@code true} when the id belongs to a session open on that endpoint
     */
    boolean isValid(String sessionId, DeliveryMode mode)
    {
        return capabilityOf(sessionId, mode) != null;
    }

    /**
     * Closes a session. Unknown or {@code null} ids are ignored (closing is idempotent).
     *
     * @param sessionId the session id to close (may be {@code null})
     */
    public void close(String sessionId)
    {
        close(sessionId, DeliveryMode.STRUCTURED);
    }

    /**
     * Closes a session on one endpoint. A session open on the other endpoint is not closed, as the plugin's
     * {@code DELETE} closes only its own endpoint's sessions.
     *
     * @param sessionId the session id to close (may be {@code null})
     * @param mode the endpoint the {@code DELETE} came on
     * @return what the id named; a session open on the other endpoint is kept
     */
    synchronized Closure close(String sessionId, DeliveryMode mode)
    {
        Session session = sessionId == null ? null : sessions.get(sessionId);
        if (session == null)
        {
            return Closure.UNKNOWN;
        }
        if (session.mode() != mode)
        {
            return Closure.OTHER_ENDPOINT;
        }
        sessions.remove(sessionId);
        return Closure.CLOSED;
    }

    /**
     * The number of currently open client sessions.
     *
     * @return the open session count
     */
    public synchronized int activeCount()
    {
        return sessions.size();
    }
}
