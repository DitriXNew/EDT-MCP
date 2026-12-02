/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

/** Tests the "Handlers named after the old name" note of a form element rename ({@link FormHandlerHints}). */
public class FormHandlerHintsTest
{
    private static final List<String[]> BOUND = Arrays.asList(new String[] { "OnChange", "EHFieldOnChange" }, //$NON-NLS-1$ //$NON-NLS-2$
        new String[] { "StartChoice", "Pick" }, //$NON-NLS-1$ //$NON-NLS-2$
        new String[] { "Clearing", "ehfieldClear" }); //$NON-NLS-1$ //$NON-NLS-2$

    @Test
    public void testOnlyProceduresContainingTheOldNameAreKept()
    {
        List<String[]> hits = FormHandlerHints.namedAfter(BOUND, "EHField"); //$NON-NLS-1$
        assertEquals(2, hits.size());
        assertEquals("EHFieldOnChange", hits.get(0)[1]); //$NON-NLS-1$
        assertEquals("ehfieldClear", hits.get(1)[1]); //$NON-NLS-1$
    }

    @Test
    public void testRussianNames()
    {
        List<String[]> bound = Collections.singletonList(
            new String[] { "ПриИзменении", //$NON-NLS-1$
                "ЦенаПриИзменении" }); //$NON-NLS-1$
        assertEquals(1, FormHandlerHints.namedAfter(bound, "цена").size()); //$NON-NLS-1$
    }

    @Test
    public void testNothingToSay()
    {
        assertTrue(FormHandlerHints.namedAfter(BOUND, "Absent").isEmpty()); //$NON-NLS-1$
        assertTrue(FormHandlerHints.namedAfter(null, "x").isEmpty()); //$NON-NLS-1$
        assertTrue(FormHandlerHints.namedAfter(BOUND, "").isEmpty()); //$NON-NLS-1$
        assertEquals("", FormHandlerHints.section(Collections.<String[]> emptyList(), "a", "b")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testSectionNamesEventsProceduresAndTheFix()
    {
        String md = FormHandlerHints.section(FormHandlerHints.namedAfter(BOUND, "EHField"), "EHField", //$NON-NLS-1$ //$NON-NLS-2$
            "EHFieldRenamed"); //$NON-NLS-1$
        assertTrue(md.startsWith("## Handlers named after the old name")); //$NON-NLS-1$
        assertTrue(md.contains("| OnChange | EHFieldOnChange |")); //$NON-NLS-1$
        assertTrue(md.contains("Rename the procedure in the form module")); //$NON-NLS-1$
        assertTrue(md.contains("nothing was changed")); //$NON-NLS-1$
        assertFalse(md.contains("Pick")); //$NON-NLS-1$
    }

    @Test
    public void testSectionEscapesCells()
    {
        String md = FormHandlerHints.section(Collections.singletonList(new String[] { "A|B", "x|y" }), "x", "z"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(md.contains("A\\|B")); //$NON-NLS-1$
    }
}
