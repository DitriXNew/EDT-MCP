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
}
