/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Locale;
import java.util.Objects;

/** Recognizes reference, defined type, characteristic and form-specific names. */
final class MetadataTypeNames
{
    private MetadataTypeNames()
    {
    }

    /**
     * The RUSSIAN platform names of the primitives, parallel to {@link #EN_PRIMITIVE_NAMES}. Read-side
     * only: a resolved type answers its name in the configuration's language, while a spec always
     * spells its {@code kind} the way {@link MetadataTypeAliases#normalizePrimitive} maps it.
     */
    private static final String[] RU_PRIMITIVE_NAMES = {
        MetadataLanguageUtils.cp(0x0421, 0x0442, 0x0440, 0x043e, 0x043a, 0x0430), // Stroka
        MetadataLanguageUtils.cp(0x0427, 0x0438, 0x0441, 0x043b, 0x043e), // Chislo
        MetadataLanguageUtils.cp(0x0411, 0x0443, 0x043b, 0x0435, 0x0432, 0x043e), // Bulevo
        MetadataLanguageUtils.cp(0x0414, 0x0430, 0x0442, 0x0430) }; // Data

    /** The canonical ENGLISH platform names of the primitives, parallel to {@link #RU_PRIMITIVE_NAMES}. */
    private static final String[] EN_PRIMITIVE_NAMES = {"String", "Number", "Boolean", "Date"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

    /** The reusable metadata type-set kind in both supported type-token languages. */
    static final String DEFINED_TYPE_KIND = "DefinedType"; //$NON-NLS-1$
    static final String CHARACTERISTIC_KIND = "Characteristic"; //$NON-NLS-1$
    private static final String RU_CHARACTERISTIC_KIND = "Характеристика"; //$NON-NLS-1$
    private static final String RU_DEFINED_TYPE_KIND = MetadataLanguageUtils.cp(0x041E, 0x043F, 0x0440,
        0x0435, 0x0434, 0x0435, 0x043B, 0x044F, 0x0435, 0x043C, 0x044B, 0x0439, 0x0422, 0x0438,
        0x043F);

    /**
     * The platform's StandardPeriod type in both spellings - the one platform value a data-composition
     * parameter takes beyond the primitives and references (EDT's ParameterCategoryTypeInfoProvider
     * includes it; issue #665).
     */
    static final String STANDARD_PERIOD = "StandardPeriod"; //$NON-NLS-1$
    static final String RU_STANDARD_PERIOD = MetadataLanguageUtils.cp(0x0421, 0x0442, 0x0430,
        0x043D, 0x0434, 0x0430, 0x0440, 0x0442, 0x043D, 0x044B, 0x0439, 0x041F, 0x0435, 0x0440, 0x0438,
        0x043E, 0x0434);

    /** The platform pseudo-type a form list attribute carries as its value type. */
    static final String DYNAMIC_LIST_TYPE = "DynamicList"; //$NON-NLS-1$

    static boolean isCharacteristicKind(String kind)
    {
        return kind != null && (CHARACTERISTIC_KIND.equalsIgnoreCase(kind.trim())
            || RU_CHARACTERISTIC_KIND.equalsIgnoreCase(kind.trim()));
    }

    /** The token is bilingual; the remaining segment is the chart's programmatic Name. */
    static String inlineCharacteristicName(String kind)
    {
        if (kind == null)
        {
            return null;
        }
        String candidate = kind.trim();
        int dot = candidate.indexOf('.');
        return dot > 0 && dot < candidate.length() - 1 && isCharacteristicKind(candidate.substring(0, dot))
            ? candidate.substring(dot + 1) : null;
    }

    /** The platform pseudo-type name a form list attribute carries, in both languages. */
    private static final String RU_DYNAMIC_LIST = MetadataLanguageUtils.cp(0x0414, 0x0438, 0x043d, 0x0430,
        0x043c, 0x0438, 0x0447, 0x0435, 0x0441, 0x043a, 0x0438, 0x0439, 0x0421, 0x043f, 0x0438, 0x0441,
        0x043e, 0x043a); // DinamicheskijSpisok

    /**
     * Whether {@code kind} names the {@code DynamicList} pseudo-type. It resolves like any other platform
     * type, but a dynamic list is NOT just a value type: it also needs its {@code DynamicListExtInfo}
     * query settings, which {@code modify_metadata}'s {@code queryText} / {@code mainTable} path owns
     * (and which prompts its own conversion consent). Building it from a bare {@code type} spec would
     * produce a list with no query, so the spec refuses it and names the property that does the job.
     *
     * @param kind the raw {@code kind} token from the spec
     * @return {@code true} for the dynamic-list pseudo-type in either language
     */
    static boolean isDynamicListKind(String kind)
    {
        if (kind == null)
        {
            return false;
        }
        String k = kind.trim();
        return DYNAMIC_LIST_TYPE.equalsIgnoreCase(k) || RU_DYNAMIC_LIST.equalsIgnoreCase(k);
    }

    /**
     * A reference-shaped kind is DefinedType, literal Ref, or a {@code <Type>Ref} token - with the Ref
     * suffix in either language ({@code CatalogRef} / {@code СправочникСсылка}), the platform naming
     * catalogue's own Ref entry rather than a second spelling list.
     */
    static boolean isRefKind(String kind)
    {
        if (kind == null)
        {
            return false;
        }
        String k = Objects.requireNonNull(kind.trim());
        return isDefinedTypeKind(k) || k.equalsIgnoreCase("Ref") || isTypedRefKind(k); //$NON-NLS-1$
    }

    /**
     * Whether {@code kind} is a {@code <Type>Ref} token: a non-empty prefix followed by the Ref suffix in
     * either language. With {@code ref} it names one object's reference type ({@code CatalogRef.Goods});
     * without it, the generic reference type set the platform declares under that name
     * ({@code CatalogRef}, {@code DocumentRef}, {@code AnyRef}, ...; issue #966).
     */
    static boolean isTypedRefKind(String kind)
    {
        if (kind == null)
        {
            return false;
        }
        String k = kind.trim();
        int suffixLength = MetadataTypeCatalogue.matchingSuffixLength(k, MetadataTypeCatalogue.refTypeSuffix());
        return suffixLength > 0 && k.length() > suffixLength && !isDefinedTypeKind(k);
    }

    /**
     * Where an inline reference kind such as {@code CatalogRef.Goods} splits into the typed reference and the
     * object's Name: the index of the dot, or {@code -1} for any other kind.
     */
    static int inlineRefSplit(String kind)
    {
        int dot = kind == null ? -1 : kind.indexOf('.');
        return dot > 0 && !kind.substring(dot + 1).isBlank() && isTypedRefKind(kind.substring(0, dot)) ? dot : -1;
    }

    static boolean isStandardPeriodKind(String kind)
    {
        if (kind == null)
        {
            return false;
        }
        String k = kind.trim();
        return STANDARD_PERIOD.equalsIgnoreCase(k) || RU_STANDARD_PERIOD.equalsIgnoreCase(k);
    }

    static boolean isDefinedTypeKind(String kind)
    {
        if (kind == null)
        {
            return false;
        }
        String k = kind.trim();
        return DEFINED_TYPE_KIND.equalsIgnoreCase(k) || RU_DEFINED_TYPE_KIND.equalsIgnoreCase(k);
    }

    /** Whether the whole kind is a bilingual DefinedType FQN such as DefinedType.MoneyAmount. */
    static boolean isInlineDefinedTypeKind(String kind)
    {
        if (kind == null)
        {
            return false;
        }
        String normalized = MetadataTypeUtils.normalizeFqn(kind.trim());
        String prefix = DEFINED_TYPE_KIND + "."; //$NON-NLS-1$
        return normalized != null && normalized.length() > prefix.length()
            && normalized.regionMatches(true, 0, prefix, 0, prefix.length());
    }

    /**
     * Whether {@code kind} names a fixed collection (FixedArray / FixedStructure / FixedMap, English or
     * Russian) - the platform values a session parameter holds on top of the METADATA vocabulary.
     *
     * @param kind the raw {@code kind} token from the spec
     * @return {@code true} for a fixed collection kind
     */
    static boolean isFixedCollectionKind(String kind)
    {
        if (kind == null)
        {
            return false;
        }
        switch (kind.trim().toLowerCase(Locale.ROOT))
        {
            case "fixedarray": //$NON-NLS-1$
            case "фиксированныймассив": //$NON-NLS-1$
            case "fixedstructure": //$NON-NLS-1$
            case "фиксированнаяструктура": //$NON-NLS-1$
            case "fixedmap": //$NON-NLS-1$
            case "фиксированноесоответствие": //$NON-NLS-1$
                return true;
            default:
                return false;
        }
    }

    /**
     * The canonical platform name of a PRIMITIVE, accepting a resolved Russian type name as well as
     * every EN {@code kind} token {@link MetadataTypeAliases#normalizePrimitive} maps. Kept beside it so the primitive
     * vocabulary lives in one place; the Russian names are read-side only (a spec still spells its
     * kinds the way the tool documents them).
     *
     * @param typeName a {@code kind} token or a resolved platform type name
     * @return the canonical EN name, or {@code null} when it names no primitive
     */
    static String normalizePrimitiveTypeName(String typeName)
    {
        String canonical = MetadataTypeAliases.normalizePrimitive(typeName);
        if (canonical != null)
        {
            return canonical;
        }
        String trimmed = Objects.requireNonNull(typeName).trim();
        for (int i = 0; i < RU_PRIMITIVE_NAMES.length; i++)
        {
            if (RU_PRIMITIVE_NAMES[i].equalsIgnoreCase(trimmed))
            {
                return EN_PRIMITIVE_NAMES[i];
            }
        }
        return null;
    }
}
