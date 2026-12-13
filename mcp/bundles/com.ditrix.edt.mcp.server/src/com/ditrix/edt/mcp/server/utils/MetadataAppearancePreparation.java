// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.*;

import java.util.List;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.metadata.mdclass.CommonPicture;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector.PropertyInfo;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Prepares style, picture, color and font values for a write transaction. */
public final class MetadataAppearancePreparation
{
    private MetadataAppearancePreparation() { }

    /**
     * Validates a {@code STYLE_VALUE} property (building the StyleItem Color / Font value) and, on
     * success, appends the prepared style-value change to {@code out} (which also keeps the sibling
     * {@code type} feature consistent with the value). Returns a JSON error on failure, or {@code null}
     * on success. Read-only: it only builds and queues the change (no model mutation).
     */
    static String prepareStyleValue(PrepareContext ctx, String name, JsonObject prop,
        EObject target, PropertyInfo info, List<PreparedChange> out)
    {
        StyleValueBuilder.Result sv = StyleValueBuilder.build(prop.get(KEY_VALUE),
            StyleValueBuilder.forConfiguration(ctx.config, AppearanceValueBuilder.colorCatalogue(ctx.version)));
        if (sv.error != null)
        {
            return ToolResult.error("Invalid StyleItem '" + name + "': " + sv.error).toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        // The style item's `type` (Color / Font) is kept consistent with the value it holds, so
        // the change sets both the `value` and the sibling `type` feature in one shot.
        EStructuralFeature typeFeature = target.eClass().getEStructuralFeature("type"); //$NON-NLS-1$
        out.add(MetadataAppearanceChanges.styleValue(info.feature, typeFeature, sv.value, sv.type));
        return null;
    }

    /**
     * Validates and resolves a contained mcore Picture value. A standard-picture proxy is safe to
     * queue directly; a live CommonPicture crosses the prepare/write boundary only by BM id. The
     * PictureRef itself is created and attached inside the caller's existing write transaction.
     * The typed request {@code {clear:true}} queues the removal of the assigned PictureRef instead
     * (issue #1211); an empty value is still refused, never taken as a clear.
     */
    static String preparePicture(PrepareContext ctx, String name, JsonObject prop,
        PropertyInfo info, List<PreparedChange> out)
    {
        JsonElement raw = prop.get(KEY_VALUE);
        if (MetadataPropertyValues.isMissingOrEmptyString(raw) || PictureValueBuilder.isClearRequest(raw))
        {
            return preparePictureClear(name, raw, info.feature, out);
        }
        PicturePreparation prepared = buildPictureValue(name, raw, ctx.scope, ctx.version);
        if (prepared.error != null)
        {
            return prepared.error;
        }
        out.add(MetadataAppearanceChanges.picture(info.feature, prepared.platformPictureProxy,
            prepared.commonPictureBmId));
        return null;
    }

    public static String preparePictureClear(String name, JsonElement raw, EStructuralFeature feature,
        List<PreparedChange> out)
    {
        if (MetadataPropertyValues.isMissingOrEmptyString(raw))
        {
            return ToolResult.error("Property '" + name + "' needs a non-empty 'value'. An empty value " //$NON-NLS-1$ //$NON-NLS-2$
                + "does not remove a picture: pass " + PictureValueBuilder.CLEAR_SHAPE //$NON-NLS-1$
                + " to remove the assigned picture, or a 'StdPicture.<Name>', 'StdExtPicture.<Name>' " //$NON-NLS-1$
                + "or 'CommonPicture.<Name>' value to assign one.").toJson(); //$NON-NLS-1$
        }
        out.add(MetadataAppearanceChanges.pictureClear(feature));
        return null;
    }

    /**
     * Validates a contained {@code COLOR} / {@code FONT} value (a form item's {@code textColor},
     * {@code titleFont}, ... - issue #660) and queues it. Read-only: the value is built detached and a
     * configuration style / palette item crosses into the write transaction only by its BM id.
     */
    static String prepareAppearance(PrepareContext ctx, EObject target, String name,
        JsonObject prop, PropertyInfo info, List<PreparedChange> out)
    {
        // The designer offers configuration style / palette items only on an ordinary owner: a style
        // item or palette color of its own, and an external object (whose configuration lives in
        // another project), take platform values only.
        Configuration configuration = target instanceof MdObject || ctx.scope.isExternalObjects()
            ? null : ctx.config;
        boolean color = info.valueKind == MetadataPropertyIntrospector.ValueKind.COLOR;
        return prepareAppearanceWith(color, name, prop.get(KEY_VALUE), configuration,
            color ? AppearanceValueBuilder.colorCatalogue(ctx.version)
                : AppearanceValueBuilder.fontCatalogue(ctx.version),
            info.feature, out);
    }

    public static String prepareAppearanceWith(boolean color, String name, JsonElement raw, // NOSONAR the parameter list is the injected inputs of one property
        Configuration configuration, IEObjectProvider catalogue,
        EStructuralFeature feature, List<PreparedChange> out)
    {
        AppearanceValueBuilder.Result built = color
            ? AppearanceValueBuilder.buildColor(raw, configuration, catalogue)
            : AppearanceValueBuilder.buildFont(raw, configuration, catalogue);
        if (built.error != null)
        {
            return ToolResult.error("Invalid " + (color ? "color" : "font") + " for property '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + name + "': " + built.error).toJson(); //$NON-NLS-1$
        }
        Long itemBmId = built.configurationItem instanceof IBmObject
            ? Long.valueOf(((IBmObject)built.configurationItem).bmGetId()) : null;
        out.add(MetadataAppearanceChanges.appearance(feature, built.value, itemBmId));
        return null;
    }

    public static PicturePreparation buildPictureValue(String name, JsonElement raw,
        MetadataScope scope, Version version)
    {
        PictureValueBuilder.Result built = PictureValueBuilder.build(raw, scope, version);
        if (built.error != null)
        {
            return PicturePreparation.failed(ToolResult.error(
                "Invalid picture for property '" + name + "': " + built.error).toJson()); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return prepareResolvedPicture(built.picture);
    }

    /** Keeps a platform proxy directly and reduces a CommonPicture to its BM id for the write. */
    public static PicturePreparation prepareResolvedPicture(EObject picture)
    {
        if (picture instanceof CommonPicture)
        {
            return PicturePreparation.common(((IBmObject)picture).bmGetId());
        }
        return PicturePreparation.standard(picture);
    }
}
