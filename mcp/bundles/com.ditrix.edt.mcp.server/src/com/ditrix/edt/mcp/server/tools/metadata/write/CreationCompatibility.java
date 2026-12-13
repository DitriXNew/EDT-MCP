/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import org.eclipse.emf.ecore.EClass;

import com._1c.g5.v8.dt.metadata.mdclass.CompatibilityMode;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** Checks platform and extension compatibility of the requested metadata kind. */
public final class CreationCompatibility
{
    private CreationCompatibility() {}

    /** The EDT factory initializes PaletteColor without checking the configuration's mode. */
    public static String paletteColorCompatibilityError(EClass type, Configuration config)
    {
        if (type != MdClassPackage.Literals.PALETTE_COLOR)
        {
            return null;
        }
        boolean extensionMode = usesExtensionCompatibilityMode(config);
        CompatibilityMode mode = extensionMode
            ? config.getConfigurationExtensionCompatibilityMode() : config.getCompatibilityMode();
        if (mode != null && mode.getValue() >= CompatibilityMode.VERSION8_51.getValue())
        {
            return null;
        }
        return ToolResult.error("Cannot create PaletteColor with " //$NON-NLS-1$
            + (extensionMode ? "extension " : "") + "compatibility mode '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + (mode == null ? "unknown" : mode.getLiteral()) //$NON-NLS-1$
            + "'. Set the " + (extensionMode ? "extension" : "configuration") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + " compatibility mode to 8.5.1 or later in EDT, then retry create_metadata.") //$NON-NLS-1$
            .toJson();
    }

    /** EDT's own rule: an extension root without its own compatibilityMode runs in the extension mode. */
    public static boolean usesExtensionCompatibilityMode(Configuration config)
    {
        return config.getObjectBelonging() == ObjectBelonging.ADOPTED
            && !config.eIsSet(MdClassPackage.Literals.CONFIGURATION__COMPATIBILITY_MODE);
    }
}
