/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.move;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;

import com.ditrix.edt.mcp.server.tools.hierarchy.CandidateModules;
import com.ditrix.edt.mcp.server.utils.BslModuleUtils;
import com.ditrix.edt.mcp.server.utils.InOrderPool;
import com.ditrix.edt.mcp.server.utils.ModuleAddressAnswer;
import com.ditrix.edt.mcp.server.utils.Refusals;

/** Workspace inventory, independent of the reference index. Filtering never grants write authority. */
record MoveInventory(List<IProject> projects, Map<IFile, Long> stamps, Map<IFile, Long> metadata)
{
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
                    String extension = other.getFileExtension();
                    if ("form".equalsIgnoreCase(extension) || "mdo".equalsIgnoreCase(extension))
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
                    throw Refusals.state("Incomplete source inventory in " + project.getName()
                        + ". Check the source folder and retry.");
                }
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

    List<IFile> candidates(MoveScope scope, List<String> methods, BooleanSupplier expired)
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
            if (decisions[i] == CandidateModules.PREFILTER_UNREADABLE)
            {
                throw Refusals.state("Cannot read " + label(file) + ". Check encoding and refresh it in EDT.");
            }
            // An adopted target can capture a helper even without mentioning a selected method.
            if (decisions[i] == CandidateModules.PREFILTER_MENTIONS
                || counterpart(file, scope.source()) || counterpart(file, scope.target()))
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

    /** Re-run under the workspace rule, including previously irrelevant files and newly added callers. */
    String recheck(BooleanSupplier expired)
    {
        MoveInventory current = capture(projects, expired);
        if (!metadata.equals(current.metadata()))
        {
            return "A form or metadata object changed during the scan. Preview again to verify call bindings.";
        }
        Map<IFile, Long> now = current.stamps();
        for (var entry : stamps.entrySet())
        {
            if (expired.getAsBoolean()) return "Call verification was interrupted. Preview again.";
            IFile file = entry.getKey();
            if (!entry.getValue().equals(now.remove(file)) || !file.isSynchronized(IResource.DEPTH_ZERO))
            {
                return label(file) + " changed during the scan. Refresh and preview again.";
            }
        }
        return now.isEmpty() ? null : "New module " + label(now.keySet().iterator().next()) + ". Preview again.";
    }

    static String label(IFile file)
    {
        return file.getProject().getName() + " / " + ModuleAddressAnswer.ofFile(file).label();
    }
}
