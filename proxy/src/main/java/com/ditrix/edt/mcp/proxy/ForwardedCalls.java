/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;

/**
 * The {@code tools/call} requests this proxy has forwarded and not finished, so that a
 * {@code notifications/cancelled} can follow its call to the backend that runs it - under the backend
 * session the call went out on, with the client's original request id.
 *
 * <p>One cell per (proxy session, request id): the call in flight, or the mark of a cancellation that
 * arrived before its call - concurrent POSTs reach the proxy in any order. Both sides go through
 * {@link ConcurrentHashMap#compute}, so neither can slip between the other's lookup and its write.
 *
 * <p>Each client's calls go out under that client's own backend session ({@link Backend#forward(String, String,
 * String, Backend.Dispatch, String)}), so the original request id is unique on the backend and a forwarded
 * cancellation can only reach a call of the client that sent it.
 */
final class ForwardedCalls
{
    static final long MARK_TTL_MS = 10_000L;

    static final int MARK_LIMIT = 256;

    /** The longest id key a mark keeps (see {@code McpServer.EARLY_CANCELLATION_MAX_ID_CHARS}). */
    static final int MARK_MAX_ID_CHARS = 1024;

    private sealed interface Slot permits Call, Mark { }

    /** A cancellation that arrived before its call, with its arrival time in ms. */
    private record Mark(long at) implements Slot { }

    /** A forwarded call; also the {@link Backend.Dispatch} that learns its backend session. */
    static final class Call implements Slot, Backend.Dispatch
    {
        private Backend backend;
        private boolean cancelled;
        /** Set when the proxy stops waiting on the call; read by a cancellation relay waiting in its pool. */
        private volatile boolean closed;
        private boolean sent;
        private String backendSession;

        Call(Backend backend)
        {
            this.backend = backend;
        }

        @Override
        public synchronized void beforeAttempt() throws Backend.CancelledBeforeSendException
        {
            if (cancelled)
            {
                throw new Backend.CancelledBeforeSendException();
            }
            // An attempt begins with a handshake and a workspace check, so the call is not at a backend - also
            // when an earlier attempt went out and met a session the backend no longer knew: that one was refused,
            // and a cancellation must neither wait for the retry nor follow the expired session.
            sent = false;
            backendSession = null;
        }

        @Override
        public synchronized void sending(String session) throws Backend.CancelledBeforeSendException
        {
            if (cancelled)
            {
                throw new Backend.CancelledBeforeSendException();
            }
            // From the send on the backend runs the call: a cancellation goes there, and its answer ends the
            // exchange. Until here - routing, the backend's handshake, the workspace check - it ends locally.
            sent = true;
            backendSession = session;
        }

        /** @return whether the client cancelled this call */
        synchronized boolean isCancelled()
        {
            return cancelled;
        }

        private Runnable onCancel;
        private boolean answered;

        /**
         * What ends the call's exchange when its client cancels it while no backend runs it: a call the proxy
         * serves itself, and a forwarded one until it is sent ({@link #sending}).
         *
         * @param end ends the exchange
         * @return false when the call was already cancelled: the caller ends it
         */
        synchronized boolean onCancel(Runnable end)
        {
            onCancel = end;
            return !cancelled;
        }

        /**
         * Hands a call registered before its route was known to the backend that will run it. A cancellation still
         * ends it locally until it is actually sent ({@link #sending}); from then on it is forwarded there.
         *
         * @param target the backend
         * @return false when the call was already cancelled (its exchange is ended): it must not be forwarded
         */
        synchronized boolean handOff(Backend target)
        {
            if (cancelled)
            {
                return false;
            }
            backend = target;
            return true;
        }

        private final java.util.concurrent.CountDownLatch answerWritten = new java.util.concurrent.CountDownLatch(1);

        /** @return true for the one caller that may answer the exchange: the result or the cancellation */
        synchronized boolean claimAnswer()
        {
            if (answered)
            {
                return false;
            }
            answered = true;
            return true;
        }

        /** The caller that {@link #claimAnswer claimed} the exchange has written its answer. */
        void answerWritten()
        {
            answerWritten.countDown();
        }

