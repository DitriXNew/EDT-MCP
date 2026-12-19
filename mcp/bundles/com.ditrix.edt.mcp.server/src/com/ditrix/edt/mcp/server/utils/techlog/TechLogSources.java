// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.utils.techlog;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.zip.ZipFile;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.WorkspacePaths;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.Capture;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogReader.Source;

final class TechLogSources
{
    private TechLogSources() { }

    /** {@code named}: the file as the caller gave it, whose name says its format when {@code path} is its real path. */
    static List<Source> sources(Path path, Path named, long deadline) throws IOException
    {
        if (!path.isAbsolute() || !Files.exists(path))
            throw new IOException("Path '" + path + "' must be an existing absolute file or directory; pass path again.");
        List<Path> files = Files.isDirectory(path) ? discover(path, deadline) : List.of(path);
        List<Source> result = new ArrayList<>();
        for (Path file : files)
        {
            if (Files.isDirectory(path)) checkDiscovery(path, deadline, result.size());
            long size = Files.size(file), mtime = Files.getLastModifiedTime(file).toMillis();
            if ((Files.isDirectory(path) ? file : named).toString().endsWith(".zip"))
            {
                try (ZipFile zip = new ZipFile(file.toFile()))
                {
                    TechLogReader.zipSources(path, file, size, mtime, deadline, zip.entries(), result);
                }
            }
            else result.add(new Source(file, "", size, mtime, size));
        }
        result.sort(Comparator.comparing(s -> s.file() + "!" + s.member()));
        return result;
    }

    /** A folder link or junction leading outside the walked directory is skipped (Java walks junctions). */
    private static List<Path> discover(Path path, long deadline) throws IOException
    {
        Path realRoot = path.toRealPath();
        List<Path> found = new ArrayList<>();
        List<Path> skipped = new ArrayList<>();
        Files.walkFileTree(path, new SimpleFileVisitor<Path>()
        {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) throws IOException
            {
                checkDiscovery(path, deadline, found.size());
                if (!dir.equals(path) && WorkspacePaths.leavesRoot(dir, attributes, realRoot))
                {
                    skipped.add(dir);
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException
            {
                checkDiscovery(path, deadline, found.size());
                if (attributes.isSymbolicLink() && isLog(file))
                    throw new IOException("Linked log entries are not supported. Pass a regular file or directory.");
                if (attributes.isRegularFile() && isLog(file))
                    found.add(file);
                return FileVisitResult.CONTINUE;
            }
        });
        if (!skipped.isEmpty())
            Log.warning("Tech log discovery under '" + path + "' skipped " + skipped.size()
                + " folder(s) leading outside it through a link or junction, first '" + skipped.get(0) + "'.");
        found.sort(Comparator.naturalOrder());
        return found;
    }

    static void checkDiscovery(Path path, long deadline, int found) throws IOException
    {
        if (System.nanoTime() >= deadline || found >= 50_000 || Thread.currentThread().isInterrupted())
            throw new IOException("File discovery budget reached at '" + path + "' after " + found
                + " log files/members; total MB is not yet known and no complete index was produced. "
                + "Use a file/subdirectory or a larger readBudgetSeconds (up to 30).");
    }

    private static boolean isLog(Path path)
    { return isLog(path.getFileName().toString()); }

    static boolean isLog(String fileName)
    {
        String name = fileName.toLowerCase(java.util.Locale.ROOT);
        return name.matches(".*\\.log(?:\\.\\d+)?(?:\\.zip)?");
    }

    static Path realPath(Path named) throws IOException
    {
        // The real path is read and keys the cache; the caller's name says the format and where the manifest lies.
        Path path = named;
        if (named.isAbsolute() && Files.exists(named))
        {
            try
            {
                path = named.toRealPath();
            }
            catch (java.nio.file.NoSuchFileException e) // Gone meanwhile: sources() refuses it as on master
            {
                path = named;
            }
        }
        return path;
    }

    static Capture capture(Path path)
    {
        Path manifest = (Files.isDirectory(path) ? path : path.getParent()).resolve("edt-mcp-capture.json");
        if (!Files.isRegularFile(manifest, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return Capture.NONE;
        String unreadable = "Unreadable capture manifest " + manifest;
        try
        {
            if (Files.size(manifest) > 1024 * 1024) return new Capture(null, unreadable + " (exceeds 1 MB); coverage unknown.");
            var parsed = com.google.gson.JsonParser.parseString(Files.readString(manifest)).getAsJsonObject();
            var own = TechLogCapture.Manifest.parse(parsed, manifest.getParent());
            return new Capture(own, own != null ? "Capture manifest: " + manifest : "Capture manifest " + manifest
                + " is not one manage_tech_log wrote, or its events disagree with its settings; coverage unknown.");
        }
        catch (Exception e)
        {
            // The parser quotes the file (a key path, a token).
            return new Capture(null, unreadable + " (" + e.getClass().getSimpleName() + "); coverage unknown.");
        }
    }
}
