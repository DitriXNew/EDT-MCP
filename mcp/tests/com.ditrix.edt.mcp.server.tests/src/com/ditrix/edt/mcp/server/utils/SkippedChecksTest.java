// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

/** The shared wording for a project whose checks EDT skips. */
public class SkippedChecksTest
{
    private static final SkippedChecks SETTING = new SkippedChecks(false, List.of("A", "B")); //$NON-NLS-1$ //$NON-NLS-2$

    private static final SkippedChecks FLAG = new SkippedChecks(true, List.of("A")); //$NON-NLS-1$

    @Test
    public void everyNoteNamesTheSwitch()
    {
        assertEquals("the setting 'Disable massive checks computation' is on in project(s) A, B", SETTING.cause()); //$NON-NLS-1$
        assertEquals("EDT runs with project checks disabled (-DdisableProjectChecks)", FLAG.cause()); //$NON-NLS-1$
        for (SkippedChecks skipped : List.of(SETTING, FLAG))
        {
            assertTrue(skipped.any());
            for (String note : List.of(skipped.problemsNote(), skipped.referencesNote(), skipped.changeNote("it"), //$NON-NLS-1$
                skipped.nothingCheckedNote()))
            {
                assertTrue(note, note.contains(skipped.cause()));
                assertTrue(note, note.endsWith(".")); //$NON-NLS-1$
            }
        }
    }

    @Test
    public void onlyTheSettingOffersToCheckNamedObjects()
    {
        String advice = "revalidate_objects with objects"; //$NON-NLS-1$
        assertTrue(SETTING.problemsNote().contains(advice));
        assertTrue(SETTING.changeNote("it").contains(advice)); //$NON-NLS-1$
        assertFalse(FLAG.problemsNote().contains(advice));
        assertFalse(FLAG.changeNote("it").contains(advice)); //$NON-NLS-1$
    }

    @Test
    public void nothingIsSaidWhenTheChecksRun()
    {
        SkippedChecks none = SkippedChecks.NONE;
        assertFalse(none.any());
        assertEquals("", none.problemsNote() + none.referencesNote() + none.changeNote("it") //$NON-NLS-1$ //$NON-NLS-2$
            + none.nothingCheckedNote());
    }
}
