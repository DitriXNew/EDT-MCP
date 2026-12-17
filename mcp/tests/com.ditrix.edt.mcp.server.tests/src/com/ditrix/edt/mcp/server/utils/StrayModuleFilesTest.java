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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceProxy;
import org.eclipse.core.resources.IResourceProxyVisitor;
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
    /** A resource of the fake tree: a folder has children, produced one at a time, and a file has none. */
    private record Node(String path, Iterable<Node> children)
    {
    }

    private final List<String> visited = new ArrayList<>();

    private static Node folder(String path, Node... members)
    {
        return new Node(path, List.of(members));
    }

    private static Node file(String path)
    {
        return new Node(path, null);
    }

    /** A project whose accept() walks the nodes as the platform does: depth first, one proxy at a time. */
    private IProject project(Node... members) throws CoreException
    {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("P");
        doAnswer(call -> {
            walk(new Node("", List.of(members)), call.getArgument(0));
            return null;
        }).when(project).accept(any(IResourceProxyVisitor.class), anyInt());
        return project;
    }

    private void walk(Node node, IResourceProxyVisitor visitor) throws CoreException
    {
        visited.add(node.path());
        int type = node.path().isEmpty() ? IResource.PROJECT : node.children() == null ? IResource.FILE : IResource.FOLDER;
        if (visitor.visit(proxy(node.path(), type)) && node.children() != null)
        {
            for (Node child : node.children())
            {
                walk(child, visitor);
            }
        }
    }

    private static IResourceProxy proxy(String path, int type)
    {
        Path full = new Path("/P/" + path);
        return (IResourceProxy)Proxy.newProxyInstance(StrayModuleFilesTest.class.getClassLoader(),
            new Class<?>[] { IResourceProxy.class }, (self, method, args) -> switch (method.getName())
            {
            case "getType" -> type;
            case "getName" -> full.lastSegment();
            case "requestFullPath" -> full;
            default -> throw new UnsupportedOperationException(method.getName());
            });
    }

    @Test
    public void aProjectWithModulesOnlyUnderSrcHasNoFindingAndSrcIsNotWalked() throws CoreException
    {
        IProject project = project(folder("src", file("src/x.bsl")), folder("DT-INF", file("DT-INF/PROJECT.PMF")), file(".project"));
        assertNull(StrayModuleFiles.scan(project));
        assertFalse(visited.contains("src/x.bsl"));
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
        IProject project = project(folder("alt", folder("alt/CommonModules", file("alt/CommonModules/x.bsl")),
            folder("alt/Configuration", file("alt/Configuration/ManagedApplicationModule.bsl")),
            file("alt/loose.bsl")));
        StrayModuleFiles.Finding finding = StrayModuleFiles.scan(project);
        assertEquals(List.of("alt/loose.bsl"), finding.paths());
        assertFalse(visited.contains("alt/CommonModules/x.bsl"));
        assertTrue(StrayModuleFiles.isStray(new Path("drafts/tmp/x.bsl")));
        assertFalse(StrayModuleFiles.isStray(new Path("alt/ExternalDataProcessors/E/ObjectModule.bsl")));
        assertFalse(StrayModuleFiles.isStray(new Path("src/CommonModules/M/Module.bsl")));
    }

    @Test
    public void theListIsCappedAndTheTotalCountsEveryFile() throws CoreException
    {
        List<Node> files = new ArrayList<>();
        for (int i = 0; i < StrayModuleFiles.MAX_LISTED + 5; i++)
        {
            files.add(file("drafts/d" + i + ".bsl"));
        }
        IProject project = project(folder("drafts", files.toArray(new Node[0])));
        StrayModuleFiles.Finding finding = StrayModuleFiles.scan(project);
        assertEquals(StrayModuleFiles.MAX_LISTED + 5, finding.total());
        assertEquals(StrayModuleFiles.MAX_LISTED, finding.paths().size());
        assertTrue(StrayModuleFiles.warning(List.of(finding)), StrayModuleFiles.warning(List.of(finding))
            .contains(" and 5 more"));
    }

    @Test
    public void theWalkStopsAtItsBound() throws CoreException
    {
        // An endless folder: only a walk that stops during the enumeration returns at all.
        Iterable<Node> endless = () -> Stream.concat(Stream.of(file("big/x.bsl")),
            Stream.generate(() -> file("big/a.txt"))).iterator();
        StrayModuleFiles.Finding finding = StrayModuleFiles.scan(project(new Node("big", endless)));
        assertEquals("the project, then the bound and the one past it", StrayModuleFiles.MAX_VISITED + 2, visited.size());
        assertFalse(finding.complete());
        assertTrue(StrayModuleFiles.warning(List.of(finding)).startsWith("At least 1 .bsl file lies"));
    }

    @Test
    public void anUnreadableTreeReportsNothing() throws CoreException
    {
        IProject project = mock(IProject.class);
        doThrow(new CoreException(org.eclipse.core.runtime.Status.CANCEL_STATUS)).when(project)
            .accept(any(IResourceProxyVisitor.class), anyInt());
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
