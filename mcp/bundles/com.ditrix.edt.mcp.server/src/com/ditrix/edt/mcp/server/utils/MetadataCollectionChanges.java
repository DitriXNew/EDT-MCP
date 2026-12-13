// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EStructuralFeature;

import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.McoreValuePreparation;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PreparedChange;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PreparedChange.Kind;

/** Reference identities and detached collection values that survive the write boundary. */
public final class MetadataCollectionChanges
{
    private MetadataCollectionChanges() { }

    public static PreparedChange reference(EStructuralFeature feature, long targetBmId)
    {
        return new PreparedChange(feature, Kind.REFERENCE, null, null, null,
            java.util.Collections.singletonList(targetBmId), null, false);
    }

    public static PreparedChange manyReference(EStructuralFeature feature, List<Long> targetBmIds)
    {
        return new PreparedChange(feature, Kind.MANY_REFERENCE, null, null, null, targetBmIds,
            null, false);
    }

    /** A detached list of enum instances that replaces a many-valued EAttribute in the write tx. */
    public static PreparedChange manyEnum(EStructuralFeature feature, List<Object> values)
    {
        return new PreparedChange(feature, Kind.MANY_ENUM,
            java.util.Collections.unmodifiableList(new ArrayList<>(values)), null, null, null,
            null, false);
    }

    /** An ordered replacement list carrying only namespace strings and reference BM ids. */
    public static PreparedChange mcoreValueList(EStructuralFeature feature,
        List<McoreValuePreparation> values)
    {
        return new PreparedChange(feature, Kind.MCORE_VALUE_LIST, values, null, null, null,
            null, false);
    }
}
