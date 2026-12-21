/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.preferences.ToolGroup;
import com.ditrix.edt.mcp.server.utils.ToolParameterSettings.ParameterDef;

/**
 * Tests for {@link ToolParameterSettings}.
 * Tests parameter definitions and key building (no Eclipse runtime needed).
 */
public class ToolParameterSettingsTest
{
    private final ToolParameterSettings settings = ToolParameterSettings.getInstance();

    // === Singleton ===

    @Test
    public void testSingleton()
    {
        assertSame(ToolParameterSettings.getInstance(), ToolParameterSettings.getInstance());
    }

    // === Parameter definitions ===

    @Test
    public void testConfigurableToolsExist()
    {
        List<String> tools = settings.getConfigurableToolNames();
        assertFalse("Should have configurable tools", tools.isEmpty());
    }

    @Test
    public void testGetProjectErrorsHasLimitParam()
    {
        List<ParameterDef> params = settings.getParametersForTool("get_project_errors");
        assertFalse("get_project_errors should have parameters", params.isEmpty());
        assertEquals("limit", params.get(0).getName());
    }

    @Test
    public void testSearchInCodeHasTwoParams()
    {
        List<ParameterDef> params = settings.getParametersForTool("search_in_code");
        assertEquals("search_in_code should have 2 parameters", 2, params.size());

        boolean hasMaxResults = false;
        boolean hasContextLines = false;
        for (ParameterDef p : params)
        {
            if ("maxResults".equals(p.getName()))
            {
                hasMaxResults = true;
            }
            if ("contextLines".equals(p.getName()))
            {
                hasContextLines = true;
            }
        }
        assertTrue("Should have maxResults param", hasMaxResults);
        assertTrue("Should have contextLines param", hasContextLines);
    }

    @Test
    public void testNonConfigurableToolReturnsEmpty()
    {
        List<ParameterDef> params = settings.getParametersForTool("get_edt_version");
        assertNotNull(params);
        assertTrue("get_edt_version should have no configurable params", params.isEmpty());
    }

    @Test
    public void testUnknownToolReturnsEmpty()
    {
        List<ParameterDef> params = settings.getParametersForTool("nonexistent_tool");
        assertNotNull(params);
        assertTrue(params.isEmpty());
    }

    // === ParameterDef validation ===

    @Test
    public void testAllParametersHaveValidRanges()
    {
        for (Map.Entry<String, List<ParameterDef>> entry : settings.getAllParameters().entrySet())
        {
            for (ParameterDef param : entry.getValue())
            {
                assertTrue("Min should be <= max for " + entry.getKey() + "." + param.getName(),
                    param.getMinValue() <= param.getMaxValue());
                assertTrue("Default should be >= min for " + entry.getKey() + "." + param.getName(),
                    param.getDefaultValue() >= param.getMinValue());
                assertTrue("Default should be <= max for " + entry.getKey() + "." + param.getName(),
                    param.getDefaultValue() <= param.getMaxValue());
            }
        }
    }

    @Test
    public void testAllParametersHaveDisplayName()
    {
        for (Map.Entry<String, List<ParameterDef>> entry : settings.getAllParameters().entrySet())
        {
            for (ParameterDef param : entry.getValue())
            {
                assertNotNull("Display name should not be null for " + param.getName(),
                    param.getDisplayName());
                assertFalse("Display name should not be empty for " + param.getName(),
                    param.getDisplayName().isEmpty());
            }
        }
    }

    @Test
    public void testAllParametersHaveDescription()
    {
        for (Map.Entry<String, List<ParameterDef>> entry : settings.getAllParameters().entrySet())
        {
            for (ParameterDef param : entry.getValue())
            {
                assertNotNull("Description should not be null for " + param.getName(),
                    param.getDescription());
                assertFalse("Description should not be empty for " + param.getName(),
                    param.getDescription().isEmpty());
            }
        }
    }

    // === Choice parameter (rejectOnNewMarkers, issue #1067) ===

