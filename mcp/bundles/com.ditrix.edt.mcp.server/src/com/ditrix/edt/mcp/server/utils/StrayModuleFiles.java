/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceProxy;
import org.eclipse.core.resources.IResourceProxyVisitor;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.OperationCanceledException;

import com.ditrix.edt.mcp.server.protocol.ToolResult;

/**
 * The .bsl files an EDT project holds outside its source folder, such as an agent's drafts in
 * {@code .qwen/tmp/}. EDT takes every .bsl of a project for a configuration module, and its export
 * logs an ExportException for each one it cannot attach to an object.
 * <p>
 * Cheap at any scale: visits resource proxies of the workspace tree, never descends into {@code src/} or into
 * a module root of another top-level folder ({@link BslModuleFiles#resolveModuleFile} accepts those,
 * #649), and stops after {@link #MAX_VISITED} resources. Never throws: a scan that cannot read the
 * tree reports nothing.
 */
public final class StrayModuleFiles
{
    /** The result member with the human-readable warning. */
    public static final String KEY_WARNING = "warning"; //$NON-NLS-1$

    /** The result member with the structured findings, one per project. */
    public static final String KEY_STRAY_MODULE_FILES = "strayModuleFiles"; //$NON-NLS-1$

    /** How many paths a finding lists. */
    static final int MAX_LISTED = 10;

    /** How many resources a project scan visits at most. */
    static final int MAX_VISITED = 20_000;

    private static final String BSL_SUFFIX = ".bsl"; //$NON-NLS-1$
    private static final String CONFIGURATION_FOLDER = "Configuration"; //$NON-NLS-1$
    private static final String GIT_FOLDER = ".git"; //$NON-NLS-1$

    private StrayModuleFiles()
    {
    }

    /**
     * Stray .bsl files of one project.
     *
     * @param project the project name
     * @param total how many were found
     * @param complete whether the scan saw the whole tree; {@code false}: there may be more
     * @param paths up to {@link #MAX_LISTED} project-relative paths
     */
    public record Finding(String project, int total, boolean complete, List<String> paths)
    {
    }

    /**
     * Adds the warning to a JSON result when any of the projects holds stray .bsl files; any other
     * result, or one that cannot be parsed, is returned as it was.
     *
     * @param json the tool's result
     * @param projectNames the projects to scan
     * @return the result, with {@link #KEY_WARNING} and {@link #KEY_STRAY_MODULE_FILES} when found
     */
    public static String annotate(String json, Collection<String> projectNames)
    {
        try
        {
            List<Finding> findings = new ArrayList<>();
            for (String name : projectNames)
            {
                ProjectContext context = ProjectContext.of(name);
                Finding finding = context.isOpen() ? scan(context.project()) : null;
                if (finding != null)
                {
                    findings.add(finding);
                }
            }
            return withFindings(json, findings);
        }
        catch (RuntimeException e) // NOSONAR a warning must never fail the result it annotates
        {
            return json;
        }
    }

    /** Package-visible for tests: puts the findings into the result. */
    static String withFindings(String json, List<Finding> findings)
    {
        if (findings.isEmpty() || json == null)
        {
            return json;
        }
        ToolResult result;
        try
        {
            result = ToolResult.parse(json);
        }
        catch (RuntimeException e) // NOSONAR a result that is not a JSON object passes unchanged
        {
            return json;
        }
        result.put(KEY_WARNING, warning(findings));
        List<Map<String, Object>> entries = new ArrayList<>();
        for (Finding finding : findings)
        {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("project", finding.project()); //$NON-NLS-1$
            entry.put("total", finding.total()); //$NON-NLS-1$
            entry.put("scanComplete", finding.complete()); //$NON-NLS-1$
            entry.put("paths", finding.paths()); //$NON-NLS-1$
            entries.add(entry);
        }
        result.put(KEY_STRAY_MODULE_FILES, entries);
        return result.toJson();
    }

    /**
     * Scans one project.
     *
     * @param project an open project
     * @return the finding, or {@code null} when there is none or the tree cannot be read
     */
    static Finding scan(IProject project)
    {
        Walk walk = new Walk();
        try
        {
            project.accept(walk, IResource.NONE);
        }
        catch (OperationCanceledException e)
        {
            walk.cut = true; // the walk stopped itself at its bound
        }
        catch (CoreException e)
        {
            return null;
        }
        return walk.total == 0 ? null
            : new Finding(project.getName(), walk.total, !walk.cut, walk.paths);
    }

    /** Whether a .bsl at this project-relative path lies outside every place a module may live. */
    static boolean isStray(IPath path)
    {
        if (path.segmentCount() < 3)
        {
            return true; // at the project root or directly under a top-level folder
        }
        return !BslModuleUtils.SOURCE_FOLDER.equals(path.segment(0)) && !isModuleRoot(path.segment(1));
    }

    private static boolean isModuleRoot(String folder)
    {
        return CONFIGURATION_FOLDER.equals(folder) || MetadataTypeUtils.getTypeByDirectoryName(folder) != null;
    }

    static String warning(List<Finding> findings)
    {
        StringBuilder text = new StringBuilder();
        for (Finding finding : findings)
        {
            text.append(finding.complete() ? "" : "At least ").append(finding.total()) //$NON-NLS-1$ //$NON-NLS-2$
                .append(finding.total() == 1 ? " .bsl file lies" : " .bsl files lie") //$NON-NLS-1$ //$NON-NLS-2$
                .append(" outside the source folder of project '").append(finding.project()).append("': ") //$NON-NLS-1$ //$NON-NLS-2$
                .append(String.join(", ", finding.paths())); //$NON-NLS-1$
            if (finding.total() > finding.paths().size())
            {
                text.append(" and ").append(finding.total() - finding.paths().size()).append(" more"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            text.append(". "); //$NON-NLS-1$
        }
        return text.append("EDT takes them for configuration modules: the export logs an ExportException for each, " //$NON-NLS-1$
            + "and moving or deleting one during a build can break the build. Move them out of the project folder.") //$NON-NLS-1$
            .toString();
    }

    /** One bounded walk: proxies come one at a time, so the bound also stops the enumeration of a wide folder. */
    private static final class Walk implements IResourceProxyVisitor
    {
        private final List<String> paths = new ArrayList<>();
        private int total;
        private int visited;
        private boolean cut;

        @Override
        public boolean visit(IResourceProxy proxy)
        {
            if (proxy.getType() == IResource.PROJECT)
            {
                return true;
            }
            if (++visited > MAX_VISITED)
            {
                throw new OperationCanceledException();
            }
            if (proxy.getType() == IResource.FILE)
            {
                file(proxy);
                return false;
            }
            return descends(projectRelative(proxy));
        }

        private void file(IResourceProxy proxy)
        {
            if (!proxy.getName().toLowerCase(Locale.ROOT).endsWith(BSL_SUFFIX))
            {
                return;
            }
            IPath path = projectRelative(proxy);
            if (isStray(path))
            {
                total++;
                if (paths.size() < MAX_LISTED)
                {
                    paths.add(path.toString());
                }
            }
        }

        private static IPath projectRelative(IResourceProxy proxy)
        {
            return proxy.requestFullPath().removeFirstSegments(1).makeRelative();
        }

        private static boolean descends(IPath folder)
        {
            String name = folder.lastSegment();
            if (folder.segmentCount() == 1)
            {
                return !BslModuleUtils.SOURCE_FOLDER.equals(name) && !GIT_FOLDER.equals(name);
            }
            return folder.segmentCount() != 2 || !isModuleRoot(name);
        }
    }
}
