/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.jface.preference.IPreferenceStore;

import com.ditrix.edt.mcp.server.host.PluginState;
import com.ditrix.edt.mcp.server.host.PluginContext;

/**
 * Manages per-tool configurable parameter defaults.
 * Parameters are stored in the preference store with key format: tool.{toolName}.{paramName}
 * These defaults are used when the AI client does not specify the parameter explicitly.
 */
public final class ToolParameterSettings // NOSONAR intentional singleton (Eclipse service / getInstance); a single instance is by design
{
    private static final String TIMEOUT = "timeout"; //$NON-NLS-1$

    /** Preference key prefix for tool parameters */
    private static final String KEY_PREFIX = "tool."; //$NON-NLS-1$

    /** Common "limit" result-cap parameter name shared by several tools. */
    private static final String LIMIT = "limit"; //$NON-NLS-1$
    /** Display name for the shared "limit" parameter. */
    private static final String RESULT_LIMIT = "Result limit"; //$NON-NLS-1$

    private static final ToolParameterSettings INSTANCE = new ToolParameterSettings();

    /**
     * Describes a single configurable parameter.
     */
    public static final class ParameterDef
    {
        private final String name;
        private final String displayName;
        private final String description;
        private final int defaultValue;
        private final int minValue;
        private final int maxValue;
        /** The wire values of a choice parameter, in the order of the stored index; empty for a number. */
        private final List<String> choices;

        ParameterDef(String name, String displayName, String description,
                     int defaultValue, int minValue, int maxValue)
        {
            this.name = name;
            this.displayName = displayName;
            this.description = description;
            this.defaultValue = defaultValue;
            this.minValue = minValue;
            this.maxValue = maxValue;
            this.choices = Collections.emptyList();
        }

        /**
         * A choice parameter: stored as the index into {@code choices} (default {@code defaultIndex}).
         */
        ParameterDef(String name, String displayName, String description, List<String> choices, int defaultIndex)
        {
            this.name = name;
            this.displayName = displayName;
            this.description = description;
            this.defaultValue = defaultIndex;
            this.minValue = 0;
            this.maxValue = choices.size() - 1;
            this.choices = Collections.unmodifiableList(new ArrayList<>(choices));
        }

        /** @return whether the parameter is a choice among {@link #getChoices()} rather than a number */
        public boolean isChoice()
        {
            return !choices.isEmpty();
        }

        /** @return the wire values of a choice parameter, in index order; empty for a number */
        public List<String> getChoices()
        {
            return choices;
        }

        public String getName()
        {
            return name;
        }

        public String getDisplayName()
        {
            return displayName;
        }

        public String getDescription()
        {
            return description;
        }

        public int getDefaultValue()
        {
            return defaultValue;
        }

        public int getMinValue()
        {
            return minValue;
        }

        public int getMaxValue()
        {
            return maxValue;
        }
    }

    /** All configurable tool parameters, keyed by tool name */
    private static final Map<String, List<ParameterDef>> TOOL_PARAMETERS;

