/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.preferences;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com.ditrix.edt.mcp.server.McpServer;
import com.ditrix.edt.mcp.server.preferences.ConsentSettingsService.Level;

/**
 * Tests for {@link ConsentSettingsService.Level} pure preference-token mapping.
 * Exercises the enum round-trip without requiring the Eclipse runtime or SWT.
 * The full env&gt;headless&gt;session&gt;level&gt;per-tool decision table is asserted by
 * {@code DestructiveConsentGateTest}.
 */
public class ConsentSettingsServiceTest
{
    @Test
    public void testConsentWaitFitsTheTransportAndClampsLegacyPreferences()
    {
        int max = McpServer.MAX_TOOL_WAIT_SECONDS;
        assertTrue(PreferenceConstants.DEFAULT_DESTRUCTIVE_CONSENT_WAIT_SECONDS <= max);
        assertEquals(max - 1, ConsentSettingsService.clampPromptWaitSeconds(Integer.toString(max - 1)));
        assertEquals(max, ConsentSettingsService.clampPromptWaitSeconds(Integer.toString(max)));
        assertEquals(max, ConsentSettingsService.clampPromptWaitSeconds(Integer.toString(max + 1)));
        assertEquals(max, ConsentSettingsService.clampPromptWaitSeconds("600")); //$NON-NLS-1$
        assertEquals(max, ConsentSettingsService.clampPromptWaitSeconds(Long.toString(Long.MAX_VALUE)));
    }

    @Test
    public void testDefaultLevelIsAskAlways()
    {
        assertEquals(Level.ASK_ALWAYS,
            Level.fromPreferenceValue(PreferenceConstants.DEFAULT_DESTRUCTIVE_CONSENT_LEVEL));
    }

    @Test
    public void testFromPreferenceValueAskAlways()
    {
        assertEquals(Level.ASK_ALWAYS,
            Level.fromPreferenceValue(PreferenceConstants.CONSENT_LEVEL_ASK_ALWAYS));
    }

    @Test
    public void testFromPreferenceValueAllowAll()
    {
        assertEquals(Level.ALLOW_ALL,
            Level.fromPreferenceValue(PreferenceConstants.CONSENT_LEVEL_ALLOW_ALL));
    }

    @Test
    public void testFromPreferenceValuePerTool()
    {
        assertEquals(Level.PER_TOOL,
            Level.fromPreferenceValue(PreferenceConstants.CONSENT_LEVEL_PER_TOOL));
    }

    @Test
    public void testFromPreferenceValueNullFallsBackToAskAlways()
    {
        assertEquals(Level.ASK_ALWAYS, Level.fromPreferenceValue(null));
    }

    @Test
    public void testFromPreferenceValueUnknownFallsBackToAskAlways()
    {
        assertEquals(Level.ASK_ALWAYS, Level.fromPreferenceValue("bogus"));
    }

    @Test
    public void testPreferenceValueRoundTrip()
    {
        for (Level level : Level.values())
        {
            assertEquals(level, Level.fromPreferenceValue(level.getPreferenceValue()));
        }
    }
}
