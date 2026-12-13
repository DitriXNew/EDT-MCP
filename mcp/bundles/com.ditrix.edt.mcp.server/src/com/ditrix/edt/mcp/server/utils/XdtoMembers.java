/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import com._1c.g5.v8.dt.xdto.model.ObjectType;
import com._1c.g5.v8.dt.xdto.model.Package;
import com._1c.g5.v8.dt.xdto.model.Property;
import com._1c.g5.v8.dt.xdto.model.Type;
import com._1c.g5.v8.dt.xdto.model.ValueType;
import com._1c.g5.v8.dt.xdto.model.XdtoFactory;

import org.eclipse.emf.common.util.EList;

public final class XdtoMembers
{
    private XdtoMembers() { }

    /**
     * Finds an ObjectType by EXACT (case-SENSITIVE) name, or {@code null} when {@code pkg} is
     * {@code null} or has none by that name. Unlike a 1C mdclass member name (matched
     * case-insensitively elsewhere in this codebase, e.g. {@link MetadataNodeResolver}), an XDTO/XML
     * QName local name is case-SENSITIVE: {@code "Order"} and {@code "order"} are different names, so a
     * case-insensitive match would wrongly collide two distinct members or make a case-distinct member
     * uncreatable.
     *
     * <p>On an EXACT miss, retries once with {@code name} run through {@link MdNameNormalizer#normalizeYo}
     * (issue #183 P2): {@code create_metadata} normalizes 'yo'->'ye' in a member's own NAME segment by
     * default (the FQN LEAF only - {@code CreateMetadataTool#normalizeLeafName}), so an ObjectType created
     * from an FQN spelled with the original 'yo' is stored under its 'ye'-normalized name. A LATER
     * member-FQN request (modify/delete, or a create addressing this ObjectType as the OWNER segment of a
     * nested Property FQN - never the leaf, so never normalized on the way in) that still spells the name
     * with 'yo' would otherwise miss it entirely and report "not found" for a member that in fact exists.
     * The retry is a no-op (and therefore free) whenever {@code name} carries no 'yo' at all.</p>
     */
    public static ObjectType findObjectType(Package pkg, String name)
    {
        if (pkg == null || name == null)
        {
            return null;
        }
        ObjectType exact = findObjectTypeExact(pkg, name);
        if (exact != null)
        {
            return exact;
        }
        String normalized = MdNameNormalizer.normalizeYo(name);
        return name.equals(normalized) ? null : findObjectTypeExact(pkg, normalized);
    }

    /**
     * EXACT-name ObjectType lookup, NO yo fallback: used by create-time duplicate checks, where the
     * yo-tolerant {@link #findObjectType} would wrongly flag a distinct name differing only by yo as
     * a duplicate (XDTO local names are character-sensitive).
     */
    public static ObjectType findObjectTypeExact(Package pkg, String name)
    {
        if (pkg == null || name == null)
        {
            return null;
        }
        for (ObjectType type : pkg.getObjects())
        {
            if (name.equals(type.getName()))
            {
                return type;
            }
        }
        return null;
    }

    /** EXACT-name local ValueType lookup, NO yo fallback (see {@link #findObjectTypeExact}). */
    public static ValueType findValueTypeExact(Package pkg, String name)
    {
        if (pkg == null || name == null)
        {
            return null;
        }
        for (ValueType valueType : pkg.getTypes())
        {
            if (name.equals(valueType.getName()))
            {
                return valueType;
            }
        }
        return null;
    }

    /** EXACT-name Property lookup, NO yo fallback (see {@link #findObjectTypeExact}). */
    public static Property findPropertyExact(EList<Property> owner, String name)
    {
        if (owner == null || name == null)
        {
            return null;
        }
        for (Property property : owner)
        {
            if (name.equals(property.getName()))
            {
                return property;
            }
        }
        return null;
    }

    /**
     * Finds a LOCAL type (an {@link ObjectType} from {@code Package.getObjects()} OR a
     * {@link ValueType} from {@code Package.getTypes()}) by name, with the same yo fallback
     * {@link #findObjectType} applies. XDTO property QNames may legitimately target a local
     * value type (e.g. an imported package's enumerations), not only object types.
     *
     * @return the matching type, or {@code null}
     */
    public static Type findLocalType(Package pkg, String name)
    {
        if (pkg == null || name == null)
        {
            return null;
        }
        // ALL exact passes precede ANY yo fallback: an ObjectType yo-match must not shadow a
        // ValueType stored under the exact requested spelling (and vice versa).
        Type exact = findObjectTypeExact(pkg, name);
        if (exact == null)
        {
            exact = findValueTypeExact(pkg, name);
        }
        if (exact != null)
        {
            return exact;
        }
        String normalized = MdNameNormalizer.normalizeYo(name);
        if (name.equals(normalized))
        {
            return null;
        }
        ObjectType object = findObjectTypeExact(pkg, normalized);
        return object != null ? object : findValueTypeExact(pkg, normalized);
    }

    /**
     * Finds a Property by EXACT (case-SENSITIVE) name in an owner list (either
     * {@code Package.getProperties()} - package-global - or {@code ObjectType.getProperties()} - object
     * members), or {@code null} when not found. Case-sensitive for the same reason as
     * {@link #findObjectType} (an XDTO/XML QName local name is case-sensitive).
     *
     * <p>On an EXACT miss, retries once with the yo-normalized {@code name} - see
     * {@link #findObjectType}'s javadoc for the full rationale (the SAME create-time normalization /
     * later-lookup mismatch applies to a Property's own name).</p>
     */
    public static Property findProperty(EList<Property> owner, String name)
    {
        if (owner == null || name == null)
        {
            return null;
        }
        Property exact = findPropertyExact(owner, name);
        if (exact != null)
        {
            return exact;
        }
        String normalized = MdNameNormalizer.normalizeYo(name);
        return name.equals(normalized) ? null : findPropertyExact(owner, normalized);
    }


    /** Creates and appends a new (unchecked - the caller must have already rejected a duplicate) ObjectType. */
    public static ObjectType createObjectType(Package pkg, String name)
    {
        ObjectType type = XdtoFactory.eINSTANCE.createObjectType();
        type.setName(name);
        pkg.getObjects().add(type);
        return type;
    }

    /** Creates and appends a new (unchecked - the caller must have already rejected a duplicate) Property. */
    public static Property createProperty(EList<Property> owner, String name)
    {
        Property property = XdtoFactory.eINSTANCE.createProperty();
        property.setName(name);
        owner.add(property);
        return property;
    }

    /** Removes an ObjectType from its package (its own properties are containment - removed with it). */
    public static void removeObjectType(Package pkg, ObjectType type)
    {
        pkg.getObjects().remove(type);
    }

    /** Removes a Property from its owner list (package-global or nested in an ObjectType). */
    public static void removeProperty(EList<Property> owner, Property property)
    {
        owner.remove(property);
    }
}
