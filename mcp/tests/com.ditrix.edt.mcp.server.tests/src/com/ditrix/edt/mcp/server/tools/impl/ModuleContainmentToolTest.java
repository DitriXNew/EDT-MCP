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

import com._1c.g5.v8.dt.metadata.mdclass.CommonModule;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com.ditrix.edt.mcp.server.utils.HeadlessReadFixture;
import com.ditrix.edt.mcp.server.utils.Junctions;

/**
 * Module tools stay inside the project: list_modules does not list modules behind a linked folder or a junction,
 * and the read tools refuse a module address whose file lies behind one, through the real tools on a real project.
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
        // Both objects exist in the model; only their folders lead outside the project.
        for (String name : new String[] { "Linked", "Junction" }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            CommonModule module = MdClassFactory.eINSTANCE.createCommonModule();
            module.setName(name);
            fixture.config.getCommonModules().add(module);
        }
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
        assertTrue(all, all.contains("| CommonModule.EnglishName | Module |")); //$NON-NLS-1$
        assertFalse(all, all.contains("CommonModule.Linked")); //$NON-NLS-1$
        assertFalse(all, all.contains("CommonModule.Junction")); //$NON-NLS-1$
        assertFalse(all, all.contains("CommonModules/Linked/")); //$NON-NLS-1$
        assertFalse(all, all.contains("CommonModules/Junction/")); //$NON-NLS-1$
    }

    @Test
    public void readModuleSourceRefusesAModuleOutsideTheProject()
    {
        for (String name : new String[] { "Linked", "Junction" }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            String answer = fixture.call(new ReadModuleSourceTool(), Map.of("fqn", "CommonModule." + name)); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(answer, answer.contains(OUTSIDE_TEXT));
            assertTrue(answer, answer.contains("Module 'CommonModule." + name + " Module' of project '" //$NON-NLS-1$ //$NON-NLS-2$
                + fixture.name() + "' lies outside the project (through a linked folder, a symbolic link or a " //$NON-NLS-1$
                + "junction). Nothing was read or written.")); //$NON-NLS-1$
        }
    }

    /**
     * A path spelled as the fqn is no address and is answered before any BM read (the fixture counts every BM
     * read); a module behind a linked folder or a junction is refused when it is resolved, before its file is read.
     */
    @Test
    public void moduleReadToolsRefuseABadAddressBeforeAnyModelRead()
    {
        String absolute = fixture.project().getFile("src/CommonModules/EnglishName/Module.bsl").getLocation() //$NON-NLS-1$
            .toOSString();
        for (String fqn : new String[] { "CommonModule.Linked", "CommonModule.Junction", //$NON-NLS-1$ //$NON-NLS-2$
            "../CommonModules/EnglishName/Module.bsl", "CommonModules/EnglishName/Module.bsl", absolute, //$NON-NLS-1$ //$NON-NLS-2$
            "\\\\192.0.2.1\\share\\Module.bsl" }) //$NON-NLS-1$
        {
            Map<String, Map<String, String>> calls = Map.of(
                GetModuleStructureTool.NAME, Map.of("fqn", fqn), //$NON-NLS-1$
                ReadMethodSourceTool.NAME, Map.of("fqn", fqn, "methodName", "Marker")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            for (var call : calls.entrySet())
            {
                int reads = fixture.reads;
                String answer = fixture.call(tool(call.getKey()), call.getValue());
                String context = call.getKey() + " " + fqn + ": " + answer; //$NON-NLS-1$ //$NON-NLS-2$
                assertTrue(context, answer.contains("\"success\":false")); //$NON-NLS-1$
                assertFalse(context, answer.contains(OUTSIDE_TEXT));
                if (fqn.startsWith("CommonModule.")) //$NON-NLS-1$
                {
                    assertTrue(context, answer.contains("lies outside the project")); //$NON-NLS-1$
                }
                else
                {
                    assertTrue(context, fixture.reads == reads);
                }
            }
        }
    }

    private static com.ditrix.edt.mcp.server.tools.IMcpTool tool(String name)
    {
        return GetModuleStructureTool.NAME.equals(name) ? new GetModuleStructureTool() : new ReadMethodSourceTool();
    }
}