    static
    {
        Map<String, List<ParameterDef>> map = new LinkedHashMap<>();

        map.put("get_project_errors", Collections.singletonList( //$NON-NLS-1$
            new ParameterDef(LIMIT, RESULT_LIMIT,
                "Default number of errors to return", 100, 1, 1000))); //$NON-NLS-1$

        map.put("get_markers", Collections.singletonList( //$NON-NLS-1$
            new ParameterDef(LIMIT, RESULT_LIMIT,
                "Default number of markers to return", 100, 1, 1000))); //$NON-NLS-1$

        map.put("get_metadata_objects", Collections.singletonList( //$NON-NLS-1$
            new ParameterDef(LIMIT, RESULT_LIMIT,
                "Default number of metadata objects to return", 100, 1, 1000))); //$NON-NLS-1$

        map.put("list_subsystems", Collections.singletonList( //$NON-NLS-1$
            new ParameterDef(LIMIT, RESULT_LIMIT,
                "Default number of subsystems to return", 100, 1, 1000))); //$NON-NLS-1$

        map.put("get_content_assist", Collections.singletonList( //$NON-NLS-1$
            new ParameterDef(LIMIT, RESULT_LIMIT,
                "Default number of content assist proposals to return", 100, 1, 1000))); //$NON-NLS-1$

        map.put("search_in_code", Arrays.asList( //$NON-NLS-1$
            new ParameterDef("maxResults", "Max results", //$NON-NLS-1$ //$NON-NLS-2$
                "Maximum number of search matches to return", 100, 1, 500), //$NON-NLS-1$
            new ParameterDef("contextLines", "Context lines", //$NON-NLS-1$ //$NON-NLS-2$
                "Lines of context around each match", 2, 0, 5))); //$NON-NLS-1$

        map.put("read_module_source", Collections.singletonList( //$NON-NLS-1$
            new ParameterDef("maxLines", "Max lines", //$NON-NLS-1$ //$NON-NLS-2$
                "Maximum lines to return per call", 500, 100, 50000))); //$NON-NLS-1$

        map.put("terminate_launch", Collections.singletonList( //$NON-NLS-1$
            new ParameterDef("timeoutSeconds", "Termination timeout (sec)", //$NON-NLS-1$ //$NON-NLS-2$
                "How long to wait for a polite ILaunch.terminate() to take effect before " //$NON-NLS-1$
                    + "reporting timeout (or escalating to force-kill when force=true)", //$NON-NLS-1$
                10, 1, 120)));

        map.put("clean_project", Collections.singletonList( //$NON-NLS-1$
            new ParameterDef(TIMEOUT, "Clean build timeout (sec)", //$NON-NLS-1$
                "How long to wait for the clean build itself before failing with a timeout " //$NON-NLS-1$
                    + "instead of holding the call open. Raise it for very large configurations", //$NON-NLS-1$
                120, 10, 3600)));

        map.put("delete_metadata", Collections.singletonList( //$NON-NLS-1$
            new ParameterDef(TIMEOUT, "Delete timeout (sec)", //$NON-NLS-1$
                "How long to wait for the UI-thread delete work before failing with a timeout " //$NON-NLS-1$
                    + "instead of holding the call open. EDT may still finish a confirmed delete, " //$NON-NLS-1$
                    + "so lowering it risks an uncertain, partially applied cascade", //$NON-NLS-1$
                MetadataCascadeBudget.DEFAULT_DELETE_TIMEOUT_SECONDS, 60,
                MetadataCascadeBudget.MAX_DELETE_TIMEOUT_SECONDS)));

        map.put("rename_metadata_object", Collections.singletonList( //$NON-NLS-1$
            new ParameterDef(TIMEOUT, "Rename timeout (sec)", //$NON-NLS-1$
                "How long to wait for the cascade rename itself before failing with a timeout " //$NON-NLS-1$
                    + "instead of holding the call open. The default clears the worst measured " //$NON-NLS-1$
                    + "legitimate wait (301s); lowering it risks reporting a rename as failed " //$NON-NLS-1$
                    + "while EDT still applies it", //$NON-NLS-1$
                MetadataCascadeBudget.DEFAULT_RENAME_TIMEOUT_SECONDS, 60, MetadataCascadeBudget.MAX_TIMEOUT_SECONDS)));

        map.put("write_module_source", Arrays.asList( //$NON-NLS-1$
            new ParameterDef("rejectOnNewMarkers", "Reject on new markers", //$NON-NLS-1$ //$NON-NLS-2$
                "Default for rejectOnNewMarkers: undo a module write that adds EDT markers of this severity " //$NON-NLS-1$
                    + "or higher (errors, major, all). none keeps every write. A call's own parameter overrides it", //$NON-NLS-1$
                RejectLevel.wires(), RejectLevel.NONE.preferenceIndex()),
            // Not a call parameter: it decides whether mode=replace is offered at all (#1430).
            new ParameterDef("wholeModuleOverwrite", "Whole-module overwrite (deprecated)", //$NON-NLS-1$ //$NON-NLS-2$
                "Deprecated. on offers mode=replace, which rewrites a whole module that holds code; off (default) " //$NON-NLS-1$
                    + "leaves only block edits and mode=create for a missing or blank module. " //$NON-NLS-1$
                    + "EDT_MCP_WHOLE_MODULE_OVERWRITE=on|off wins over it", //$NON-NLS-1$
                Arrays.asList("off", "on"), 0))); //$NON-NLS-1$ //$NON-NLS-2$

        TOOL_PARAMETERS = Collections.unmodifiableMap(map);
    }

