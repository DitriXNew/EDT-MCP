/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import java.util.List;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com.ditrix.edt.mcp.server.utils.BuildUtils;
import com.ditrix.edt.mcp.server.utils.MetadataCloneDestination;
import com.ditrix.edt.mcp.server.utils.MetadataClonePlan;
import com.google.gson.JsonObject;

import org.eclipse.core.resources.IProject;

public final class CloneProjects
{
    private CloneProjects() { }

    /** The cross-project clone writes only the destination, so no source-project relation can be transferred. */
    public static String targetRequestError(String projectName, boolean present, String target, List<JsonObject> transfer)
    {
        if (present && (target == null || target.isBlank()))
        {
            return "targetProjectName is blank. Pass the destination project from list_projects, or omit it to clone "
                + "inside projectName.";
        }
        if (crossProject(projectName, target) && !transfer.isEmpty())
        {
            return "transfer is not supported with targetProjectName '" + target + "': the selected owners belong to "
                + "project '" + projectName + "', and a cross-project clone writes only the destination. Omit "
                + "transfer, then add the clone to the destination's subsystems and roles with modify_metadata.";
        }
        return null;
    }

    /** Whether the call names a destination other than the source project; the same name is today's clone. */
    public static boolean crossProject(String projectName, String target)
    {
        return target != null && !target.isBlank() && !target.equals(projectName);
    }

    /**
     * The shared pre-flight of a clone: both projects exist, the destination is not rebuilding and both exports
     * are drained. Used by {@code clone_metadata_set} too.
     *
     * @param target the destination project, {@code null} or the source name for a clone in one project
     * @return the refusal text, {@code null} when the projects are ready
     */
    public static String exportGateError(String projectName, String target)
    {
        com.ditrix.edt.mcp.server.utils.ProjectContext project =
            com.ditrix.edt.mcp.server.utils.ProjectContext.of(projectName);
        if (!project.exists())
        {
            return com.ditrix.edt.mcp.server.utils.ProjectContext.notFoundMessage(projectName);
        }
        if (crossProject(projectName, target))
        {
            com.ditrix.edt.mcp.server.utils.ProjectContext destination =
                com.ditrix.edt.mcp.server.utils.ProjectContext.of(target);
            if (!destination.exists())
            {
                return com.ditrix.edt.mcp.server.utils.ProjectContext.notFoundMessage(target);
            }
            // The shared derived-data gate asks about projectName only; the destination is the project written
            // (its lifecycle is gated with the source's, AbstractMetadataCloneTool.lifecycleGatedProjects).
            String gate = com.ditrix.edt.mcp.server.utils.ProjectStateChecker.modelBuildingErrorOrNull(target);
            if (gate != null)
            {
                return gate;
            }
            if (BuildUtils.waitForDiskExport(destination.project(), 10_000L) != BuildUtils.DiskExportState.DRAINED)
            {
                return "Destination export is not confirmed for project '" + target
                    + "'. Wait for list_projects to report it ready, then preview again.";
            }
        }
        return BuildUtils.waitForDiskExport(project.project(), 10_000L) == BuildUtils.DiskExportState.DRAINED
            ? null : "Source export is not confirmed for project '" + projectName
                + "'. Save the source, wait for list_projects to report ready, then preview again.";
    }

    /**
     * The base configuration of an extension project, read in {@code tx}; {@code null} outside an extension. A clone
     * of any kind inside an extension needs it: the extension inherits the base's objects, so the clone's name is
     * checked against them like a clone written into the extension from another project.
     */
    public static Configuration baseOf(IBmTransaction tx, boolean extensionProject, String baseNamespace,
        String baseName, String projectName)
    {
        if (!extensionProject)
        {
            return null;
        }
        if (baseNamespace == null)
        {
            throw new MetadataClonePlan.Refusal("Extension '" + projectName + "' has no loaded base configuration "
                + "project, so the clone's name cannot be checked against the objects the extension inherits from "
                + "it. Import or open the base project, wait for list_projects to report it ready, then preview "
                + "again.");
        }
        return MetadataCloneDestination.source(tx, baseNamespace, baseName);
    }

    /**
     * The namespace of the base configuration of a source extension, known when that base is one of the projects of
     * this clone: the destination itself, or the base of the destination extension. Only then does one extended
     * configuration hold the source and the clone, and nothing else is asked about that base.
     *
     * @param sourceBase the base configuration project of the source extension, {@code null} for a source that is
     *     not an extension or has no loaded base
     * @param destinationBase the base configuration project of the destination extension, {@code null} otherwise
     */
    public static String sourceBaseNamespace(IProject sourceBase, IProject destination, String destinationNamespace,
        IProject destinationBase, String destinationBaseNamespace)
    {
        if (sourceBase == null)
        {
            return null;
        }
        if (sourceBase.equals(destination))
        {
            return destinationNamespace;
        }
        return sourceBase.equals(destinationBase) ? destinationBaseNamespace : null;
    }

    /** Reads the cross-project state in the transaction it is given. */
}
