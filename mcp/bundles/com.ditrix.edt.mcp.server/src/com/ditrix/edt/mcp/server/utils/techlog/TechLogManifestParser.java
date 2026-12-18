// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.utils.techlog;

import static com.ditrix.edt.mcp.server.utils.techlog.TechLogCapture.ID;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.ditrix.edt.mcp.server.protocol.JsonNumbers;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogCapture.Manifest;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogCapture.Options;
import com.google.gson.JsonObject;

final class TechLogManifestParser
{
    private static final String STATUS = "status";
    private static final String STOP_TIME = "stopTime";
    private static final String PROFILE = "profile";

    private TechLogManifestParser() { }

    private static final Set<String> STATUSES = Set.of("prepared", "config-written", "stopped");

    static Manifest parse(JsonObject m, Path location)
    {
        try
        {
            if (!hasIdentity(m)) return null;
            String status = string(m, STATUS);
            Instant start = Instant.parse(string(m, "startTime")), stop = null;
            if (m.has(STOP_TIME))
            {
                if (string(m, STOP_TIME) == null)
                {
                    return null;
                }
                stop = Instant.parse(string(m, STOP_TIME));
            }
            if ("stopped".equals(status) != (stop != null)) return null;
            Options options = options(m, location);
            return options == null ? null : new Manifest(options, status, start, stop);
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    private static boolean hasIdentity(JsonObject m)
    {
        for (String key : List.of("id", PROFILE, "startTime", "targetConfigPath", "backupPath", "location",
            "originalHash", "writtenHash", STATUS))
            if (string(m, key) == null) return false;
        return string(m, "id").matches(ID) && STATUSES.contains(string(m, STATUS))
            && bool(m, "originalExisted") != null && bool(m, "createdDirectory") != null;
    }

    private static Options options(JsonObject m, Path location)
    {
        if (!(m.get("overrides") instanceof JsonObject o)) return null;
        List<String> extra = catalogNames(o.get("extraEvents")), events = strings(m.get("events")).orElse(null);
        Integer threshold = integer(o, "thresholdMs"), history = integer(o, "historyHours"), rotation = integer(o, "rotationMb");
        if (TechLogKnowledge.key("profiles", string(m, PROFILE)) == null || extra == null || events == null
            || !validOverrides(o, threshold, history, rotation)) return null;
        Options options = new Options(string(m, PROFILE), location.toAbsolutePath(), threshold, extra,
            string(o, "infobase"), bool(o, "plans"), bool(o, "dbmsLocks"), history, rotation);
        return events.equals(options.events()) ? options : null;
    }

    private static boolean validOverrides(JsonObject o, Integer threshold, Integer history, Integer rotation)
    {
        return threshold != null && history != null && rotation != null && string(o, "infobase") != null
            && bool(o, "plans") != null && bool(o, "dbmsLocks") != null;
    }

    private static String string(JsonObject m, String key)
    {
        var v = m.get(key);
        return v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isString() ? v.getAsString() : null;
    }

    private static Boolean bool(JsonObject m, String key)
    {
        var v = m.get(key);
        return v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isBoolean() ? v.getAsBoolean() : null;
    }

    /** An integral JSON number within {@code int}; {@code null} for anything else. */
    private static Integer integer(JsonObject m, String key)
    {
        var v = m.get(key);
        return v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isNumber()
            ? JsonNumbers.parseIntegralInt(v.getAsString()) : null;
    }

    /** The strings of a JSON array (possibly none); empty for anything else. */
    private static Optional<List<String>> strings(com.google.gson.JsonElement names)
    {
        if (names == null || !names.isJsonArray()) return Optional.empty();
        List<String> out = new ArrayList<>();
        for (var name : names.getAsJsonArray())
        {
            if (!name.isJsonPrimitive() || !name.getAsJsonPrimitive().isString()) return Optional.empty();
            out.add(name.getAsString());
        }
        return Optional.of(out);
    }

    /** Event names of the catalog, as written; {@code null} for anything else. */
    private static List<String> catalogNames(com.google.gson.JsonElement names)
    {
        return strings(names).filter(out -> out.stream().allMatch(n -> TechLogKnowledge.key("events", n) != null)).orElse(null);
    }
}
