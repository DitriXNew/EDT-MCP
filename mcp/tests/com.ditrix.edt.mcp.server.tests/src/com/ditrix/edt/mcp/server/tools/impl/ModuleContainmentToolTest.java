/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Stream;

import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.HeadlessReadFixture;
import com.ditrix.edt.mcp.server.utils.Junctions;

/**
 * Module tools stay inside the project: list_modules does not list modules behind a linked folder or a junction,
 * and read_module_source refuses them, through the real tools on a real project.
 */
public class ModuleContainmentToolTest
{
    private static final String OUTSIDE_TEXT = "OutsideOnlyMarker"; //$NON-NLS-1$

    private HeadlessReadFixture fixture;
    private Path outside;
    private Path junction;

    @Before
    public void setUp() throws Exception
    {
        outside = Files.createTempDirectory("module-tools-outside").toRealPath(); //$NON-NLS-1$
        Files.writeString(outside.resolve("Module.bsl"), "// " + OUTSIDE_TEXT + "\n", StandardCharsets.UTF_8); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        fixture = new HeadlessReadFixture();
        IFolder modules = fixture.project().getFolder("src/CommonModules"); //$NON-NLS-1$
        modules.getFolder("Linked").createLink(outside.toUri(), IResource.NONE, new NullProgressMonitor()); //$NON-NLS-1$
        junction = modules.getLocation().toFile().toPath().resolve("Junction"); //$NON-NLS-1$
        Junctions.link(junction, outside);
        fixture.project().refreshLocal(IResource.DEPTH_INFINITE, new NullProgressMonitor());
    }

    @After
    public void tearDown() throws Exception
    {
        Junctions.unlink(junction);
        if (fixture != null)
        {
            fixture.project().refreshLocal(IResource.DEPTH_INFINITE, new NullProgressMonitor());
            fixture.close();
        }
        try (Stream<Path> entries = Files.walk(outside))
        {
            entries.sorted((a, b) -> b.compareTo(a)).forEach(p -> p.toFile().delete());
        }
    }

    @Test
    public void listModulesSkipsFoldersOutsideTheProject()
    {
        String all = fixture.call(new ListModulesTool(), Map.of());
        assertTrue(all, all.contains("CommonModules/EnglishName/Module.bsl")); //$NON-NLS-1$
        assertFalse(all, all.contains("CommonModules/Linked/")); //$NON-NLS-1$
        assertFalse(all, all.contains("CommonModules/Junction/")); //$NON-NLS-1$
    }

    @Test
    public void readModuleSourceRefusesAModuleOutsideTheProject()
    {
        for (String path : new String[] { "CommonModules/Linked/Module.bsl", "CommonModules/Junction/Module.bsl" }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            String answer = fixture.call(new ReadModuleSourceTool(), Map.of("modulePath", path)); //$NON-NLS-1$
            assertFalse(answer, answer.contains(OUTSIDE_TEXT));
            assertTrue(answer, answer.contains("resolves outside project")); //$NON-NLS-1$
            assertTrue(answer, answer.contains(path));
        }
    }

    /**
     * A badly spelled address is answered before any parse slot or BM read (the fixture counts every BM read); a
     * module behind a linked folder or a junction is refused when it is resolved, before its file is read.
     */
    @Test
    public void moduleReadToolsRefuseABadAddressBeforeAnyModelRead()
    {
        String absolute = fixture.project().getFile("src/CommonModules/EnglishName/Module.bsl").getLocation() //$NON-NLS-1$
            .toOSString();
        for (String path : new String[] { "CommonModules/Linked/Module.bsl", "CommonModules/Junction/Module.bsl", //$NON-NLS-1$ //$NON-NLS-2$
            "../CommonModules/EnglishName/Module.bsl", absolute, "\\\\192.0.2.1\\share\\Module.bsl" }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            Map<String, Map<String, String>> calls = Map.of(
                GetModuleStructureTool.NAME, Map.of("modulePath", path), //$NON-NLS-1$
                ReadMethodSourceTool.NAME, Map.of("modulePath", path, "methodName", "Marker"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                GetOutgoingStructuresTool.NAME, Map.of("modulePath", path), //$NON-NLS-1$
                GoToDefinitionTool.NAME, Map.of("modulePath", path, "symbol", "Marker"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                GetMethodCallHierarchyTool.NAME, Map.of("modulePath", path, "methodName", "Marker")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            for (var call : calls.entrySet())
            {
                int reads = fixture.reads;
                String answer = fixture.call(tool(call.getKey()), call.getValue());
                String context = call.getKey() + " " + path + ": " + answer; //$NON-NLS-1$ //$NON-NLS-2$
                assertTrue(context, answer.contains("\"success\":false")); //$NON-NLS-1$
                assertTrue(context, answer.contains(path.replace("\\", "\\\\"))); //$NON-NLS-1$ //$NON-NLS-2$
                assertFalse(context, answer.contains(OUTSIDE_TEXT));
                if (!path.startsWith("CommonModules/")) //$NON-NLS-1$
                {
                    assertTrue(context, fixture.reads == reads);
                }
            }
        }
    }

    private static com.ditrix.edt.mcp.server.tools.IMcpTool tool(String name)
    {
        switch (name)
        {
            case GetModuleStructureTool.NAME: return new GetModuleStructureTool();
            case ReadMethodSourceTool.NAME: return new ReadMethodSourceTool();
            case GetOutgoingStructuresTool.NAME: return new GetOutgoingStructuresTool();
            case GoToDefinitionTool.NAME: return new GoToDefinitionTool();
            default: return new GetMethodCallHierarchyTool();
        }
    }
}
