/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.Test;

/**
 * The body of an EDT's answer: read as it comes, one part asked for at a time, and left at once by a reader that is
 * interrupted while it waits - the proxy's stop - on every JDK.
 */
public class InterruptibleBodyTest
{
    /** What the body asks of the EDT's side. */
    private static final class Asked implements Flow.Subscription
    {
        final AtomicLong requested = new AtomicLong();
        final AtomicBoolean cancelled = new AtomicBoolean();

        @Override
        public void request(long n)
        {
            requested.addAndGet(n);
        }

        @Override
        public void cancel()
        {
            cancelled.set(true);
        }
    }

    @Test
    public void whatTheEdtSentIsReadToItsEndOnePartAskedForAtATime() throws Exception
    {
        InterruptibleBody body = new InterruptibleBody();
        Asked asked = new Asked();
        body.onSubscribe(asked);
        assertEquals("one part asked for", 1, asked.requested.get()); //$NON-NLS-1$
        body.onNext(List.of(bytes("ab"), bytes("c"))); //$NON-NLS-1$ //$NON-NLS-2$
        byte[] read = new byte[8];

        assertEquals(2, body.read(read, 0, 8));
        assertEquals("the next part asked for once this one is taken", 2, asked.requested.get()); //$NON-NLS-1$
        assertEquals('c', body.read());
        body.onNext(List.of(bytes("d"))); //$NON-NLS-1$
        assertEquals('d', body.read());
        assertEquals(3, asked.requested.get());
        body.onComplete();
        assertEquals("the end of the body", -1, body.read(read, 0, 8)); //$NON-NLS-1$
        assertEquals("ab", new String(read, 0, 2, StandardCharsets.UTF_8)); //$NON-NLS-1$
        body.close();
        assertFalse("a body read to its end is not cancelled", asked.cancelled.get()); //$NON-NLS-1$
    }

