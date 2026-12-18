/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertFalse;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IPath;

import com.google.gson.JsonPrimitive;

/** Asserts that a tool answer names no server-side folder, in raw or JSON-escaped spelling. */
public final class LocationLeakAssert
{
    private LocationLeakAssert()
    {
    }

    /**
     * @param answer the tool answer
     * @param location the absolute location that must not appear
     */
    public static void assertNoLocation(String answer, String location)
    {
        String escaped = new JsonPrimitive(location).toString();
        String quoted = escaped.substring(1, escaped.length() - 1);
        String portable = location.replace('\\', '/');
        assertFalse("answer names " + location + ": " + answer, answer.contains(location));
        assertFalse("answer names " + quoted + ": " + answer, answer.contains(quoted));
        assertFalse("answer names " + portable + ": " + answer, answer.contains(portable));
    }

    /** @param project a project whose folder must not appear in {@code answer} */
    public static void assertNoProjectLocation(String answer, IProject project)
    {
        IPath location = project.getLocation();
        if (location == null)
        {
            throw new AssertionError("project " + project.getName() + " has no location to check");
        }
        assertNoLocation(answer, location.toOSString());
    }
}
