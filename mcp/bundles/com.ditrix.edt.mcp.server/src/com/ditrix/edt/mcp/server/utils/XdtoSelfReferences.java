/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.XdtoMembers.findObjectTypeExact;
import static com.ditrix.edt.mcp.server.utils.XdtoMembers.findPropertyExact;
import static com.ditrix.edt.mcp.server.utils.XdtoMembers.findValueTypeExact;

import com._1c.g5.v8.dt.mcore.QName;
import com._1c.g5.v8.dt.xdto.model.Enumeration;
import com._1c.g5.v8.dt.xdto.model.ObjectType;
import com._1c.g5.v8.dt.xdto.model.Package;
import com._1c.g5.v8.dt.xdto.model.Property;
import com._1c.g5.v8.dt.xdto.model.Type;
import com._1c.g5.v8.dt.xdto.model.ValueType;

import org.eclipse.emf.common.util.EList;

final class XdtoSelfReferences
{
    private XdtoSelfReferences() { }

    static boolean rewriteStaleSelfReferences(Package content, String staleNs, String ownNs)
    {
        if (content == null || staleNs == null || ownNs == null || staleNs.equals(ownNs))
        {
            return false;
        }
        boolean changed = selfRewriteProperties(content.getProperties(), content, staleNs, ownNs);
        for (ObjectType type : content.getObjects())
        {
            changed |= selfRewriteTypeTree(type, content, staleNs, ownNs);
        }
        for (ValueType type : content.getTypes())
        {
            changed |= selfRewriteTypeTree(type, content, staleNs, ownNs);
        }
        return changed;
    }

    /** Recursive self-pass mirror of the namespace cascade: every TYPE-space QName (baseType,
     * itemType, union members, enumeration types) at any nesting depth is disambiguated against the
     * content's local types; nested anonymous {@code typeDefs} are walked too. */
    private static boolean selfRewriteTypeTree(Type type, Package content, String staleNs, String ownNs)
    {
        boolean changed = retargetSelfTypeQName(type.getBaseType(), content, staleNs, ownNs);
        if (type instanceof ObjectType)
        {
            changed |= selfRewriteProperties(((ObjectType)type).getProperties(), content, staleNs, ownNs);
        }
        if (type instanceof ValueType)
        {
            ValueType valueType = (ValueType)type;
            changed |= retargetSelfTypeQName(valueType.getItemType(), content, staleNs, ownNs);
            for (QName member : valueType.getMemeberTypes())
            {
                changed |= retargetSelfTypeQName(member, content, staleNs, ownNs);
            }
            for (Enumeration enumeration : valueType.getEnumerations())
            {
                changed |= retargetSelfTypeQName(enumeration.getType(), content, staleNs, ownNs);
            }
            for (Type nested : valueType.getTypeDefs())
            {
                changed |= selfRewriteTypeTree(nested, content, staleNs, ownNs);
            }
        }
        return changed;
    }

    /** Self-pass property walk: type QNames against the TYPE space, ref QNames against PACKAGE-GLOBAL
     * properties, plus each property's anonymous nested {@code typeDefs} tree. */
    private static boolean selfRewriteProperties(EList<Property> properties, Package content,
        String staleNs, String ownNs)
    {
        boolean changed = false;
        for (Property property : properties)
        {
            changed |= retargetSelfTypeQName(property.getType(), content, staleNs, ownNs);
            changed |= retargetSelfRefQName(property.getRef(), content, staleNs, ownNs);
            if (property.getTypeDefs() != null)
            {
                changed |= selfRewriteTypeTree(property.getTypeDefs(), content, staleNs, ownNs);
            }
        }
        return changed;
    }

    /** Self-retarget for a TYPE-space QName: the local name must match a local ObjectType/ValueType. */
    private static boolean retargetSelfTypeQName(QName qname, Package content, String staleNs, String ownNs)
    {
        if (qname == null || !staleNs.equals(qname.getNsUri()))
        {
            return false;
        }
        String local = qname.getName();
        if (findObjectTypeExact(content, local) == null && findValueTypeExact(content, local) == null)
        {
            return false;
        }
        qname.setNsUri(ownNs);
        return true;
    }

    /** Self-retarget for a REF QName: refs target PACKAGE-GLOBAL properties, not types. */
    private static boolean retargetSelfRefQName(QName qname, Package content, String staleNs, String ownNs)
    {
        if (qname == null || !staleNs.equals(qname.getNsUri()))
        {
            return false;
        }
        if (findPropertyExact(content.getProperties(), qname.getName()) == null)
        {
            return false;
        }
        qname.setNsUri(ownNs);
        return true;
    }
}
