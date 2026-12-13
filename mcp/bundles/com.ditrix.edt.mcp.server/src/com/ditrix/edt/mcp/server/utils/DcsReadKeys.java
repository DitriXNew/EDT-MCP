/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.FEATURE_ITEMS;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.FEATURE_VARIANTS;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.stringFeature;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.core.DataCompositionAppearance;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameter;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameterValue;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetUnion;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameter;
import com._1c.g5.v8.dt.mcore.Structure;

/** Checks natural keys, appearance keys and template names during replacement validation. */
final class DcsReadKeys
{
    private DcsReadKeys() {}

    static final Set<String> NATURAL_NAME_COLLECTIONS = Collections.unmodifiableSet(
        new LinkedHashSet<>(Arrays.asList("dataSources", "dataSets", "parameters", FEATURE_VARIANTS))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    static final Set<String> DATA_PATH_COLLECTIONS = Collections.unmodifiableSet(
        new LinkedHashSet<>(Arrays.asList("fields", "calculatedFields", "totalFields"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    /** Keys must survive the same object-map or natural-key lookup used by the writer. */
    static String collectionKeyRefusal(EObject owner, String collection, EObject item,
        Set<Object> seen, DcsWriterCatalogues catalogues)
    {
        if (owner instanceof DataCompositionAppearance && FEATURE_ITEMS.equals(collection)
            && item instanceof DataCompositionParameterValue)
        {
            return appearanceKeyRefusal(item, seen, catalogues);
        }
        if (owner instanceof DataCompositionSchema && DcsTemplateProjection.TEMPLATES.equals(collection))
        {
            return templateKeyRefusal(item, seen);
        }
        return naturalKeyRefusal(owner, collection, item, seen);
    }

    private static String appearanceKeyRefusal(EObject item, Set<Object> seen, DcsWriterCatalogues catalogues)
    {
        DataCompositionParameter parameter = ((DataCompositionParameterValue)item).getParameter();
        DcsWriterCatalogues.Lookup lookup = catalogues.appearanceCatalogue();
        // The item guard reports missing/unresolvable identities and catalogue failures.
        if (parameter == null || parameter.getValue() == null || lookup.failure() != null)
            return null;
        DcsAvailableParameter declared = DcsAppearanceWriter.findAppearanceParameter(lookup.parameters(), parameter.getValue());
        return declared != null && !seen.add(declared)
            ? "duplicate resolved appearance parameter '" + declared.key(0) //$NON-NLS-1$
                + "'; an appearance body can write it only once" : null; //$NON-NLS-1$
    }

    private static String templateKeyRefusal(EObject item, Set<Object> seen)
    {
        // The template writer keys a template by a unique name that does not read as an index.
        String name = stringFeature(item, "name"); //$NON-NLS-1$
        String key = name.toLowerCase(Locale.ROOT);
        if (name.isEmpty() || DcsAddress.isZeroBasedIndex(name) || !seen.add(key))
        {
            return "template name '" + name + "' cannot key a body: the writer keys a template by " //$NON-NLS-1$ //$NON-NLS-2$
                + "a unique (case-insensitive), non-numeric name"; //$NON-NLS-1$
        }
        return null;
    }

    private static String naturalKeyRefusal(EObject owner, String collection, EObject item, Set<Object> seen)
    {
        String member = naturalKeyMember(owner, collection);
        if (member == null) return null; // Indexed arrays preserve repeated or absent identities.
        String key = stringFeature(item, member);
        if (key.isEmpty())
            return "empty '" + member + "' key; the writer needs a non-empty string"; //$NON-NLS-1$ //$NON-NLS-2$
        return !seen.add(key) ? "duplicate '" + member + "' key '" + key //$NON-NLS-1$ //$NON-NLS-2$
            + "'; the writer can write it only once in this collection" : null; //$NON-NLS-1$
    }

    private static String naturalKeyMember(EObject owner, String collection)
    {
        if (owner instanceof DataCompositionSchema)
        {
            if (NATURAL_NAME_COLLECTIONS.contains(collection)) return "name"; //$NON-NLS-1$
            return DATA_PATH_COLLECTIONS.contains(collection) ? "dataPath" : null; //$NON-NLS-1$
        }
        return nestedKeyMember(owner, collection);
    }

    private static String nestedKeyMember(EObject owner, String collection)
    {
        if (owner instanceof Structure && "property".equals(collection) //$NON-NLS-1$
            || owner instanceof DataCompositionSchemaDataSetUnion && FEATURE_ITEMS.equals(collection))
        {
            return "name"; //$NON-NLS-1$
        }
        return owner instanceof DataSet && "fields".equals(collection) ? "dataPath" : null; //$NON-NLS-1$ //$NON-NLS-2$
    }
}