    private ParameterDef rejectOnNewMarkers()
    {
        List<ParameterDef> params = settings.getParametersForTool("write_module_source");
        assertEquals(2, params.size());
        return params.get(0);
    }

    /** #1430: the deprecated whole-module overwrite is a choice, off by default. */
    @Test
    public void testWriteModuleSourceHasTheWholeModuleOverwriteChoiceOffByDefault()
    {
        ParameterDef def = settings.getParametersForTool("write_module_source").get(1);
        assertEquals("wholeModuleOverwrite", def.getName());
        assertTrue(def.isChoice());
        assertEquals(java.util.Arrays.asList("off", "on"), def.getChoices());
        assertEquals(0, def.getDefaultValue());
        assertTrue(def.getDisplayName().contains("deprecated"));
        assertEquals("off", settings.getChoiceValue("write_module_source", "wholeModuleOverwrite"));
    }

    @Test
    public void testWriteModuleSourceHasTheRejectChoice()
    {
        ParameterDef def = rejectOnNewMarkers();
        assertEquals("rejectOnNewMarkers", def.getName());
        assertTrue(def.isChoice());
        assertEquals(java.util.Arrays.asList("none", "errors", "major", "all"), def.getChoices());
        assertEquals(0, def.getDefaultValue());
        assertEquals(0, def.getMinValue());
        assertEquals(3, def.getMaxValue());
    }

    @Test
    public void testChoiceIndexIsClampedAndMapsToTheWireValue()
    {
        ParameterDef def = rejectOnNewMarkers();
        assertEquals("none", ToolParameterSettings.choiceAt(def, -3));
        assertEquals("none", ToolParameterSettings.choiceAt(def, 0));
        assertEquals("errors", ToolParameterSettings.choiceAt(def, 1));
        assertEquals("major", ToolParameterSettings.choiceAt(def, 2));
        assertEquals("all", ToolParameterSettings.choiceAt(def, 3));
        assertEquals("all", ToolParameterSettings.choiceAt(def, 99));
    }

    @Test
    public void testChoiceValueWithoutAStoreIsTheDefaultChoice()
    {
        assertEquals("none", settings.getChoiceValue("write_module_source", "rejectOnNewMarkers"));
        assertNull(settings.getChoiceValue("write_module_source", "nope"));
        assertNull(settings.getChoiceValue("get_project_errors", "limit"));
    }

    @Test
    public void testNumberParametersAreNotChoices()
    {
        for (Map.Entry<String, List<ParameterDef>> entry : settings.getAllParameters().entrySet())
        {
            for (ParameterDef param : entry.getValue())
            {
                if (!"write_module_source".equals(entry.getKey()))
                {
                    assertFalse(entry.getKey() + "." + param.getName(), param.isChoice());
                }
            }
        }
        assertEquals(100, settings.getParametersForTool("get_project_errors").get(0).getDefaultValue());
        assertEquals(1000, settings.getParametersForTool("get_project_errors").get(0).getMaxValue());
    }

    // === Key building ===

    @Test
    public void rejectChoiceIndicesAgreeWithEveryRejectLevel()
    {
        ParameterDef def = rejectOnNewMarkers();
        for (com.ditrix.edt.mcp.server.utils.RejectLevel level
            : com.ditrix.edt.mcp.server.utils.RejectLevel.values())
        {
            assertEquals(level.wire(), ToolParameterSettings.choiceAt(def, level.preferenceIndex()));
        }
    }

