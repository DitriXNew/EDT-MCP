/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.BslModuleUtils.SOURCE_FOLDER;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.Path;

import com.ditrix.edt.mcp.server.host.Log;

final class BslPathLookup
{
    private BslPathLookup()
    {
    }

    static IFile resolveIgnoringCase(IProject project, IResource[] sourceFolders, String modulePath)
        throws CoreException
    {
        IPath relativePath = new Path(modulePath);
        IFile sourceTarget = findIgnoringCase(project, new Path(SOURCE_FOLDER).append(relativePath), modulePath);
        if (sourceTarget != null && sourceTarget.exists())
        {
            Log.info("Resolved modulePath ignoring case: " + modulePath //$NON-NLS-1$
                + " -> " + sourceTarget.getFullPath()); //$NON-NLS-1$
            return sourceTarget;
        }
        List<IFile> creationTargets = new ArrayList<>();
        IFile matched = matchAlternatives(sourceFolders, relativePath, modulePath, creationTargets);
        if (matched != null)
        {
            Log.info("Resolved modulePath ignoring case: " + modulePath //$NON-NLS-1$
                + " -> " + matched.getFullPath()); //$NON-NLS-1$
            return matched;
        }
        return creationTarget(modulePath, sourceTarget, creationTargets);
    }

    private static IFile creationTarget(String modulePath, IFile sourceTarget, List<IFile> creationTargets)
    {
        // Prefer an existing module in any source root to a missing leaf. Only
        // then select a creation handle under the canonical existing parent.
        if (sourceTarget == null && creationTargets.size() > 1)
        {
            throw Refusals.argument("Ambiguous modulePath '" + modulePath //$NON-NLS-1$
                + "': existing parent folders allow multiple creation targets: " //$NON-NLS-1$
                + creationTargets.stream().map(file -> file.getFullPath().toString()).sorted()
                    .collect(java.util.stream.Collectors.joining(", ")) //$NON-NLS-1$
                + ". Create the intended module in EDT, then pass its absolute file path."); //$NON-NLS-1$
        }
        IFile target;
        if (sourceTarget != null)
        {
            target = sourceTarget;
        }
        else
        {
            target = creationTargets.isEmpty() ? null : creationTargets.get(0);
        }
        if (target != null)
        {
            Log.info("Resolved modulePath ignoring case: " + modulePath //$NON-NLS-1$
                + " -> " + target.getFullPath()); //$NON-NLS-1$
            return target;
        }
        return null;
    }

    private static boolean alternativeFolder(IResource member)
    {
        return member.getType() == IResource.FOLDER && !SOURCE_FOLDER.equals(member.getName());
    }

    private static IFile matchAlternatives(IResource[] sourceFolders, IPath relativePath, String modulePath,
        List<IFile> creationTargets) throws CoreException
    {
        IFile matched = null;
        for (IResource member : sourceFolders)
        {
            if (!alternativeFolder(member))
            {
                continue;
            }
            IFile candidate = findIgnoringCase((IFolder) member, relativePath, modulePath);
            if (candidate == null)
            {
                continue;
            }
            if (!candidate.exists())
            {
                if (!creationTargets.contains(candidate))
                {
                    creationTargets.add(candidate);
                }
                continue;
            }
            if (matched != null && !matched.equals(candidate))
            {
                throw Refusals.argument("Ambiguous modulePath '" + modulePath //$NON-NLS-1$
                    + "': matching files exist at '" + matched.getFullPath() //$NON-NLS-1$
                    + "' and '" + candidate.getFullPath() //$NON-NLS-1$
                    + "'. Pass an absolute file path to select the intended module."); //$NON-NLS-1$
            }
            matched = candidate;
        }
        return matched;
    }

    /**
     * Walks actual resource names without consulting the host filesystem's case rules.
     * A case-sensitive segment wins even when a differently-cased sibling exists;
     * otherwise exactly one case-insensitive match is required. A folder at the final
     * segment is not a module file. A missing leaf under an existing folder returns
     * a creation handle under that folder, retaining the real parent spelling.
     */
    private static IFile findIgnoringCase(IContainer root, IPath relativePath, String modulePath)
        throws CoreException
    {
        IResource current = root;
        for (int index = 0; index < relativePath.segmentCount(); index++)
        {
            String segment = relativePath.segment(index);
            if (!(current instanceof IContainer container))
            {
                return null;
            }
            IResource matched = matchSegment(container, segment, modulePath);
            if (matched == null)
            {
                return index == relativePath.segmentCount() - 1 && container instanceof IFolder folder
                    ? folder.getFile(new Path(segment)) : null;
            }
            current = matched;
        }
        return current instanceof IFile file && file.exists() ? file : null;
    }

    private static IResource matchSegment(IContainer container, String segment, String modulePath)
        throws CoreException
    {
        IResource matched = null;
        List<String> matchingNames = new ArrayList<>();
        for (IResource member : container.members())
        {
            String name = member.getName();
            if (segment.equals(name))
            {
                return member;
            }
            if (segment.equalsIgnoreCase(name))
            {
                matched = member;
                matchingNames.add(name);
            }
        }
        if (matchingNames.size() > 1)
        {
            matchingNames.sort(String::compareTo);
            throw Refusals.argument("Ambiguous modulePath '" + modulePath //$NON-NLS-1$
                + "': segment '" + segment + "' matches " + String.join(", ", matchingNames) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + " under '" + container.getFullPath() //$NON-NLS-1$
                + "'. Use list_modules and pass the exact resource names."); //$NON-NLS-1$
        }
        return matched;
    }
}
