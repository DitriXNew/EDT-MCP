// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** Which of the installation's identifiers names the EDT version. */
public class EdtVersionTest
{
    private static final String CORE = "29.0.0.v202612181030";

    @Test
    public void theReleaseInTheBuildIdWins()
    {
        assertEquals("2027.1.0.609", EdtVersion.select("2027.1.0.609", "2027.1.0", CORE));
    }

    @Test
    public void anEclipseBuildIdIsNotAnEdtRelease()
    {
        assertEquals("2027.1.0", EdtVersion.select("4.38.0.I20251201-0920", "2027.1.0", CORE));
        assertEquals(CORE, EdtVersion.select("4.38.0.I20251201-0920", null, CORE));
    }

    @Test
    public void theReleaseIsNeverGuessedFromTheCoreBuildDate()
    {
        assertEquals(CORE, EdtVersion.select(null, "", CORE));
    }

    @Test
    public void nothingKnownIsSaidSo()
    {
        assertEquals("Unknown", EdtVersion.select(null, null, null));
    }
}
