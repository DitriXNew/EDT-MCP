/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.List;

import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com.ditrix.edt.mcp.server.utils.MetadataSetReferences.Member;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;

final class MetadataSetStrings
{
    private MetadataSetStrings() { }

    static void checkStrings(Member member, String key, EObject original, EObject copy, PrefixRename rename)
    {
        for (EAttribute attribute : copy.eClass().getEAllAttributes())
        {
            if (!renamed(original, attribute))
            {
                continue;
            }
            Object before = original.eGet(attribute);
            Object after = copy.eGet(attribute);
            if (before instanceof String text)
            {
                requireSwapped(member, key, attribute,
                    attribute == MdClassPackage.Literals.MD_OBJECT__NAME ? rename.name(text) : rename.text(text), after);
            }
            else if (before instanceof List<?> values && values.stream().allMatch(String.class::isInstance))
            {
                // AbstractDataPath identities are composed from a many-valued string feature (segments).
                requireSwapped(member, key, attribute, values.stream().map(value -> rename.text((String)value)).toList(),
                    after);
            }
        }
    }

    private static void requireSwapped(Member member, String key, EAttribute attribute, Object expected, Object after)
    {
        if (!expected.equals(after))
        {
            throw new IllegalStateException("Clone of " + member.sourceTop() + " has '" + after + "' in '"
                + attribute.getName() + "' at '" + key + "' where the prefix swap gives '" + expected
                + "'. Inspect the clone before retrying.");
        }
    }

    private static boolean renamed(EObject original, EAttribute attribute)
    {
        return !attribute.isDerived() && !attribute.isTransient()
            && (attribute == MdClassPackage.Literals.MD_OBJECT__NAME || NativeMetadataClone.renamesStrings(attribute))
            && original.eClass().getEAllAttributes().contains(attribute);
    }
}
