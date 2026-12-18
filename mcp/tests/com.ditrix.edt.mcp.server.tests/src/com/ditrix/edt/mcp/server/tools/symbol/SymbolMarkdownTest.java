/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.symbol;

import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.utils.BslMethodRecovery;
import com.ditrix.edt.mcp.server.utils.BslSourceLocations;
import com.ditrix.edt.mcp.server.utils.BslTestModules;

/** The method rows of get_symbol_info. */
public class SymbolMarkdownTest
{
    @Test
    public void theLinesOfAMethodEdtEndsAtAnExtensionMarkerReachItsTerminatorInBothDialects()
    {
        for (List<String> lines : List.of(BslTestModules.RUSSIAN_MARKERS, BslTestModules.ENGLISH_MARKERS))
        {
            Module module = BslTestModules.parse(lines);
            String name = BslMethodRecovery.scan(lines).spans().get(0).name;
            Method marked = module.allMethods().stream().filter(m -> name.equalsIgnoreCase(m.getName())).findFirst()
                .orElseThrow();
            assertTrue("EDT ends the method before its terminator", BslSourceLocations.getEndLine(marked) < 12);

            String info = SymbolMarkdown.buildEObjectInfo(marked);
            assertTrue(info, info.contains("| **Lines** | " + BslSourceLocations.getStartLine(marked) + " - 12 |\n")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void aCleanlyParsedMethodKeepsTheModelLines()
    {
        Module module = BslTestModules.parse(List.of("Procedure Clean() Export", "\tA = 1;", "EndProcedure")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String info = SymbolMarkdown.buildEObjectInfo(module.allMethods().get(0));
        assertTrue(info, info.contains("| **Lines** | 1 - 3 |\n")); //$NON-NLS-1$
    }
}
