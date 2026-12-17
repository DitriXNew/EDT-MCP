/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsCommit.copy;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com._1c.g5.v8.dt.dcs.model.settings.SettingsVariant;
import com._1c.g5.v8.dt.platform.version.Version;
import com.google.gson.JsonObject;

/** Resolves variant names and selectors for exact settings changes. */
final class DcsVariantTargets
{
    private DcsVariantTargets() {}

    static SchemaResult planSchemaVariant(DataCompositionSchema schema, String action,
        DcsAddress address, JsonObject body, DcsPresentationParser.LanguageContext languages, Version version,
        DataCompositionSettings defaultSettings, List<SettingsVariant> variants)
    {
        List<String> segments = address.segments();
        String pointerName = null;
        if (segments.isEmpty() || segments.size() == 1 && DcsReadFeatures.FEATURE_VARIANTS.equals(segments.get(0)))
        {
            // natural key comes from body
        }
        else if (segments.size() == 2 && DcsReadFeatures.FEATURE_VARIANTS.equals(segments.get(0)))
        {
            pointerName = segments.get(1);
        }
        else
        {
            return SchemaResult.failure("type='variant' needs the root, '#/variants', or an " //$NON-NLS-1$
                + "exact '#/variants/<name>' address; got '" + address //$NON-NLS-1$
                + "'. Copy a variant address from dcs action='get'."); //$NON-NLS-1$
        }
        VariantMatch match = matchVariant(variants, pointerName, action, address);
        if (match.error() != null) return SchemaResult.failure(match.error());
        if (ACTION_REMOVE.equals(action))
        {
            return removeVariant(defaultSettings, variants, pointerName, match.index());
        }
        String error = DcsVariantWriter.applyVariant(variants, pointerName, action, body, languages, version, "body"); //$NON-NLS-1$
        if (error != null) return SchemaResult.failure(error);
        return DcsSchemaSettings.finishSchemaPlan(schema, address, action, defaultSettings, variants, false, true);
    }

    private static VariantMatch matchVariant(List<SettingsVariant> variants, String pointerName,
        String action, DcsAddress address)
    {
        if (pointerName == null) return new VariantMatch(-1, null);
        List<Integer> naturalMatches = findVariants(variants, pointerName);
        if (naturalMatches.size() > 1)
        {
            return new VariantMatch(-1, ambiguousVariant(action, pointerName,
                address.toString(), naturalMatches.size()));
        }
        List<Integer> matches = findVariantSelectors(variants, pointerName);
        if (matches.size() > 1)
        {
            return new VariantMatch(-1, ambiguousVariantSelector(action, pointerName,
                address.toString(), matches.size()));
        }
        return new VariantMatch(matches.isEmpty() ? -1 : matches.get(0).intValue(), null);
    }

