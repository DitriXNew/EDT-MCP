/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.PresentationResult;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.presentation;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.arrayObject;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.object;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.optionalString;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.settings.DcsFactory;
import com._1c.g5.v8.dt.dcs.model.settings.SettingsVariant;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Plans variant properties and applies the detached settings body. */
final class DcsVariantWriter
{
    private static final String SETTINGS = "settings"; //$NON-NLS-1$

    private DcsVariantWriter() {}

    static String variantBodyKeyError(JsonArray variants)
    {
        Set<String> names = new LinkedHashSet<>();
        for (int i = 0; i < variants.size(); i++)
        {
            JsonObject body = arrayObject(variants, i, "variants"); //$NON-NLS-1$
            if (body == null) return parseScratch().arrayObjectError;
            String name = optionalString(body, KEY_NAME, "body.variants[" + i + "]"); //$NON-NLS-1$ //$NON-NLS-2$
            if (parseScratch().stringError != null) return parseScratch().stringError;
            if (name != null && !name.isEmpty() && !names.add(name))
            {
                return "The body names variant natural key '" + name //$NON-NLS-1$
                    + "' more than once. Keep exactly one entry for that key."; //$NON-NLS-1$
            }
        }
        return null;
    }

    static String variantReplacementNameScoped(DataCompositionSchema schema,
        DcsAddress address, JsonObject body)
    {
        if (body == null) return null;
        String pointerName = address.segments().size() == 2 ? address.segments().get(1) : null;
        VariantName parsed = variantName(pointerName, body, "body"); //$NON-NLS-1$
        if (parsed.error() != null) return null;
        return DcsVariantTargets.findVariants(schema.getSettingsVariants(), parsed.name()).size() == 1
            ? parsed.name() : null;
    }

    /** Shared by the planner and the guard, including the exact-pointer natural-key semantics. */
    private static VariantName variantName(String pointerName, JsonObject body, String path)
    {
        String bodyName = optionalString(body, KEY_NAME, path);
        if (parseScratch().stringError != null) return new VariantName(null, parseScratch().stringError);
        if (pointerName != null && bodyName != null && !pointerName.equals(bodyName))
        {
            return new VariantName(null,
                "Variant body name '" + bodyName + "' does not match address name '" //$NON-NLS-1$ //$NON-NLS-2$
                    + pointerName + "'. Make 'name' match the pointer, or omit it."); //$NON-NLS-1$
        }
        String name = pointerName != null ? pointerName : bodyName;
        if (name == null || name.isEmpty())
        {
            return new VariantName(null, "Variant body at '" + path //$NON-NLS-1$
                + "' needs a non-empty 'name'. Add its natural key and retry."); //$NON-NLS-1$
        }
        return new VariantName(name, null);
    }

    static String applyVariant(List<SettingsVariant> variants, String pointerName, DcsAuthoring authoring,
        JsonObject body, String path)
    {
        String action = authoring.action();
        String members = JsonUtils.unknownMemberError(body, path, KEY_NAME, KEY_PRESENTATION, SETTINGS);
        if (members != null)
        {
            return members;
        }
        VariantName parsedName = variantName(pointerName, body, path);
        if (parsedName.error() != null) return parsedName.error();
        String name = parsedName.name();
        List<Integer> matches = DcsVariantTargets.findVariants(variants, name);
        if (matches.size() > 1)
        {
            return DcsVariantTargets.ambiguousVariant(action, name, path, matches.size());
        }
        int index = matches.isEmpty() ? -1 : matches.get(0).intValue();
        if (ACTION_UPDATE.equals(action) && index < 0)
        {
            return "action='update' could not find variant '" + name + "'. Existing variants: " //$NON-NLS-1$ //$NON-NLS-2$
                + DcsVariantTargets.variantNames(variants) + ". Use action='upsert' to create it."; //$NON-NLS-1$
        }
        return storeVariant(variants, authoring, body, path, name, index);
    }

    private static String applyVariantPresentation(JsonObject body,
        DcsPresentationParser.LanguageContext languages, String path, SettingsVariant variant,
        boolean buildsFresh, String name)
    {
        if (body.has(KEY_PRESENTATION))
        {
            PresentationResult presentation = presentation(body.get(KEY_PRESENTATION), languages,
                path + ".presentation"); //$NON-NLS-1$
            if (presentation.error != null)
            {
                return presentation.error;
            }
            variant.setPresentation(presentation.value);
        }
        // Checking the RESOLVED presentation, not merely that the member was supplied: the parser
        // reports success with a null plan for JSON null, "" and {} alike, so a presence-only guard
        // still lets all three through and stores a presentation-less variant - the shape that makes
        // the platform's DataCompositionNameVariantDefaultCheck throw and stop validating the schema.
        // A variant that ALREADY had none and whose body does not mention it is left alone, so this
        // never refuses over a member the caller never touched.
        if (variant.getPresentation() == null && (buildsFresh || body.has(KEY_PRESENTATION)))
        {
            return "Variant '" + name + "' at '" + path //$NON-NLS-1$ //$NON-NLS-2$
                + "' needs a non-empty 'presentation'. Pass a string or a {languageCode: text} map; " //$NON-NLS-1$
                + "null, an empty string and {} all leave the variant without one."; //$NON-NLS-1$
        }
        return null;
    }

    private static String applyVariantSettings(String action, JsonObject body,
        DcsPresentationParser.LanguageContext languages, Version version, String path,
        SettingsVariant variant, boolean buildsFresh)
    {
        if (body.has(SETTINGS))
        {
            JsonObject settingsBody = object(body, SETTINGS, path);
            if (settingsBody == null)
            {
                return parseScratch().objectError;
            }
            SettingsResult settings = planSettings(variant.getSettings(), Collections.emptyList(),
                action, TYPE_USER_SETTINGS, settingsBody, languages, version);
            if (!settings.isSuccess())
            {
                return settings.error();
            }
            variant.setSettings(settings.settings());
        }
        else if (variant.getSettings() == null && buildsFresh)
        {
            variant.setSettings(DcsFactory.eINSTANCE.createDataCompositionSettings());
        }
        return null;
    }

    private static String storeVariant(List<SettingsVariant> variants, DcsAuthoring authoring, JsonObject body,
        String path, String name, int index)
    {
        String action = authoring.action();
        boolean buildsFresh = index < 0 || ACTION_REPLACE.equals(action);
        SettingsVariant variant = buildsFresh
            ? DcsFactory.eINSTANCE.createSettingsVariant()
            : EcoreUtil.copy(variants.get(index));
        variant.setName(name);
        String presentationError = applyVariantPresentation(body, authoring.languages(), path, variant, buildsFresh,
            name);
        if (presentationError != null) return presentationError;
        String settingsError = applyVariantSettings(action, body, authoring.languages(), authoring.version(), path,
            variant, buildsFresh);
        if (settingsError != null) return settingsError;
        if (index < 0)
        {
            variants.add(variant);
        }
        else
        {
            variants.set(index, variant);
        }
        return null;
    }

    private record VariantName(String name, String error) { }
}
