/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.utils.BslMethodDescription;
import com.ditrix.edt.mcp.server.utils.BslMethodRecovery;
import com.ditrix.edt.mcp.server.utils.BslModuleText;
import com.ditrix.edt.mcp.server.utils.BslSourceLocations;
import com.ditrix.edt.mcp.server.utils.BslTestModules;

/** The containing method a rename preview names for a BSL change. */
public class RenameBslSourceTest
{
    @Test
    public void aLineAfterEdtsEarlyMethodEndStillBelongsToItsMethodInBothDialects()
    {
        for (List<String> lines : List.of(BslTestModules.RUSSIAN_MARKERS, BslTestModules.ENGLISH_MARKERS))
        {
            Module module = BslTestModules.parse(lines);
            String name = BslMethodRecovery.scan(lines).spans().get(0).name;
            Method marked = module.allMethods().stream().filter(m -> name.equalsIgnoreCase(m.getName())).findFirst()
                .orElseThrow();
            int modelEnd = BslSourceLocations.getEndLine(marked);
            assertTrue("EDT ends the method before its terminator", modelEnd < 11);

            // Line 11 is in the body after the marker, which EDT's method node no longer covers.
            assertEquals(BslMethodDescription.buildSignature(marked), new RenameModules.ModuleSource(
                new BslModuleText.OffsetText("", 0), () -> module).methodAt(11));
        }
    }
}
