// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.utils.techlog;

import static com.ditrix.edt.mcp.server.utils.techlog.TechLogCaptureFiles.atomicWrite;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogCaptureFiles.deleteIfEmpty;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogCaptureFiles.digest;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogCaptureFiles.json;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.function.Supplier;

import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogCapture.Manifest;
import com.google.gson.JsonObject;

record TechLogCaptureStop(Path target, Path state)
{
    private static final String BACKUP_PATH = "backupPath";

    String restore(JsonObject m, Supplier<String> refusal) throws IOException
    {
        if (m == null) throw new IOException("Capture state disappeared; inspect status and retry stop.");
        byte[] current = currentBytes();
        byte[] original = original(m);
        boolean alreadyRestored = restored(m, current, original);
        String denied = refusal.get(); if (denied != null) return denied;
        if (!java.util.Arrays.equals(current, currentBytes()))
            throw new IOException("Config changed during consent; inspect status before retrying stop.");
        if (!alreadyRestored)
        {
            if (original == null) Files.delete(target); else atomicWrite(target, original);
        }
        return finish(m, original);
    }

    private byte[] currentBytes() throws IOException
    {
        return Files.exists(target) ? Files.readAllBytes(target) : null;
    }

    private static byte[] original(JsonObject m) throws IOException
    {
        byte[] original = m.get("originalExisted").getAsBoolean()
            ? Files.readAllBytes(Path.of(m.get(BACKUP_PATH).getAsString())) : null;
        if (original != null && !digest(original).equals(m.get("originalHash").getAsString()))
            throw new IOException("Capture backup changed; restore the original backup before retrying stop: " + m.get(BACKUP_PATH));
        return original;
    }

    private boolean restored(JsonObject m, byte[] current, byte[] original) throws IOException
    {
        boolean alreadyRestored = java.util.Arrays.equals(current, original);
        if (!alreadyRestored && (current == null || !digest(current).equals(m.get("writtenHash").getAsString())))
            throw new IOException("Config changed outside capture: " + target + ". Stop refuses to discard foreign edits; reconcile with backup "
                + m.get(BACKUP_PATH) + " and restore the byte-exact original before retrying stop.");
        return alreadyRestored;
    }

    private String finish(JsonObject m, byte[] original) throws IOException
    {
        Path location = Path.of(m.get("location").getAsString());
        m.addProperty("stopTime", Instant.now().toString()); m.addProperty("status", "stopped");
        atomicWrite(location.resolve("edt-mcp-capture.json"), json(m));
        Files.deleteIfExists(state());
        if (original != null) Files.delete(Path.of(m.get(BACKUP_PATH).getAsString()));
        else if (m.has("createdDirectory") && m.get("createdDirectory").getAsBoolean()) deleteIfEmpty(target.getParent());
        return "Stopped; original config restored byte-exactly (original absence restored when applicable). Log files kept. "
            + "Platform pickup may take ≤60 s.\n\nCapture settings (local machine time with offset): "
            + MarkdownUtils.escapeMarkdown(TechLogAnalysis.captureSettings(Manifest.parse(m, location), true))
            + "\n\nNext: get_tech_log {\"mode\":\"summary\",\"path\":\""
            + location.toString().replace("\\", "\\\\") + "\"}";
    }
}
