// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.utils.techlog;

import static com.ditrix.edt.mcp.server.utils.techlog.TechLogCaptureFiles.atomicWrite;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogCaptureFiles.deleteIfEmpty;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogCaptureFiles.digest;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogCaptureFiles.json;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogCaptureFiles.writeNew;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogConfig.insert;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogConfig.xml;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

import com.ditrix.edt.mcp.server.utils.techlog.TechLogCapture.Options;
import com.google.gson.JsonObject;

/** Compared by content; {@code toString} names only the sizes of the logcfg.xml bytes. */
record TechLogCaptureStart(TechLogCapture capture, Options o, String id, byte[] original, byte[] generated)
{
    @Override
    public boolean equals(Object other)
    {
        return other instanceof TechLogCaptureStart that && Objects.equals(capture, that.capture)
            && Objects.equals(o, that.o) && Objects.equals(id, that.id) && Arrays.equals(original, that.original)
            && Arrays.equals(generated, that.generated);
    }

    @Override
    public int hashCode()
    {
        return 31 * (31 * Objects.hash(capture, o, id) + Arrays.hashCode(original)) + Arrays.hashCode(generated);
    }

    @Override
    public String toString()
    {
        return "TechLogCaptureStart[capture=" + capture + ", o=" + o + ", id=" + id + ", original="
            + size(original) + ", generated=" + size(generated) + "]";
    }

    private static String size(byte[] bytes)
    {
        return bytes == null ? "none" : bytes.length + " bytes";
    }

    static String start(TechLogCapture capture, Options o, Supplier<String> refusal, Path state) throws Exception
    {
        Path target = capture.target();
        if (Files.exists(state)) throw new IOException("Capture state exists: " + state + "; call status then stop before start.");
        String id = UUID.randomUUID().toString();
        byte[] original = Files.exists(target) ? Files.readAllBytes(target) : null;
        byte[] generated = insert(original, xml(o, id));
        requireEmpty(o);
        String denied = refusal.get(); if (denied != null) return denied;
        if (!java.util.Arrays.equals(original, Files.exists(target) ? Files.readAllBytes(target) : null))
            throw new IOException("logcfg.xml changed during consent; preview and start again.");
        return new TechLogCaptureStart(capture, o, id, original, generated).install(state);
    }

    private static void requireEmpty(Options o) throws IOException
    {
        if (Files.exists(o.location()))
        {
            try (var contents = Files.list(o.location()))
            { if (contents.findAny().isPresent()) throw new IOException("Capture location must be empty: " + o.location() + "; use a new dedicated directory."); }
        }
    }

    private String install(Path state) throws Exception
    {
        Path target = capture.target();
        boolean createdDirectory = !Files.isDirectory(target.getParent());
        boolean configWritten = false;
        try
        {
            Files.createDirectories(target.getParent());
            Files.createDirectories(o.location());
            Path backup = target.resolveSibling("logcfg.xml.edt-mcp-" + id + ".bak");
            if (original != null) Files.write(backup, original, StandardOpenOption.CREATE_NEW);
            JsonObject manifest = manifest(target, backup, createdDirectory);
            // Durable recovery record precedes config mutation. Never overwrite an unrelated manifest/state.
            writeNew(o.location().resolve("edt-mcp-capture.json"), manifest);
            writeNew(state, manifest);
            atomicWrite(target, generated);
            configWritten = true;
            manifest.addProperty("status", "config-written");
            atomicWrite(state, json(manifest)); atomicWrite(o.location().resolve("edt-mcp-capture.json"), json(manifest));
            return "Config written: " + target + ". Capture " + id + "; location " + o.location()
                + ". Waiting for pickup (≤60 s); log-file appearance is not yet observed.\n\n"
                + "Shadowing configurations: " + capture.shadowing() + ". Service accounts use their own configuration lookup.\n\n"
                + "Next: manage_tech_log mode=status; reproduce briefly, then mode=stop.";
        }
        catch (Exception | Error failure)
        {
            if (createdDirectory && !configWritten && Files.isDirectory(target.getParent()))
            {
                try { deleteIfEmpty(target.getParent()); }
                catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            }
            throw failure;
        }
    }

    private JsonObject manifest(Path target, Path backup, boolean createdDirectory)
    {
        JsonObject manifest = new JsonObject();
        manifest.addProperty("id", id); manifest.addProperty("profile", o.profile());
        manifest.addProperty("startTime", Instant.now().toString()); manifest.addProperty("targetConfigPath", target.toString());
        manifest.addProperty("backupPath", original == null ? "" : backup.toString());
        manifest.addProperty("location", o.location().toString()); manifest.addProperty("originalExisted", original != null);
        manifest.addProperty("createdDirectory", createdDirectory);
        manifest.addProperty("originalHash", original == null ? "" : digest(original));
        manifest.addProperty("writtenHash", digest(generated)); manifest.addProperty("status", "prepared");
        JsonObject overrides = new JsonObject();
        overrides.addProperty("thresholdMs", o.thresholdMs()); overrides.addProperty("infobase", o.infobase());
        overrides.addProperty("plans", o.plans()); overrides.addProperty("dbmsLocks", o.dbmsLocks());
        overrides.addProperty("historyHours", o.historyHours()); overrides.addProperty("rotationMb", o.rotationMb());
        var extra = new com.google.gson.JsonArray(); o.extraEvents().forEach(extra::add); overrides.add("extraEvents", extra);
        manifest.add("overrides", overrides);
        var events = new com.google.gson.JsonArray(); o.events().forEach(events::add); manifest.add("events", events);
        return manifest;
    }
}
