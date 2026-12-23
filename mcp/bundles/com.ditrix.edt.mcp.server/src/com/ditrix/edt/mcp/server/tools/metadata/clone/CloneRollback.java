/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import java.io.IOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.IPath;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.CopyWrites;

/**
 * The files of a native copy whose BM transaction rolled back. EDT's copier writes the external files of the clone
 * during the transaction, so a rollback leaves them on disk; this removes exactly what the copiers of this call
 * created (each refused an existing target), never a file or folder that existed before, and never anything that
 * appeared in a created folder without this call writing it.
 */
final class CloneRollback
{
    /**
     * What the removal did, as project-relative paths (a folder ends with '/'): what was removed; what this call
     * created and could not remove or could not confirm absent; and created folders left in place because they hold
     * content this call did not write.
     */
    record Outcome(List<String> removed, List<String> remaining, List<String> kept)
    {
        /** This outcome and a later one; each path is named once. */
        private Outcome and(Outcome later)
        {
            return new Outcome(union(removed, later.removed), union(remaining, later.remaining),
                union(kept, later.kept));
        }

        private static List<String> union(List<String> first, List<String> second)
        {
            Set<String> all = new LinkedHashSet<>(first);
            all.addAll(second);
            return List.copyOf(all);
        }
    }

    private static final LinkOption[] NO_FOLLOW = {LinkOption.NOFOLLOW_LINKS};
    private static final int ALL_MEMBERS = IContainer.INCLUDE_HIDDEN | IContainer.INCLUDE_TEAM_PRIVATE_MEMBERS;

    /** The copiers of this call; the transaction body adds each before it copies. */
    final List<CopyWrites> copiers = new CopyOnWriteArrayList<>();
    private final AtomicBoolean bodyFailed = new AtomicBoolean();
    private final AtomicReference<Outcome> outcome = new AtomicReference<>();
    /** What removing the files of the attempts BM rolled back and ran again did. */
    private final AtomicReference<Outcome> earlier = new AtomicReference<>(new Outcome(List.of(), List.of(), List.of()));
    private final AtomicReference<IProject> target = new AtomicReference<>();

    /**
     * Runs one attempt of the BM task body. A throw from it makes BM roll that transaction back; BM may run the body
     * again (a deadlock retry), so only the last attempt decides. The files of the attempt before are removed first:
     * the copy refuses a target that exists.
     */
    <T> T body(Supplier<T> body)
    {
        if (bodyFailed.getAndSet(false) && !copiers.isEmpty())
        {
            Outcome undone = removeWritten(target.get());
            copiers.clear();
            earlier.updateAndGet(before -> before.and(undone));
        }
        try
        {
            return body.get();
        }
        catch (RuntimeException | Error e) // NOSONAR BM's deadlock signal is an Error; it is rethrown unchanged
        {
            bodyFailed.set(true);
            throw e;
        }
    }

    /**
     * Runs the whole write, still under the caller's workspace rule; after a rolled-back body it removes what the
     * copiers wrote before the failure leaves. The failure is always rethrown as it was.
     */
    <T> T write(IProject project, Supplier<T> write)
    {
        target.set(project);
        try
        {
            return write.get();
        }
        catch (RuntimeException e)
        {
            if (bodyFailed.get())
            {
                cleanUp(project, e);
            }
            throw e;
        }
    }

    /** A cleanup failure never replaces {@code failure}; when the writes cannot even be listed the outcome stays unknown. */
    private void cleanUp(IProject project, RuntimeException failure)
    {
        try
        {
            outcome.set(earlier.get().and(removeWritten(project)));
        }
        catch (RuntimeException listing)
        {
            failure.addSuppressed(listing);
        }
    }

