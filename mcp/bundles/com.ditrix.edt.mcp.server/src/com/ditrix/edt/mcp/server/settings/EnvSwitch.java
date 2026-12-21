/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.settings;

import java.util.Locale;
import java.util.Set;

/**
 * An on/off environment switch that wins over a stored preference: an on-family value forces ON, an off-family
 * value forces OFF, anything else (unset, blank, unknown) defers to the preference.
 */
public final class EnvSwitch
{
    /** Values (case-insensitive, trimmed) that force the switch ON. */
    private static final Set<String> ON_VALUES =
        Set.of("on", "true", "1", "yes", "enabled"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$

    /** Values (case-insensitive, trimmed) that force the switch OFF. */
    private static final Set<String> OFF_VALUES =
        Set.of("off", "false", "0", "no", "disabled"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$

    private EnvSwitch()
    {
    }

    /**
     * @param rawEnvValue the raw environment value, may be {@code null}
     * @param preference the stored preference
     * @return the effective flag: a forcing environment value wins
     */
    public static boolean resolve(String rawEnvValue, boolean preference)
    {
        if (forcesOn(rawEnvValue))
        {
            return true;
        }
        if (forcesOff(rawEnvValue))
        {
            return false;
        }
        return preference;
    }

    /** @return whether the value is in the on-family */
    public static boolean forcesOn(String rawEnvValue)
    {
        return rawEnvValue != null && ON_VALUES.contains(rawEnvValue.trim().toLowerCase(Locale.ROOT));
    }

    /** @return whether the value is in the off-family */
    public static boolean forcesOff(String rawEnvValue)
    {
        return rawEnvValue != null && OFF_VALUES.contains(rawEnvValue.trim().toLowerCase(Locale.ROOT));
    }
}
