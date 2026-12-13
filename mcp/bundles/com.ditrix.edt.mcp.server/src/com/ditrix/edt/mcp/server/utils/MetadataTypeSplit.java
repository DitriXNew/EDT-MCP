/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.MetadataTypeBuilder.ProducedTypeKind;
import static com.ditrix.edt.mcp.server.utils.MetadataTypeCatalogue.ProducedTypeSuffix;

/** Splits produced type names, trying top-level owners before nested metadata. */
final class MetadataTypeSplit
{
    private MetadataTypeSplit()
    {
    }

    /**
     * Splits a produced-type kind into its bilingual metadata-token prefix and canonical suffix. The
     * prefix scan runs from longest to shortest and delegates every candidate to
     * {@link MetadataTypeUtils#toEnglishSingular(String)}; this is what keeps long tokens such as
     * {@code ChartOfCalculationTypesObject} intact instead of guessing from a local token table.
     *
     * <p>When the kind ends in a family suffix but its prefix names neither a top-level metadata object
     * nor a nested object that declares the suffix's feature, the returned item carries a {@code null}
     * {@link ProducedTypeKind#englishMetadataType}. A non-null value may still identify such a nested
     * object, which top-level lookup and object resolution cannot resolve;
     * {@link ProducedTypeKind#isNested()} distinguishes it. A DefinedType is deliberately excluded
     * because its existing TypeSet grammar is separate.</p>
     *
     * @param kind the requested type kind
     * @return the split, or {@code null} when the kind does not have this family shape
     */
    static ProducedTypeKind splitProducedTypeKind(String kind)
    {
        if (kind == null)
        {
            return null;
        }
        String candidate = kind.trim();
        if (excludedKind(candidate)) { return null; }

        ProducedTypeKind topLevel = topLevelKind(candidate);
        if (topLevel != null) { return topLevel; }

        // Run the nested pass only after the top-level pass completes: EnumValueManager must split as
        // top-level Enum + ValueManager, not nested EnumValue + Manager.
        ProducedTypeKind nested = nestedKind(candidate);
        return nested == null ? unknownKind(candidate) : nested;

    }

    private static ProducedTypeKind topLevelKind(String candidate)
    {
        for (int split = candidate.length() - 1; split > 0; split--)
        {
            String prefix = candidate.substring(0, split);
            String englishMetadataType = MetadataTypeUtils.toEnglishSingular(prefix);
            if (englishMetadataType == null)
            {
                continue;
            }
            ProducedTypeSuffix suffix = MetadataTypeCatalogue.producedTypeSuffix(candidate.substring(split));
            if (suffix != null && !MetadataTypeNames.DEFINED_TYPE_KIND.equals(englishMetadataType))
            {
                return new ProducedTypeKind(prefix, englishMetadataType, suffix, false);
            }
        }
        return null;
    }

    private static ProducedTypeKind nestedKind(String candidate)
    {
        for (int split = candidate.length() - 1; split > 0; split--)
        {
            String prefix = candidate.substring(0, split);
            MetadataTypeUtils.NestedKindInfo nestedKind =
                MetadataTypeUtils.resolveNestedKind(prefix);
            if (nestedKind == null)
            {
                continue;
            }
            ProducedTypeSuffix suffix = MetadataTypeCatalogue.producedTypeSuffix(candidate.substring(split));
            if (suffix != null
                && MetadataTypeCatalogue.nestedProducedTypeFeatures(nestedKind.getEnglish()).contains(suffix.featureName))
            {
                return new ProducedTypeKind(prefix, nestedKind.getEnglish(), suffix, true);
            }
        }
        return null;
    }

    private static ProducedTypeKind unknownKind(String candidate)
    {
        ProducedTypeSuffix suffix = MetadataTypeCatalogue.trailingProducedTypeSuffix(candidate);
        if (suffix == null)
        {
            return null;
        }
        int suffixLength = MetadataTypeCatalogue.matchingSuffixLength(candidate, suffix);
        String prefix = candidate.substring(0, candidate.length() - suffixLength);
        String englishMetadataType = MetadataTypeUtils.toEnglishSingular(prefix);
        if (MetadataTypeNames.DEFINED_TYPE_KIND.equals(englishMetadataType))
        {
            return null;
        }
        return prefix.isEmpty() ? null : new ProducedTypeKind(prefix, null, suffix, false);
    }

    private static boolean excludedKind(String candidate)
    {
        if (candidate.isEmpty() || MetadataTypeNames.isDynamicListKind(candidate)
            || "ValueList".equalsIgnoreCase(candidate)) //$NON-NLS-1$
        {
            return true;
        }
        // Ref stays in the suffix catalogue, because the "it offers:" listing is honest to name
        // CatalogRef among a Catalog's produced types - but this SPLIT never claims a Ref spelling.
        // <Type>Ref already has its own branch here, with its own resolution and its own
        // extension-adopt hint, and it is the most-used kind in the tool: rerouting it through this
        // family would silently change the behaviour of the thing most callers depend on, to reach a
        // type that branch already builds. The family exists for what Ref cannot name.
        // No produced-type prefix contains a dot, but an inline DefinedType name may end in a suffix.
        if (MetadataTypeNames.isRefKind(candidate) || MetadataTypeNames.isInlineDefinedTypeKind(candidate)
            || MetadataTypeNames.inlineCharacteristicName(candidate) != null)
        {
            return true;
        }
        return false;
    }
}