    private static SchemaResult removeVariant(DataCompositionSettings defaultSettings,
        List<SettingsVariant> variants, String pointerName, int index)
    {
        if (pointerName == null)
        {
            return SchemaResult.failure("action='remove' needs an exact '#/variants/<name>' " //$NON-NLS-1$
                + "address copied from get."); //$NON-NLS-1$
        }
        if (index < 0)
        {
            return SchemaResult.failure("Variant '" + pointerName //$NON-NLS-1$
                + "' was not found. Existing variants: " + variantNames(variants) + "."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        variants.remove(index);
        return SchemaResult.success(new SchemaPlan(defaultSettings, variants, false, true));
    }

    static SettingsLocation locateSchemaSettings(DataCompositionSchema schema,
        List<SettingsVariant> variants, DcsAddress address, String type, String action)
    {
        List<String> segments = new ArrayList<>(address.segments());
        if (segments.isEmpty())
        {
            return SettingsLocation.defaultSettings(copy(schema.getDefaultSettings()), DcsSettingsPath.defaultPath(type));
        }
        if ("defaultSettings".equals(segments.get(0))) //$NON-NLS-1$
        {
            segments.remove(0);
            return SettingsLocation.defaultSettings(copy(schema.getDefaultSettings()), segments);
        }
        if (segments.size() >= 3 && DcsReadFeatures.FEATURE_VARIANTS.equals(segments.get(0))
            && "settings".equals(segments.get(2))) //$NON-NLS-1$
        {
            String name = segments.get(1);
            VariantMatch match = matchVariant(variants, name, action, address);
            if (match.error() != null) return SettingsLocation.failure(match.error());
            int index = match.index();
            if (index < 0)
            {
                return SettingsLocation.failure("Settings variant '" + name //$NON-NLS-1$
                    + "' was not found. Existing variants: " + variantNames(variants) //$NON-NLS-1$
                    + ". Copy a variant address from dcs action='get', or upsert the variant first."); //$NON-NLS-1$
            }
            return SettingsLocation.variant(copy(variants.get(index).getSettings()),
                new ArrayList<>(segments.subList(3, segments.size())), index);
        }
        return SettingsLocation.failure("Settings address '" + address //$NON-NLS-1$
            + "' must start with '#/defaultSettings' or '#/variants/<name>/settings'. " //$NON-NLS-1$
            + "Copy an address from dcs action='get'."); //$NON-NLS-1$
    }

    static List<Integer> findVariants(List<SettingsVariant> variants, String name)
    {
        List<Integer> result = new ArrayList<>();
        for (int i = 0; i < variants.size(); i++)
        {
            if (name.equals(variants.get(i).getName()))
            {
                result.add(Integer.valueOf(i));
            }
        }
        return result;
    }

    private static List<Integer> findVariantSelectors(List<SettingsVariant> variants, String selector)
    {
        Set<Integer> result = new LinkedHashSet<>(findVariants(variants, selector));
        if (DcsAddress.isZeroBasedIndex(selector))
        {
            int index = Integer.parseInt(selector);
            if (index < variants.size()) result.add(Integer.valueOf(index));
        }
        return new ArrayList<>(result);
    }

    static String ambiguousVariant(String action, String name, String address, int count)
    {
        return "Cannot " + action + " variant '" + name + "' at '" + address //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "' because natural key '" + name + "' matches " + count //$NON-NLS-1$ //$NON-NLS-2$
            + " existing nodes. The address is ambiguous; disambiguate the duplicates in the DCS " //$NON-NLS-1$
            + "designer first, re-run get, and retry."; //$NON-NLS-1$
    }

    private static String ambiguousVariantSelector(String action, String selector, String address,
        int count)
    {
        return "Cannot " + action + " variant '" + selector + "' at '" + address //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "' because selector '" + selector + "' identifies " + count //$NON-NLS-1$ //$NON-NLS-2$
            + " existing nodes. The address is ambiguous; disambiguate the conflicting natural " //$NON-NLS-1$
            + "key and index fallback in the DCS designer first, re-run get, and retry."; //$NON-NLS-1$
    }

    static String variantNames(List<SettingsVariant> variants)
    {
        List<String> names = new ArrayList<>();
        for (SettingsVariant variant : variants)
        {
            names.add(variant.getName());
        }
        return names.isEmpty() ? "(none)" : String.join(", ", names); //$NON-NLS-1$ //$NON-NLS-2$
    }

    static List<SettingsVariant> copyVariants(List<SettingsVariant> variants)
    {
        List<SettingsVariant> result = new ArrayList<>();
        for (SettingsVariant variant : variants)
        {
            result.add(EcoreUtil.copy(variant));
        }
        return result;
    }

    record VariantMatch(int index, String error) {}

    static final class SettingsLocation
    {
        final DataCompositionSettings settings;
        final List<String> relative;
        final int variantIndex;
        final String error;
        private SettingsLocation(DataCompositionSettings settings, List<String> relative,
            int variantIndex, String error)
        {
            this.settings = settings; this.relative = relative; this.variantIndex = variantIndex;
            this.error = error;
        }
        static SettingsLocation defaultSettings(DataCompositionSettings value, List<String> relative)
        { return new SettingsLocation(value, relative, -1, null); }
        static SettingsLocation variant(DataCompositionSettings value, List<String> relative, int index)
        { return new SettingsLocation(value, relative, index, null); }
        static SettingsLocation failure(String error)
        { return new SettingsLocation(null, null, -1, error); }
    }
}
