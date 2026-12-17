// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector.PropertyInfo;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Cross-property validation against the final state of a metadata or form batch. */
public final class MetadataBatchValidation
{
    private MetadataBatchValidation() { }

    /** Checks the final type of the batch even when a fill value precedes the type change. */
    public static String memberValueTypeError(EObject target, List<PreparedChange> changes)
    {
        boolean hasFillValue = changes.stream().anyMatch(change ->
            change.scalarValue instanceof MetadataMemberValues.Plan plan && plan.value() != null);
        if (!hasFillValue) return null;
        TypeDescription effective = MetadataMemberValues.typeOf(target);
        for (PreparedChange change : changes)
            if (change.isTypeChange() && change.scalarValue instanceof TypeDescription)
                effective = (TypeDescription)change.scalarValue;
        for (PreparedChange change : changes)
        {
            if (change.scalarValue instanceof MetadataMemberValues.Plan plan)
            {
                String error = plan.typeRefusal(effective);
                if (error != null) return error;
            }
        }
        return null;
    }

    /**
     * Rejects a list that names a standard field whose availability changes in the same batch (#740).
     * EDT derives offered fields from the current model and may accept stale entries after the write.
     * The last write to each deciding property determines availability. For catalog owners we check
     * the list shape here, then resolve the individual names during reference preparation.
     */
    public static String fieldListBatchError(EObject target, List<JsonObject> properties)
    {
        if (FieldListSupport.isAdopted(target))
        {
            return null;
        }
        // Keyed by feature: a repeated list, like a repeated deciding property, is decided by its last write.
        Map<EStructuralFeature, PropertyInfo> lists = new LinkedHashMap<>();
        Map<EStructuralFeature, JsonElement> values = new LinkedHashMap<>();
        Map<EStructuralFeature, Object> ends = new LinkedHashMap<>();
        for (JsonObject prop : properties)
        {
            String name = prop == null ? null : MetadataPropertyValues.asString(prop.get("name")); //$NON-NLS-1$
            PropertyInfo info = name == null ? null : MetadataPropertyIntrospector.findFeature(target, name);
            if (info == null)
            {
                continue;
            }
            if (info.valueKind == MetadataPropertyIntrospector.ValueKind.FIELD_LIST)
            {
                lists.put(info.feature, info);
                values.put(info.feature, prop.get(KEY_VALUE));
            }
            else if (FieldListSupport.isDecidingProperty(info.feature))
            {
                updateDecidingValue(ends, info, prop.get(KEY_VALUE));
            }
        }
        return checkFieldOffers(target, lists, values, ends);
    }

    private static void updateDecidingValue(Map<EStructuralFeature, Object> ends, PropertyInfo info,
        JsonElement raw)
    {
        Object end = FieldListBatchValues.batchEndValue(info, raw);
        if (end != null)
        {
            ends.put(info.feature, end);
        }
        else
        {
            ends.remove(info.feature);
        }
    }

    private static String checkFieldOffers(EObject target, Map<EStructuralFeature, PropertyInfo> lists,
        Map<EStructuralFeature, JsonElement> values, Map<EStructuralFeature, Object> ends)
    {
        for (Map.Entry<EStructuralFeature, PropertyInfo> list : lists.entrySet())
        {
            FieldListSupport.OfferChange change = FieldListSupport.offerChange(target, list.getKey(),
                values.get(list.getKey()), ends);
            if (change != null)
            {
                return ToolResult.error(change.offeredNow ? FieldListBatchValues.takesAwayRefusal(list.getValue().name, change)
                    : FieldListBatchValues.bringsBackRefusal(list.getValue().name, change)).toJson();
            }
        }
        return null;
    }

    /**
     * Run inside the preparation read so the main table is resolved before asking for consent.
     * Returns a refusal, an empty string to skip the prompt, or {@code null} to ask.
     */
    public static String dynamicListRetypeVerdict(Configuration config, Version version, EObject formModel, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        EObject member, String mainTable)
    {
        if (member == null)
        {
            return ""; //$NON-NLS-1$
        }
        // A form model that cannot represent a dynamic list at all refuses the conversion no matter
        // what the user answers - the write raised it from inside the transaction (issue #295 review).
        String unsupported = FormDynamicListErrors.dynamicListUnsupportedError(formModel);
        if (unsupported != null)
        {
            return unsupported;
        }
        // The main table is resolved HERE, in the same read, because the write callback resolves it
        // too late: an FQN that names nothing would raise the destructive prompt first and answer the
        // resolution failure only after ALLOW (issue #295 review).
        String mainTableErr = FormDynamicListErrors.mainTableResolutionError(config, mainTable);
        if (mainTableErr != null)
        {
            return mainTableErr;
        }
        if (FormDynamicListWriter.isDynamicListAttribute(member))
        {
            return ""; //$NON-NLS-1$
        }
        String orphan = orphanColumnsError(member);
        if (orphan != null)
        {
            return orphan;
        }
        // LAST, because it only matters once a conversion is really going to happen: the value type
        // the conversion must build. Unbuildable = the write refuses whatever the user answers, and it
        // refuses only AFTER having set the ext-info classifier - so this belongs above the gate, and
        // the version is resolved before it (issue #295 review).
        return FormDynamicListErrors.dynamicListTypeUnavailableError(version);
    }

    /** Refuses a conversion from a collection to a type that cannot own the existing columns. */
    public static String orphanColumnsError(EObject member)
    {
        List<String> columns = FormAttributeUsage.attributeColumnNames(member);
        if (columns.isEmpty())
        {
            return null;
        }
        return ToolResult.error("This form attribute still has " + columns.size() + " column(s) (" //$NON-NLS-1$ //$NON-NLS-2$
            + String.join(", ", columns) + "), which only a collection type can own. Delete the " //$NON-NLS-1$ //$NON-NLS-2$
            + "columns first with delete_metadata, or keep a collection type (ValueTable / " //$NON-NLS-1$
            + "ValueTree).").toJson(); //$NON-NLS-1$
    }

    /** Returns the language codes after the last rename, or an empty list if this batch changes none. */
    public static List<String> declaredCodesAfterBatch(Configuration config, MdObject target, List<JsonObject> properties)
    {
        return MetadataBatchLanguages.declaredCodesAfterBatch(config, target, properties);
    }
}
