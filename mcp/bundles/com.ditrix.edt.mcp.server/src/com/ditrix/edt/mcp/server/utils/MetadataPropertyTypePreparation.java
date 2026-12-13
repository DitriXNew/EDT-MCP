// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.*;

import java.util.List;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector.PropertyInfo;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Builds a property type and checks it against the type editor for its owner. */
public final class MetadataPropertyTypePreparation
{
    private MetadataPropertyTypePreparation() { }

    /**
     * Validates a {@code TYPE_DESCRIPTION} property (building the type description for the resolved
     * platform version) and, on success, appends the prepared scalar change to {@code out}. Returns a
     * JSON error on failure, or {@code null} on success. Read-only: it only builds and queues the
     * change (no model mutation). {@code isExtensionProject} is forwarded to
     * {@link MetadataTypeBuilder#build(JsonElement, Configuration, MetadataScope, Version, boolean,
     * MetadataTypeBuilder.TypeTarget)} so an unresolved reference target's error can append the
     * extension-adopt hint (issue #262); {@code ctx.typeTarget} rides along so the in-memory collection
     * kinds are admitted on a form attribute and refused on a stored metadata feature (issue #295),
     * with the feature-level exceptions of {@link #typeTargetForFeature}. A refusal of a defined type's
     * own type names that defined type ({@link #definedTypeOwner}).
     */
    static String prepareTypeDescription(PrepareContext ctx, EObject target, String name,
        JsonObject prop, PropertyInfo info, List<PreparedChange> out, boolean isExtensionProject)
    {
        if (AdoptedPropertyRouter.FROM_BASE.equals(MetadataPropertyValues.strictString(prop.get(KEY_VALUE))))
        {
            if (info.feature != AdoptedPropertyRouter.BASIC_FEATURE_TYPE || !ExtensionServices.isAdopted(target))
            {
                return ToolResult.error("Type value 'fromBase' requires an adopted metadata attribute, dimension "
                    + "or resource. Use the structured type value for this object.").toJson();
            }
            out.add(MetadataValueChanges.scalar(info.feature, AdoptedPropertyRouter.FROM_BASE));
            return null;
        }
        if (ctx.version == null)
        {
            return ToolResult.error("Cannot resolve the platform version needed to build a " //$NON-NLS-1$
                + "type for '" + name + "'.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        MetadataTypeBuilder.TypeTarget typeTarget = typeTargetForFeature(ctx.typeTarget, info.feature);
        MetadataTypeBuilder.Result tr = ctx.typeBuilder.build(prop.get(KEY_VALUE), ctx.config,
            ctx.scope, ctx.version, isExtensionProject, typeTarget);
        if (tr.error != null)
        {
            String message = "Invalid 'type' for '" + name + "'" + definedTypeOwner(typeTarget, target) //$NON-NLS-1$ //$NON-NLS-2$
                + ": " + tr.error; //$NON-NLS-1$
            if (tr.platformFailure)
            {
                // Not the caller's spec: the platform failed, so it reaches the log as an ERROR with a stack.
                Log.error("Error building the type for '" + name + "'", tr.asException(message)); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return ToolResult.error(message).toJson();
        }
        String error = checkTypeOffer(target, name, info, typeTarget, tr);
        if (error != null) return error;
        out.add(MetadataTypeChanges.typeDescription(info.feature, tr.typeDescription));
        return null;
    }

    private static String checkTypeOffer(EObject target, String name, PropertyInfo info,
        MetadataTypeBuilder.TypeTarget typeTarget, MetadataTypeBuilder.Result tr)
    {
        FormValueTypePolicy.Problem problem = info.feature == target.eClass().getEStructuralFeature("valueType") //$NON-NLS-1$
            ? FormValueTypePolicy.check(target, tr.typeDescription) : null;
        if (problem != null)
        {
            return ToolResult.error(problem.message()).toJson();
        }
        String offerError = genericReferenceOfferError(typeTarget, target, info.feature, name, tr.typeDescription);
        return offerError == null ? null : ToolResult.error(offerError).toJson();
    }

    /**
     * EDT's verdict on a generic reference type ({@code {kind:'DocumentRef'}}, issue #966) for a stored
     * feature or a session parameter: EDT's type editor of that very feature decides
     * ({@link GenericReferenceTypeOffer}). A form member is judged by the form type picker
     * ({@link FormValueTypePolicy}) and a defined type by its own category, so neither is asked twice.
     *
     * @return the refusal message, or {@code null} when the type may be written
     */
    static String genericReferenceOfferError(MetadataTypeBuilder.TypeTarget typeTarget, EObject target,
        EStructuralFeature feature, String name, TypeDescription built)
    {
        if (typeTarget != MetadataTypeBuilder.TypeTarget.METADATA
            && typeTarget != MetadataTypeBuilder.TypeTarget.SESSION_PARAMETER)
        {
            return null;
        }
        GenericReferenceTypeOffer.Problem offer = GenericReferenceTypeOffer.check(target, feature, built);
        if (offer == null)
        {
            return null;
        }
        String message = "Invalid 'type' for '" + name + "': " + offer.message(); //$NON-NLS-1$ //$NON-NLS-2$
        if (offer.platformFailure())
        {
            Log.error("Error checking the type for '" + name + "'", new IllegalStateException(message)); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return message;
    }

    static MetadataTypeBuilder.Result buildTypeDescription(JsonElement spec, Configuration config,
        MetadataScope scope, Version version, boolean extension, MetadataTypeBuilder.TypeTarget target)
    {
        return MetadataTypeBuilder.build(spec, config, scope, version, extension, target);
    }

    /** Uses the feature-specific type editor for subscription sources, session parameters and defined types. */
    public static MetadataTypeBuilder.TypeTarget typeTargetForFeature(
        MetadataTypeBuilder.TypeTarget contextTarget, EStructuralFeature feature)
    {
        if (contextTarget != MetadataTypeBuilder.TypeTarget.METADATA)
        {
            return contextTarget;
        }
        if (feature == MdClassPackage.Literals.EVENT_SUBSCRIPTION__SOURCE)
        {
            return MetadataTypeBuilder.TypeTarget.EVENT_SOURCE;
        }
        if (feature == MdClassPackage.Literals.SESSION_PARAMETER__TYPE)
        {
            return MetadataTypeBuilder.TypeTarget.SESSION_PARAMETER;
        }
        if (feature == MdClassPackage.Literals.DEFINED_TYPE__TYPE)
        {
            return MetadataTypeBuilder.TypeTarget.DEFINED_TYPE;
        }
        return contextTarget;
    }

    /**
     * The clause naming the defined type a {@code type} refusal is about - {@code " of 'DefinedType.X'"} -
     * for a {@link MetadataTypeBuilder.TypeTarget#DEFINED_TYPE} target (issue #727), else empty: the
     * other targets' refusals keep their wording.
     */
    static String definedTypeOwner(MetadataTypeBuilder.TypeTarget typeTarget, EObject target)
    {
        String address = typeTarget == MetadataTypeBuilder.TypeTarget.DEFINED_TYPE && target instanceof MdObject
            ? MetadataNodeResolver.resolvableAddressOf((MdObject)target) : null;
        return address == null ? "" : " of '" + address + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }
}
