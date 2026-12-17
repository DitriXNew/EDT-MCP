/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.HashSet;
import java.util.Set;

import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.mcore.TypeSet;
import com._1c.g5.v8.dt.mcore.util.McoreUtil;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.BaseRead;

/** Identifies types and type sets consistently in extension and base snapshots. */
final class AdoptedTypes
{
    private AdoptedTypes()
    {
    }

    static Set<String> typeKeys(BaseRead read)
    {
        Set<String> keys = new HashSet<>();
        for (int i = 0; i < read.typeNames.size(); i++)
        {
            keys.add(typeKey(read.typeNames.get(i), read.typeSets.get(i)));
        }
        return keys;
    }

    static String typeKey(String name, boolean typeSet)
    {
        return name + (typeSet ? "|set" : "|type");
    }

    static String typeKey(TypeItem item)
    {
        String name = typeName(item);
        return name == null ? null : typeKey(name, item instanceof TypeSet);
    }

    static boolean isCompositeReference(BaseRead type)
    {
        // A qualified name holds a dot, and not as its first character.
        return type.typeNames.size() > 1
            && type.typeNames.stream().anyMatch(name -> name.contains(".") && !name.startsWith(".")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The English type name of an item, as EDT names it in the file, or {@code null} when it cannot be read. */
    static String typeName(TypeItem item)
    {
        if (item == null)
        {
            return null;
        }
        try
        {
            String name = McoreUtil.getTypeName(item);
            return name == null || name.isEmpty() ? null : name;
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    static TypeItem typeSnapshot(TypeItem item)
    {
        return com.ditrix.edt.mcp.server.host.HostKind.current() == com.ditrix.edt.mcp.server.host.HostKind.HEADLESS
            ? MetadataTypeSnapshot.snapshotTypeReference(item) : item;
    }

    static TypeItem currentType(TypeItem item, com._1c.g5.v8.bm.core.IBmTransaction tx)
    {
        return tx != null && com.ditrix.edt.mcp.server.host.HostKind.current() == com.ditrix.edt.mcp.server.host.HostKind.HEADLESS
            ? MetadataTypeSnapshot.typeInTransaction(item, tx) : item;
    }
}