    @Test
    public void storedRejectChoiceUsesTheDefaultFlagAndClampsSavedIndices() throws Exception
    {
        // Substitute only the in-memory service; never open or write a real workspace preference store.
        Field plugin = Activator.class.getDeclaredField("plugin"); //$NON-NLS-1$
        plugin.setAccessible(true);
        Object previous = plugin.get(null);
        Activator activator = org.mockito.Mockito.mock(Activator.class);
        org.eclipse.jface.preference.IPreferenceStore store =
            org.mockito.Mockito.mock(org.eclipse.jface.preference.IPreferenceStore.class);
        org.mockito.Mockito.when(activator.getPreferenceStore()).thenReturn(store);
        String tool = "write_module_source"; //$NON-NLS-1$
        String parameter = "rejectOnNewMarkers"; //$NON-NLS-1$
        String key = ToolParameterSettings.buildKey(tool, parameter);
        try
        {
            plugin.set(null, activator);
            org.mockito.Mockito.when(store.isDefault(key)).thenReturn(true);
            org.mockito.Mockito.when(store.getInt(key)).thenReturn(3);
            assertEquals("none", settings.getChoiceValue(tool, parameter)); //$NON-NLS-1$
            org.mockito.Mockito.verify(store, org.mockito.Mockito.never()).getInt(key);
            org.mockito.Mockito.when(store.isDefault(key)).thenReturn(false);
            for (int index : new int[] { -10, 0, 1, 2, 3, 99 })
            {
                org.mockito.Mockito.when(store.getInt(key)).thenReturn(index);
                String expected = com.ditrix.edt.mcp.server.utils.RejectLevel.fromPreferenceIndex(index).wire();
                assertEquals(expected, settings.getChoiceValue(tool, parameter));
            }
        }
        finally
        {
            plugin.set(null, previous);
        }
    }

    @Test
    public void legacyCascadeDefaultsAreClampedWithoutWritingPreferences() throws Exception
    {
        Field plugin = Activator.class.getDeclaredField("plugin"); //$NON-NLS-1$
        plugin.setAccessible(true);
        Object previous = plugin.get(null);
        Activator activator = org.mockito.Mockito.mock(Activator.class);
        org.eclipse.jface.preference.PreferenceStore store = new org.eclipse.jface.preference.PreferenceStore();
        org.mockito.Mockito.when(activator.getPreferenceStore()).thenReturn(store);
        try
        {
            plugin.set(null, activator);
            for (String tool : new String[] {"delete_metadata", "rename_metadata_object"}) //$NON-NLS-1$ //$NON-NLS-2$
            {
                String key = ToolParameterSettings.buildKey(tool, "timeout"); //$NON-NLS-1$
                store.setValue(key, 3600);
                int max = "delete_metadata".equals(tool) ? MetadataCascadeBudget.MAX_DELETE_TIMEOUT_SECONDS //$NON-NLS-1$
                    : MetadataCascadeBudget.MAX_TIMEOUT_SECONDS; //$NON-NLS-1$
                assertEquals(max, settings.getParametersForTool(tool).get(0).getMaxValue());
                assertEquals(max, settings.getParameterValue(tool, "timeout", 420)); //$NON-NLS-1$
                assertEquals(3600, store.getInt(key));
            }
        }
        finally
        {
            plugin.set(null, previous);
        }
    }

    @Test
    public void testBuildKey()
    {
        assertEquals("tool.search_in_code.maxResults",
            ToolParameterSettings.buildKey("search_in_code", "maxResults"));
    }

    @Test
    public void testBuildKeyWithLimit()
    {
        assertEquals("tool.get_project_errors.limit",
            ToolParameterSettings.buildKey("get_project_errors", "limit"));
    }

    // === terminate_launch.timeoutSeconds ===

    @Test
    public void testTerminateLaunchExposesTimeoutSecondsParam()
    {
        List<ParameterDef> params = settings.getParametersForTool("terminate_launch");
        assertEquals("terminate_launch should have exactly 1 configurable parameter",
            1, params.size());
        ParameterDef def = params.get(0);
        assertEquals("timeoutSeconds", def.getName());
        assertEquals("default termination timeout should be 10 seconds",
            10, def.getDefaultValue());
        assertEquals("min should be 1 second", 1, def.getMinValue());
        assertEquals("max should be 120 seconds", 120, def.getMaxValue());
    }

    // === All configurable tools belong to groups ===

    @Test
    public void testAllConfigurableToolsBelongToGroups()
    {
        for (String toolName : settings.getConfigurableToolNames())
        {
            assertNotNull("Configurable tool '" + toolName + "' should belong to a group",
                ToolGroup.getGroupForTool(toolName));
        }
    }
}
