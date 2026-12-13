/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.*;

import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver.CreateTarget;

/** Resolves creation options specific to a common module or an XDTO package. */
final class CreationOptions
{
    private CreationOptions() {}

    /**
     * Resolves the type-specific options from the tool parameters for a TOP-object create. For a
     * member create (or any other top-type) it returns an empty holder; the CommonModule /
     * XDTOPackage modifiers in {@code params} are simply ignored.
     *
     * @param target the resolved create target
     * @param params the tool parameters
     * @return the resolved holder (never null)
     * @throws IllegalArgumentException with a clear English message if a CommonModule
     *             kind/modifier combination is unknown or has no validator-accepted flag set
     */
    static TypeSpecific resolve(CreateTarget target, Map<String, String> params)
    {
        if (target == null || !target.topLevel)
        {
            return new TypeSpecific(null, null);
        }
        if (TYPE_COMMON_MODULE.equals(target.topLevelType))
        {
            return new TypeSpecific(CommonModuleFlags.resolve(params), null);
        }
        if (TYPE_XDTO_PACKAGE.equals(target.topLevelType))
        {
            String requested = JsonUtils.extractStringArgument(params, KEY_TARGET_NAMESPACE);
            String ns = (requested != null && !requested.trim().isEmpty())
                ? requested.trim()
                : "http://example.org/" + target.childName; //$NON-NLS-1$
            return new TypeSpecific(null, ns);
        }
        return new TypeSpecific(null, null);
    }
}
