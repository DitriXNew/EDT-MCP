/** Copyright (c) 2026 DitriX */
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;

import org.junit.Test;

/** A module read refusal names the queryText fallback exactly once (#921). */
public class ValidateQueryToolModuleErrorTest
{
    private static final String MODULE = "CommonModule.M Module";

    @Test
    public void anExtractorRefusalKeepsItsOwnFixWithoutASecondFallback()
    {
        String refusal = "Stored BSL has a syntax error at line 8 (x). This is the module's BSL, not a query; "
            + "fix it using read_module_source or pass queryText directly.";
        String error = ValidateQueryTool.moduleReadError(MODULE, new IllegalArgumentException(refusal));
        assertEquals("Could not read query literals from module '" + MODULE + "': " + refusal, error);
        assertEquals(error, 1, error.split("queryText", -1).length - 1);
        assertFalse(error, error.contains(".."));
    }

    @Test
    public void anUnexpectedFailureGetsTheGenericFallback()
    {
        String error = ValidateQueryTool.moduleReadError(MODULE, new IllegalStateException("resource gone"));
        assertEquals("Could not read query literals from module '" + MODULE
            + "': resource gone. Check read_module_source or pass queryText directly.", error);
    }
}
