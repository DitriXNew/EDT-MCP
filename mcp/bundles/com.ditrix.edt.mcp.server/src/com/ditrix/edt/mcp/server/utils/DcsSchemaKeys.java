/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.*;

import java.util.List;

/** Reconciles natural keys in addressed schema payloads with their pointers. */
final class DcsSchemaKeys
{
    private DcsSchemaKeys() {}

    static KeyResult naturalKey(Request request, String collection, String member)
    {
        List<String> segments = request.address.segments();
        if (segments.isEmpty())
        {
            return key(request, member, null);
        }
        if (segments.size() == 1 && collection.equals(segments.get(0)))
        {
            return key(request, member, null);
        }
        if (segments.size() == 2 && collection.equals(segments.get(0)))
        {
            return key(request, member, segments.get(1));
        }
        return KeyResult.failure("type='" + request.type + "' needs the bare root, '#/" //$NON-NLS-1$ //$NON-NLS-2$
            + collection + "', or '#/" + collection + "/<naturalKey>'; got '" //$NON-NLS-1$ //$NON-NLS-2$
            + request.address + "'. Copy a matching address from dcs action='get'."); //$NON-NLS-1$
    }

    static KeyResult key(Request request, String member, String pointerKey)
    {
        String bodyKey = DcsSchemaJson.stringMember(request.body, member);
        if (pointerKey != null && bodyKey != null && !pointerKey.equals(bodyKey))
        {
            if (ACTION_UPDATE.equals(request.action) && bodyKey.equals(request.renamedTo))
            {
                return KeyResult.success(bodyKey);
            }
            return KeyResult.failure("Body natural key '" + bodyKey + "' does not match address key '" //$NON-NLS-1$ //$NON-NLS-2$
                + pointerKey + "' at '" + request.address + "'. Make '" + member //$NON-NLS-1$ //$NON-NLS-2$
                + "' match the pointer, or omit it from the partial body."); //$NON-NLS-1$
        }
        String effective = pointerKey != null ? pointerKey : bodyKey;
        if (effective == null || effective.isEmpty())
        {
            return KeyResult.failure("Body for type='" + request.type + "' needs a non-empty '" //$NON-NLS-1$ //$NON-NLS-2$
                + member + "' natural key when the fqn does not name one. Add it and retry."); //$NON-NLS-1$
        }
        return KeyResult.success(effective);
    }
}
