/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.Path;
import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** .bsl files outside the source folder (#1344): found cheaply, listed bounded, legitimate roots respected. */
public class StrayModuleFilesTest
{
    private IProject project(IResource... members) throws CoreException
    {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("P");
        when(project.members()).thenReturn(members);
        return project;
    }

    private static IFolder folder(String path, IResource... members) throws CoreException
    {
        IFolder folder = mock(IFolder.class);
        when(folder.getType()).thenReturn(IResource.FOLDER);
        when(folder.getName()).thenReturn(new Path(path).lastSegment());
        when(folder.getProjectRelativePath()).thenReturn(new Path(path));
        when(folder.members()).thenReturn(members);
        return folder;
    }

    private static IFile file(String path)
    {
        IFile file = mock(IFile.class);
        Path p = new Path(path);
        when(file.getType()).thenReturn(IResource.FILE);
        when(file.getName()).thenReturn(p.lastSegment());
        when(file.getFileExtension()).thenReturn(p.getFileExtension());
        when(file.getProjectRelativePath()).thenReturn(p);
        return file;
    }

    @Test
    public void aProjectWithModulesOnlyUnderSrcHasNoFindingAndSrcIsNotWalked() throws CoreException
    {
        IFolder src = folder("src");
        IProject project = project(src, folder("DT-INF", file("DT-INF/PROJECT.PMF")), file(".project"));
        assertNull(StrayModuleFiles.scan(project));
        verify(src, never()).members();
        String json = ToolResult.success().put("action", "preview").toJson();
        assertSame(json, StrayModuleFiles.withFindings(json, List.of()));
    }

    @Test
    public void anAgentDraftOutsideSrcIsFound() throws CoreException
    {
        IProject project = project(folder("src"),
            folder(".qwen", folder(".qwen/tmp", file(".qwen/tmp/x.bsl"), file(".qwen/tmp/notes.md"))),
            file("Draft.BSL"));
        StrayModuleFiles.Finding finding = StrayModuleFiles.scan(project);
        assertEquals(2, finding.total());
        assertTrue(finding.complete());
        assertEquals(List.of(".qwen/tmp/x.bsl", "Draft.BSL"), finding.paths());
    }

    @Test
    public void aModuleUnderAnotherTopLevelSourceRootIsLegitimate() throws CoreException
    {
        // BslModuleFiles.resolveModuleFile accepts a module path under any top-level folder (#649).
        IFolder commonModules = folder("alt/CommonModules");
        IProject project = project(folder("alt", commonModules,
            folder("alt/Configuration", file("alt/Configuration/ManagedApplicationModule.bsl")),
            file("alt/loose.bsl")));
        StrayModuleFiles.Finding finding = StrayModuleFiles.scan(project);
        assertEquals(List.of("alt/loose.bsl"), finding.paths());
        verify(commonModules, never()).members();
        assertTrue(StrayModuleFiles.isStray(new Path("drafts/tmp/x.bsl")));
        assertFalse(StrayModuleFiles.isStray(new Path("alt/ExternalDataProcessors/E/ObjectModule.bsl")));
        assertFalse(StrayModuleFiles.isStray(new Path("src/CommonModules/M/Module.bsl")));
    }

    @Test
    public void theListIsCappedAndTheTotalCountsEveryFile() throws CoreException
    {
        List<IResource> files = new ArrayList<>();
        for (int i = 0; i < StrayModuleFiles.MAX_LISTED + 5; i++)
        {
            files.add(file("drafts/d" + i + ".bsl"));
        }
        IProject project = project(folder("drafts", files.toArray(new IResource[0])));
        StrayModuleFiles.Finding finding = StrayModuleFiles.scan(project);
        assertEquals(StrayModuleFiles.MAX_LISTED + 5, finding.total());
        assertEquals(StrayModuleFiles.MAX_LISTED, finding.paths().size());
        assertTrue(StrayModuleFiles.warning(List.of(finding)), StrayModuleFiles.warning(List.of(finding))
            .contains(" and 5 more"));
    }

    @Test
    public void theWalkStopsAtItsBound() throws CoreException
    {
        IResource[] many = new IResource[StrayModuleFiles.MAX_VISITED + 10];
        IFile plain = file("big/a.txt");
        java.util.Arrays.fill(many, plain);
        many[0] = file("big/x.bsl");
        StrayModuleFiles.Finding finding = StrayModuleFiles.scan(project(folder("big", many)));
        assertFalse(finding.complete());
        assertTrue(StrayModuleFiles.warning(List.of(finding)).startsWith("At least 1 .bsl file lies"));
    }

    @Test
    public void anUnreadableTreeReportsNothing() throws CoreException
    {
        IProject project = mock(IProject.class);
        when(project.members()).thenThrow(new CoreException(org.eclipse.core.runtime.Status.CANCEL_STATUS));
        assertNull(StrayModuleFiles.scan(project));
    }

    @Test
    public void theWarningAndThePathsGoIntoTheResultAsJson() throws CoreException
    {
        StrayModuleFiles.Finding finding = new StrayModuleFiles.Finding("P", 1, true, List.of("a \"b\"\\c.bsl"));
        String json = StrayModuleFiles.withFindings(ToolResult.error("Database update failed").toJson(), List.of(finding));
        JsonObject out = JsonParser.parseString(json).getAsJsonObject();
        assertFalse(out.get("success").getAsBoolean());
        assertEquals("Database update failed", out.get("error").getAsString());
        assertTrue(out.get(StrayModuleFiles.KEY_WARNING).getAsString(),
            out.get(StrayModuleFiles.KEY_WARNING).getAsString().contains("'P': a \"b\"\\c.bsl."));
        JsonArray stray = out.getAsJsonArray(StrayModuleFiles.KEY_STRAY_MODULE_FILES);
        JsonObject entry = stray.get(0).getAsJsonObject();
        assertEquals("P", entry.get("project").getAsString());
        assertEquals(1, entry.get("total").getAsInt());
        assertEquals("a \"b\"\\c.bsl", entry.getAsJsonArray("paths").get(0).getAsString());
        assertEquals("not JSON", StrayModuleFiles.withFindings("not JSON", List.of(finding)));
    }
}
