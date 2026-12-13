/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsXmlCodec.safeEndAtOrBefore;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.google.gson.JsonObject;

/** Fits a complete JSON envelope to the transfer budget without splitting UTF-16 pairs. */
final class DcsXmlPages
{
    private DcsXmlPages() { }

    static String serializePageEnvelope(String xml, String hash, int offset, int limit, int maxSerializedChars)
    {
        validate(xml, hash, maxSerializedChars);
        int total = xml.length();
        int start = Math.min(Math.max(0, offset), total);
        start = safeStart(xml, start);
        long requestedEnd = (long)start + Math.max(1, limit);
        int end = safeEndAtOrBefore(xml, start, (int)Math.min(total, requestedEnd));
        if (end == start && start < total)
        {
            end = nextBoundary(xml, start);
        }

        String envelope = buildEnvelope(xml, hash, total, start, end);
        if (envelope.length() <= maxSerializedChars)
        {
            return envelope;
        }

        return fitEnvelope(xml, hash, start, end, maxSerializedChars);
    }

    private static String fitEnvelope(String xml, String hash, int start, int end, int maxSerializedChars)
    {
        int total = xml.length();
        int minimumEnd = start < total ? nextBoundary(xml, start) : start;
        String minimum = buildEnvelope(xml, hash, total, start, minimumEnd);
        if (minimum.length() > maxSerializedChars)
        {
            throw new IllegalArgumentException("The XML page envelope cannot fit the configured output budget"); //$NON-NLS-1$
        }

        int bestEnd = minimumEnd;
        String best = minimum;
        int low = minimumEnd + 1;
        int high = end - 1;
        while (low <= high)
        {
            int midpoint = low + (high - low) / 2;
            int candidateEnd = safeEndAtOrBefore(xml, start, midpoint);
            if (candidateEnd < minimumEnd)
            {
                low = midpoint + 1;
                continue;
            }
            String candidate = buildEnvelope(xml, hash, total, start, candidateEnd);
            if (candidate.length() <= maxSerializedChars)
            {
                bestEnd = candidateEnd;
                best = candidate;
                low = midpoint + 1;
            }
            else
            {
                high = midpoint - 1;
            }
        }

        // Rebuild from the selected boundary so the returned nextOffset and XML slice are visibly
        // coupled even if the search visited the same surrogate-safe boundary more than once.
        return measuredEnvelope(xml, hash, start, bestEnd, maxSerializedChars, best);
    }

    private static String measuredEnvelope(String xml, String hash, int start, int bestEnd,
        int maxSerializedChars, String best)
    {
        String fitted = buildEnvelope(xml, hash, xml.length(), start, bestEnd);
        if (fitted.length() > maxSerializedChars)
        {
            throw new IllegalStateException("Measured XML page envelope exceeds the output budget"); //$NON-NLS-1$
        }
        return fitted.equals(best) ? best : fitted;
    }

    private static String buildEnvelope(String xml, String hash, int total, int start, int end)
    {
        JsonObject result = new JsonObject();
        result.addProperty("success", true); //$NON-NLS-1$
        result.addProperty("totalChars", total); //$NON-NLS-1$
        result.addProperty("offset", start); //$NON-NLS-1$
        boolean hasMore = end < total;
        result.addProperty("hasMore", hasMore); //$NON-NLS-1$
        if (hasMore)
        {
            result.addProperty("nextOffset", end); //$NON-NLS-1$
        }
        result.addProperty("hash", hash); //$NON-NLS-1$
        result.addProperty("xml", xml.substring(start, end)); //$NON-NLS-1$
        return GsonProvider.toJson(result);
    }

    private static void validate(String xml, String hash, int maxSerializedChars)
    {
        if (xml == null)
        {
            throw new IllegalArgumentException("Complete DCS XML is required"); //$NON-NLS-1$
        }
        if (hash == null || !hash.matches("[0-9a-f]{20}")) //$NON-NLS-1$
        {
            throw new IllegalArgumentException("A 20-character lowercase DCS hash is required"); //$NON-NLS-1$
        }
        if (maxSerializedChars < 1)
        {
            throw new IllegalArgumentException("The serialized-envelope budget must be positive"); //$NON-NLS-1$
        }
    }

    static int safeStart(String value, int offset)
    {
        if (offset > 0 && offset < value.length()
            && Character.isHighSurrogate(value.charAt(offset - 1))
            && Character.isLowSurrogate(value.charAt(offset)))
        {
            return offset - 1;
        }
        return offset;
    }

    static int nextBoundary(String value, int start)
    {
        if (start < value.length() - 1 && Character.isHighSurrogate(value.charAt(start))
            && Character.isLowSurrogate(value.charAt(start + 1)))
        {
            return start + 2;
        }
        return Math.min(value.length(), start + 1);
    }
}
