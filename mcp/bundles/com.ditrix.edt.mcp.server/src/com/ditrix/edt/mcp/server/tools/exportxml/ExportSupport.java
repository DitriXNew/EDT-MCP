/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.exportxml;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.bm.integration.IBmModel;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.BinaryToXmlConverter;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.TemporaryProjects;
import com.ditrix.edt.mcp.server.utils.WorkspacePaths;

/** Provides EDT and filesystem operations resolved by the worker at the point of use. */
public class ExportSupport
{
    private final Function<String, IProject> resolveProject;

    public ExportSupport()
    {
        this(name -> ProjectContext.of(name).project());
    }

    protected ExportSupport(Function<String, IProject> resolveProject)
    {
        this.resolveProject = resolveProject;
    }

    protected BoundedJob.Result runBounded(String name, long timeoutMs, BoundedJob.IBoundedWork work,
        Runnable beforeCancellation, Runnable completion)
    {
        try
        {
            return BoundedJob.runWithCancellation(name, timeoutMs, work, beforeCancellation, completion);
        }
        catch (RuntimeException | Error failure) // NOSONAR clean up, then rethrow the same failure
        {
            completion.run();
            throw failure;
        }
    }

    protected Path prepareStage(Path outputPath, Runnable prepared) throws IOException
    {
        Path parent = outputPath.getParent();
        Files.createDirectories(parent);
        prepared.run();
        while (true)
        {
            try
            {
                // Normal directory creation applies the same umask/inherited ACL as outputPath would get.
                return Files.createDirectory(parent.resolve(".edtmcp-export-" + UUID.randomUUID())); //$NON-NLS-1$
            }
            catch (FileAlreadyExistsException collision)
            {
                // Retry a name collision without touching another attempt's directory.
            }
        }
    }

    protected Path publish(Path staging, Path outputPath, BasicFileAttributes expected, boolean emptyOnly,
        Consumer<Path> published)
        throws IOException
    {
        return new ExportPublication(this).publish(staging, outputPath, expected, emptyOnly, published);
    }

    protected boolean cleanRetired(Path retired)
    {
        // Link-safe: links and junctions inside the old export are removed, never descended into.
        return BinaryToXmlConverter.deleteQuietly(retired);
    }

    /** Test seam: applies one access copy to staging. */
    protected void copyAccess(String attribute, AccessCopy copy) throws IOException // NOSONAR test seam: overrides read attribute
    {
        copy.run();
    }

    protected Path protectedOverlap(Path outputPath)
    {
        List<Path> locations = WorkspacePaths.workspaceAndProjectLocations();
        String home = System.getProperty("user.home"); //$NON-NLS-1$
        return WorkspacePaths.protectedOverlap(outputPath, locations,
            home == null || home.isBlank() ? null : Paths.get(home));
    }

    protected void moveDirectory(Path source, Path destination) throws IOException
    {
        Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE);
    }

    protected boolean requireProject(String projectName)
    {
        IProject project = resolveProject.apply(projectName);
        if (project == null || !project.exists())
        {
            throw new IllegalArgumentException(ProjectContext.notFoundMessage(projectName));
        }
        return MetadataScope.of(project, null).isExternalObjects();
    }

    /**
     * The root XML files an export of this external-objects project must write, from its model.
     *
     * @return the sorted relative roots, or {@code null} while EDT has not started the project
     * @throws IllegalStateException when the model cannot be read
     */
    protected List<String> externalRoots(String projectName)
    {
        IProject project = resolveProject.apply(projectName);
        MetadataScope scope = MetadataScope.of(project, null);
        if (scope.externalRootUnavailable())
        {
            return null; // NOSONAR null means "not readable yet", distinct from an empty project
        }
        IBmModel model = BmModelResolver.resolve(project).getModel();
        if (model == null)
        {
            return null; // NOSONAR null means "not readable yet", distinct from an empty project
        }
        return BmTransactions.read(model, "ExportConfigurationToXml.externalRoots", //$NON-NLS-1$
            (tx, monitor) -> ExportRoot.externalRoots(scope.allExternalObjects()));
    }

    /** @see TemporaryProjects#unstarted() */
    protected List<String> unstartedTemporaryProjects()
    {
        return TemporaryProjects.unstarted();
    }

    protected Object exportApi()
    {
        return EdtAccess.projects().getExportConfigurationFilesApi();
    }

    protected boolean outsideWorkspace(Path outputPath)
    {
        return WorkspacePaths.isOutsideWorkspace(outputPath);
    }

    /** One access-copy step of publication. */
    @FunctionalInterface
    public interface AccessCopy
    {
        void run() throws IOException;
    }
}
