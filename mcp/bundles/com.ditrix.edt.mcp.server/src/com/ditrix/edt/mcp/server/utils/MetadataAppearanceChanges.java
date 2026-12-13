// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.List;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.mcore.Value;
import com._1c.g5.v8.dt.metadata.mdclass.StyleElementType;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PreparedChange;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PreparedChange.ContainedValue;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PreparedChange.Kind;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.StyleBinding;

/** Style, picture and other contained values created or rebound in the write transaction. */
public final class MetadataAppearanceChanges
{
    private MetadataAppearanceChanges() { }

    /**
     * A StyleItem value change: the freshly-built mcore {@link Value} ({@code styleValue}) is a
     * detached containment object, so it is set directly on the re-fetched style item inside the
     * tx (like the TYPE_DESCRIPTION scalar). The sibling {@code typeFeature} (Color / Font) is set
     * to {@code type} in the same change so the style item's type stays consistent with its value.
     */
    public static PreparedChange styleValue(EStructuralFeature valueFeature, EStructuralFeature typeFeature,
        Value styleValue, StyleElementType type)
    {
        return new PreparedChange(valueFeature, Kind.STYLE_VALUE, styleValue, null, null, null,
            new StyleBinding(typeFeature, type), false);
    }

    /**
     * A contained value that may point at a configuration object: the object crosses the
     * prepare/write boundary only as {@code referenceBmId}, and {@code factory} builds the value
     * in {@link PreparedChange#applyTo} from the object re-fetched inside the write transaction.
     */
    public static PreparedChange contained(EStructuralFeature feature, Long referenceBmId,
        ContainedValue factory)
    {
        List<Long> ids = referenceBmId == null ? null
            : java.util.Collections.singletonList(referenceBmId);
        return new PreparedChange(feature, Kind.CONTAINED, factory, null, null, ids, null, false);
    }

    /**
     * A picture change: a safe platform proxy, or one CommonPicture BM id. The PictureRef is
     * built only in applyTo.
     */
    public static PreparedChange picture(EStructuralFeature feature, EObject platformPictureProxy,
        Long commonPictureBmId)
    {
        return contained(feature, commonPictureBmId, picture -> {
            EObject pictureRef = EcoreUtil.create(McorePackage.Literals.PICTURE_REF);
            pictureRef.eSet(McorePackage.Literals.PICTURE_REF__PICTURE,
                picture != null ? picture : platformPictureProxy);
            return pictureRef;
        });
    }

    /**
     * The removal of an assigned picture (issue #1211): the PictureRef is unset inside the write
     * transaction, the way the designer's clear leaves the property, and no picture object is
     * touched.
     */
    public static PreparedChange pictureClear(EStructuralFeature feature)
    {
        return contained(feature, null, ignored -> null);
    }

    /**
     * A contained colour / font change (issue #660): {@code value} is the detached Color / Font
     * (holding no live object), or {@code null} to CLEAR the property (the automatic value).
     * {@code itemBmId} names the configuration StyleItem / PaletteColor a ColorRef / FontRef is
     * bound to, inside the write transaction.
     */
    public static PreparedChange appearance(EStructuralFeature feature, EObject value, Long itemBmId)
    {
        return contained(feature, itemBmId, item -> {
            if (value != null && item != null)
            {
                AppearanceValueBuilder.bind(value, item);
            }
            return value;
        });
    }
}
