/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.move;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.eclipse.core.filesystem.EFS;
import org.eclipse.core.filesystem.IFileStore;
import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceProxy;
import org.eclipse.core.runtime.CoreException;

import com._1c.g5.v8.dt.bsl.resource.BslBinaryContentDescriber;
import com.ditrix.edt.mcp.server.tools.hierarchy.CandidateModules;
import com.ditrix.edt.mcp.server.utils.BslModuleUtils;
import com.ditrix.edt.mcp.server.utils.InOrderPool;
import com.ditrix.edt.mcp.server.utils.ModuleAddressAnswer;
import com.ditrix.edt.mcp.server.utils.Refusals;

/** Workspace inventory, independent of the reference index. Filtering never grants write authority. */
record MoveInventory(List<IProject> projects, Map<IFile, Long> stamps, Map<IFile, Long> metadata)
{
    /** How old a full disk check may be when the write starts. Its own walk is of the same order on a large project. */
    static final long FRESH_NANOS = TimeUnit.SECONDS.toNanos(10);
    private static final String METADATA_CHANGED =
        "A form or metadata object changed during the scan. Preview again to verify call bindings.";
    private static final String INTERRUPTED = "Call verification was interrupted. Preview again.";

    static MoveInventory capture(List<IProject> projects, BooleanSupplier expired)
    {
        List<IFile> files = new ArrayList<>();
        Map<IFile, Long> metadata = new LinkedHashMap<>();
        for (IProject project : projects)
        {
            var folder = project.getFolder(BslModuleUtils.SOURCE_FOLDER);
            try
            {
                if (!folder.exists() || !CandidateModules.collectFiles(folder, files, expired, skipped -> {
                    throw Refusals.state("Cannot follow a link at " + skipped.getFullPath()
                        + ". Keep the source tree inside its project.");
                }, other -> {
                    // A new form attribute or object property can shadow a qualifier without
                    // changing a single BSL byte while consent is pending.
                    if (isMetadata(other.getName()))
                    {
                        if (!other.isSynchronized(IResource.DEPTH_ZERO))
                        {
                            throw Refusals.state("Metadata is out of sync in " + project.getName()
                                + ". Refresh the project before previewing.");
                        }
                        metadata.put(other, other.getModificationStamp());
                    }
                }))
                {
                    throw incomplete(project);
                }
                requireNothingNewOnDisk(folder, expired);
            }
            catch (CoreException e)
            {
                throw Refusals.state("Cannot enumerate " + project.getName() + ". Refresh it and preview again.");
            }
        }
        files.sort(Comparator.comparing(file -> file.getFullPath().toString()));
        Map<IFile, Long> stamps = new LinkedHashMap<>();
        for (IFile file : files)
        {
            stamps.put(file, file.getModificationStamp());
        }
        return new MoveInventory(projects, stamps, metadata);
    }

    private static IllegalStateException incomplete(IProject project)
    {
        return Refusals.state("Incomplete source inventory in " + project.getName()
            + ". Check the source folder and retry.");
    }

    /** The resource tree holds only what EDT has read, so a caller created by another program needs a disk listing. */
    private static void requireNothingNewOnDisk(IFolder source, BooleanSupplier expired) throws CoreException
    {
        List<IFolder> folders = new ArrayList<>();
        source.accept(proxy -> {
            if (proxy.getType() != IResource.FOLDER)
            {
                return false;
            }
            folders.add((IFolder)proxy.requestResource());
            return true;
        }, IResource.NONE);
        InOrderPool.forEachInOrder(folders, MoveInventory::newOnDisk, expired, InOrderPool.defaultThreads(),
            "MCP-move-disk", (index, found) -> {
                if (found == null)
                {
                    throw incomplete(source.getProject());
                }
                if (!found.isEmpty())
                {
                    throw Refusals.state(found);
                }
            });
    }

