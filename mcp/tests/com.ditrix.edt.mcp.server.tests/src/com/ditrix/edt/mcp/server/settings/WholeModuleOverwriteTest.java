/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.settings;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** #1430: the deprecated whole-module overwrite is off unless the preference or the environment turns it on. */
public class WholeModuleOverwriteTest
{
    @Test
    public void itIsOffByDefault()
    {
        assertFalse(WholeModuleOverwrite.resolve(null, null));
        assertFalse(WholeModuleOverwrite.resolve(null, "off")); //$NON-NLS-1$
        assertFalse(WholeModuleOverwrite.resolve("", "off")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void thePreferenceTurnsItOn()
    {
        assertTrue(WholeModuleOverwrite.resolve(null, "on")); //$NON-NLS-1$
        assertTrue(WholeModuleOverwrite.resolve("maybe", "on")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void theEnvironmentWinsBothWays()
    {
        assertTrue(WholeModuleOverwrite.resolve("on", "off")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(WholeModuleOverwrite.resolve(" TRUE ", null)); //$NON-NLS-1$
        assertFalse(WholeModuleOverwrite.resolve("off", "on")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(WholeModuleOverwrite.resolve("0", "on")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void theEnvSwitchFamiliesAreThePiiRedactionOnes()
    {
        for (String on : new String[] { "on", "true", "1", "yes", "enabled" }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        {
            assertTrue(on, EnvSwitch.forcesOn(on));
            assertTrue(on, PiiRedactionSettings.PiiRedactionGate.envForcesOn(on));
        }
        for (String off : new String[] { "off", "false", "0", "no", "disabled" }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        {
            assertTrue(off, EnvSwitch.forcesOff(off));
            assertTrue(off, PiiRedactionSettings.PiiRedactionGate.envForcesOff(off));
        }
        assertFalse(EnvSwitch.forcesOn(null));
        assertFalse(EnvSwitch.forcesOff("maybe")); //$NON-NLS-1$
    }
}
