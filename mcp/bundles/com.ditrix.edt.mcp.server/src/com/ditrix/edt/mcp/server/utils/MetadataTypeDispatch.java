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
import static com.ditrix.edt.mcp.server.utils.MetadataTypePlatform.TypeProbe;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.mcore.Type;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.md.resource.MdTypeUtil;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCharacteristicTypes;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com.google.gson.JsonObject;

/** Chooses the builder for each type item in the current metadata scope. */
final class MetadataTypeDispatch
{
    private MetadataTypeDispatch()
    {
    }

    /** One destination and lookup context for all entries of a type description. */
    record TypeAppender(TypeDescription td, IEObjectProvider provider, Configuration config,
        MetadataScope scope, boolean isExtensionProject, TypeTarget typeTarget)
    {
        TypeAppender
        {
            if (scope == null)
            {
                scope = MetadataScope.ofConfiguration(config);
            }
        }

        Result append(JsonObject item, String kind)
        {
            ProducedTypeKind producedKind = typeTarget != TypeTarget.DCS_PARAMETER
                ? MetadataTypeSplit.splitProducedTypeKind(kind) : null;
            if (producedKind != null && producedKind.hasKnownMetadataType())
            {
                // An event source must be checked even for an abstract kind without a ref.
                if (typeTarget == TypeTarget.EVENT_SOURCE && !isEventSourceProducedType(producedKind))
                {
                    return error(eventSourceProducedTypeRefusal(kind));
                }
                if (item.has("ref")) //$NON-NLS-1$
                {
                    return MetadataTypeProduced.addConcreteProducedType(td, item, kind, producedKind, scope, isExtensionProject, typeTarget);
                }
            }
            return appendValue(item, kind, producedKind);
        }

        private Result appendValue(JsonObject item, String kind, ProducedTypeKind producedKind)
        {
            String characteristicName = MetadataTypeNames.inlineCharacteristicName(kind);
            if (MetadataTypeNames.isCharacteristicKind(kind) || characteristicName != null)
            {
                return appendCharacteristic(item, characteristicName);
            }
            if (MetadataTypeNames.isInlineDefinedTypeKind(kind))
            {
                MetadataNodeResolver.MetadataNode node = MetadataNodeResolver.resolveExisting(config, kind);
                if (node == null || !MetadataTypeReference.isDefinedType(node.object))
                {
                    return error(MetadataTypeRules.unresolvedDefinedType(kind, kind, isExtensionProject));
                }
                return MetadataTypeReference.addContainerTypeSet(td, node.object, kind, MetadataTypeNames.DEFINED_TYPE_KIND);
            }

            if (MetadataTypeNames.isRefKind(kind))
            {
                return appendReference(item, kind);
            }

            String primitive = MetadataTypeAliases.normalizePrimitive(kind);
            if (primitive != null)
            {
                EObject proxy = provider.createProxy(primitive);
                if (!(proxy instanceof TypeItem))
                {
                    return platformError(MetadataTypePlatform.primitiveNotCreated(primitive));
                }
                td.getTypes().add((TypeItem)proxy);
                MetadataTypeQualifiers.applyQualifiers(td, item, primitive);
                return null;
            }

            return appendPlatformType(kind, producedKind);
        }

        private Result appendCharacteristic(JsonObject item, String characteristicName)
        {
            String name = characteristicName != null ? characteristicName : MetadataTypeQualifiers.asString(item.get("ref")); //$NON-NLS-1$
            MdObject chart = MetadataTypeUtils.findObject(config, "ChartOfCharacteristicTypes", name); //$NON-NLS-1$
            String requested = MetadataTypeNames.CHARACTERISTIC_KIND + "." + name; //$NON-NLS-1$
            if (!(chart instanceof ChartOfCharacteristicTypes))
            {
                return error("Cannot resolve '" + requested + "'. Use the programmatic Name of an existing " //$NON-NLS-1$ //$NON-NLS-2$
                    + "ChartOfCharacteristicTypes, not its synonym. Use get_metadata_objects to find it, " //$NON-NLS-1$
                    + "then pass {kind:'Characteristic', ref:'Name'} or {kind:'Characteristic.Name'}." //$NON-NLS-1$
                    + MetadataTypeRules.extensionAdoptHint(isExtensionProject));
            }
            return MetadataTypeReference.addContainerTypeSet(td, chart, requested, MetadataTypeNames.CHARACTERISTIC_KIND);
        }

        private Result appendReference(JsonObject item, String kind)
        {
            if (!item.has("ref") && MetadataTypeNames.isTypedRefKind(kind)) //$NON-NLS-1$
            {
                return MetadataTypeGenericRef.addGenericReferenceType(td, kind, provider, typeTarget);
            }
            String ref = MetadataTypeQualifiers.asString(item.get("ref")); //$NON-NLS-1$
            MdObject target = MetadataTypeReference.resolveRefTarget(config, kind, ref);
            if (target == null)
            {
                if (MetadataTypeNames.isDefinedTypeKind(kind))
                {
                    return error(MetadataTypeRules.unresolvedDefinedType(kind, ref, isExtensionProject));
                }
                return error("Cannot resolve the reference target for kind '" + kind + "' ref '" //$NON-NLS-1$ //$NON-NLS-2$
                    + ref + "'. Use {kind:'Ref', ref:'Catalog.Name'} (or ref:'CatalogRef.Name') or " //$NON-NLS-1$ //$NON-NLS-2$
                    + "{kind:'CatalogRef', ref:'Name'} and check the object exists." //$NON-NLS-1$
                    + MetadataTypeGenericRef.genericReferenceHint(kind, ref) + MetadataTypeRules.extensionAdoptHint(isExtensionProject));
            }
            if (MetadataTypeReference.isDefinedType(target))
            {
                String requested = MetadataTypeNames.isDefinedTypeKind(kind) ? kind + "." + ref : ref; //$NON-NLS-1$
                return MetadataTypeReference.addContainerTypeSet(td, target, requested, MetadataTypeNames.DEFINED_TYPE_KIND);
            }
            String memberRefusal = ReferencedTopObjects.memberOperationRefusal("Metadata type assignment", ref); //$NON-NLS-1$
            if (memberRefusal != null)
            {
                return error(memberRefusal);
            }
            return appendObjectReference(target);
        }

        private Result appendObjectReference(MdObject target)
        {
            Type refType;
            try
            {
                // The generic getRefType(MdObject) dispatcher does NOT route Enum (it has a separate
                // overload) and THROWS AssertionError for kinds with no ref type (registers, reports,
                // ...). AssertionError is an Error, so it would escape the tool's catch(Exception) - // NOSONAR explanatory comment, not commented-out code
                // route Enum explicitly and convert the AssertionError into a clean error Result.
                refType = (target instanceof com._1c.g5.v8.dt.metadata.mdclass.Enum)
                    ? MdTypeUtil.getRefType((com._1c.g5.v8.dt.metadata.mdclass.Enum)target)
                    : MdTypeUtil.getRefType(target);
            }
            catch (AssertionError e)
            {
                return error("Object '" + target.getName() + "' is not a reference type. Only objects with a " //$NON-NLS-1$ //$NON-NLS-2$
                    + "Ref type (Catalog / Document / Enum / ChartOf* / ExchangePlan / BusinessProcess / " //$NON-NLS-1$
                    + "Task) can be referenced."); //$NON-NLS-1$
            }
            if (refType == null)
            {
                // The dispatcher routed a reference kind but its produced Ref type is absent: derived data.
                return platformError("Object '" + target.getName() + "' " + MetadataTypePlatform.REF_TYPE_UNAVAILABLE //$NON-NLS-1$ //$NON-NLS-2$
                    + " Wait for project indexing to finish, run revalidate_objects for the object " //$NON-NLS-1$
                    + "if needed, and retry."); //$NON-NLS-1$
            }
            td.getTypes().add(refType);
            return null;
        }

        private Result appendPlatformType(String kind, ProducedTypeKind producedKind)
        {
            String[] simpleTypeCandidates = MetadataTypeAliases.platformSimpleTypeCandidates(kind);
            if (simpleTypeCandidates.length > 0)
            {
                if (MetadataTypeAliases.isCollectionKind(kind) && !MetadataTypeRules.buildsFormVocabulary(typeTarget))
                {
                    return error(MetadataTypeRules.collectionKindRefusal(kind, typeTarget));
                }
                return MetadataTypePlatform.addSimplePlatformType(td, provider, simpleTypeCandidates);
            }

            TypeProbe probe = probeIndexedType(kind);
            if (probe.item() != null)
            {
                return appendIndexedType(probe.item(), kind, producedKind);
            }
            if (probe.crash() != null)
            {
                return platformError(MetadataTypePlatform.PLATFORM_TYPE_NOT_CREATED + " Tried: " + kind + ".", probe.crash()); //$NON-NLS-1$ //$NON-NLS-2$
            }

            if (producedKind != null && !producedKind.hasKnownMetadataType()
                && !MetadataTypeCatalogue.isCataloguedNestedProducedTypePrefix(producedKind.prefix))
            {
                return error(MetadataTypeRules.unknownProducedTypePrefix(kind, producedKind));
            }

            return error(MetadataTypeRules.unknownTypeKindRefusal(kind, typeTarget));
        }

        private TypeProbe probeIndexedType(String kind)
        {
            // Any OTHER type the platform knows for this version - ValueList, SpreadsheetDocument, Chart,
            // StandardPeriod, TypeDescription, ... (issue #369). The provider indexes every type under BOTH
            // its English and its Russian name, so the bilingual spelling resolves with no alias table here.
            TypeProbe probe = MetadataTypePlatform.probeTypeItem(provider, kind);
            if (probe.item() == null && probe.crash() == null && MetadataTypeNames.isStandardPeriodKind(kind))
            {
                // The type index knows only the exact spellings, while the DCS value spec writes the
                // same type 'standardPeriod' (issue #920): any case resolves through the English name.
                return MetadataTypePlatform.probeTypeItem(provider, MetadataTypeNames.STANDARD_PERIOD);
            }
            return probe;
        }

        private Result appendIndexedType(TypeItem platformType, String kind, ProducedTypeKind producedKind)
        {
            // A form list needs its query. For a DefinedType the category decides like any other type.
            if (MetadataTypeNames.isDynamicListKind(kind) && typeTarget != TypeTarget.DEFINED_TYPE)
            {
                return error(MetadataTypeRules.dynamicListKindRefusal(kind));
            }
            boolean produced = producedKind != null && producedKind.hasKnownMetadataType();
            if (acceptsIndexedType(kind, produced))
            {
                td.getTypes().add(platformType);
                return null;
            }
            if (produced && (typeTarget == TypeTarget.METADATA || typeTarget == TypeTarget.SESSION_PARAMETER))
            {
                return error(MetadataTypeRules.producedTypeRefusal(kind));
            }
            return error(MetadataTypeRules.formOnlyTypeRefusal(kind, typeTarget));
        }

        private boolean acceptsIndexedType(String kind, boolean produced)
        {
            // EDT's ParameterCategoryTypeInfoProvider explicitly includes StandardPeriod.
            return MetadataTypeRules.buildsFormVocabulary(typeTarget)
                || (typeTarget == TypeTarget.EVENT_SOURCE && produced)
                || (typeTarget == TypeTarget.DCS_PARAMETER && MetadataTypeNames.isStandardPeriodKind(kind))
                || (typeTarget == TypeTarget.SESSION_PARAMETER && MetadataTypeNames.isFixedCollectionKind(kind));
        }

        private static boolean isEventSourceProducedType(ProducedTypeKind producedKind)
        {
            for (String suffix : MetadataTypeRules.EVENT_SOURCE_PRODUCED_TYPE_SUFFIXES)
            {
                if (suffix.equals(producedKind.producedSuffix))
                {
                    return true;
                }
            }
            return false;
        }

        private static String eventSourceProducedTypeRefusal(String kind)
        {
            return "Type kind '" + kind + "' cannot be used as an event subscription's source: an " //$NON-NLS-1$ //$NON-NLS-2$
                + "event subscription's source is an object that publishes write events. Accepted " //$NON-NLS-1$
                + "produced-type suffixes: " + String.join(", ", MetadataTypeRules.EVENT_SOURCE_PRODUCED_TYPE_SUFFIXES) //$NON-NLS-1$ //$NON-NLS-2$
                + "."; //$NON-NLS-1$
        }
    }

