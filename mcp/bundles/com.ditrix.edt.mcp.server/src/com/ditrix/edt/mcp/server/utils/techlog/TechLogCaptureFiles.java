// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.utils.techlog;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;

record TechLogCaptureFiles(Path target)
{
    Path state() { return target.resolveSibling("edt-mcp-active-capture.json"); }
    Path lock()
    { return Path.of(System.getProperty("java.io.tmpdir")).resolve("edt-mcp-tech-log-" + TechLogAnalysis.hash(target.toString()) + ".lock"); }

    FileChannel lockChannel() throws IOException
    {
        // Windows keeps a delete-pending entry reserved until its handle closes, including on a crash.
        // Other systems keep the stable inode: unlinking an active Unix lock permits a second owner.
        return System.getProperty("os.name", "").startsWith("Windows")
            ? FileChannel.open(lock(), StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.DELETE_ON_CLOSE)
            : FileChannel.open(lock(), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
    }

    static void deleteIfEmpty(Path directory) throws IOException
    {
        try (var entries = Files.list(directory)) { if (entries.findAny().isPresent()) return; }
        Files.deleteIfExists(directory);
    }
    static byte[] json(JsonObject object)
    { return new GsonBuilder().setPrettyPrinting().create().toJson(object).getBytes(StandardCharsets.UTF_8); }
    static void writeNew(Path path, JsonObject object) throws IOException
    { Files.write(path, json(object), StandardOpenOption.CREATE_NEW); }
    static String digest(byte[] bytes)
    {
        try { return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    static void atomicWrite(Path path, byte[] bytes) throws IOException
    {
        Path temporary = Files.createTempFile(path.getParent(), ".edt-mcp-", ".tmp");
        try
        {
            try (FileChannel file = FileChannel.open(temporary, StandardOpenOption.WRITE))
            {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) file.write(buffer);
                file.force(true);
            }
            Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        }
        finally { Files.deleteIfExists(temporary); }
    }
}