    private ToolParameterSettings()
    {
        // Singleton
    }

    /**
     * Returns the singleton instance.
     */
    public static ToolParameterSettings getInstance()
    {
        return INSTANCE;
    }

    /**
     * Returns the list of configurable parameters for a tool, or empty list if none.
     */
    public List<ParameterDef> getParametersForTool(String toolName)
    {
        return TOOL_PARAMETERS.getOrDefault(toolName, Collections.emptyList());
    }

    /**
     * Returns all tool names that have configurable parameters.
     */
    public List<String> getConfigurableToolNames()
    {
        return new ArrayList<>(TOOL_PARAMETERS.keySet());
    }

    /**
     * Returns all configurable parameters keyed by tool name.
     */
    public Map<String, List<ParameterDef>> getAllParameters()
    {
        return TOOL_PARAMETERS;
    }

    /**
     * Gets the current value for a tool parameter from preferences.
     * Returns the parameter's default if not set.
     *
     * @param toolName  the tool name
     * @param paramName the parameter name
     * @param fallback  fallback value if parameter definition not found
     * @return the parameter value
     */
    public int getParameterValue(String toolName, String paramName, int fallback)
    {
        List<ParameterDef> params = TOOL_PARAMETERS.get(toolName);
        if (params == null)
        {
            return fallback;
        }
        ParameterDef def = null;
        for (ParameterDef p : params)
        {
            if (p.getName().equals(paramName))
            {
                def = p;
                break;
            }
        }
        if (def == null)
        {
            return fallback;
        }

        IPreferenceStore store = getStore();
        if (store == null)
        {
            return def.getDefaultValue();
        }

        String key = buildKey(toolName, paramName);
        // If the preference has never been set, return the parameter default
        if (store.isDefault(key))
        {
            return def.getDefaultValue();
        }
        int value = store.getInt(key);
        return Math.max(def.getMinValue(), Math.min(def.getMaxValue(), value));
    }

    /**
     * The current value of a choice parameter: its wire string.
     *
     * @param toolName  the tool name
     * @param paramName the parameter name
     * @return the chosen wire value; the default choice when nothing is stored or the parameter is not a choice
     *         ({@code null} when the tool has no such parameter at all)
     */
    public String getChoiceValue(String toolName, String paramName)
    {
        for (ParameterDef def : getParametersForTool(toolName))
        {
            if (def.getName().equals(paramName) && def.isChoice())
            {
                return choiceAt(def, getParameterValue(toolName, paramName, def.getDefaultValue()));
            }
        }
        return null;
    }

    /**
     * @param def a choice parameter
     * @param index a stored index; out of range is clamped
     * @return the wire value at the index
     */
    static String choiceAt(ParameterDef def, int index)
    {
        List<String> choices = def.getChoices();
        return choices.get(Math.max(0, Math.min(choices.size() - 1, index)));
    }

    /**
     * Sets a tool parameter value in preferences.
     */
    public void setParameterValue(String toolName, String paramName, int value)
    {
        IPreferenceStore store = getStore();
        if (store == null)
        {
            return;
        }
        store.setValue(buildKey(toolName, paramName), value);
    }

    /**
     * Resets a tool parameter to its default value.
     */
    public void resetParameter(String toolName, String paramName)
    {
        IPreferenceStore store = getStore();
        if (store == null)
        {
            return;
        }
        store.setToDefault(buildKey(toolName, paramName));
    }

    /**
     * Initializes default values for all tool parameters in the preference store.
     */
    public void initializeDefaults(IPreferenceStore store)
    {
        for (Map.Entry<String, List<ParameterDef>> entry : TOOL_PARAMETERS.entrySet())
        {
            for (ParameterDef param : entry.getValue())
            {
                store.setDefault(buildKey(entry.getKey(), param.getName()), param.getDefaultValue());
            }
        }
    }

    /**
     * Builds the preference key for a tool parameter.
     */
    public static String buildKey(String toolName, String paramName)
    {
        return KEY_PREFIX + toolName + "." + paramName; //$NON-NLS-1$
    }

    private IPreferenceStore getStore()
    {
        PluginContext activator = PluginState.current();
        return activator != null ? activator.getPreferenceStore() : null;
    }
}