    /** Removes what the registered copiers wrote; throws only when their writes cannot be listed. */
    private Outcome removeWritten(IProject project)
    {
        List<String> files = new ArrayList<>();
        Set<String> folders = new LinkedHashSet<>();
        List<String> uncertain = new ArrayList<>();
        for (CopyWrites copier : copiers)
        {
            files.addAll(copier.writtenFiles());
            folders.addAll(copier.createdFolders());
            uncertain.addAll(copier.uncertainWrites());
        }
        try
        {
            return remove(project, files, folders, uncertain);
        }
        catch (RuntimeException cleanup)
        {
            Log.warning("Could not remove the files of a rolled-back clone: " + cleanup); //$NON-NLS-1$
            List<String> all = new ArrayList<>(files);
            folders.forEach(folder -> all.add(folder + "/"));
            all.addAll(uncertain);
            return new Outcome(List.of(), List.copyOf(all), List.of());
        }
    }

    /** The removal after a rolled-back body, or {@code null} when the body did not fail or its writes are unknown. */
    Outcome outcome()
    {
        return outcome.get();
    }

    /**
     * Removes the files, then each folder that is really empty, deepest first. Each removal is isolated; whatever
     * fails is reported, never thrown.
     *
     * @param files project-relative files the copiers created
     * @param folders project-relative folders the copiers created
     * @param uncertain writes the copiers could not enumerate; reported as remaining
     */
    static Outcome remove(IProject project, List<String> files, Set<String> folders, List<String> uncertain)
    {
        List<String> removed = new ArrayList<>();
        List<String> remaining = new ArrayList<>();
        List<String> kept = new ArrayList<>();
        for (String path : files)
        {
            try
            {
                removeFile(project.getFile(path), path, removed, remaining);
            }
            catch (Exception e)
            {
                remaining.add(path);
            }
        }
        List<String> deepestFirst = new ArrayList<>(folders);
        deepestFirst.sort(Comparator.comparingInt(String::length).reversed());
        for (String path : deepestFirst)
        {
            try
            {
                removeFolder(project.getFolder(path), path + "/", removed, remaining, kept);
            }
            catch (Exception e)
            {
                remaining.add(path + "/");
            }
        }
        remaining.addAll(uncertain);
        return new Outcome(List.copyOf(removed), List.copyOf(remaining), List.copyOf(kept));
    }

    private static void removeFile(IFile file, String path, List<String> removed, List<String> remaining)
        throws Exception
    {
        // A file written behind the workspace's back is unknown to it until refreshed.
        file.refreshLocal(IResource.DEPTH_ZERO, null);
        Path location = location(file);
        boolean present = file.exists() || location == null || Files.exists(location, NO_FOLLOW);
        if (!present)
        {
            return;
        }
        if (file.exists())
        {
            // Not forced; the refresh above brought it in sync with the disk.
            file.delete(false, null);
        }
        if (location == null || Files.exists(location, NO_FOLLOW))
        {
            remaining.add(path);
        }
        else
        {
            removed.add(path);
        }
    }

    private static void removeFolder(IFolder folder, String path, List<String> removed, List<String> remaining,
        List<String> kept) throws Exception
    {
        Path location = location(folder);
        if (location == null)
        {
            remaining.add(path);
            return;
        }
        if (!Files.exists(location, NO_FOLLOW))
        {
            folder.refreshLocal(IResource.DEPTH_ZERO, null);
            return;
        }
        if (!Files.isDirectory(location, NO_FOLLOW) || hasEntries(location)
            || folder.exists() && folder.members(ALL_MEMBERS).length > 0)
        {
            kept.add(path);
            return;
        }
        try
        {
            // Unlike IResource.delete, this removes only an empty directory and never takes children with it.
            Files.delete(location);
        }
        catch (DirectoryNotEmptyException e)
        {
            kept.add(path);
            return;
        }
        folder.refreshLocal(IResource.DEPTH_ZERO, null);
        removed.add(path);
    }

    private static boolean hasEntries(Path directory) throws IOException
    {
        try (Stream<Path> entries = Files.list(directory))
        {
            return entries.findAny().isPresent();
        }
    }

    private static Path location(IResource resource)
    {
        IPath location = resource.getLocation();
        return location == null ? null : location.toFile().toPath();
    }
}
