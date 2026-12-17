/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Locale;
import java.util.List;
import java.util.Map;

/** Maps English and Russian aliases to canonical primitive and platform names. */
public final class MetadataTypeAliases
{
    private static final String BOOLEAN = "Boolean"; //$NON-NLS-1$
    private static final String VALUE_TABLE = "ValueTable"; //$NON-NLS-1$
    private static final String VALUE_TREE = "ValueTree"; //$NON-NLS-1$

    private MetadataTypeAliases()
    {
    }

    /** Maps a primitive kind to its canonical platform type name, or {@code null} if not a primitive. */
    static String normalizePrimitive(String kind)
    {
        return kind == null ? null : PRIMITIVES.get(kind.trim().toLowerCase(Locale.ROOT));
    }

    private static final Map<String, String> PRIMITIVES = Map.of(
        "строка", "String", "string", "String", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "число", "Number", "number", "Number", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "булево", BOOLEAN, "boolean", BOOLEAN, "bool", BOOLEAN, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "дата", "Date", "date", "Date"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

    private static final List<String> UUID_NAMES = List.of("UUID", "UniqueIdentifier"); //$NON-NLS-1$ //$NON-NLS-2$
    private static final Map<String, List<String>> SIMPLE_TYPES = Map.of(
        "valuestorage", List.of("ValueStorage"), "хранилищезначения", List.of("ValueStorage"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "uuid", UUID_NAMES, "uniqueidentifier", UUID_NAMES, "уникальныйидентификатор", UUID_NAMES, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "valuetable", List.of(VALUE_TABLE), "таблицазначений", List.of(VALUE_TABLE), //$NON-NLS-1$ //$NON-NLS-2$
        "valuetree", List.of(VALUE_TREE), "деревозначений", List.of(VALUE_TREE)); //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * Maps a NO-QUALIFIER platform type kind (ValueStorage / UUID / ValueTable / ValueTree, bilingual,
     * case-insensitive) to its candidate platform proxy NAMES, in resolution order, or an empty array
     * when {@code kind} is none of them. The collection kinds (ValueTable / ValueTree) are in-memory
     * types: the platform stores them only in a FORM attribute, never in a database attribute (issue
     * #295). Unlike {@link #normalizePrimitive}, a kind here may carry MORE THAN ONE candidate name:
     * some platform versions expose the type under a different proxy name (issue #279), and
     * {@code createProxy} throws for a name it does not know, so the caller tries each name in turn -
     * {@link MetadataTypePlatform#addSimplePlatformType} does the trying. These kinds take no inline qualifiers
     * ({@link MetadataTypeQualifiers#applyQualifiers} is never invoked for them).
     *
     * @param kind the raw {@code kind} token from the spec
     * @return the candidate proxy names, or an empty array when {@code kind} is not one of the
     *             no-qualifier platform types (ValueStorage / UUID / ValueTable / ValueTree)
     */
    static String[] platformSimpleTypeCandidates(String kind)
    {
        List<String> candidates = kind == null ? null : SIMPLE_TYPES.get(kind.trim().toLowerCase(Locale.ROOT));
        return candidates == null ? new String[0] : candidates.toArray(new String[0]);
    }

    /**
     * Whether {@code kind} names an IN-MEMORY collection (ValueTable / ValueTree). Keyed off the
     * CANONICAL name {@link #platformSimpleTypeCandidates} resolves to, so the bilingual alias list
     * stays in exactly one place.
     *
     * @param kind the raw {@code kind} token from the spec
     * @return {@code true} for a collection kind, {@code false} for anything else
     */
    public static boolean isCollectionKind(String kind)
    {
        String[] candidates = platformSimpleTypeCandidates(kind);
        return candidates.length > 0
            && (VALUE_TABLE.equals(candidates[0]) || VALUE_TREE.equals(candidates[0]));
    }
}
