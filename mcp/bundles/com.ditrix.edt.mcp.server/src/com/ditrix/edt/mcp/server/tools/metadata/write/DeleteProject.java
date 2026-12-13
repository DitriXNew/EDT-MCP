/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;

/** Keeps the host-specific preparation scope lazy until the project read has begun. */
final class DeleteProject
{
    final IProject project;
    final MetadataScope scope;
    final String error;
    final Supplier<MetadataScope> preparationScope;

    DeleteProject(IProject project, MetadataScope scope, String error, Supplier<MetadataScope> preparationScope)
    {
        this.project = project;
        this.scope = scope;
        this.error = error;
        this.preparationScope = preparationScope;
    }

    boolean hasError()
    {
        return error != null;
    }

    static <T> T readPreparation(IProject project, Supplier<T> work)
    {
        return ReadToolExecution.readOnHost(project, "Prepare metadata write", work);
    }

    static String prepareWrite(IProject project, Supplier<Supplier<String>> preparation)
    {
        return readPreparation(project, preparation).get();
    }
}
