// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.junit.Test;

import com._1c.g5.v8.bm.integration.IBmLocalEditingContext;
import com._1c.g5.v8.bm.integration.IBmModel;

public class UnsavedModelContextsTest
{
    @Test
    public void listsDirtyProjectsSorted()
    {
        IProject b = project("B");
        IProject a = project("A");
        IProject c = project("C");
        var models = Map.of(a, model(true), b, model(true), c, model(false));
        var result = UnsavedModelContexts.inspect(List.of(b, a, c), models::get);
        assertTrue(result.isVerified());
        assertEquals(List.of("A", "B"), result.dirtyProjects());
    }

    @Test
    public void cleanProjectsHaveNoDirtyNames()
    {
        IProject a = project("A");
        var result = UnsavedModelContexts.inspect(List.of(a), p -> model(false));
        assertTrue(result.isVerified());
        assertTrue(result.dirtyProjects().isEmpty());
    }

    @Test
    public void missingModelIsUnverified()
    {
        IProject a = project("A");
        var result = UnsavedModelContexts.inspect(List.of(a), p -> null);
        assertFalse(result.isVerified());
        assertEquals("A", result.unverifiedProject());
        assertTrue(result.dirtyProjects().isEmpty());
    }

    @Test
    public void verifiedResultHasNoUnverifiedProject()
    {
        assertNull(UnsavedModelContexts.inspect(List.of(), p -> null).unverifiedProject());
    }

    private static IProject project(String name)
    {
        var project = mock(IProject.class);
        when(project.getName()).thenReturn(name);
        return project;
    }

    private static IBmModel model(boolean dirty)
    {
        var context = mock(IBmLocalEditingContext.class);
        when(context.isDirty()).thenReturn(dirty);
        var model = mock(IBmModel.class);
        when(model.getAllLocalContexts()).thenReturn(List.of(context));
        return model;
    }
}
