// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils.git;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmLocalEditingContext;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com.ditrix.edt.mcp.server.utils.ProjectImportValidation;

/** A real workspace project under a disposable repository, with a model supplied by the test. */
public record GitModelProject(IProject project) implements AutoCloseable
{
    public static GitModelProject open(Path repository, String name) throws CoreException
    {
        var workspace = ResourcesPlugin.getWorkspace();
        IProject project = workspace.getRoot().getProject(name);
        var description = workspace.newProjectDescription(name);
        description.setLocation(org.eclipse.core.runtime.Path.fromOSString(repository.resolve(name).toString()));
        project.create(description, null);
        try
        {
            project.open(null);
            description = project.getDescription();
            description.setNatureIds(new String[] { ProjectImportValidation.NATURE_CONFIGURATION });
            project.setDescription(description, IResource.AVOID_NATURE_CONFIG, null);
            return new GitModelProject(project);
        }
        catch (CoreException | RuntimeException e)
        {
            project.delete(false, true, null);
            throw e;
        }
    }

    @Override
    public void close() throws CoreException
    {
        project.delete(false, true, null);
    }

    public static IBmModel model(boolean dirty)
    {
        IBmLocalEditingContext context = mock(IBmLocalEditingContext.class);
        when(context.isDirty()).thenReturn(dirty);
        IBmModel model = mock(IBmModel.class);
        when(model.getAllLocalContexts()).thenReturn(List.of(context));
        when(model.executeReadonlyTask(any())).thenAnswer(call -> {
            IBmTask<?> task = call.getArgument(0);
            return task.execute(mock(IBmTransaction.class), null);
        });
        return model;
    }
}
