// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EStructuralFeature;

import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PreparedChange;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PreparedChange.Kind;

/** Edits to form bindings, choices, command visibility and field lists. */
public final class MetadataFormChanges
{
    private MetadataFormChanges() { }

    public static PreparedChange formChoiceValues(EStructuralFeature feature, FormChoiceParameters.Plan value)
    {
        return new PreparedChange(feature, Kind.FORM_CHOICE_VALUES, value, null, null, null, null, false);
    }

    /** A form item's contained data path, planned without changing the model. */
    public static PreparedChange formDataPath(EStructuralFeature feature, FormElementWriter.DataPathPlan plan)
    {
        return new PreparedChange(feature, Kind.FORM_DATA_PATH, plan, null, null, null, null, false);
    }

    /** A form attribute's {@code useAlways} change: the validated per-path plans (#661). */
    public static PreparedChange useAlways(EStructuralFeature feature, List<UseAlwaysSupport.Plan> plans)
    {
        return new PreparedChange(feature, Kind.USE_ALWAYS, java.util.Collections.unmodifiableList(
            new ArrayList<>(plans)), null, null, null, null, false);
    }

    /** A validated standard-command replacement carrying canonical names only. */
    public static PreparedChange excludedCommands(EStructuralFeature feature, ExcludedCommandsSupport.Plan plan)
    {
        return new PreparedChange(feature, Kind.EXCLUDED_COMMANDS, plan, null, null, null, null, false);
    }

    /**
     * A field list's whole-list replacement (issue #740): only the field ids cross into the write,
     * where {@link FieldListSupport#apply} turns them into the proxies EDT stores.
     */
    public static PreparedChange fieldList(EStructuralFeature feature, List<String> fieldIds)
    {
        return new PreparedChange(feature, Kind.FIELD_LIST, java.util.Collections.unmodifiableList(
            new ArrayList<>(fieldIds)), null, null, null, null, false);
    }
}
