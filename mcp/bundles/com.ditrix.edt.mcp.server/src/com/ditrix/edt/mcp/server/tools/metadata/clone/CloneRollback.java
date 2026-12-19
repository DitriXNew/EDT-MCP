/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;

import com.ditrix.edt.mcp.server.utils.NativeMetadataClone;

/**
 * The files of a native copy whose BM transaction rolled back. EDT's copier writes the external files of the clone
 * during the transaction, so a rollback leaves them on disk; this removes exactly what the copiers of this call
 * created (each refused an existing target), never a file or folder that existed before.
 */
final class CloneRollback
{
    /** What the removal did: project-relative paths removed, and those left behind (a folder ends with '/'). */
    record Outcome(List<String> removed, List<String> remaining)
    {
    }

    /** The copiers of this call; the transaction body adds each before it copies. */
    final List<NativeMetadataClone> copiers = new CopyOnWriteArrayList<>();
    private final AtomicBoolean bodyFailed = new AtomicBoolean();
    private final AtomicReference<Outcome> outcome = new AtomicReference<>();

    /** Runs the BM task body; a throw from it makes BM roll the transaction back, which is recorded here. */
    <T> T body(Supplier<T> body)
    {
        try
        {
            return body.get();
        }
        catch (RuntimeException e)
        {
            bodyFailed.set(true);
            throw e;
        }
    }

    /**
     * Runs the whole write, still under the caller's workspace rule; after a rolled-back body it removes what the
     * copiers wrote before the failure leaves.
     */
    <T> T write(IProject project, Supplier<T> write)
    {
        try
        {
            return write.get();
        }
        catch (RuntimeException e)
        {
            if (bodyFailed.get())
            {
                List<String> files = new ArrayList<>();
                Set<String> folders = new LinkedHashSet<>();
                for (NativeMetadataClone copier : copiers)
                {
                    files.addAll(copier.writtenFiles());
                    folders.addAll(copier.createdFolders());
                }
                outcome.set(remove(project, files, folders));
            }
            throw e;
        }
    }

    /** The removal after a rolled-back body, or {@code null} when the body did not fail. */
    Outcome outcome()
    {
        return outcome.get();
    }

    /**
     * Removes the files, then each folder once it is empty, deepest first.
     *
     * @param files project-relative files the copiers created
     * @param folders project-relative folders the copiers created
     */
    static Outcome remove(IProject project, List<String> files, Set<String> folders)
    {
        List<String> removed = new ArrayList<>();
        List<String> remaining = new ArrayList<>();
        for (String path : files)
        {
            deleteFile(project.getFile(path), path, removed, remaining);
        }
        List<String> deepestFirst = new ArrayList<>(folders);
        deepestFirst.sort(Comparator.comparingInt(String::length).reversed());
        for (String path : deepestFirst)
        {
            deleteEmptyFolder(project.getFolder(path), path, removed, remaining);
        }
        return new Outcome(List.copyOf(removed), List.copyOf(remaining));
    }

    private static void deleteFile(IFile file, String path, List<String> removed, List<String> remaining)
    {
        if (!file.exists())
        {
            return;
        }
        try
        {
            // Not forced: a file out of sync with the disk is someone else's change and stays.
            file.delete(false, null);
            removed.add(path);
        }
        catch (CoreException e)
        {
            remaining.add(path);
        }
    }

    private static void deleteEmptyFolder(IFolder folder, String path, List<String> removed, List<String> remaining)
    {
        if (!folder.exists())
        {
            return;
        }
        try
        {
            if (folder.members().length > 0)
            {
                remaining.add(path + "/");
                return;
            }
            folder.delete(false, null);
            removed.add(path + "/");
        }
        catch (CoreException e)
        {
            remaining.add(path + "/");
        }
    }
}
