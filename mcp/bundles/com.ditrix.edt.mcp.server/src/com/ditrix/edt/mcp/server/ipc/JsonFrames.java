/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.ipc;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import com.ditrix.edt.mcp.server.protocol.McpConstants;

/** Newline-delimited UTF-8. Socket reads and writes deliberately do not use Channels streams:
 * those streams share a blocking lock and can deadlock a full-duplex connection. */
public final class JsonFrames
{
    private JsonFrames() { }

    public static String read(InputStream input) throws IOException
    {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int next;
        while ((next = input.read()) != -1)
        {
            if (next == '\n') { return decode(bytes.toByteArray()); }
            if (bytes.size() >= McpConstants.FRAME_LIMIT_BYTES) { throw new IOException(McpConstants.FRAME_EXCEEDS_FRAME_LIMIT); }
            bytes.write(next);
        }
        if (bytes.size() != 0) { throw new EOFException("Truncated JSON-RPC frame"); }
        return null;
    }

    public static String decode(byte[] bytes) throws CharacterCodingException
    {
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString().stripTrailing();
    }

    /**
     * Writes one frame. Not synchronized: a stream that several threads write to goes through one
     * {@link Writer}, which owns the lock that keeps their frames whole.
     */
    public static void write(OutputStream output, String json) throws IOException
    {
        byte[] bytes = encode(json);
        output.write(bytes);
        output.flush();
    }

    /**
     * The single writer of a frame stream that several threads share. Each frame is written and
     * flushed under the writer's own lock, so concurrent frames never interleave.
     */
    public static final class Writer
    {
        private final OutputStream output;
        private final Object writeLock = new Object();

        public Writer(OutputStream output) { this.output = output; }

        public void write(String json) throws IOException
        {
            byte[] bytes = encode(json);
            synchronized (writeLock) { output.write(bytes); output.flush(); }
        }

        /**
         * Writes a frame once {@code first} has run under the lock that orders the frames: no other frame comes
         * between the two, and every frame written after it began comes after this one. The frame is encoded before
         * the lock is taken, as {@link #write(String)} encodes its own: the other writers do not wait on that, and a
         * frame the encoder refuses runs nothing under the lock.
         */
        public void write(String json, Runnable first) throws IOException
        {
            byte[] bytes = encode(json);
            synchronized (writeLock) { first.run(); output.write(bytes); output.flush(); }
        }
    }

    private static byte[] encode(String json) throws IOException
    {
        if (json.indexOf('\n') >= 0 || json.indexOf('\r') >= 0) { throw new IOException("Noncompact frame"); }
        byte[] bytes = (json + "\n").getBytes(StandardCharsets.UTF_8);
        if (bytes.length > McpConstants.FRAME_LIMIT_BYTES + 1) { throw new IOException(McpConstants.FRAME_EXCEEDS_FRAME_LIMIT); }
        return bytes;
    }

    public static final class Socket implements AutoCloseable
    {
        private final SocketChannel channel;
        private final Object writeLock = new Object();
        private final ByteBuffer buffer = ByteBuffer.allocate(8192);
        public Socket(SocketChannel channel) { this.channel = channel; buffer.limit(0); }
        public void connect(java.net.SocketAddress address) throws IOException { channel.connect(address); }
        public String read() throws IOException
        {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            while (true)
            {
                if (!buffer.hasRemaining() && !refill(bytes.size()))
                {
                    return null;
                }
                String frame = drain(bytes);
                if (frame != null) { return frame; }
            }
        }
        /** Refills the empty buffer; false at a clean end of stream, which a partial frame turns into an error. */
        private boolean refill(int pendingBytes) throws IOException
        {
            buffer.clear();
            if (channel.read(buffer) < 0)
            {
                if (pendingBytes != 0) { throw new EOFException("Truncated IPC frame"); }
                return false;
            }
            buffer.flip();
            return true;
        }
        /** Moves buffered bytes into the frame; the decoded frame once its newline arrives, else null. */
        private String drain(ByteArrayOutputStream bytes) throws IOException
        {
            while (buffer.hasRemaining())
            {
                byte next = buffer.get();
                if (next == '\n') { return decode(bytes.toByteArray()); }
                if (bytes.size() >= McpConstants.FRAME_LIMIT_BYTES) { throw new IOException(McpConstants.FRAME_EXCEEDS_FRAME_LIMIT); }
                bytes.write(next);
            }
            return null;
        }
        public void write(String json) throws IOException
        {
            ByteBuffer bytes = ByteBuffer.wrap(encode(json));
            synchronized (writeLock) { while (bytes.hasRemaining()) { channel.write(bytes); } }
        }
        @Override public void close() throws IOException { channel.close(); }
    }
}
