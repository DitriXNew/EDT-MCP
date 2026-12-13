/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FieldListSupport.COMMON_ATTRIBUTE;
import static com.ditrix.edt.mcp.server.utils.FieldListSupport.STANDARD_ATTRIBUTE;
import static com.ditrix.edt.mcp.server.utils.FieldReferences.symbolicName;

import java.util.List;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Table;
import com.google.gson.JsonElement;

/** Parses field addresses including external table and common attribute addresses. */
final class FieldListEntries
{
    private FieldListEntries() { }

    private static final String GRAMMAR = "A field address is '<Type>.<Object>.<Kind>.<Name>' - e.g. " //$NON-NLS-1$
        + "'Catalog.Goods.StandardAttribute.Description' or 'Catalog.Goods.Attribute.Weight' (Kind: " //$NON-NLS-1$
        + "StandardAttribute / Attribute / AddressingAttribute / AccountingFlag, in English or Russian) - " //$NON-NLS-1$
        + "or 'CommonAttribute.<Name>' for a common attribute's field, as get_metadata_details with " //$NON-NLS-1$
        + "assignable:true lists them. On an external data source table: " //$NON-NLS-1$
        + "'ExternalDataSource.<Source>.Table.<Table>.Field.<Name>'."; //$NON-NLS-1$

    /** One parsed address: the kind (a field id prefix), the field name as given, the canonical form. */
    static final class Target
    {
        String kind;
        String name;
        String canonical;
    }

