/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.MetadataTypeBuilder.Result;
import static com.ditrix.edt.mcp.server.utils.MetadataTypeBuilder.Result.platformError;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.util.MdClassUtil;
import com._1c.g5.v8.dt.metadata.mdtype.MdTypes;

/** Resolves object references and container type sets in the supplied scope. */
final class MetadataTypeReference
{
    private MetadataTypeReference()
    {
    }

    /** Adds a DefinedType's or characteristic chart's model-owned TypeSet without expanding it. */
    static Result addContainerTypeSet(TypeDescription td, MdObject owner, String requested,
        String typeKind)
    {
        TypeItem typeSet = null;
        try
        {
            MdTypes producedTypes = MdClassUtil.getProducedTypes(owner);
            EObject containerType = featureValue(producedTypes, "containerType", EObject.class); //$NON-NLS-1$
            typeSet = featureValue(containerType, "typeSet", TypeItem.class); //$NON-NLS-1$
        }
        catch (RuntimeException e)
        {
            return platformError(unavailableContainerTypeChain(requested, typeKind), e);
        }
        if (typeSet == null)
        {
            return platformError(unavailableContainerTypeChain(requested, typeKind));
        }
        // TypeDescription.types is NON-containment: share the model-owned TypeSet, do not copy it.
        td.getTypes().add(typeSet);
        return null;
    }

    private static String unavailableContainerTypeChain(String requested, String typeKind)
    {
        return typeKind + " '" + requested + "' resolved, but " + MetadataTypePlatform.CONTAINER_TYPE_CHAIN_UNAVAILABLE + " " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "Wait for project indexing to finish, run revalidate_objects for the " + typeKind + " if " //$NON-NLS-1$ //$NON-NLS-2$
            + "needed, and retry."; //$NON-NLS-1$
    }

    /** Reads one named EMF feature without depending on a per-kind generated holder interface. */
    static <T> T featureValue(EObject owner, String featureName, Class<T> valueClass)
    {
        if (owner == null || owner.eClass() == null)
        {
            return null;
        }
        EStructuralFeature feature = owner.eClass().getEStructuralFeature(featureName);
        if (feature == null)
        {
            return null;
        }
        Object value = owner.eGet(feature);
        return valueClass.isInstance(value) ? valueClass.cast(value) : null;
    }

    static boolean isDefinedType(MdObject object)
    {
        return object != null && object.eClass() != null
            && MdClassPackage.Literals.DEFINED_TYPE.isSuperTypeOf(object.eClass());
    }

    static MdObject resolveRefTarget(Configuration config, String kind, String ref)
    {
        if (ref == null || ref.isEmpty())
        {
            return null;
        }
        if (MetadataTypeNames.isDefinedTypeKind(kind))
        {
            return MetadataTypeUtils.findObject(config, kind, ref);
        }
        if (kind.equalsIgnoreCase("Ref")) //$NON-NLS-1$
        {
            // ref is a full FQN ('Type.Name'), or the reference TYPE name the platform stores and every
            // read prints ('CatalogRef.Name', issue #920); resolve it bilingually.
            String address = MetadataTypeGenericRef.objectAddressOfRefTypeName(ref);
            MetadataNodeResolver.MetadataNode node =
                MetadataNodeResolver.resolveExisting(config, address != null ? address : ref);
            return node != null ? node.object : null;
        }
        // kind is '<Type>Ref' (either language); the leading token is the type, ref is the object Name.
        String trimmed = kind.trim();
        String type = trimmed.substring(0, trimmed.length() - MetadataTypeCatalogue.matchingSuffixLength(trimmed, MetadataTypeCatalogue.refTypeSuffix()));
        return MetadataTypeUtils.findObject(config, type, ref);
    }
}
