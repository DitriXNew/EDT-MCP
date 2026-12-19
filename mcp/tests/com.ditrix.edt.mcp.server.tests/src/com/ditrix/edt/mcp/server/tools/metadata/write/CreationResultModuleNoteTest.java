/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;

/** A created common module says that its module is still to be written, and how. */
public class CreationResultModuleNoteTest
{
    @Test
    public void aNewCommonModuleNamesItsModuleAndTheWriteThatCreatesIt()
    {
        assertEquals(". Its module has no source file yet: create CommonModules/Helpers/Module.bsl with " //$NON-NLS-1$
            + "write_module_source mode=replace", //$NON-NLS-1$
            CreationResult.moduleNote(MdClassPackage.Literals.COMMON_MODULE, "Helpers")); //$NON-NLS-1$
    }

    @Test
    public void anyOtherKindGetsNoNote()
    {
        assertEquals("", CreationResult.moduleNote(MdClassPackage.Literals.CATALOG, "Goods")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("", CreationResult.moduleNote(null, "Goods")); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
