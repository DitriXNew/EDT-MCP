/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.BitSet;
import java.util.List;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.AdoptedModuleState;
import com.ditrix.edt.mcp.server.utils.BslSyntaxChecker;
import com.ditrix.edt.mcp.server.utils.InvalidFileCharacters;

/** Production response assembly and the #1011 balance-check boundary without SWT/OSGi. */
public class WriteModuleSourceNormalizationTest
{
    @Test
    public void theResponseNamesBothKindsOfCharactersAndNumericModuleLines()
    {
        String text = "// old\nA = \"\u00a0\"; // \u2014\n"; //$NON-NLS-1$
        BitSet supplied = new BitSet();
        supplied.set(7, text.length());
        InvalidFileCharacters.Result result = InvalidFileCharacters.normalizeSupplied(text, supplied, true);
        String response = WriteModuleSourceTool.buildSuccessResponse(
            "P", "CommonModules/X/Module.bsl", //$NON-NLS-1$ //$NON-NLS-2$
            "append", false, List.of("// old", "A = data;"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            true, 1, "hash", result.summary(), //$NON-NLS-1$
            AdoptedModuleState.Result.notApplicable(), null, null, null, result);
        assertTrue(response, response.contains("normalizedCharacters: EM DASH (U+2014) x1")); //$NON-NLS-1$
        assertTrue(response, response.contains("keptInvalidCharacters: NO-BREAK SPACE (U+00A0) x1")); //$NON-NLS-1$
        assertTrue(response, response.contains("keptInvalidCharacterLines: [2]")); //$NON-NLS-1$
        assertTrue(response, response.contains("they are data")); //$NON-NLS-1$
        assertEquals(1, response.split("\nwarning:", -1).length - 1); //$NON-NLS-1$
        assertTrue(response, response.contains("status: success")); //$NON-NLS-1$
        assertFalse(response.contains("newMarkerCheck")); //$NON-NLS-1$
    }

    @Test
    public void issue1011ExpressionPassesThePluginCheckWithoutSkipping()
    {
        assertTrue(BslSyntaxChecker.check(List.of("Function Double(Quantity) Export", //$NON-NLS-1$
            "    Return Quantity * ;", "EndFunction")).isValid()); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
