/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * The body of an EDT's answer, read as a stream that a thread interrupted while it waits for the next bytes leaves at
 * once: the read fails with an {@link IOException} whose cause is the {@link InterruptedException}, the interrupt stays
 * set, and the body is closed. The proxy stops by interrupting the threads that read these bodies
 * ({@code ProxyServer.stop}), and each of them owes its client an answer before the server's stop closes that
 * client's connection. The stop also closes the bodies of answers a call relays ({@code Backend.stopCalls}); the
 * proxy's own reads - a handshake, a workspace check, a listing, {@code tools/list}, a health probe - are woken by the
 * interrupt alone. The JDK's own stream ({@link HttpResponse.BodyHandlers#ofInputStream()}) was seen to leave on
 * an interrupt on JDK 21 and 25; on JDK 17 - the release the proxy is compiled for ({@code maven.compiler.release}),
 * so the oldest it runs on - it was seen to drop the interrupt and wait on, for bytes the EDT may not send before the
 * stop is over.
 * <p>
 * A body that breaks off is read to the last byte the EDT sent before its failure is thrown: whether an answer broke
 * off past what the proxy holds depends on what the EDT sent, not on how far its reader got when the break-off came.
 * A closed body throws once its reader has read the rest of the buffer it is on - one of the JDK's
 * ({@code jdk.httpclient.bufsize}, 16 KiB by default); nothing after that buffer is read.
 * <p>
 * One thread reads it; {@link #close} may come from any.
 */
final class InterruptibleBody extends InputStream implements HttpResponse.BodySubscriber<InputStream>
{
    /** What every body of an EDT's answer is read with. */
    static final HttpResponse.BodyHandler<InputStream> HANDLER = info -> new InterruptibleBody();

    private long deadline;

    static HttpResponse.BodyHandler<InputStream> bounded(int seconds)
    {
        long end = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(seconds);
        return info -> {
            InterruptibleBody body = new InterruptibleBody();
            body.deadline = end;
            return body;
        };
    }

    /** Put after the last part, by the end of the body, its failure or {@link #close}. Compared by identity. */
    private static final List<ByteBuffer> END = new ArrayList<>(0);

    /** The parts the EDT sent; at most one asked for at a time, and {@link #END}. */
    private final BlockingQueue<List<ByteBuffer>> parts = new LinkedBlockingQueue<>();
    private volatile Flow.Subscription subscription;
    private volatile boolean closed;
    private volatile Throwable failure;

    private Iterator<ByteBuffer> part = Collections.emptyIterator();
    private ByteBuffer bytes;
    private boolean ended;

    @Override
    public CompletionStage<InputStream> getBody()
    {
        return CompletableFuture.completedStage(this);
    }

    @Override
    public void onSubscribe(Flow.Subscription given)
    {
        Objects.requireNonNull(given);
        boolean taken;
        synchronized (this)
        {
            taken = !closed && subscription == null;
            if (taken)
            {
                subscription = given;
            }
        }
        if (taken)
        {
            given.request(1);
        }
        else
        {
            given.cancel();
        }
    }

    @Override
    public void onNext(List<ByteBuffer> item)
    {
        parts.add(Objects.requireNonNull(item));
    }

    @Override
    public void onError(Throwable error)
    {
        // Ended: a close no longer cancels it.
        subscription = null;
        failure = Objects.requireNonNull(error);
        parts.add(END);
    }

    @Override
    public void onComplete()
    {
        // Ended: a close no longer cancels it, and its connection can serve the next request.
        subscription = null;
        parts.add(END);
    }

    /**
     * @return the bytes to read next, or {@code null} at the end of the body
     * @throws IOException when the body is closed or failed, or the reading thread is interrupted
     */
    private ByteBuffer next() throws IOException
    {
        while (bytes == null || !bytes.hasRemaining())
        {
            if (closed || ended && failure != null)
            {
                // The JDK's own words for a body that failed or was closed, so the failure reads as it always did.
                throw new IOException("closed", failure); //$NON-NLS-1$
            }
            if (ended)
            {
                return null;
            }
            if (part.hasNext())
            {
                bytes = part.next();
                continue;
            }
            List<ByteBuffer> taken;
            try
            {
                taken = deadline == 0 ? parts.take()
                    : parts.poll(deadline - System.nanoTime(), java.util.concurrent.TimeUnit.NANOSECONDS);
                if (taken == null || (deadline != 0 && deadline - System.nanoTime() <= 0))
                {
                    close();
                    throw new java.net.http.HttpTimeoutException("Backend response body timed out");
                }
            }
            catch (InterruptedException e)
            {
                close();
                Thread.currentThread().interrupt();
                throw new IOException(e);
            }
            if (taken == END)
            {
                ended = true;
                continue;
            }
            part = taken.iterator();
            Flow.Subscription asked = subscription;
            if (asked != null)
            {
                asked.request(1);
            }
        }
        return bytes;
    }

    @Override
    public int read(byte[] into, int offset, int length) throws IOException
    {
        Objects.checkFromIndexSize(offset, length, into.length);
        if (length == 0)
        {
            return 0;
        }
        ByteBuffer from = next();
        if (from == null)
        {
            return -1;
        }
        int count = Math.min(length, from.remaining());
        from.get(into, offset, count);
        return count;
    }

    @Override
    public int read() throws IOException
    {
        ByteBuffer from = next();
        return from == null ? -1 : from.get() & 0xFF;
    }

    @Override
    public int available()
    {
        ByteBuffer current = bytes;
        return closed || current == null ? 0 : current.remaining();
    }

    /** Stops the body: what the EDT has not sent yet is not taken, and a read from now on fails. */
    @Override
    public void close()
    {
        Flow.Subscription taken;
        synchronized (this)
        {
            if (closed)
            {
                return;
            }
            closed = true;
            taken = subscription;
        }
        if (taken != null)
        {
            taken.cancel();
        }
        // Wakes a read waiting for the next part.
        parts.add(END);
    }
}
