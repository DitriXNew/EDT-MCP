// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Function;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.bm.integration.IBmModel;

/** Finds EDT models whose local editing contexts hold unsaved (dirty) changes. */
public final class UnsavedModelContexts
{
    /**
     * Outcome of a check.
     *
     * @param dirtyProjects names of the projects with unsaved changes, sorted
     * @param unverifiedProject name of the first project whose model could not be read, or null when every
     *            project was verified
     */
    public record Result(List<String> dirtyProjects, String unverifiedProject)
    {
        public Result
        {
            dirtyProjects = List.copyOf(dirtyProjects);
        }

        /** True when every project was inspected. */
        public boolean isVerified()
        {
            return unverifiedProject == null;
        }
    }

    private UnsavedModelContexts()
    {
    }

    /**
     * Inspects the models of the given projects, in iteration order. Stops at the first project whose model is
     * unavailable (fail closed: the caller must refuse). A {@link RuntimeException} from {@code findModel} or
     * the model propagates to the caller, which decides how to report it.
     */
    public static Result inspect(Collection<IProject> projects, Function<IProject, IBmModel> findModel)
    {
        List<String> dirty = new ArrayList<>();
        for (IProject item : projects)
        {
            IBmModel model = findModel.apply(item);
            if (model == null)
            {
                return new Result(List.of(), item.getName());
            }
            if (model.getAllLocalContexts().stream().anyMatch(context -> context.isDirty()))
            {
                dirty.add(item.getName());
            }
        }
        return new Result(dirty.stream().sorted().toList(), null);
    }
}
