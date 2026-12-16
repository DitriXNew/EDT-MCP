/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.MetadataTypeBuilder.ProducedTypeKind;
import static com.ditrix.edt.mcp.server.utils.MetadataTypeBuilder.Result;
import static com.ditrix.edt.mcp.server.utils.MetadataTypeBuilder.TypeTarget;
import static com.ditrix.edt.mcp.server.utils.MetadataTypeBuilder.Result.error;
import static com.ditrix.edt.mcp.server.utils.MetadataTypeBuilder.Result.platformError;
import static com.ditrix.edt.mcp.server.utils.MetadataTypeCatalogue.ProducedTypeSuffix;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.mcore.Type;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.util.MdClassUtil;
import com._1c.g5.v8.dt.metadata.mdtype.MdType;
import com._1c.g5.v8.dt.metadata.mdtype.MdTypes;
import com.google.gson.JsonObject;

/** Adds a concrete runtime type produced by a metadata object. */
final class MetadataTypeProduced
{
    private static final String TYPE_KIND = "Type kind '"; //$NON-NLS-1$
    private static final String OBJECT = "Object '"; //$NON-NLS-1$

    private MetadataTypeProduced()
    {
    }

    /** Adds one concrete model-owned produced Type to the non-containment type list. */
    static Result addConcreteProducedType(TypeDescription td, JsonObject item, String kind,
        ProducedTypeKind producedKind, MetadataScope scope, boolean isExtensionProject,
        TypeTarget typeTarget)
    {
        if (typeTarget != TypeTarget.EVENT_SOURCE && !MetadataTypeRules.buildsFormVocabulary(typeTarget))
        {
            return error(MetadataTypeRules.producedTypeRefusal(kind));
        }
        if (producedKind.isNested())
        {
            return nestedRefusal(kind, producedKind, typeTarget);
        }
        String rawRef = MetadataTypeJson.jsonString(item.get("ref")); //$NON-NLS-1$
        if (rawRef == null || rawRef.trim().isEmpty())
        {
            return error(TYPE_KIND + kind + "' requires a non-empty 'ref'. Pass the object's bare " //$NON-NLS-1$
                + "Name or a qualified metadata FQN such as '" + producedKind.englishMetadataType //$NON-NLS-1$
                + ".Name'."); //$NON-NLS-1$
        }
        String ref = rawRef.trim();

        Result mismatch = qualifiedRefError(kind, producedKind, ref);
        if (mismatch != null) { return mismatch; }

        MdObject target = resolveProducedTypeTarget(scope, producedKind, ref);
        if (target == null)
        {
            return error("Cannot resolve the reference target for kind '" + kind + "' ref '" //$NON-NLS-1$ //$NON-NLS-2$
                + ref + "'. Use {kind:'" + producedKind.englishMetadataType //$NON-NLS-1$ //$NON-NLS-2$
                + producedKind.producedSuffix + "', ref:'Name'} or pass ref:'" //$NON-NLS-1$
                + producedKind.englishMetadataType + ".Name', and check the object exists." //$NON-NLS-1$
                + MetadataTypeRules.extensionAdoptHint(isExtensionProject));
        }

        return readModelType(td, producedKind, target, kind);
    }

    private static Result nestedRefusal(String kind, ProducedTypeKind producedKind, TypeTarget typeTarget)
    {
        // The advice must name the CANONICAL produced type, not replay the caller's spelling:
        // the nested split accepts a plural segment (RecalculationsRecordSet) that the platform
        // type index does not publish, so echoing it hands back a retry that cannot resolve.
        String canonical = producedKind.hasKnownMetadataType()
            ? producedKind.canonicalKind() : kind;
        // A defined type gets no retry (issue #727): EDT's DefinedType category takes a one-segment
        // name only from a fixed list of platform values (and the SettingsStorageManager type set),
        // so the abstract form would be refused in turn.
        String retry = typeTarget == TypeTarget.DEFINED_TYPE
            ? " A defined type does not take its abstract form either: EDT's DefinedType type editor " //$NON-NLS-1$
                + "does not offer it. Remove it from the defined type's type list." //$NON-NLS-1$
            : " Pass {kind:'" + canonical + "'} without ref to use its abstract form."; //$NON-NLS-1$ //$NON-NLS-2$
        if ("Recalculation".equals(producedKind.englishMetadataType)) //$NON-NLS-1$
        {
            return error(TYPE_KIND + kind + "' is a produced type of a NESTED object (" //$NON-NLS-1$
                + producedKind.englishMetadataType + " lives inside its owning register" //$NON-NLS-1$
                + "), which cannot be addressed by ref." + retry); //$NON-NLS-1$
        }
        return error(TYPE_KIND + kind + "' is a produced type of a NESTED object; a nested " //$NON-NLS-1$
            + "object is addressed through its owner, not by ref." + retry); //$NON-NLS-1$
    }

    private static Result qualifiedRefError(String kind, ProducedTypeKind producedKind, String ref)
    {
        int dot = ref.indexOf('.');
        if (dot > 0)
        {
            String refToken = ref.substring(0, dot);
            String refEnglishType = MetadataTypeUtils.toEnglishSingular(refToken);
            if (refEnglishType != null
                && !producedKind.englishMetadataType.equalsIgnoreCase(refEnglishType))
            {
                return error(TYPE_KIND + kind + "' selects metadata type '" //$NON-NLS-1$
                    + producedKind.englishMetadataType + "', but qualified ref '" + ref //$NON-NLS-1$ //$NON-NLS-2$
                    + "' selects metadata type '" + refEnglishType + "'. Make the kind and ref type " //$NON-NLS-1$ //$NON-NLS-2$
                    + "tokens match, or pass the bare object Name as ref."); //$NON-NLS-1$
            }
        }
        return null;
    }

