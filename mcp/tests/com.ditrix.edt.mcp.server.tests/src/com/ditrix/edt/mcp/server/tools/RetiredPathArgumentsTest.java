/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.impl.GetSymbolInfoTool;

public class RetiredPathArgumentsTest
{
    private static final String SCHEMA = new GetSymbolInfoTool().getInputSchema();

    @Test
    public void aRetiredPathIsRefusedWithTheAddressAdvice()
    {
        for (String retired : RetiredPathArguments.NAMES)
        {
            assertTrue(retired, RetiredPathArguments.anyIn(List.of("verbose", retired))); //$NON-NLS-1$
            String refusal = UnknownArguments.refusal("get_symbol_info", SCHEMA, List.of(retired)); //$NON-NLS-1$
            assertTrue(refusal, refusal.contains("Unknown argument '" + retired + "'")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(refusal, refusal.endsWith(RetiredPathArguments.ADVICE));
        }
    }

    @Test
    public void anotherUnknownArgumentGetsNoAddressAdvice()
    {
        assertFalse(RetiredPathArguments.anyIn(List.of("verbose", "modules"))); //$NON-NLS-1$ //$NON-NLS-2$
        String refusal = UnknownArguments.refusal("get_symbol_info", SCHEMA, List.of("verbose")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(refusal, refusal.contains(RetiredPathArguments.ADVICE));
    }
}