    static String readEntries(String property, JsonElement value, List<String> out)
    {
        if (isString(value))
        {
            out.add(value.getAsString());
            return null;
        }
        if (value == null || !value.isJsonArray())
        {
            return "'" + property + "' takes a JSON array of field addresses, e.g. " //$NON-NLS-1$ //$NON-NLS-2$
                + "[\"Catalog.Goods.StandardAttribute.Description\"]; a single address string is a one-element " //$NON-NLS-1$
                + "list, and [] clears it. Got: " //$NON-NLS-1$
                + (value == null || value.isJsonNull() ? "nothing" : value.toString()) + ". " + GRAMMAR; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return readEntryValues(property, value, out);
    }

    private static String readEntryValues(String property, JsonElement value, List<String> out)
    {
        int index = 0;
        for (JsonElement element : value.getAsJsonArray())
        {
            if (!isString(element))
            {
                return "Element at index " + index + " of '" + property + "' (" + element //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + ") is not a field address string. " + GRAMMAR; //$NON-NLS-1$
            }
            out.add(element.getAsString());
            index++;
        }
        return null;
    }

    private static boolean isString(JsonElement value)
    {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString();
    }

    /**
     * Parses one address against {@code owner}: the shape, the owner self-check and the kind token.
     * The owner part only re-states an object the call has already resolved, so it is compared
     * ё-insensitively; it must still be THIS object - a field list holds the object's own fields.
     */
    static String parse(String entry, MdObject owner, String ownerAddress, String property, Target out)
    {
        String[] parts = entry.split("\\.", -1); //$NON-NLS-1$
        if (hasEmptySegment(parts))
        {
            return "'" + entry + "' is not a field address. " + GRAMMAR; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (owner instanceof Table)
        {
            return parseTableEntry(entry, parts, ownerAddress, property, out);
        }
        if (parts.length == 2 && COMMON_ATTRIBUTE.equals(MetadataTypeUtils.toEnglishSingular(parts[0])))
        {
            out.kind = COMMON_ATTRIBUTE;
            out.name = parts[1];
            out.canonical = COMMON_ATTRIBUTE + '.' + parts[1];
            return null;
        }
        return parseQualifiedEntry(entry, owner, ownerAddress, property, out, parts);
    }

    private static boolean hasEmptySegment(String[] parts)
    {
        for (String part : parts)
        {
            if (part.isEmpty()) return true;
        }
        return false;
    }

    private static String parseQualifiedEntry(String entry, MdObject owner, String ownerAddress,
        String property, Target out, String[] parts)
    {
        if (parts.length != 4)
        {
            return "'" + entry + "' is not a field address. " + GRAMMAR; //$NON-NLS-1$ //$NON-NLS-2$
        }
        String type = MetadataTypeUtils.toEnglishSingular(parts[0]);
        if (type == null)
        {
            return "'" + entry + "': '" + parts[0] + "' is not a metadata type. '" + property + "' of " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                + ownerAddress + " holds fields of " + ownerAddress + " itself, addressed as '" + ownerAddress //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + ".<Kind>.<Name>'."; //$NON-NLS-1$
        }
        boolean sameType = type.equals(owner.eClass().getName());
        boolean sameObject = owner.getName() != null && MdNameNormalizer.normalizeYo(parts[1])
            .equalsIgnoreCase(MdNameNormalizer.normalizeYo(owner.getName()));
        if (!sameType || !sameObject)
        {
            return "'" + entry + "' names a field of " + type + '.' + parts[1] //$NON-NLS-1$ //$NON-NLS-2$
                + ", but '" + property + "' of " + ownerAddress + " holds fields of " + ownerAddress //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + " itself only."; //$NON-NLS-1$
        }
        MetadataTypeUtils.NestedKindInfo kind = MetadataTypeUtils.resolveNestedKind(parts[2]);
        if (kind == null)
        {
            return "'" + entry + "': '" + parts[2] + "' is not a field kind - use StandardAttribute / " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "Attribute / AddressingAttribute / AccountingFlag (English or Russian); a common " //$NON-NLS-1$
                + "attribute's field is 'CommonAttribute.<Name>'."; //$NON-NLS-1$
        }
        out.kind = kind.getEnglish();
        out.name = parts[3];
        out.canonical = symbolicName(ownerAddress, out.kind, out.name);
        return null;
    }

    /**
     * Parses one address against an external data source table:
     * {@code ExternalDataSource.<Source>.Table.<Table>.Field.<Name>} (type and kind tokens bilingual, the
     * source and table names compared ё-insensitively). The first four segments must name THIS table - a
     * field of another table, or of another object, is refused naming both, as EDT's designer offers only
     * the table's own fields.
     */
    private static String parseTableEntry(String entry, String[] parts, String ownerAddress, String property,
        Target out)
    {
        String[] ownerParts = ownerAddress.split("\\.", -1); //$NON-NLS-1$
        String type = MetadataTypeUtils.toEnglishSingular(parts[0]);
        if (type == null)
        {
            return "'" + entry + "': '" + parts[0] + "' is not a metadata type. '" + property + "' of " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                + ownerAddress + " holds fields of " + ownerAddress + " itself, addressed as '" + ownerAddress //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + ".Field.<Name>'."; //$NON-NLS-1$
        }
        boolean edsTable = "ExternalDataSource".equals(type) && parts.length >= 4 //$NON-NLS-1$
            && isKind(parts[2], "Table"); //$NON-NLS-1$
        if (parts.length < 4 || ownerParts.length != 4)
        {
            return "'" + entry + "' is not a field address. " + GRAMMAR; //$NON-NLS-1$ //$NON-NLS-2$
        }
        boolean sameTable = edsTable && sameName(parts[1], ownerParts[1]) && sameName(parts[3], ownerParts[3]);
        if (!sameTable)
        {
            String label = edsTable ? type + '.' + parts[1] + '.' + parts[2] + '.' + parts[3] : type + '.' + parts[1];
            return "'" + entry + "' names a field of " + label + ", but '" + property + "' of " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                + ownerAddress + " holds fields of " + ownerAddress + " itself only."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return tableField(entry, parts, ownerAddress, property, out);
    }

    private static String tableField(String entry, String[] parts, String ownerAddress, String property, Target out)
    {
        if (parts.length != 6)
        {
            return "'" + entry + "' is not a field address. " + GRAMMAR; //$NON-NLS-1$ //$NON-NLS-2$
        }
        MetadataTypeUtils.NestedKindInfo kind = MetadataTypeUtils.resolveNestedKind(parts[4]);
        if (kind == null || !("Field".equals(kind.getEnglish()) //$NON-NLS-1$
            || STANDARD_ATTRIBUTE.equals(kind.getEnglish())))
        {
            return "'" + entry + "': '" + parts[4] + "' is not a field kind of a table - use Field " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "(English or Russian), as '" + ownerAddress + ".Field.<Name>'."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        out.kind = kind.getEnglish();
        out.name = parts[5];
        out.canonical = symbolicName(ownerAddress, out.kind, out.name);
        return null;
    }

    private static boolean isKind(String token, String english)
    {
        MetadataTypeUtils.NestedKindInfo kind = MetadataTypeUtils.resolveNestedKind(token);
        return kind != null && english.equals(kind.getEnglish());
    }

    private static boolean sameName(String given, String actual)
    {
        return actual != null
            && MdNameNormalizer.normalizeYo(given).equalsIgnoreCase(MdNameNormalizer.normalizeYo(actual));
    }
}
