/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Map;
import java.util.Set;

/** Lists bilingual produced-type suffixes and the EMF features that expose them. */
final class MetadataTypeCatalogue
{
    private MetadataTypeCatalogue()
    {
    }

    /** One bilingual produced-type suffix and the generated holder feature that carries it. */
    static final class ProducedTypeSuffix
    {
        final String english;
        final String russian;
        final String featureName;

        ProducedTypeSuffix(String english, String russian, String featureName)
        {
            this.english = english;
            this.russian = russian;
            this.featureName = featureName;
        }

        boolean matches(String candidate)
        {
            return english.equalsIgnoreCase(candidate) || russian.equalsIgnoreCase(candidate);
        }
    }

    /**
     * Produced-type suffixes published by the platform naming catalogue, paired with the verified EMF
     * feature names on the generated {@link MdTypes} holder interfaces.
     */
    static final ProducedTypeSuffix[] PRODUCED_TYPE_SUFFIXES = {
        new ProducedTypeSuffix("Object", "\u041E\u0431\u044A\u0435\u043A\u0442", "objectType"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        new ProducedTypeSuffix("Manager", "\u041C\u0435\u043D\u0435\u0434\u0436\u0435\u0440", //$NON-NLS-1$ //$NON-NLS-2$
            "managerType"), //$NON-NLS-1$
        new ProducedTypeSuffix("Record", "\u0417\u0430\u043F\u0438\u0441\u044C", //$NON-NLS-1$ //$NON-NLS-2$
            "recordType"), //$NON-NLS-1$
        new ProducedTypeSuffix("RecordSet", //$NON-NLS-1$
            "\u041D\u0430\u0431\u043E\u0440\u0417\u0430\u043F\u0438\u0441\u0435\u0439", //$NON-NLS-1$
            "recordSetType"), //$NON-NLS-1$
        new ProducedTypeSuffix("RecordManager", //$NON-NLS-1$
            "\u041C\u0435\u043D\u0435\u0434\u0436\u0435\u0440\u0417\u0430\u043F\u0438\u0441\u0438", //$NON-NLS-1$
            "recordManagerType"), //$NON-NLS-1$
        new ProducedTypeSuffix("ValueManager", //$NON-NLS-1$
            "\u041C\u0435\u043D\u0435\u0434\u0436\u0435\u0440\u0417\u043D\u0430\u0447\u0435\u043D\u0438\u044F", //$NON-NLS-1$
            "valueManagerType"), //$NON-NLS-1$
        new ProducedTypeSuffix("RecordKey", //$NON-NLS-1$
            "\u041A\u043B\u044E\u0447\u0417\u0430\u043F\u0438\u0441\u0438", "recordKeyType"), //$NON-NLS-1$ //$NON-NLS-2$
        new ProducedTypeSuffix("List", "\u0421\u043F\u0438\u0441\u043E\u043A", "listType"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        new ProducedTypeSuffix("Selection", //$NON-NLS-1$
            "\u0412\u044B\u0431\u043E\u0440\u043A\u0430", "selectionType"), //$NON-NLS-1$ //$NON-NLS-2$
        new ProducedTypeSuffix("Ref", "\u0421\u0441\u044B\u043B\u043A\u0430", "refType") }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    /**
     * Catalogue of the produced types the platform declares for nested metadata objects. Each key is
     * a nested FQN segment and each value contains the produced-type feature names declared by that
     * segment's owning EMF class. A nested segment qualifies only for a feature in its own set. This
     * mapping is maintained manually; no mechanism keeps it synchronized with the platform model.
     */
    private static final Map<String, Set<String>> NESTED_PRODUCED_TYPE_FEATURES = Map.of(
        "Recalculation", //$NON-NLS-1$
        Set.of("recordType", "managerType", "recordSetType")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    static ProducedTypeSuffix producedTypeSuffix(String candidate)
    {
        for (ProducedTypeSuffix suffix : PRODUCED_TYPE_SUFFIXES)
        {
            if (suffix.matches(candidate))
            {
                return suffix;
            }
        }
        return null;
    }

    static Set<String> nestedProducedTypeFeatures(String englishNestedKind)
    {
        Set<String> features = NESTED_PRODUCED_TYPE_FEATURES.get(englishNestedKind);
        return features == null ? Set.of() : features;
    }

    static boolean hasProducedTypeSuffixFeature(String featureName)
    {
        for (ProducedTypeSuffix suffix : PRODUCED_TYPE_SUFFIXES)
        {
            if (suffix.featureName.equals(featureName))
            {
                return true;
            }
        }
        return false;
    }

    static boolean isCataloguedNestedProducedTypePrefix(String prefix)
    {
        MetadataTypeUtils.NestedKindInfo nestedKind = MetadataTypeUtils.resolveNestedKind(prefix);
        return nestedKind != null
            && NESTED_PRODUCED_TYPE_FEATURES.containsKey(nestedKind.getEnglish());
    }

    /** Returns the longest matching suffix, so RecordManager / ValueManager never become Manager. */
    static ProducedTypeSuffix trailingProducedTypeSuffix(String candidate)
    {
        ProducedTypeSuffix best = null;
        int bestLength = -1;
        for (ProducedTypeSuffix suffix : PRODUCED_TYPE_SUFFIXES)
        {
            int length = matchingSuffixLength(candidate, suffix);
            if (length > bestLength)
            {
                best = suffix;
                bestLength = length;
            }
        }
        return bestLength >= 0 ? best : null;
    }

    /**
     * The length of the trailing suffix this candidate carries, or {@code -1} when it carries none.
     * <p>
     * The comparison is {@code >=}, not {@code >}, so a candidate that IS a bare suffix
     * ({@code "RecordManager"}, {@code "ValueManager"}) matches at its full length and leaves an empty
     * prefix, which the caller rejects. A VALID kind is {@code <MetadataType><Suffix>} and is therefore
     * strictly longer than its suffix, so the two spellings of this test are identical for everything
     * this tool builds - they part only on a bare suffix, which names no object either way. There the
     * shorter reading is actively misleading: {@code >} would fall back to {@code Manager} and blame the
     * phantom prefix {@code "Record"}, a token the caller never typed.
     */
    static int matchingSuffixLength(String candidate, ProducedTypeSuffix suffix)
    {
        if (candidate.length() >= suffix.english.length()
            && candidate.regionMatches(true, candidate.length() - suffix.english.length(),
                suffix.english, 0, suffix.english.length()))
        {
            return suffix.english.length();
        }
        if (candidate.length() >= suffix.russian.length()
            && candidate.regionMatches(true, candidate.length() - suffix.russian.length(),
                suffix.russian, 0, suffix.russian.length()))
        {
            return suffix.russian.length();
        }
        return -1;
    }

    /** The naming catalogue's Ref entry ({@code Ref} / its Russian token, feature {@code refType}). */
    static ProducedTypeSuffix refTypeSuffix()
    {
        for (ProducedTypeSuffix suffix : PRODUCED_TYPE_SUFFIXES)
        {
            if ("refType".equals(suffix.featureName)) //$NON-NLS-1$
            {
                return suffix;
            }
        }
        throw new IllegalStateException("The produced-type catalogue has no Ref entry."); //$NON-NLS-1$
    }
}
