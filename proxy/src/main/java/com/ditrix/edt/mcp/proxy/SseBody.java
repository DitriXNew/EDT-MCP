/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * The one reader of a Server-Sent-Events body, and the one writer of an event the proxy sends itself. It splits
 * the body into events and hands each event's payload to its caller: one caller wants the payload of the last
 * event, another rewrites every payload in place.
 *
 * <p>Only an EMPTY line ends an event (a line holding nothing but a carriage return counts as empty): {@code event:}
 * and {@code id:} lines may sit between two {@code data:} lines of the same event, whose payload is those data
 * lines joined with a newline.
 */
final class SseBody
{
    private static final String DATA = "data:"; //$NON-NLS-1$

    private SseBody()
    {
        // Utility class
    }

    /**
     * Whether a response body is one bare JSON-RPC message rather than an SSE stream - the one place that is
     * decided.
     *
     * @param body a response body
     * @return {@code true} when it starts, after white space, with a JSON object
     */
    static boolean isBareJson(String body)
    {
        return body.stripLeading().startsWith("{"); //$NON-NLS-1$
    }

    /**
     * One SSE {@code message} event carrying a JSON-RPC message, with its event id: the frame the plugin's
     * {@code ToolCallResponder.Http.sseEvent} writes. Both are tested against the same vector, in the
     * {@code WireVectors} test class each module holds an identical copy of.
     *
     * @param eventId the event id
     * @param message the JSON-RPC message, on one line
     * @return the event, its terminating empty line included
     */
    static String sseEvent(long eventId, String message)
    {
        return "event: message\nid: " + eventId + "\ndata: " + message + "\n\n"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * @param body an SSE body
     * @return the payload of its last event that carries one; {@code null} when no event does
     */
    static String lastPayload(String body)
    {
        String[] last = new String[1];
        walk(body, payload -> {
            if (!payload.isEmpty())
            {
                last[0] = payload;
            }
            return payload;
        });
        return last[0];
    }

    /**
     * Rewrites the payload of every event, keeping every other line, the order of the lines and the line endings.
     * <p>
     * An event whose payload comes back unchanged is emitted VERBATIM, each data line still in its own place -
     * joining them would push a raw newline into the field and cut the event short. One that was rewritten carries
     * the whole new payload on its first data line (so it must be a single line) and loses the other data lines.
     *
     * @param body an SSE body
     * @param rewriter maps an event's payload to the payload to emit
     * @return the rebuilt body
     */
    static String rewrite(String body, UnaryOperator<String> rewriter)
    {
        return walk(body, rewriter);
    }

    private static String walk(String body, UnaryOperator<String> onPayload)
    {
        boolean endsWithNewline = body.endsWith("\n"); //$NON-NLS-1$
        String[] lines = body.split("\n", -1); //$NON-NLS-1$
        int lineCount = endsWithNewline ? lines.length - 1 : lines.length;
        List<String> out = new ArrayList<>();
        List<String> eventLines = new ArrayList<>();
        List<Integer> dataIndexes = new ArrayList<>();
        boolean crlf = false;
        for (int i = 0; i < lineCount; i++)
        {
            String line = lines[i];
            crlf = crlf || line.endsWith("\r"); //$NON-NLS-1$
            if (line.startsWith(DATA))
            {
                dataIndexes.add(eventLines.size());
                eventLines.add(line);
            }
            else if (stripCarriageReturn(line).isEmpty())
            {
                flushEvent(out, eventLines, dataIndexes, crlf, onPayload);
                out.add(line);
            }
            else
            {
                eventLines.add(line);
            }
        }
        flushEvent(out, eventLines, dataIndexes, crlf, onPayload);
        return String.join("\n", out) + (endsWithNewline ? "\n" : ""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * Emits one buffered event, after showing its payload to the caller.
     *
     * @param out the lines of the body being rebuilt
     * @param eventLines the event's lines, in order (cleared)
     * @param dataIndexes the positions of the event's data lines within {@code eventLines} (cleared)
     * @param crlf whether the body uses CRLF line endings
     * @param onPayload receives the payload and returns the one to emit
     */
    private static void flushEvent(List<String> out, List<String> eventLines, List<Integer> dataIndexes,
        boolean crlf, UnaryOperator<String> onPayload)
    {
        if (!dataIndexes.isEmpty())
        {
            StringBuilder payload = new StringBuilder();
            for (int index : dataIndexes)
            {
                if (payload.length() > 0)
                {
                    payload.append('\n');
                }
                payload.append(stripCarriageReturn(eventLines.get(index).substring(DATA.length())).stripLeading());
            }
            String rewritten = onPayload.apply(payload.toString());
            if (!rewritten.contentEquals(payload))
            {
                eventLines.set(dataIndexes.get(0), "data: " + rewritten + (crlf ? "\r" : "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                for (int i = dataIndexes.size() - 1; i >= 1; i--)
                {
                    eventLines.remove((int)dataIndexes.get(i));
                }
            }
        }
        out.addAll(eventLines);
        eventLines.clear();
        dataIndexes.clear();
    }

    /** The line without its trailing carriage return, if any. */
    private static String stripCarriageReturn(String line)
    {
        return line.endsWith("\r") ? line.substring(0, line.length() - 1) : line; //$NON-NLS-1$
    }
}
