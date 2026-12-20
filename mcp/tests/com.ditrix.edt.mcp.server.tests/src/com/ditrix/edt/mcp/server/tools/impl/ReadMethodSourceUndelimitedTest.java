/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.junit.Test;

import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.utils.BslMethodRecoveryTest;
import com.ditrix.edt.mcp.server.utils.BslSourceLocations;
import com.ditrix.edt.mcp.server.utils.BslTestModules;
import com.google.gson.JsonParser;

/**
 * {@code read_method_source} never gives a method EDT dropped the bounds of another one: in a module whose text the
 * line scanner cannot delimit, the answer names the declaration line and the layout to fix instead.
 */
public class ReadMethodSourceUndelimitedTest
{
    private static final String PATH = "CommonModules/Calc/Module.bsl"; //$NON-NLS-1$
    /** How the messages name {@link #PATH}: its address, never the file. */
    private static final String LABEL = "CommonModule.Calc Module"; //$NON-NLS-1$

    /** EDT's own parse of the saved lines, with its node lines. */
    private static final class Access implements ReadMethodSourceTool.ModuleAccess
    {
        final IFile file = mock(IFile.class);
        final List<String> lines;
        final Module module;

        Access(List<String> lines, Module module)
        {
            this.lines = lines;
            this.module = module;
            when(file.exists()).thenReturn(true);
        }

        @Override public Module load(IProject project, String modulePath) { return module; }
        @Override public IFile resolve(IProject project, String modulePath) { return file; }
        @Override public List<String> readLines(IFile f) { return lines; }
        @Override public String moduleHash(IFile f) { return "h1"; } //$NON-NLS-1$
        @Override public int startLine(Method method) { return BslSourceLocations.getStartLine(method); }
        @Override public int endLine(Method method) { return BslSourceLocations.getEndLine(method); }
        @Override public String footer(Module m, Method method) { return null; }
    }

    private static List<List<String>> bothDialects()
    {
        List<String> english = BslMethodRecoveryTest.DROPPED_UNDELIMITED;
        return List.of(english, BslMethodRecoveryTest.russian(english));
    }

    private static String error(String result)
    {
        var json = JsonParser.parseString(result).getAsJsonObject();
        assertFalse(result, json.get("success").getAsBoolean()); //$NON-NLS-1$
        return json.get("error").getAsString(); //$NON-NLS-1$
    }

    private static void assertNamesTheDeclaration(String message, List<String> lines)
    {
        assertTrue(message, message.contains("Method 'Target' in " + LABEL //$NON-NLS-1$
            + " is declared in saved source at line 5, but its bounds cannot be read")); //$NON-NLS-1$
        BslMethodRecoveryTest.assertQuotesNoSource(message);
        assertFalse(message, message.contains("lines 5-8")); //$NON-NLS-1$
        assertFalse(message, message.contains("\tB = 1;")); //$NON-NLS-1$
    }

    @Test
    public void theModelPathRefusesADroppedMethodItCannotDelimitInBothDialects()
    {
        for (List<String> lines : bothDialects())
        {
            Module module = BslTestModules.parse(lines);
            BslMethodRecoveryTest.assertDroppedAndBorrowed(lines, module);
            var tool = new ReadMethodSourceTool(new Access(lines, module));

            String single = error(tool.readViaEmf(null, "P", PATH, List.of("target"), false)); //$NON-NLS-1$ //$NON-NLS-2$
            assertNamesTheDeclaration(single, lines);
            assertTrue(single, single.contains("**Available methods**")); //$NON-NLS-1$

            String both = error(tool.readViaEmf(null, "P", PATH, List.of("Target", "Missing"), true)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertNamesTheDeclaration(both, lines);
            assertTrue(both, both.contains("Error: Method 'Missing' not found in " + LABEL)); //$NON-NLS-1$

            String sections = tool.readViaEmf(null, "P", PATH, List.of("Broken", "Target"), true); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertTrue(sections, sections.contains("methodsFound: 1")); //$NON-NLS-1$
            assertTrue(sections, sections.contains("### Broken\n")); //$NON-NLS-1$
            assertTrue(sections, sections.contains("> Method 'Target' in " + LABEL)); //$NON-NLS-1$
            assertNamesTheDeclaration(sections, lines);
            assertFalse(sections, sections.contains("### Target")); //$NON-NLS-1$
        }
    }

    @Test
    public void theTextPathRefusesAMethodItCannotDelimitInBothDialects()
    {
        for (List<String> lines : bothDialects())
        {
            var tool = new ReadMethodSourceTool(new Access(lines, null));
            String single = error(tool.readViaText(null, "P", PATH, List.of("Target"), false)); //$NON-NLS-1$ //$NON-NLS-2$
            assertNamesTheDeclaration(single, lines);
        }
    }
}
