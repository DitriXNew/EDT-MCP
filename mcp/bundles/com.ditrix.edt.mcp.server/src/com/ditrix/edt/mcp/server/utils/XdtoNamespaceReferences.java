/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import com._1c.g5.v8.dt.mcore.QName;
import com._1c.g5.v8.dt.xdto.model.Enumeration;
import com._1c.g5.v8.dt.xdto.model.Import;
import com._1c.g5.v8.dt.xdto.model.ObjectType;
import com._1c.g5.v8.dt.xdto.model.Package;
import com._1c.g5.v8.dt.xdto.model.Property;
import com._1c.g5.v8.dt.xdto.model.Type;
import com._1c.g5.v8.dt.xdto.model.ValueType;

import org.eclipse.emf.common.util.EList;

final class XdtoNamespaceReferences
{
    private XdtoNamespaceReferences() { }

    /** The shared walk: rewrites to {@code newNs}, or only detects when {@code newNs} is null. */
    static boolean walkNamespaceReferences(Package content, String oldNs, String newNs)
    {
        if (content == null || oldNs == null)
        {
            return false;
        }
        boolean changed = false;
        for (Import dependency : content.getDependencies())
        {
            if (oldNs.equals(dependency.getNamespace()))
            {
                if (newNs != null)
                {
                    dependency.setNamespace(newNs);
                }
                changed = true;
            }
        }
        changed |= rewritePropertyQNames(content.getProperties(), oldNs, newNs);
        for (ObjectType type : content.getObjects())
        {
            changed |= rewriteTypeTree(type, oldNs, newNs);
        }
        for (ValueType type : content.getTypes())
        {
            changed |= rewriteTypeTree(type, oldNs, newNs);
        }
        return changed;
    }

    /**
     * Recursive per-type rewrite for the broad pass: baseType, an ObjectType's properties (each of
     * which may carry an ANONYMOUS nested {@code typeDefs} type), a ValueType's itemType / union
     * member types / enumeration types and its own nested {@code typeDefs} - the model nests type
     * definitions arbitrarily deep, and a QName at any depth can carry the old namespace.
     */
    private static boolean rewriteTypeTree(Type type, String oldNs, String newNs)
    {
        boolean changed = retargetQName(type.getBaseType(), oldNs, newNs);
        if (type instanceof ObjectType)
        {
            changed |= rewritePropertyQNames(((ObjectType)type).getProperties(), oldNs, newNs);
        }
        if (type instanceof ValueType)
        {
            ValueType valueType = (ValueType)type;
            changed |= retargetQName(valueType.getItemType(), oldNs, newNs);
            for (QName member : valueType.getMemeberTypes())
            {
                changed |= retargetQName(member, oldNs, newNs);
            }
            for (Enumeration enumeration : valueType.getEnumerations())
            {
                changed |= retargetQName(enumeration.getType(), oldNs, newNs);
            }
            for (Type nested : valueType.getTypeDefs())
            {
                changed |= rewriteTypeTree(nested, oldNs, newNs);
            }
        }
        return changed;
    }

    /** Moves {@code qname} from {@code oldNs} to {@code newNs} (a null {@code newNs} only detects);
     * {@code false} when null/other ns. */
    private static boolean retargetQName(QName qname, String oldNs, String newNs)
    {
        if (qname == null || !oldNs.equals(qname.getNsUri()))
        {
            return false;
        }
        if (newNs != null)
        {
            qname.setNsUri(newNs);
        }
        return true;
    }

    /** Rewrites {@code type}/{@code ref} (and any anonymous nested {@code typeDefs} tree) on every
     * Property in {@code properties} whose QNames carry {@code oldNs}. */
    private static boolean rewritePropertyQNames(EList<Property> properties, String oldNs, String newNs)
    {
        boolean changed = false;
        for (Property property : properties)
        {
            if (property.getTypeDefs() != null)
            {
                changed |= rewriteTypeTree(property.getTypeDefs(), oldNs, newNs);
            }
            changed |= retargetQName(property.getType(), oldNs, newNs);
            changed |= retargetQName(property.getRef(), oldNs, newNs);
        }
        return changed;
    }
}
