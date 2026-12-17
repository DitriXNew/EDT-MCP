/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.XdtoValues.boolProp;
import static com.ditrix.edt.mcp.server.utils.XdtoValues.firstUnknownKey;
import static com.ditrix.edt.mcp.server.utils.XdtoValues.setOf;
import static com.ditrix.edt.mcp.server.utils.XdtoValues.toMap;
import static com.ditrix.edt.mcp.server.utils.XdtoValues.unassignableError;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com._1c.g5.v8.dt.xdto.model.ObjectType;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.XdtoValues.MapResult;
import com.ditrix.edt.mcp.server.utils.XdtoWriter.Result;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

final class XdtoObjectFlags
{
    private static final String ABSTRACT = "abstract"; //$NON-NLS-1$
    private static final String MIXED = "mixed"; //$NON-NLS-1$
    private static final String ORDERED = "ordered"; //$NON-NLS-1$
    private static final String SEQUENCED = "sequenced"; //$NON-NLS-1$

    private XdtoObjectFlags() { }

    /** ObjectType assignable property names (the boolean content-model flags). */
    private static final Set<String> OBJECT_TYPE_PROPS =
        setOf("open", ABSTRACT, MIXED, ORDERED, SEQUENCED); //$NON-NLS-1$

    static Result applyObjectTypeProperties(ObjectType type, List<JsonObject> properties)
    {
        MapResult mapResult = toMap(properties);
        if (mapResult.error != null)
        {
            return Result.failed(mapResult.error);
        }
        Map<String, JsonElement> values = mapResult.values;
        String unknown = firstUnknownKey(values.keySet(), OBJECT_TYPE_PROPS);
        if (unknown != null)
        {
            return Result.failed(unassignableError(unknown, "an XDTO ObjectType", OBJECT_TYPE_PROPS)); //$NON-NLS-1$
        }
        for (String key : values.keySet())
        {
            if (boolProp(values, key) == null)
            {
                return Result.failed(ToolResult.error("Property '" + key //$NON-NLS-1$
                    + "' on an XDTO ObjectType must be a boolean (true/false).").toJson()); //$NON-NLS-1$
            }
        }
        return applyFlags(type, values);
    }

    private static Result applyFlags(ObjectType type, Map<String, JsonElement> values)
    {
        List<String> applied = new ArrayList<>();
        Boolean open = boolProp(values, "open"); //$NON-NLS-1$
        if (open != null)
        {
            type.setOpen(open.booleanValue());
            applied.add("open"); //$NON-NLS-1$
        }
        Boolean isAbstract = boolProp(values, ABSTRACT);
        if (isAbstract != null)
        {
            type.setAbstract(isAbstract.booleanValue());
            applied.add(ABSTRACT);
        }
        Boolean mixed = boolProp(values, MIXED);
        if (mixed != null)
        {
            type.setMixed(mixed.booleanValue());
            applied.add(MIXED);
        }
        Boolean ordered = boolProp(values, ORDERED);
        if (ordered != null)
        {
            type.setOrdered(ordered.booleanValue());
            applied.add(ORDERED);
        }
        Boolean sequenced = boolProp(values, SEQUENCED);
        if (sequenced != null)
        {
            type.setSequenced(sequenced.booleanValue());
            applied.add(SEQUENCED);
        }
        return Result.ok(applied);
    }
}
