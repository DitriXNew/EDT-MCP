// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.ecore.EStructuralFeature;

import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.AdjustableBooleanEdit;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PreparedChange;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PreparedChange.Kind;

/** Scalar, localized, role-specific and scheduled values prepared for a metadata write. */
public final class MetadataValueChanges
{
    private MetadataValueChanges() { }

    public static PreparedChange memberValues(EStructuralFeature feature, MetadataMemberValues.Plan value)
    {
        return new PreparedChange(feature, Kind.MEMBER_VALUES, value, null, null, null, null, false);
    }

    /** A ScheduledJob's schedule, written in the write transaction (issue #1145). */
    public static PreparedChange schedule(EStructuralFeature feature, ScheduledJobScheduleSupport.Plan plan)
    {
        return new PreparedChange(feature, Kind.SCHEDULE, plan, null, null, null, null, false);
    }

    public static PreparedChange scalar(EStructuralFeature feature, Object value)
    {
        return new PreparedChange(feature, Kind.SCALAR, value, null, null, null, null, false);
    }

    /**
     * An {@code ADJUSTABLE_BOOLEAN} change: the boolean addresses the CONTAINED object's
     * {@code common} flag, so the applier must NOT {@code eSet} the feature itself - that would
     * replace the contained object and silently discard its {@code for} overrides (issue #382).
     */
    public static PreparedChange adjustableBoolean(EStructuralFeature feature, boolean common)
    {
        return new PreparedChange(feature, Kind.ADJUSTABLE_BOOLEAN, Boolean.valueOf(common),
            null, null, null, null, false);
    }

    /** The object form of an {@code ADJUSTABLE_BOOLEAN} change: {@code common} and role values (#719). */
    public static PreparedChange adjustableBoolean(EStructuralFeature feature, AdjustableBooleanEdit edit)
    {
        return new PreparedChange(feature, Kind.ADJUSTABLE_BOOLEAN, edit, null, null, null, null, false);
    }

    public static PreparedChange localized(EStructuralFeature feature, String language, String value)
    {
        return new PreparedChange(feature, Kind.LOCALIZED, null, language, value, null, null, false);
    }
}
