/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.doc;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.resource.IEObjectDescription;

import com._1c.g5.v8.dt.mcore.ContextDef;
import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.mcore.Property;
import com._1c.g5.v8.dt.mcore.Type;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com._1c.g5.v8.dt.platform.version.Version;

/** Resolves enumeration access properties in the declaring type resource set. */
final class PlatformEnumLookup
{
    private PlatformEnumLookup()
    {
    }

    /**
     * The values of a system enumeration: the properties of the companion type reached through the
     * global-context property named after the enumeration. Returns an empty list when the model does
     * not expose it (never {@code null}) - the caller then omits the section. Issue #299.
     */
    static List<Property> findSysEnumValues(Type type, Version version)
    {
        String enName = type.getName();
        String ruName = type.getNameRu();
        if (enName == null && ruName == null)
        {
            return List.of();
        }
        IEObjectProvider propertyProvider =
            IEObjectProvider.Registry.INSTANCE.get(McorePackage.Literals.PROPERTY, version);
        if (propertyProvider == null)
        {
            return List.of();
        }
        Iterable<IEObjectDescription> descriptions = propertyProvider.getEObjectDescriptions(null);
        if (descriptions == null)
        {
            return List.of();
        }
        // The provider hands out PROXIES. Resolve them in the resource set the ALREADY-RESOLVED type
        // lives in: that one holds the platform resources of THIS type's version, whereas a fresh,
        // empty one resolves nothing. This is the whole reason the values looked absent.
        //
        // Deliberately no fallback to "any project's resource set": in a workspace holding projects
        // on DIFFERENT platform versions that would resolve this version's proxies against another
        // version's resources - wrong values are worse than none, so a type with no resource set
        // simply reports no values.
        ResourceSet resourceSet = type.eResource() != null ? type.eResource().getResourceSet() : null;
        if (resourceSet == null)
        {
            return List.of();
        }
        return findValues(descriptions, resourceSet, enName, ruName);
    }

    private static List<Property> findValues(Iterable<IEObjectDescription> descriptions,
        ResourceSet resourceSet, String enName, String ruName)
    {
        for (IEObjectDescription desc : descriptions)
        {
            String lastSegment = desc.getName().getLastSegment();
            if (lastSegment == null
                || !lastSegment.equalsIgnoreCase(enName) && !lastSegment.equalsIgnoreCase(ruName))
            {
                continue;
            }
            List<Property> values = valuesOfEnumAccessProperty(desc, resourceSet);
            if (!values.isEmpty())
            {
                return values;
            }
        }
        return List.of();
    }

    /**
     * Resolves a global-context property description to the properties of the type it is typed at -
     * for an enumeration-access property those ARE the enumeration's values. Empty when the
     * description does not resolve or carries no such type.
     */
    private static List<Property> valuesOfEnumAccessProperty(IEObjectDescription desc, ResourceSet resourceSet)
    {
        EObject resolved = desc.getEObjectOrProxy();
        if (resolved != null && resolved.eIsProxy() && resourceSet != null)
        {
            resolved = EcoreUtil.resolve(resolved, resourceSet);
        }
        if (!(resolved instanceof Property) || resolved.eIsProxy())
        {
            return List.of();
        }
        return enumProperties((Property)resolved);
    }

    private static List<Property> enumProperties(Property property)
    {
        for (TypeItem typeItem : property.getTypes())
        {
            if (!(typeItem instanceof Type))
            {
                continue;
            }
            ContextDef holder = ((Type)typeItem).getContextDef();
            if (holder == null)
            {
                continue;
            }
            EList<Property> properties = holder.allProperties();
            if (properties != null && !properties.isEmpty())
            {
                return new ArrayList<>(properties);
            }
        }
        return List.of();
    }
}