    /** @return the refusal for a module, form, metadata object or folder EDT has not read yet, otherwise empty */
    private static String newOnDisk(IFolder folder)
    {
        try
        {
            Set<String> known = new HashSet<>();
            for (IResource member : folder.members(IContainer.INCLUDE_HIDDEN | IContainer.INCLUDE_TEAM_PRIVATE_MEMBERS))
            {
                known.add(member.getName());
            }
            IFileStore store = EFS.getStore(folder.getLocationURI());
            for (String name : store.childNames(EFS.NONE, null))
            {
                if (known.contains(name))
                {
                    continue;
                }
                boolean scanned = isScanned(name);
                // The platform's own check applies the project's resource filters: EDT never reads a filtered file.
                if ((scanned || store.getChild(name).fetchInfo().isDirectory())
                    && !folder.isSynchronized(IResource.DEPTH_ONE))
                {
                    return (scanned ? label(folder.getFile(name))
                        : folder.getProject().getName() + " / " + folder.getFolder(name).getProjectRelativePath())
                        + " is on disk but not in EDT yet. Refresh the project and preview again.";
                }
            }
            return "";
        }
        catch (CoreException e)
        {
            throw Refusals.state("Cannot list " + folder.getProject().getName() + " / "
                + folder.getProjectRelativePath() + ". Refresh the project and preview again.");
        }
    }

    /** @param withoutSource receives each module supplied without source text: nobody can read or edit its calls */
    List<IFile> candidates(MoveScope scope, List<String> methods, BooleanSupplier expired,
        Consumer<IFile> withoutSource)
    {
        for (IFile endpoint : List.of(scope.source(), scope.target()))
        {
            if (!BslModuleUtils.SOURCE_FOLDER.equals(endpoint.getProjectRelativePath().segment(0))
                || (endpoint.exists() && !stamps.containsKey(endpoint)))
            {
                throw Refusals.state(label(endpoint) + " is outside the scanned src tree. "
                    + "Use common modules in the configuration source folder.");
            }
        }
        Set<String> names = methods.stream().map(CandidateModules::foldCase).collect(Collectors.toSet());
        List<IFile> files = new ArrayList<>(stamps.keySet());
        files.remove(scope.source());
        files.remove(scope.target());
        byte[] decisions = CandidateModules.prefilterInOrder(files, MoveInventory::readForFilter,
            text -> CandidateModules.mentionsAnyIdentifier(text, names), expired, InOrderPool.defaultThreads());
        List<IFile> result = new ArrayList<>();
        // Bind declarations first. The target needs the moved bodies' dependencies to detect capture.
        result.add(scope.source());
        result.add(scope.target());
        for (int i = 0; i < decisions.length; i++)
        {
            IFile file = files.get(i);
            if (decisions[i] == CandidateModules.PREFILTER_NOT_EXAMINED || expired.getAsBoolean())
            {
                throw Refusals.state("The BSL scan is incomplete at " + label(file) + ". Preview again.");
            }
            boolean overlay = counterpart(file, scope.source()) || counterpart(file, scope.target());
            if (decisions[i] == CandidateModules.PREFILTER_UNREADABLE)
            {
                if (!overlay && hasNoSource(file))
                {
                    withoutSource.accept(file);
                    continue;
                }
                throw Refusals.state("Cannot read " + label(file) + ". Check encoding and refresh it in EDT.");
            }
            // An adopted target can capture a helper even without mentioning a selected method.
            if (decisions[i] == CandidateModules.PREFILTER_MENTIONS || overlay)
            {
                result.add(file);
            }
        }
        return result;
    }

    private static boolean counterpart(IFile file, IFile endpoint)
    {
        return file.getProjectRelativePath().toString().equalsIgnoreCase(endpoint.getProjectRelativePath().toString());
    }

    private static boolean hasNoSource(IFile file)
    {
        try (InputStream content = file.getContents(false))
        {
            return BslBinaryContentDescriber.isBslBinaryContent(content);
        }
        catch (CoreException | IOException unreadable)
        {
            return false;
        }
    }