    @Test
    public void aReaderInterruptedWhileItWaitsForTheNextBytesLeavesAtOnceWithTheInterruptKept() throws Exception
    {
        InterruptibleBody body = new InterruptibleBody();
        Asked asked = new Asked();
        body.onSubscribe(asked);
        body.onNext(List.of(bytes("a"))); //$NON-NLS-1$
        CompletableFuture<Object> read = new CompletableFuture<>();
        Thread reader = new Thread(() -> {
            try
            {
                body.read();
                read.complete(body.read());
            }
            catch (IOException e)
            {
                read.complete(List.of(e, Thread.currentThread().isInterrupted()));
            }
        });
        reader.setDaemon(true);
        reader.start();
        Poller.waitUntil("the reader waits for the next bytes", () -> reader.getState() == Thread.State.WAITING); //$NON-NLS-1$

        reader.interrupt();

        List<?> failed = (List<?>)read.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS);
        assertTrue("the read failed for the interrupt: " + failed.get(0), //$NON-NLS-1$
            ((IOException)failed.get(0)).getCause() instanceof InterruptedException);
        assertSame("the interrupt stays set", Boolean.TRUE, failed.get(1)); //$NON-NLS-1$
        assertTrue("the rest of the body is not taken", asked.cancelled.get()); //$NON-NLS-1$
    }

    @Test
    public void aReaderWaitingForTheNextBytesIsWokenByACloseFromAnotherThread() throws Exception
    {
        InterruptibleBody body = new InterruptibleBody();
        Asked asked = new Asked();
        body.onSubscribe(asked);
        CompletableFuture<Object> read = new CompletableFuture<>();
        Thread reader = new Thread(() -> {
            try
            {
                read.complete(body.read());
            }
            catch (IOException e)
            {
                read.complete(e);
            }
        });
        reader.setDaemon(true);
        reader.start();
        Poller.waitUntil("the reader waits for the next bytes", () -> reader.getState() == Thread.State.WAITING); //$NON-NLS-1$

        body.close();

        Object failed = read.get(Poller.PATIENCE_MS, TimeUnit.MILLISECONDS);
        assertTrue("the read failed: " + failed, failed instanceof IOException); //$NON-NLS-1$
        assertEquals("in the JDK's words, which Backend.describe reads", "closed", ((IOException)failed).getMessage()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the rest of the body is not taken", asked.cancelled.get()); //$NON-NLS-1$
    }

    @Test
    public void aBodyClosedBeforeItsSubscriptionCameCancelsItAndAsksForNothing()
    {
        InterruptibleBody body = new InterruptibleBody();
        body.close();
        Asked asked = new Asked();

        body.onSubscribe(asked);

        assertTrue("cancelled", asked.cancelled.get()); //$NON-NLS-1$
        assertEquals("nothing asked for", 0, asked.requested.get()); //$NON-NLS-1$
    }

    @Test
    public void aBodyThatBrokeOffIsReadAsAFailureWithItsCause() throws Exception
    {
        InterruptibleBody body = new InterruptibleBody();
        body.onSubscribe(new Asked());
        EOFException cut = new EOFException("EOF reached while reading"); //$NON-NLS-1$
        body.onError(cut);
        try
        {
            body.read(new byte[8], 0, 8);
        }
        catch (IOException e)
        {
            assertSame(cut, e.getCause());
            assertEquals("in the JDK's words, which Backend.describe reads", "closed", e.getMessage()); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("closed", Backend.describe(e)); //$NON-NLS-1$
            return;
        }
        throw new AssertionError("a body that broke off is not read as one that ended"); //$NON-NLS-1$
    }

    /**
     * The break-off comes while its reader is still on an earlier part, as when the proxy's worker reads slower than
     * the EDT's bytes arrive: the bytes that came before it are read all the same, then the failure.
     */
    @Test
    public void whatTheEdtSentBeforeItsBodyBrokeOffIsReadBeforeTheFailure() throws Exception
    {
        InterruptibleBody body = new InterruptibleBody();
        body.onSubscribe(new Asked());
        body.onNext(List.of(bytes("ab"), bytes("c"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals('a', body.read());
        body.onNext(List.of(bytes("d"))); //$NON-NLS-1$
        EOFException cut = new EOFException("EOF reached while reading"); //$NON-NLS-1$
        body.onError(cut);

        byte[] read = new byte[8];
        assertEquals("the rest of the part it is on", 1, body.read(read, 0, 8)); //$NON-NLS-1$
        assertEquals("the rest of the list that part came in", 'c', body.read()); //$NON-NLS-1$
        assertEquals("the part that came before the break-off", 'd', body.read()); //$NON-NLS-1$
        try
        {
            body.read();
        }
        catch (IOException e)
        {
            assertSame("then the break-off", cut, e.getCause()); //$NON-NLS-1$
            assertEquals("closed", Backend.describe(e)); //$NON-NLS-1$
            return;
        }
        throw new AssertionError("a body that broke off is not read as one that ended"); //$NON-NLS-1$
    }

    /**
     * Every body of an EDT's answer is read through {@link InterruptibleBody#HANDLER}: one read through a stream of
     * the JDK's own waits on through a stop on JDK 17, the release the proxy is compiled for
     * ({@code maven.compiler.release}), and a run on a later JDK, such as CI's, does not show it.
     */
    @Test
    public void noSourceOfTheProxyReadsABodyThroughAStreamOfTheJdksOwn() throws IOException
    {
        List<String> found = new ArrayList<>();
        try (Stream<Path> sources = Files.walk(Path.of("src/main/java").toAbsolutePath())) //$NON-NLS-1$
        {
            for (Path source : (Iterable<Path>)sources.filter(path -> path.toString().endsWith(".java"))::iterator) //$NON-NLS-1$
            {
                String code = NOT_CODE.matcher(Files.readString(source)).replaceAll(" "); //$NON-NLS-1$
                if (JDK_STREAM.matcher(code).find())
                {
                    found.add(source.getFileName().toString());
                }
            }
        }
        assertEquals("read it with InterruptibleBody.HANDLER", List.of(), found); //$NON-NLS-1$
    }

    /** Comments, string and character literals: no part of a call. */
    private static final Pattern NOT_CODE =
        Pattern.compile("(?s)/\\*.*?\\*/|//[^\\n]*|\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])'"); //$NON-NLS-1$

    /** The body handlers and subscribers of the JDK that read a body as a stream. */
    private static final Pattern JDK_STREAM = Pattern.compile("\\bof(InputStream|Lines)\\b"); //$NON-NLS-1$

    private static ByteBuffer bytes(String text)
    {
        return ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8));
    }
}