        /**
         * For the caller that lost {@link #claimAnswer}: waits until the winner has written its answer, so the
         * exchange is not closed under that write. Neither a timeout nor an interrupt ends the wait - either would
         * hand the exchange to its closer while the winner still writes; the winner reports from a {@code finally},
         * whatever became of its write.
         */
        void awaitAnswer()
        {
            boolean interrupted = false;
            while (true)
            {
                try
                {
                    answerWritten.await();
                    break;
                }
                catch (InterruptedException e)
                {
                    interrupted = true;
                }
            }
            if (interrupted)
            {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Where a cancellation goes: the backend, under the session its call went out on. */
    record Target(Backend backend, String session, Call call)
    {
        /** @return whether the call is still running: a cancellation for a finished one must not be sent */
        boolean stillOpen()
        {
            return call == null || !call.closed;
        }
    }

    private final ConcurrentHashMap<List<Object>, Slot> slots = new ConcurrentHashMap<>();
    private final AtomicInteger marks = new AtomicInteger();

    /** The clock of the marks; package-visible so a test can move it past their lifetime. */
    java.util.function.LongSupplier clock = System::currentTimeMillis;
    private final java.util.concurrent.atomic.AtomicLong lastPrune = new java.util.concurrent.atomic.AtomicLong();

    /**
     * Opens a forwarded call.
     *
     * @param proxySession the client's proxy session
     * @param id the request id
     * @param backend the backend it goes to
     * @return the call, or {@code null} when its session already cancelled it: it must not be forwarded
     */
    Call open(String proxySession, JsonElement id, Backend backend)
    {
        String idKey = idKey(id);
        Call call = new Call(backend);
        List<Object> key = key(proxySession, idKey);
        if (key == null)
        {
            return call;
        }
        long now = clock.getAsLong();
        boolean[] cancelled = new boolean[1];
        slots.compute(key, (k, slot) -> {
            if (slot instanceof Mark mark)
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
        return cancelled[0] ? null : call;
    }

    /**
     * Closes a call opened by {@link #open}; a newer call with the same key stays.
     *
     * @param proxySession the client's proxy session
     * @param id the request id
     * @param call the call
     */
    void close(String proxySession, JsonElement id, Call call)
    {
        if (call != null)
        {
            call.closed = true;
        }
        List<Object> key = key(proxySession, idKey(id));
        if (key != null && call != null)
        {
            slots.remove(key, call);
        }
    }

    /**
     * Records a client's cancellation.
     *
     * @param proxySession the client's proxy session
     * @param requestId {@code params.requestId} of the notification
     * @return where to forward it, or {@code null} when there is nothing to forward: no such call yet (it
     *         is then marked and never sent), or the call not sent yet (it will be refused at send)
     */
    Target cancel(String proxySession, JsonElement requestId)
    {
        String idKey = idKey(requestId);
        List<Object> key = key(proxySession, idKey);
        if (key == null)
        {
            return null;
        }
        long now = clock.getAsLong();
        long last = lastPrune.get();
        if ((marks.get() >= MARK_LIMIT || now - last > MARK_TTL_MS) && lastPrune.compareAndSet(last, now))
        {
            pruneMarks(now);
        }
        Call[] found = new Call[1];
        slots.compute(key, (k, slot) -> {
            if (slot instanceof Call call)
            {
                found[0] = call;
                return slot;
            }
            if (slot instanceof Mark)
            {
                return new Mark(now);
            }
            // The id itself, without the two-character type prefix of its key.
            if (idKey.length() - 2 > MARK_MAX_ID_CHARS)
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
        Call target = found[0];
        if (target == null)
        {
            return null;
        }
        boolean sent;
        String session;
        Runnable end;
        Backend backendOfTarget;
        synchronized (target)
        {
            if (target.cancelled)
            {
                // Already forwarded once (or refused at send): a repeat adds nothing, and the relay keeps at
                // most one notification per running call.
                return null;
            }
            target.cancelled = true;
            sent = target.sent;
            session = target.backendSession;
            end = sent ? null : target.onCancel;
            backendOfTarget = target.backend;
        }
        if (end != null)
        {
            // No backend runs it - the proxy serves it itself, or has not sent it yet: its client stops waiting
            // now, while that work finishes.
            end.run();
        }
        // A session-less backend cannot tell clients apart: a cancellation sent there could end another
        // client's call with the same id, so it is not forwarded.
        return sent && session != null ? new Target(backendOfTarget, session, target) : null;
    }

    private void pruneMarks(long now)
    {
        slots.forEach((key, slot) -> {
            if (slot instanceof Mark mark && now - mark.at() > MARK_TTL_MS && slots.remove(key, slot))
            {
                marks.decrementAndGet();
            }
        });
    }

    private static List<Object> key(String proxySession, String idKey)
    {
        return proxySession != null && idKey != null ? List.of(proxySession, idKey) : null;
    }

    /** The canonical key of a JSON-RPC id, or {@code null} when it is not a string or a number. */
    static String idKey(JsonElement id)
    {
        if (id == null || !id.isJsonPrimitive())
        {
            return null;
        }
        JsonPrimitive primitive = id.getAsJsonPrimitive();
        if (primitive.isNumber())
        {
            return numberKey(primitive);
        }
        return primitive.isString() ? "s:" + primitive.getAsString() : null; //$NON-NLS-1$
    }

    /**
     * The key of a JSON number. An integral value that fits in a {@code long} is keyed by that {@code long}, so
     * {@code 100}, {@code 100.0} and {@code 1e2} share a key; every other number is keyed by its raw text. A
     * client correlates a cancellation by echoing its own request id, so the spelling matches; equal exotic
     * spellings such as {@code 1e2147483649} and {@code 100e2147483647} deliberately do not. Total: nothing is
     * expanded and nothing throws.
     */
    static String numberKey(JsonPrimitive number)
    {
        String text = number.getAsString();
        if (text.length() > MAX_NUMBER_CHARS)
        {
            // No long is written this long, and parsing a huge literal costs time quadratic in its digits.
            return "r:" + text; //$NON-NLS-1$
        }
        try
        {
            java.math.BigDecimal value = number.getAsBigDecimal();
            if (value.signum() == 0)
            {
                return "n:0"; //$NON-NLS-1$
            }
            // At most 19 integer digits: anything longer cannot be a long, and is never expanded to find out.
            if ((long) value.precision() - value.scale() <= 19)
            {
                return "n:" + value.longValueExact(); //$NON-NLS-1$
            }
        }
        catch (ArithmeticException | NumberFormatException e)
        {
            // a fraction, or a long overflow: keyed by its text below
        }
        return "r:" + text; //$NON-NLS-1$
    }

    /** The longest number literal parsed for its value; a long needs 20 characters, spellings like 100.0 a few more. */
    private static final int MAX_NUMBER_CHARS = 64;
}