    private static String readForFilter(IFile file)
    {
        try
        {
            return MoveWrites.read(file).text();
        }
        catch (Exception unreadable)
        {
            return null; // CandidateModules reports this verdict with the module address.
        }
    }

    /** Whether a file with this name can hold a call or change how one is bound. */
    private static boolean isScanned(String name)
    {
        return isMetadata(name) || name.toLowerCase(Locale.ROOT).endsWith(".bsl");
    }

    private static boolean isMetadata(String name)
    {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".form") || lower.endsWith(".mdo");
    }

    /**
     * Compares every file with the disk, including previously irrelevant files and newly added callers. It costs
     * seconds on a large configuration, so the write runs it just before it waits for the workspace rule.
     * Nothing locks the disk against other programs: a file they create or edit after this check is not seen
     * unless EDT refreshes it before the write.
     */
    String recheck(BooleanSupplier expired)
    {
        MoveInventory current;
        try
        {
            current = capture(projects, expired);
        }
        catch (IllegalStateException refusal)
        {
            if (!(refusal instanceof Refusals.Marker)) throw refusal;
            return refusal.getMessage();
        }
        if (!metadata.equals(current.metadata()))
        {
            return METADATA_CHANGED;
        }
        Map<IFile, Long> now = current.stamps();
        for (var entry : stamps.entrySet())
        {
            if (expired.getAsBoolean()) return INTERRUPTED;
            IFile file = entry.getKey();
            if (!entry.getValue().equals(now.remove(file)) || !file.isSynchronized(IResource.DEPTH_ZERO))
            {
                return changed(file);
            }
        }
        return now.isEmpty() ? null : newModule(now.keySet().iterator().next());
    }

    /**
     * Under the workspace rule nobody can change the resource tree, so comparing it in memory covers every edit made
     * in EDT since the scan. A change outside EDT is found by {@link #recheck}: run it again when it is no longer fresh.
     */
    String recheckUnderRule(long diskCheckedAt, BooleanSupplier expired)
    {
        if (System.nanoTime() - diskCheckedAt > FRESH_NANOS)
        {
            return recheck(expired);
        }
        Map<IFile, Long> left = new HashMap<>(stamps);
        left.putAll(metadata);
        String[] problem = new String[1];
        for (IProject project : projects)
        {
            try
            {
                project.getFolder(BslModuleUtils.SOURCE_FOLDER).accept(proxy -> {
                    if (problem[0] == null && expired.getAsBoolean())
                    {
                        problem[0] = INTERRUPTED;
                    }
                    if (problem[0] == null && proxy.getType() == IResource.FILE)
                    {
                        problem[0] = compare(proxy, left);
                    }
                    return problem[0] == null;
                }, IResource.NONE);
            }
            catch (CoreException e)
            {
                return "Cannot enumerate " + project.getName() + ". Refresh it and preview again.";
            }
        }
        if (problem[0] != null || left.isEmpty())
        {
            return problem[0];
        }
        IFile gone = left.keySet().iterator().next();
        return metadata.containsKey(gone) ? METADATA_CHANGED : changed(gone);
    }

    private static String compare(IResourceProxy proxy, Map<IFile, Long> left)
    {
        boolean owner = isMetadata(proxy.getName());
        if (!isScanned(proxy.getName()))
        {
            return null;
        }
        IFile file = (IFile)proxy.requestResource();
        Long before = left.remove(file);
        if (before != null && before.longValue() == proxy.getModificationStamp())
        {
            return null;
        }
        return owner ? METADATA_CHANGED : before == null ? newModule(file) : changed(file);
    }

    private static String changed(IFile file)
    {
        return label(file) + " changed during the scan. Refresh and preview again.";
    }

    private static String newModule(IFile file)
    {
        return "New module " + label(file) + ". Preview again.";
    }

    static String label(IFile file)
    {
        return file.getProject().getName() + " / " + ModuleAddressAnswer.ofFile(file).label();
    }
}
