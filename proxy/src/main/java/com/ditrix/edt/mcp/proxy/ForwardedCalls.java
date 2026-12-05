/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import com.google.gson.JsonElement;

/**
 * The {@code tools/call} requests this proxy has forwarded and not finished, so that a
 * {@code notifications/cancelled} can follow its call to the backend that runs it - under the backend
 * session the call went out on, with the client's original request id.
 *
 * <p>Which call a cancellation names, and what becomes of one that arrives before its call - concurrent POSTs
 * reach the proxy in any order - is decided by {@link CancellationSlots}, keyed by {@link WireIds}: the same two
 * classes the EDT plugin decides it with. This class adds only what a forwarded call is.
 *
 * <p>Each client's calls go out under that client's own backend session ({@link Backend.Client}), so the original
 * request id is unique on the backend and a forwarded cancellation can only reach a call of the client that sent
 * it.
 */
final class ForwardedCalls
{
    /** A forwarded call; also the {@link Backend.Dispatch} that learns its backend session. */
    static final class Call implements Backend.Dispatch
    {
        private Backend backend;
        private boolean cancelled;
        /** Set when the proxy stops waiting on the call; read by a cancellation relay waiting in its pool. */
        private volatile boolean closed;
        private boolean sent;
        /** A cancellation of the sent call is on its way to the backend, or got there. */
        private boolean relayed;
        private String backendSession;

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

        /** @return whether the call went out to its backend in its latest attempt ({@link #sending}) */
        synchronized boolean wasSent()
        {
            return sent;
        }

        /** @return whether the client cancelled this call */
        synchronized boolean isCancelled()
        {
            return cancelled;
        }

        private Runnable onCancel;
        /** Set by {@link #claimAnswer}; read without the monitor by the registry, which frees the id with it. */
        private volatile boolean answered;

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

        /**
         * @return true for the one caller that may answer the exchange: the result or the cancellation. From then on
         *         the call holds its id no more ({@link CancellationSlots}): its client may read the answer, and send
         *         the id again, before the handler closes the call
         */
        synchronized boolean claimAnswer()
        {
            if (answered)
            {
                return false;
            }
            answered = true;
            return true;
        }

        /** @return whether the exchange's answer is decided ({@link #claimAnswer}) */
        boolean isAnswered()
        {
            return answered;
        }

        /** The caller that {@link #claimAnswer claimed} the exchange has written its answer. */
        void answerWritten()
        {
            answerWritten.countDown();
        }

        /** The thread that claimed the exchange and failed while it wrote its answer ({@link #writeFailed}). */
        private volatile Thread failedWriter;

        /** The caller that {@link #claimAnswer claimed} the exchange failed while it wrote its answer. */
        void writeFailed()
        {
            failedWriter = Thread.currentThread();
        }

        /**
         * @return whether this thread claimed the exchange and failed while it wrote its answer: it is still the one
         *         writer, and may answer the failure - as long as nothing of the answer went out
         */
        boolean writeFailedHere()
        {
            return failedWriter == Thread.currentThread();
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
            return !call.closed;
        }

        /** The cancellation was not taken for sending: the client may cancel the call again. */
        void relayRefused()
        {
            synchronized (call)
            {
                call.relayed = false;
            }
        }
    }

    private final CancellationSlots<Call> slots =
        new CancellationSlots<>(WireIds.MAX_MARK_KEY_CHARS, System::currentTimeMillis, Call::isAnswered);

    /**
     * Opens a call before its route is known; {@link Call#handOff} names its backend once it is.
     *
     * @param proxySession the client's proxy session
     * @param id the request id
     * @param call the call, new
     * @return {@link CancellationSlots.Registration#REGISTERED} when it is open; otherwise why it must not be
     *         forwarded: its session cancelled it already, or another call of its session holds its id
     */
    CancellationSlots.Registration open(String proxySession, JsonElement id, Call call)
    {
        return slots.claim(proxySession, WireIds.key(id), call);
    }

    /**
     * @param proxySession the client's proxy session
     * @param id the request id
     * @return whether a call of that session still under way holds the id, as {@link #open} would find it
     */
    boolean holds(String proxySession, JsonElement id)
    {
        return slots.holds(proxySession, WireIds.key(id));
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
            slots.unregister(proxySession, WireIds.key(id), call);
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
        Call target = slots.cancel(proxySession, WireIds.key(requestId));
        if (target == null)
        {
            return null;
        }
        boolean sent;
        String session;
        Runnable end;
        Backend backendOfTarget;
        boolean relay;
        synchronized (target)
        {
            sent = target.sent;
            session = target.backendSession;
            // A session-less backend cannot tell clients apart: a cancellation sent there could end another
            // client's call with the same id, so it is not forwarded.
            relay = sent && session != null;
            if (relay ? target.relayed : target.cancelled)
            {
                // Forwarded once already (or ended locally): a repeat adds nothing, and the relay keeps at most one
                // notification per running call. One the relay could not take is not forwarded: it may be repeated.
                return null;
            }
            target.cancelled = true;
            target.relayed = relay;
            end = sent ? null : target.onCancel;
            backendOfTarget = target.backend;
        }
        if (end != null)
        {
            // No backend runs it - the proxy serves it itself, or has not sent it yet: its client stops waiting
            // now, while that work finishes.
            end.run();
        }
        return relay ? new Target(backendOfTarget, session, target) : null;
    }

    /**
     * Drops the cancellations that still wait for a call of a proxy session that was closed.
     *
     * @param proxySession the closed session
     */
    void forget(String proxySession)
    {
        slots.forget(proxySession);
    }

    /** @return how many cancellations wait for a call that has not arrived */
    int markCount()
    {
        return slots.markCount();
    }

    /** @return how many calls are open: their handler has not finished with them */
    int openCount()
    {
        return slots.registeredCount();
    }
}
