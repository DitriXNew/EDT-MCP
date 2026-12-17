/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.Map;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;

/** EDT collection identities, shared by address rebuilding and preview uniqueness checks. */
final class MetadataCloneIdentity
{
    private MetadataCloneIdentity()
    {
    }

    /** Mirrors EDT ContainmentUtil without importing its internal OSGi package. */
    static EStructuralFeature feature(EReference reference)
    {
        var annotation = reference.getEAnnotation("http://www.1c.ru/v8/bm/CollectionItemId");
        String feature = annotation == null ? null : annotation.getDetails().get("feature");
        EClass type = reference.getEReferenceType();
        if (feature == null)
        {
            feature = type.getInstanceClass() == Map.Entry.class ? "key" : "name";
        }
        return type.getEStructuralFeature(feature);
    }

    static String renamed(EStructuralFeature identity, String value, PrefixRename rename)
    {
        if (identity == McorePackage.Literals.FIELD__FIELD_ID)
        {
            int colon = value.indexOf(':');
            return value.substring(0, colon + 1) + rename.name(value.substring(colon + 1));
        }
        if (identity instanceof EReference reference
            && com._1c.g5.v8.dt.form.model.FormPackage.Literals.ABSTRACT_DATA_PATH
                .isSuperTypeOf(reference.getEReferenceType()))
        {
            // tablePath is an AbstractDataPath: EDT keys by its toString(), composed from copied name segments.
            return rename.text(value);
        }
        if (!(identity instanceof EAttribute attribute))
        {
            throw new IllegalStateException("Unsupported clone collection identity '" + identity.getName()
                + "'. Inspect the source before retrying.");
        }
        if (identity == MdClassPackage.Literals.MD_OBJECT__NAME)
        {
            return rename.name(value);
        }
        return NativeMetadataClone.renamesStrings(attribute) ? rename.text(value) : value;
    }
}
