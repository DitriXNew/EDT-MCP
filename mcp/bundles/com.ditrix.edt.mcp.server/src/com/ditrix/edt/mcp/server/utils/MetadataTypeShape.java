/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.MetadataTypeBuilder.ProducedTypeKind;
import static com.ditrix.edt.mcp.server.utils.MetadataTypeBuilder.TypeTarget;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Validates the structure of a type specification before any platform lookup. */
final class MetadataTypeShape
{
    private MetadataTypeShape()
    {
    }

    /** Accepted JSON members for each kind-specific type-item grammar. */
    private static final String[] STRING_ITEM_MEMBERS = {"kind", "length", "fixed"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    private static final String[] NUMBER_ITEM_MEMBERS = {"kind", "precision", "scale", "nonNegative"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    private static final String[] DATE_ITEM_MEMBERS = {"kind", "fractions"}; //$NON-NLS-1$ //$NON-NLS-2$
    private static final String[] REF_ITEM_MEMBERS = {"kind", "ref"}; //$NON-NLS-1$ //$NON-NLS-2$
    private static final String[] MEMBERLESS_ITEM_MEMBERS = {"kind"}; //$NON-NLS-1$

    /**
     * The WIDEST qualifier the platform accepts anywhere: a variable String of 1024, a Number of 38
     * digits. EDT narrows both PER CONTEXT (a fixed String to 100, most attribute kinds to a Number
     * of 32, while a DCS type is capped nowhere), and that context is unknown at shape-validation
     * time - so validating against the widest limit refuses only what no context can hold, and leaves
     * the narrower per-context rule to EDT`s own validator, which surfaces it as a project error.
     */
    static final int MAX_STRING_LENGTH = 1024;

    /** Target-aware shape validation keeps non-metadata target grammars unchanged. */
    static String validateShape(JsonElement spec, TypeTarget typeTarget)
    {
        if (spec == null || !spec.isJsonObject())
        {
            return "type value must be an object like {types:[{kind:'String', length:50}]}."; //$NON-NLS-1$
        }
        JsonElement typesEl = spec.getAsJsonObject().get("types"); //$NON-NLS-1$
        if (typesEl == null || !typesEl.isJsonArray() || typesEl.getAsJsonArray().isEmpty())
        {
            return "type.types must be a non-empty array of {kind, ...} items."; //$NON-NLS-1$
        }
        if (typeTarget == TypeTarget.SPREADSHEET_CELL)
        {
            String error = MetadataTypeJson.validateCellKeys(spec);
            if (error != null) { return error; }
        }
        return validateItems(typesEl.getAsJsonArray(), typeTarget);
    }

    private static String validateItem(JsonArray types, int i, TypeTarget typeTarget,
        Set<String> cellPrimitives)
    {
        JsonElement itemEl = types.get(i);
        if (!itemEl.isJsonObject())
        {
            return "each entry of type.types must be an object like {kind:'String'}."; //$NON-NLS-1$
        }
        JsonObject item = itemEl.getAsJsonObject();
        String kind = MetadataTypeJson.jsonString(item.get("kind")); //$NON-NLS-1$
        if (kind == null || kind.trim().isEmpty())
        {
            return "Invalid member 'kind' in type.types[" + i + "]. Expected a non-empty " //$NON-NLS-1$ //$NON-NLS-2$
                + "string naming String/Number/Boolean/Date, a DefinedType/Ref, or a platform type."; //$NON-NLS-1$
        }
        if (typeTarget == TypeTarget.SPREADSHEET_CELL)
        {
            String error = MetadataTypeJson.validateCellKind(kind, i, cellPrimitives);
            if (error != null) { return error; }
        }
        return validateItemMembers(item, kind, i, typeTarget);
    }

    private static String validateItems(JsonArray types, TypeTarget typeTarget)
    {
        Set<String> cellPrimitives = new HashSet<>();
        for (int i = 0; i < types.size(); i++)
        {
            String memberError = validateItem(types, i, typeTarget, cellPrimitives);
            if (memberError != null)
            {
                return memberError;
            }
        }
        return null;
    }

    /**
     * Refuses a member that the item's OWN kind cannot consume. Keeping the sets kind-specific is
     * important: advertising the union would make a misplaced {@code length} on Number look valid and
     * preserve the same silent-drop ambiguity this validation removes. Non-primitive platform kinds
     * (ValueStorage / UUID / form-only values / an as-yet unknown kind) carry no inline qualifiers, so
     * their only accepted member is {@code kind}; unknown-kind resolution still reports the kind itself
     * later when the item has no extra member.
     */
    private static String validateItemMembers(JsonObject item, String kind, int index,
        TypeTarget typeTarget)
    {
        String primitive = MetadataTypeAliases.normalizePrimitive(kind);
        ProducedTypeKind producedKind = typeTarget != TypeTarget.DCS_PARAMETER
            ? MetadataTypeSplit.splitProducedTypeKind(kind) : null;
        String[] accepted = acceptedMembers(primitive, kind, producedKind);

        Set<String> allowed = new HashSet<>(Arrays.asList(accepted));
        for (String member : item.keySet())
        {
            if (!allowed.contains(member))
            {
                return "Unknown member '" + member + "' in type.types[" + index //$NON-NLS-1$ //$NON-NLS-2$
                    + "]. Accepted members: " + String.join(", ", accepted) + ". Remove '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + member + "' or use one of them."; //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        if ("String".equals(primitive)) //$NON-NLS-1$
        {
            return MetadataTypeValidation.validateStringItem(item, index);
        }
        if ("Number".equals(primitive)) //$NON-NLS-1$
        {
            return MetadataTypeValidation.validateNumberItem(item, index);
        }
        if ("Date".equals(primitive)) //$NON-NLS-1$
        {
            return MetadataTypeValidation.validateDateItem(item, index);
        }
        return validateReference(item, index, kind, producedKind);
    }

    private static String[] acceptedMembers(String primitive, String kind, ProducedTypeKind producedKind)
    {
        String[] accepted;
        if ("String".equals(primitive)) //$NON-NLS-1$
        {
            accepted = STRING_ITEM_MEMBERS;
        }
        else if ("Number".equals(primitive)) //$NON-NLS-1$
        {
            accepted = NUMBER_ITEM_MEMBERS;
        }
        else if ("Date".equals(primitive)) //$NON-NLS-1$
        {
            accepted = DATE_ITEM_MEMBERS;
        }
        // Inline type-set and Ref classifications must stay in this order as in addType; a mismatch
        // can validate a member that the selected addType branch ignores.
        else if (MetadataTypeNames.isInlineDefinedTypeKind(kind) || MetadataTypeNames.inlineCharacteristicName(kind) != null)
        {
            accepted = MEMBERLESS_ITEM_MEMBERS;
        }
        else if (MetadataTypeNames.isRefKind(kind) || MetadataTypeNames.isCharacteristicKind(kind) || producedKind != null)
        {
            accepted = REF_ITEM_MEMBERS;
        }
        else
        {
            // Boolean and every qualifier-free platform kind accept only `kind`.
            accepted = MEMBERLESS_ITEM_MEMBERS;
        }
        return accepted;
    }

    private static String validateReference(JsonObject item, int index, String kind, ProducedTypeKind producedKind)
    {
        if (MetadataTypeNames.isInlineDefinedTypeKind(kind) || MetadataTypeNames.inlineCharacteristicName(kind) != null)
        {
            return null;
        }
        if (producedKind != null || MetadataTypeNames.isTypedRefKind(kind))
        {
            // Without ref a <Type>Ref kind names the generic reference type set (issue #966), as an
            // omitted ref names the abstract produced type; a ref that IS given must still be usable.
            return item.has("ref") ? MetadataTypeValidation.validateRefItem(item, index) : null; //$NON-NLS-1$
        }
        if (MetadataTypeNames.isRefKind(kind) || MetadataTypeNames.isCharacteristicKind(kind))
        {
            return MetadataTypeValidation.validateRefItem(item, index);
        }
        // Boolean and platform/memberless kinds have no value-bearing member beyond the already
        // validated non-empty string `kind`.
        return null;
    }
}
