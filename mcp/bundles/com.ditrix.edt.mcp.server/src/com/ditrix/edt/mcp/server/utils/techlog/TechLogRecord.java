// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.utils.techlog;

import static com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.get;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.number;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.time;

import java.io.IOException;
import java.io.StringReader;
import java.util.Map;
import java.util.TreeMap;

import com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.RejectedLine;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.TextFormatException;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

final class TechLogRecord
{
    private TechLogRecord() { }

    private static final java.util.Set<String> IDENTITY_KEYS = java.util.Set.of("ts", "duration", "name", "depth", "level", "process");

    static Map<String, String> parse(String line)
    {
        if (line.startsWith("\ufeff")) line = line.substring(1);
        if (textFormat(line)) throw new TextFormatException();
        Map<String, String> values = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        try (JsonReader reader = new JsonReader(new StringReader(line)))
        {
            reader.beginObject();
            while (reader.hasNext()) readProperty(reader, values);
            reader.endObject();
            if (reader.peek() != JsonToken.END_DOCUMENT) throw new RejectedLine("Trailing JSON data");
        }
        catch (IOException e) { throw new IllegalArgumentException("Invalid JSON: " + e.getMessage(), e); }
        validate(values);
        return values;
    }

    private static boolean textFormat(String line)
    {
        // Both text-format shapes start with a digit; a JSON line never does.
        return !line.isEmpty() && line.charAt(0) >= '0' && line.charAt(0) <= '9'
            && (line.matches("\\d{2}:\\d{2}\\..*") || line.matches("\\d{4}-\\d{2}-\\d{2}T[^,]+,.*"));
    }

    private static void readProperty(JsonReader reader, Map<String, String> values) throws IOException
    {
        String key = reader.nextName();
        if (reader.peek() != JsonToken.STRING)
            throw new IllegalArgumentException("Expected string value for " + key);
        String value = reader.nextString();
        // The platform repeats some keys (SDBL "Func":"Transaction","Func":"CommitTransaction"; CONN t:clientID).
        // Identity keys stay strict: a second ts/duration/name would make the event ambiguous.
        String previous = values.get(key);
        if (previous != null && IDENTITY_KEYS.contains(key.toLowerCase(java.util.Locale.ROOT)))
            throw new IllegalArgumentException("Duplicate property " + key);
        if (previous == null) values.put(key, value);
        else if (!previous.equals(value)) values.put(key, previous + ", " + value);
    }

    private static void validate(Map<String, String> values)
    {
        if (!values.containsKey("ts") || get(values, "name").isBlank())
            throw new RejectedLine("Expected JSON ts and name properties");
        time(get(values, "ts"));
        long duration = number(values, "duration");
        if (duration < 0 || duration > Long.MAX_VALUE / 1000)
            throw new RejectedLine("Invalid duration in microseconds");
        // Validate aggregation fields before publishing the event or any group mutations.
        if (get(values, "name").equalsIgnoreCase("CALL")) number(values, "MemoryPeak");
        number(values, "depth");
    }

    /**
     * Why a line was rejected, without anything read from it: the path may name any file, and parser messages quote
     * its keys and values (a JSON path, {@code For input string}, {@code Text '...' could not be parsed}).
     */
    static String reason(RuntimeException e)
    {
        return e instanceof RejectedLine ? e.getMessage()
            : "not a JSON technological-log record (" + e.getClass().getSimpleName() + ")";
    }

    static boolean isIncomplete(Throwable failure)
    {
        for (Throwable cause = failure; cause != null; cause = cause.getCause())
            if (cause instanceof java.io.EOFException || cause.getMessage() != null
                && (cause.getMessage().contains("Unterminated") || cause.getMessage().contains("End of input"))) return true;
        return false;
    }
}