    // Package-visible (not private) so MetadataTypeBuilderTest can exercise the Ref-not-found branch -
    // including the extension-adopt hint - directly, without a registered platform type `provider`
    // (which only the primitive branch needs; see MetadataTypeBuilderTest's class doc).
    static String addType(TypeDescription td, JsonObject item, String kind,
        IEObjectProvider provider, Configuration config, boolean isExtensionProject, TypeTarget typeTarget)
    {
        return addType(td, item, kind, provider, config, MetadataScope.ofConfiguration(config),
            isExtensionProject, typeTarget);
    }

    /**
     * Scope-aware test seam over {@link #appendType}: the failure's message, or {@code null} on success.
     */
    static String addType(TypeDescription td, JsonObject item, String kind,
        IEObjectProvider provider, Configuration config, MetadataScope scope,
        boolean isExtensionProject, TypeTarget typeTarget)
    {
        Result failure = appendType(td, item, kind, provider, config, scope, isExtensionProject,
            typeTarget);
        return failure == null ? null : failure.error;
    }

    /**
     * Appends the one type {@code item} names to {@code td}. Returns {@code null} on success, else the
     * failure, classified as the caller's refusal or the platform's failure at the branch producing it.
     */
    static Result appendType(TypeDescription td, JsonObject item, String kind,
        IEObjectProvider provider, Configuration config, MetadataScope scope,
        boolean isExtensionProject, TypeTarget typeTarget)
    {
        return new TypeAppender(td, provider, config, scope, isExtensionProject, typeTarget).append(item, kind);
    }
}
