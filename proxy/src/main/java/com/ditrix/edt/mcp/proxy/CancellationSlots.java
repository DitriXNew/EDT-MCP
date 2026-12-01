/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

// Mirrors com.ditrix.edt.mcp.server.transport.CancellationSlots of the EDT plugin, which this module does not compile against.
// Everything but this note and the package line is identical to it; MirroredSourcesTest compares the two files.
package com.ditrix.edt.mcp.proxy;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiPredicate;
import java.util.function.LongSupplier;

/**
 * The calls a {@code notifications/cancelled} can name, and the cancellations that arrived before their call:
 * concurrent requests reach a server in any order.
 *
 * <p>One cell per (session, id key) holds either the call in progress or the mark of an early cancellation. A
 * request id is unique only within its session, hence the pair. Registration and cancellation both go through
 * {@link ConcurrentHashMap#compute} on the cell, so neither can slip between the other's lookup and its write.
 *
 * <p>Marks are bounded three ways, because a mark is kept on a client's word alone: each lives
 * {@link #MARK_TTL_MS}, at most {@link #MARK_LIMIT} exist at once, and none is kept for an id key longer than the
 * owner allows - a mark holds its key. A cancellation that leaves no mark still reaches a call that is registered.
 *
 * <p>Depends on the JDK only, so that every process that relays cancellations can hold the same class.
 *
 * @param <C> the handle of a call in progress, compared by identity
 */
public final class CancellationSlots<C>
{
    /** How long an early cancellation waits for its call, in ms. */
    public static final long MARK_TTL_MS = 10_000L;

    /** How many early cancellations are kept at once. */
    public static final int MARK_LIMIT = 256;

    /** A cancellation that arrived before its call, with its arrival time in ms. */
    private record Mark(long at)
    {
    }

    /** Each cell is a {@link Mark} or a call handle. */
    private final ConcurrentHashMap<List<Object>, Object> cells = new ConcurrentHashMap<>();

    private final AtomicInteger marks = new AtomicInteger();

    private final AtomicLong lastPrune = new AtomicLong();

    private final int maxMarkKeyChars;

    private final LongSupplier clock;

    /**
     * @param maxMarkKeyChars the longest id key a mark may keep
     * @param clock the time in ms
     */
    public CancellationSlots(int maxMarkKeyChars, LongSupplier clock)
    {
        this.maxMarkKeyChars = maxMarkKeyChars;
        this.clock = clock;
    }

    /**
     * Makes a call reachable by a cancellation from its session - unless that session already cancelled it: the
     * mark is then consumed and the call is not registered.
     *
     * @param session the session the call belongs to; {@code null} leaves the call unregistered
     * @param idKey the key of its request id; {@code null} leaves the call unregistered
     * @param call the call
     * @return false if the call was cancelled before it arrived: it must not start
     */
    public boolean register(Object session, String idKey, C call)
    {
        List<Object> key = key(session, idKey);
        if (key == null)
        {
            return true;
        }
        long now = clock.getAsLong();
        boolean[] cancelled = new boolean[1];
        cells.compute(key, (k, cell) -> {
            if (cell instanceof Mark mark)
            {
                marks.decrementAndGet();
                if (now - mark.at() <= MARK_TTL_MS)
                {
                    cancelled[0] = true;
                    return null;
                }
            }
            return call;
        });
        return !cancelled[0];
    }

    /**
     * Removes a registered call; a newer call under the same key stays.
     *
     * @param session the session passed to {@link #register}
     * @param idKey the key passed to {@link #register}
     * @param call the call
     */
    public void unregister(Object session, String idKey, C call)
    {
        List<Object> key = key(session, idKey);
        if (key != null)
        {
            cells.computeIfPresent(key, (k, cell) -> cell == call ? null : cell);
        }
    }

    /**
     * Records a cancellation.
     *
     * @param session the session the cancellation arrived on
     * @param idKey the key of the request id it names
     * @return the call in progress it names; or {@code null} when there is none - the cancellation is then kept
     *         as a mark, so that its call never starts, unless a bound refuses the mark
     */
    @SuppressWarnings("unchecked")
    public C cancel(Object session, String idKey)
    {
        List<Object> key = key(session, idKey);
        if (key == null)
        {
            return null;
        }
        long now = clock.getAsLong();
        long last = lastPrune.get();
        // By age as well as at the limit: a mark nobody consumes must not keep its session reachable for longer
        // than its lifetime.
        if ((marks.get() >= MARK_LIMIT || now - last > MARK_TTL_MS) && lastPrune.compareAndSet(last, now))
        {
            dropMarks((k, mark) -> now - mark.at() > MARK_TTL_MS);
        }
        Object[] found = new Object[1];
        cells.compute(key, (k, cell) -> {
            if (cell instanceof Mark)
            {
                // A repeated cancellation refreshes its mark rather than adding one.
                return new Mark(now);
            }
            if (cell != null)
            {
                found[0] = cell;
                return cell;
            }
            if (idKey.length() > maxMarkKeyChars)
            {
                return null;
            }
            // Reserve before inserting, so concurrent cancellations of different ids cannot overshoot the bound.
            if (marks.incrementAndGet() > MARK_LIMIT)
            {
                marks.decrementAndGet();
                return null;
            }
            return new Mark(now);
        });
        return (C)found[0];
    }

    /**
     * Drops the marks of a session that was closed: its ids can no longer arrive.
     *
     * @param session the closed session
     */
    public void forget(Object session)
    {
        if (session != null)
        {
            dropMarks((key, mark) -> session.equals(key.get(0)));
        }
    }

    /** @return how many marks are kept */
    public int markCount()
    {
        return marks.get();
    }

    /** @return how many calls are registered */
    public int registeredCount()
    {
        return (int)cells.values().stream().filter(cell -> !(cell instanceof Mark)).count();
    }

    private void dropMarks(BiPredicate<List<Object>, Mark> which)
    {
        cells.forEach((key, cell) -> {
            if (cell instanceof Mark mark && which.test(key, mark) && cells.remove(key, cell))
            {
                marks.decrementAndGet();
            }
        });
    }

    private static List<Object> key(Object session, String idKey)
    {
        return session != null && idKey != null ? List.of(session, idKey) : null;
    }
}
