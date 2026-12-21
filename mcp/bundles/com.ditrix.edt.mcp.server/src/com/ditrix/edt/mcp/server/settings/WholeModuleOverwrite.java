/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.settings;

import com.ditrix.edt.mcp.server.utils.ToolParameterSettings;

/**
 * The deprecated whole-module overwrite of {@code write_module_source} ({@code mode=replace} over a module that
 * holds code). Off by default; the tool's Preferences parameter turns it on, and {@link #ENV} wins over it.
 */
public final class WholeModuleOverwrite
{
    /** Environment switch that wins over the preference (on/off families of {@link EnvSwitch}). */
    public static final String ENV = "EDT_MCP_WHOLE_MODULE_OVERWRITE"; //$NON-NLS-1$

    /** The tool whose parameter holds the preference. */
    public static final String TOOL = "write_module_source"; //$NON-NLS-1$

    /** The Preferences parameter name. */
    public static final String PARAMETER = "wholeModuleOverwrite"; //$NON-NLS-1$

    /** The choice that turns it on; the choices themselves are declared in {@link ToolParameterSettings}. */
    private static final String ON = "on"; //$NON-NLS-1$

    private WholeModuleOverwrite()
    {
    }

    /** @return whether the whole-module overwrite is on now: the environment, else the preference, else off */
    public static boolean enabled()
    {
        return resolve(System.getenv(ENV), ToolParameterSettings.getInstance().getChoiceValue(TOOL, PARAMETER));
    }

    /**
     * @param rawEnvValue the environment value, may be {@code null}
     * @param preferenceChoice the stored choice, may be {@code null}
     * @return the effective flag
     */
    public static boolean resolve(String rawEnvValue, String preferenceChoice)
    {
        return EnvSwitch.resolve(rawEnvValue, ON.equals(preferenceChoice));
    }
}
