/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Map;

import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.impl.GetSymbolInfoTool;

public class RetiredPathArgumentsTest
{
    private static final String SCHEMA = new GetSymbolInfoTool().getInputSchema();

    @Test
    public void aRetiredPathIsRefusedWithTheAddressAdvice()
    {
        for (String retired : new String[] { "modulePath", "modulePaths", "fromModulePath", "filePath", "objectName", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "formName", "commandName" }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            String refusal = RetiredPathArguments.refusal("get_symbol_info", SCHEMA, //$NON-NLS-1$
                Map.of("projectName", "P", retired, "CommonModules/Calc/Module.bsl")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertTrue(retired, refusal != null && refusal.contains(retired));
            assertTrue(refusal, refusal.contains("fqn")); //$NON-NLS-1$
            assertTrue(refusal, refusal.contains("moduleType")); //$NON-NLS-1$
        }
    }

    @Test
    public void declaredOrOtherUnknownArgumentsAreLeftToTheDispatcher()
    {
        assertNull(RetiredPathArguments.refusal("get_symbol_info", SCHEMA, null)); //$NON-NLS-1$
        assertNull(RetiredPathArguments.refusal("get_symbol_info", SCHEMA, //$NON-NLS-1$
            Map.of("projectName", "P", "fqn", "CommonModule.Calc", "line", "1"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        assertNull(RetiredPathArguments.refusal("get_symbol_info", SCHEMA, //$NON-NLS-1$
            Map.of("projectName", "P", "verbose", "true"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }
}