    private static Result appendModelType(TypeDescription td, ProducedTypeKind producedKind,
        MdTypes producedTypes, EStructuralFeature feature, String objectFqn)
    {
        RuntimeException readFailure = null;
        MdType mdType;
        Type modelType;
        try
        {
            Object value = producedTypes.eGet(feature);
            mdType = value instanceof MdType ? (MdType)value : null;
            modelType = mdType != null ? mdType.getType() : null;
        }
        catch (RuntimeException e)
        {
            modelType = null;
            readFailure = e;
        }
        if (modelType == null)
        {
            return platformError(OBJECT + objectFqn + "' offers produced type '" //$NON-NLS-1$
                + producedKind.englishMetadataType + producedKind.producedSuffix + "', but its " //$NON-NLS-1$
                + "producedTypes/" + producedKind.featureName + MetadataTypePlatform.PRODUCED_TYPE_CHAIN_UNAVAILABLE + " " //$NON-NLS-1$ //$NON-NLS-2$
                + "Wait for project indexing to finish, run revalidate_objects for the object if " //$NON-NLS-1$
                + "needed, and retry. Available produced types: " //$NON-NLS-1$
                + availableProducedTypeKinds(producedTypes, producedKind.englishMetadataType) + ".", //$NON-NLS-1$
                readFailure);
        }

        // TypeDescription.types is NON-containment: share the model-owned Type, do not copy it.
        td.getTypes().add(modelType);
        return null;
    }

    private static Result readModelType(TypeDescription td, ProducedTypeKind producedKind,
        MdObject target, String kind)
    {
        MdTypes producedTypes;
        RuntimeException readFailure = null;
        try
        {
            producedTypes = MdClassUtil.getProducedTypes(target);
        }
        catch (RuntimeException e)
        {
            producedTypes = null;
            readFailure = e;
        }
        String objectFqn = producedKind.englishMetadataType + "." + target.getName(); //$NON-NLS-1$
        if (producedTypes == null || producedTypes.eClass() == null)
        {
            return platformError(OBJECT + objectFqn + "' " + MetadataTypePlatform.PRODUCED_TYPES_UNAVAILABLE //$NON-NLS-1$
                + " Wait for project indexing to finish, run revalidate_objects for the object " //$NON-NLS-1$
                + "if needed, and retry.", readFailure); //$NON-NLS-1$
        }

        EStructuralFeature feature =
            producedTypes.eClass().getEStructuralFeature(producedKind.featureName);
        if (feature == null)
        {
            return error(unsupportedProducedType(objectFqn, kind, producedKind, producedTypes));
        }

        return appendModelType(td, producedKind, producedTypes, feature, objectFqn);
    }

    private static MdObject resolveProducedTypeTarget(MetadataScope scope,
        ProducedTypeKind producedKind, String ref)
    {
        // An external-objects form can name both its project's own objects and objects from the
        // linked configuration. Consult the scope first: if both roots ever expose the same
        // type+Name, the object owned by this project wins. Only an external scope gets the linked-
        // configuration fallback; an ordinary scope already delegates to its Configuration, so its
        // single-root result (including a miss) remains exactly unchanged.
        if (ref.indexOf('.') < 0)
        {
            MdObject target = scope.findObject(producedKind.englishMetadataType, ref);
            if (target != null || !scope.isExternalObjects())
            {
                return target;
            }
            return MetadataTypeUtils.findObject(scope.configuration(),
                producedKind.englishMetadataType, ref);
        }
        MetadataNodeResolver.MetadataNode node = MetadataNodeResolver.resolveExisting(scope, ref);
        if ((node == null || !node.topLevel) && scope.isExternalObjects())
        {
            node = MetadataNodeResolver.resolveExisting(scope.configuration(), ref);
        }
        return node != null && node.topLevel ? node.object : null;
    }

    private static String unsupportedProducedType(String objectFqn, String kind,
        ProducedTypeKind producedKind, MdTypes producedTypes)
    {
        return OBJECT + objectFqn + "' does not offer produced type '" //$NON-NLS-1$
            + producedKind.producedSuffix + "' requested by kind '" + kind + "'. It offers: " //$NON-NLS-1$ //$NON-NLS-2$
            + availableProducedTypeKinds(producedTypes, producedKind.englishMetadataType)
            + ". Use one of those kinds, or choose an object whose produced types include '" //$NON-NLS-1$
            + producedKind.producedSuffix + "'."; //$NON-NLS-1$
    }

    private static String availableProducedTypeKinds(MdTypes producedTypes, String englishMetadataType)
    {
        List<String> available = new ArrayList<>();
        if (producedTypes != null && producedTypes.eClass() != null)
        {
            for (ProducedTypeSuffix suffix : MetadataTypeCatalogue.PRODUCED_TYPE_SUFFIXES)
            {
                if (producedTypes.eClass().getEStructuralFeature(suffix.featureName) != null)
                {
                    available.add(englishMetadataType + suffix.english);
                }
            }
        }
        return available.isEmpty()
            ? "none from the Object / Manager / Record / RecordSet / RecordManager / ValueManager / " //$NON-NLS-1$
                + "RecordKey / List / Selection / Ref family" : String.join(", ", available); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
