/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** A module path names a module kind of its owner only when the file name is one of that owner's modules. */
public class AdoptedModuleStateModuleKindTest
{
    @Test
    public void aRealModuleKindOfTheOwnerIsAModule()
    {
        for (String path : new String[] {
            "CommonModules/Calc/Module.bsl", //$NON-NLS-1$
            "src/Catalogs/Goods/ManagerModule.bsl", //$NON-NLS-1$
            "Catalogs/Goods/ObjectModule.bsl", //$NON-NLS-1$
            "Catalogs/Goods/Forms/ItemForm/Module.bsl", //$NON-NLS-1$
            "Catalogs/Goods/Commands/Open/CommandModule.bsl", //$NON-NLS-1$
            "CommonForms/Settings/Module.bsl", //$NON-NLS-1$
            "Configuration/ManagedApplicationModule.bsl", //$NON-NLS-1$
            "InformationRegisters/Prices/RecordSetModule.bsl" }) //$NON-NLS-1$
        {
            assertTrue(path, AdoptedModuleState.namesAModuleKind(path));
        }
    }

    @Test
    public void aMisspelledOrForeignFileNameIsNoModule()
    {
        for (String path : new String[] {
            "CommonModules/Calc/Modul.bsl", //$NON-NLS-1$
            "CommonModules/Calc/ObjectModule.bsl", //$NON-NLS-1$
            "Catalogs/Goods/Module.bsl", //$NON-NLS-1$
            "Catalogs/Goods/Comment.bsl", //$NON-NLS-1$
            "Catalogs/Goods/Forms/ItemForm/Modul.bsl", //$NON-NLS-1$
            "Catalogs/Goods/Commands/Open/Module.bsl", //$NON-NLS-1$
            "NoSuchTypes/X/Module.bsl", //$NON-NLS-1$
            "CommonModules/Calc/Module.txt" }) //$NON-NLS-1$
        {
            assertFalse(path, AdoptedModuleState.namesAModuleKind(path));
        }
    }
}
