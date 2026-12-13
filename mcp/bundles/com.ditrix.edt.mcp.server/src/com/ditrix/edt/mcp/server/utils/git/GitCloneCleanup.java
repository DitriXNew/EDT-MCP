/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.git;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.git.GitCloneStaging.Staging;

/** Removes clone staging contents without following links or deleting a foreign container. */
final class GitCloneCleanup
{
    private GitCloneCleanup()
    {
    }

    /** Pause between those attempts. */
    private static final long CLEANUP_PAUSE_MILLIS = 200;

    /**
     * Removes the container once nothing but its marker is left in it: the marker - the proof of
     * ownership - goes last, then the directory with a NON-recursive delete, which fails on a directory
     * that has content, so a directory swapped in at that moment loses nothing.
     *
     * @return {@code true} when the container is gone
     */
    static boolean removeEmptyContainer(Staging staging)
    {
        Path container = staging.path();
        staging.beforeEmptyCheck.run();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(container))
        {
            for (Path entry : entries)
            {
                if (!Staging.MARKER.equals(entry.getFileName().toString()))
                {
                    return false; // more than the marker: keep the proof for the next attempt
                }
            }
        }
        catch (java.nio.file.NoSuchFileException e)
        {
            return true; // gone already (another program removed it): nothing is left over
        }
        catch (IOException | RuntimeException e) // NOSONAR not readable now: keep the proof, report a leftover
        {
            return false;
        }
        try
        {
            Files.deleteIfExists(container.resolve(Staging.MARKER));
        }
        catch (AccessDeniedException e)
        {
            deleteQuietly(container.resolve(Staging.MARKER));
        }
        catch (IOException | RuntimeException e) // NOSONAR kept for the next attempt
        {
            return false;
        }
        // ONE try: the marker - the proof of ownership - is gone now, so a retry could no longer tell this
        // container from one swapped in during the pause. A failure is reported, with the path.
        try
        {
            staging.containerDelete.delete(container);
            return true;
        }
        catch (IOException | RuntimeException e) // NOSONAR a handle Windows has not released yet, or content
        {
            Log.warning("git clone: the emptied staging directory " + container + " could not be removed"); //$NON-NLS-1$ //$NON-NLS-2$
            return false;
        }
    }

    /** A real directory: not a link, not a junction or other reparse point (Java reports those as "other"). */
    static boolean isPlainDirectory(BasicFileAttributes attrs)
    {
        return attrs.isDirectory() && !attrs.isSymbolicLink() && !attrs.isOther();
    }

    static boolean pause()
    {
        try
        {
            Thread.sleep(CLEANUP_PAUSE_MILLIS);
            return true;
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Deletes what {@code root} (a real path) holds - everything but its marker, which stays as the proof
     * of ownership until the container is otherwise empty. A directory that is not a plain directory (a
     * link, a junction) or whose real location is not under {@code root}'s is removed as an entry, never
     * entered; the root itself, whose identity the caller has checked just before, is not entered unless
     * it is a plain directory, and is not deleted here.
     */
    static void deleteContentsExceptMarker(Path root)
    {
        Path marker = root.resolve(Staging.MARKER);
        try
        {
            Files.walkFileTree(root, new SimpleFileVisitor<Path>()
            {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs)
                {
                    if (dir.equals(root) && !isPlainDirectory(attrs))
                    {
                        // Swapped after the identity check: not this run's to touch at all.
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    if (!isPlainDirectory(attrs) || !insideRoot(dir, root))
                    {
                        // Leads out (a junction, or anything swapped in): remove the entry, not what it names.
                        deleteQuietly(dir);
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                {
                    if (!file.equals(marker))
                    {
                        deleteQuietly(file);
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc)
                {
                    if (!file.equals(marker))
                    {
                        deleteQuietly(file);
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException exc)
                {
                    if (!dir.equals(root))
                    {
                        deleteQuietly(dir);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        }
        catch (IOException | RuntimeException e)
        {
            Log.error(GitFailureLog.typesOnly("git clone: removing a failed clone failed", e), null); //$NON-NLS-1$
        }
    }

    private static boolean insideRoot(Path dir, Path root)
    {
        try
        {
            return dir.toRealPath().startsWith(root);
        }
        catch (IOException | RuntimeException e) // NOSONAR cannot tell where it leads: do not enter it
        {
            return false;
        }
    }

    private static void deleteQuietly(Path path)
    {
        try
        {
            Files.deleteIfExists(path);
        }
        catch (AccessDeniedException e)
        {
            // git writes its object files read-only, and Windows refuses to delete a read-only file.
            try
            {
                Files.setAttribute(path, "dos:readonly", Boolean.FALSE, LinkOption.NOFOLLOW_LINKS); //$NON-NLS-1$
                Files.deleteIfExists(path);
            }
            catch (IOException | RuntimeException again) // NOSONAR retried by the caller, reported as left over
            {
                // left for the next attempt
            }
        }
        catch (IOException | RuntimeException e) // NOSONAR retried by the caller, reported as left over
        {
            // left for the next attempt (a handle Windows has not released yet)
        }
    }
}
