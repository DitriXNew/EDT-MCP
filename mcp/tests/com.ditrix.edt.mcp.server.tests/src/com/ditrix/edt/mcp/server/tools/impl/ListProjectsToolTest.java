/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.ditrix.edt.mcp.server.utils.LocationLeakAssert;

import com.ditrix.edt.mcp.server.protocol.WorkspaceId;
import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Tests for {@link ListProjectsTool}.
 * Checks the schema contract and the workspace identity in the headless Eclipse workspace.
 */
public class ListProjectsToolTest
{
    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    /** Both formats list the projects by name and never by folder, in or outside the workspace. */
    @Test
    public void testListingNamesNoProjectLocation() throws Exception
    {
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        NullProgressMonitor monitor = new NullProgressMonitor();
        IProject inside = workspace.getRoot().getProject("NoPathInside");
        IProjectDescription description = workspace.newProjectDescription("NoPathOutside");
        description.setLocation(org.eclipse.core.runtime.Path.fromOSString(temp.newFolder("Outside").getPath()));
        IProject outside = workspace.getRoot().getProject(description.getName());
        try
        {
            inside.create(monitor);
            outside.create(description, monitor);
            String markdown = ListProjectsTool.listProjects();
            String json = ListProjectsTool.listProjectsJson();
            assertTrue(markdown, markdown.contains("| NoPathInside |") && markdown.contains("| NoPathOutside |"));
            assertTrue(json, json.contains("\"NoPathInside\"") && json.contains("\"NoPathOutside\""));
            for (String answer : new String[] { markdown, json })
            {
                LocationLeakAssert.assertNoProjectLocation(answer, inside);
                LocationLeakAssert.assertNoProjectLocation(answer, outside);
            }
            LocationLeakAssert.assertNoLocation(markdown, workspace.getRoot().getLocation().toOSString());
            JsonParser.parseString(json).getAsJsonObject().getAsJsonArray("projects")
                .forEach(row -> assertFalse(row.toString(), row.getAsJsonObject().has("path")));
        }
        finally
        {
            inside.delete(true, true, monitor);
            outside.delete(false, true, monitor);
        }
    }

    @Test
    public void testMachineListReportsTheWorkspaceIdButNotItsLocation()
    {
        String json = ListProjectsTool.listProjectsJson();
        JsonObject result = JsonParser.parseString(json).getAsJsonObject();
        assertTrue(result.toString(), result.get("success").getAsBoolean());
        IPath root = ResourcesPlugin.getWorkspace().getRoot().getLocation();
        assertEquals(WorkspaceId.of(root.toOSString()), result.get("workspace").getAsString());
        assertTrue(result.get("workspace").getAsString().startsWith(root.lastSegment() + "~")); //$NON-NLS-1$
        assertFalse(result.has("workspacePath")); //$NON-NLS-1$
        LocationLeakAssert.assertNoLocation(json, root.toOSString());
        assertTrue(result.get("projects").isJsonArray());
    }

    @Test
    public void testName()
    {
        assertEquals("list_projects", new ListProjectsTool().getName()); //$NON-NLS-1$
    }

    @Test
    public void testNameConstant()
    {
        assertEquals(ListProjectsTool.NAME, new ListProjectsTool().getName());
    }

    @Test
    public void testResponseTypeMarkdown()
    {
        assertEquals(ResponseType.MARKDOWN, new ListProjectsTool().getResponseType());
    }

    @Test
    public void testConnectsToInfobaseIsFalse()
    {
        // #270: list_projects is a pure workspace-metadata read — it must NOT arm the
        // auth-dialog suppressor's activity window, so constant polling by this tool
        // no longer keeps a human's manual credentials dialog fought back.
        assertFalse(new ListProjectsTool().connectsToInfobase());
    }

    @Test
    public void testDescriptionNotEmpty()
    {
        String desc = new ListProjectsTool().getDescription();
        assertNotNull(desc);
        assertTrue(desc.length() > 0);
    }

    @Test
    public void testSchemaIsValidObject()
    {
        String schema = new ListProjectsTool().getInputSchema();
        assertNotNull(schema);
        assertTrue(schema.contains("object")); //$NON-NLS-1$
    }

    @Test
    public void testNoOutputSchemaForContentTool()
    {
        // MARKDOWN content tools carry their data in content, not structuredContent,
        // so they leave the output schema null (IMcpTool default).
        assertNull(new ListProjectsTool().getOutputSchema());
    }

    @Test
    public void testGuideNeverNull()
    {
        // GuideLoader returns "" when no bundled guide exists; never null.
        assertNotNull(new ListProjectsTool().getGuide());
    }

    @Test
    public void testResultFileNameIsMarkdownDefault()
    {
        // No override: the IMcpTool default derives the file name from the tool name.
        assertEquals("list_projects.md", //$NON-NLS-1$
            new ListProjectsTool().getResultFileName(new HashMap<>()));
    }

    // ==================== the 'format' parameter (issue #302) ====================

    @Test
    public void testSchemaDeclaresFormatParameter()
    {
        // Schema/execute parity: execute() reads 'format', so tools/list must declare it (with both
        // allowed values) or a schema-driven client cannot discover the machine format.
        String schema = new ListProjectsTool().getInputSchema();
        assertTrue(schema.contains("\"format\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"md\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"json\"")); //$NON-NLS-1$
    }

    @Test
    public void testResponseTypeIsMarkdownByDefault()
    {
        // No format argument -> the human Markdown table (the no-regression default).
        assertEquals(ResponseType.MARKDOWN,
            new ListProjectsTool().getResponseType(new HashMap<>()));
    }

    @Test
    public void testResponseTypeIsJsonWhenFormatJson()
    {
        HashMap<String, String> params = new HashMap<>();
        params.put("format", "json"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(ResponseType.JSON, new ListProjectsTool().getResponseType(params));
    }

    @Test
    public void testResponseTypeIsMarkdownForExplicitMdAndUnknownValues()
    {
        ListProjectsTool tool = new ListProjectsTool();
        HashMap<String, String> md = new HashMap<>();
        md.put("format", "md"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(ResponseType.MARKDOWN, tool.getResponseType(md));

        // Anything that is not 'json' keeps the human default rather than failing the call.
        HashMap<String, String> other = new HashMap<>();
        other.put("format", "xml"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(ResponseType.MARKDOWN, tool.getResponseType(other));
    }

    @Test
    public void testFormatJsonIsCaseInsensitiveAndTrimmed()
    {
        ListProjectsTool tool = new ListProjectsTool();
        HashMap<String, String> params = new HashMap<>();
        params.put("format", " JSON "); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(ResponseType.JSON, tool.getResponseType(params));
    }
}
