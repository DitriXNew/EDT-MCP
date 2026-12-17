/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsCommit.copy;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.array;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.arrayObject;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.object;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;
import static com.ditrix.edt.mcp.server.utils.DcsVariantTargets.SettingsLocation;

import java.util.Collections;
import java.util.List;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com._1c.g5.v8.dt.dcs.model.settings.SettingsVariant;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Plans schema root changes and resolves exact settings targets. */
final class DcsSchemaSettings
{
    private static final String DEFAULT_SETTINGS = "defaultSettings"; //$NON-NLS-1$
    private static final String SCHEMA_SETTINGS_BODY = "schema settings body"; //$NON-NLS-1$

    private DcsSchemaSettings() {}

    static SchemaResult planSchemaScoped(DataCompositionSchema schema, String action, String type,
        DcsAddress address, JsonObject body, DcsPresentationParser.LanguageContext languages,
        Version version)
    {
        String common = DcsSettingsPath.validateCommon(action, type, address, body, languages);
        if (common != null)
        {
            return SchemaResult.failure(common);
        }
        DataCompositionSettings defaultSettings = copy(schema.getDefaultSettings());
        List<SettingsVariant> variants = DcsVariantTargets.copyVariants(schema.getSettingsVariants());

        if (TYPE_SCHEMA.equals(type))
        {
            return planSchemaRoot(schema, action, address, body, languages, version, defaultSettings, variants);
        }

        if (TYPE_VARIANT.equals(type))
        {
            return DcsVariantTargets.planSchemaVariant(schema, action, address, body, languages, version, defaultSettings, variants);
        }

        return planSchemaChild(schema, action, type, address, body, languages, version, defaultSettings, variants);
    }

    private static SchemaResult planSchemaRoot(DataCompositionSchema schema, String action,
        DcsAddress address, JsonObject body, DcsPresentationParser.LanguageContext languages, Version version,
        DataCompositionSettings defaultSettings, List<SettingsVariant> variants)
    {
        boolean defaultTouched = false;
        boolean variantsTouched = false;
        String rootError = schemaRootError(address, body);
        if (rootError != null) return SchemaResult.failure(rootError);
        if (ACTION_REPLACE.equals(action))
        {
            defaultSettings = null;
            variants.clear();
            defaultTouched = true;
            variantsTouched = true;
        }
        if (body.has(DEFAULT_SETTINGS))
        {
            SettingsResult planned = planDefaultSettings(defaultSettings, body, action, languages, version);
            if (!planned.isSuccess())
            {
                return SchemaResult.failure(planned.error());
            }
            defaultSettings = planned.settings();
            defaultTouched = true;
        }
        if (body.has(DcsReadFeatures.FEATURE_VARIANTS))
        {
            JsonArray array = array(body, DcsReadFeatures.FEATURE_VARIANTS, SCHEMA_SETTINGS_BODY);
            if (array == null)
            {
                return SchemaResult.failure(parseScratch().arrayError);
            }
            String error = applyVariants(variants, array, action, languages, version);
            if (error != null) return SchemaResult.failure(error);
            variantsTouched = variantsTouched || !array.isEmpty();
        }
        return finishSchemaPlan(schema, address, action, defaultSettings, variants, defaultTouched, variantsTouched);
    }

    static SchemaResult finishSchemaPlan(DataCompositionSchema schema, DcsAddress address,
        String action, DataCompositionSettings defaultSettings, List<SettingsVariant> variants,
        boolean defaultTouched, boolean variantsTouched)
    {
        String referenceError = ACTION_REPLACE.equals(action)
            ? DcsSettingsReferences.omittedSchemaSettingsReferenceError(schema, defaultSettings, variants,
                address.rootFqn()) : null;
        return referenceError == null
            ? SchemaResult.success(new SchemaPlan(defaultSettings, variants, defaultTouched,
                variantsTouched))
            : SchemaResult.failure(referenceError);
    }

    private static SettingsResult planDefaultSettings(DataCompositionSettings defaultSettings,
        JsonObject body, String action, DcsPresentationParser.LanguageContext languages, Version version)
    {
        JsonObject settingsBody = object(body, DEFAULT_SETTINGS, SCHEMA_SETTINGS_BODY);
        if (settingsBody == null)
        {
            return SettingsResult.failure(parseScratch().objectError);
        }
        return planSettings(defaultSettings, Collections.emptyList(), action,
            TYPE_USER_SETTINGS, settingsBody, languages, version);
    }

    private static String applyVariants(List<SettingsVariant> variants, JsonArray array,
        String action, DcsPresentationParser.LanguageContext languages, Version version)
    {
        String duplicate = DcsVariantWriter.variantBodyKeyError(array);
        if (duplicate != null)
        {
            return duplicate;
        }
        for (int i = 0; i < array.size(); i++)
        {
            JsonObject variantBody = arrayObject(array, i, DcsReadFeatures.FEATURE_VARIANTS);
            if (variantBody == null)
            {
                return parseScratch().arrayObjectError;
            }
            String error = DcsVariantWriter.applyVariant(variants, null, action, variantBody, languages, version,
                "body.variants[" + i + "]"); //$NON-NLS-1$ //$NON-NLS-2$
            if (error != null)
            {
                return error;
            }
        }
        return null;
    }

    private static String schemaRootError(DcsAddress address, JsonObject body)
    {
        if (address.hasPointer())
        {
            return "type='schema' settings target the bare root; got '" //$NON-NLS-1$
                + address + "'. Remove the '#/...' fragment."; //$NON-NLS-1$
        }
        return JsonUtils.unknownMemberError(body, SCHEMA_SETTINGS_BODY,
            DEFAULT_SETTINGS, DcsReadFeatures.FEATURE_VARIANTS);
    }

    private static SchemaResult planSchemaChild(DataCompositionSchema schema, String action, String type,
        DcsAddress address, JsonObject body, DcsPresentationParser.LanguageContext languages, Version version,
        DataCompositionSettings defaultSettings, List<SettingsVariant> variants)
    {
        boolean defaultTouched = false;
        boolean variantsTouched = false;
        if (ACTION_REMOVE.equals(action) && address.segments().size() == 1
            && DEFAULT_SETTINGS.equals(address.segments().get(0)))
        {
            if (schema.getDefaultSettings() == null)
                return SchemaResult.failure("defaultSettings is not present. Re-run get."); //$NON-NLS-1$
            String typeError = DcsSettingsPath.resolvedSettingsTypeError(schema.getDefaultSettings(),
                address.segments(), action, type);
            if (typeError != null) return SchemaResult.failure(typeError);
            return SchemaResult.success(new SchemaPlan(null, variants, true, false));
        }
        SettingsLocation location = DcsVariantTargets.locateSchemaSettings(schema, variants, address, type, action);
        if (location.error != null)
        {
            return SchemaResult.failure(location.error);
        }
        SettingsResult planned = DcsSettingsChanges.planAddressedSettings(location.settings, location.relative, action, type, body,
            languages, version, address, DcsSettingsReferences.schemaSettingsRootAddress(address, location.relative));
        if (!planned.isSuccess())
        {
            return SchemaResult.failure(planned.error());
        }
        if (location.variantIndex >= 0)
        {
            variants.get(location.variantIndex).setSettings(planned.settings());
            variantsTouched = true;
        }
        else
        {
            defaultSettings = planned.settings();
            defaultTouched = true;
        }
        return SchemaResult.success(new SchemaPlan(defaultSettings, variants, defaultTouched,
            variantsTouched));
    }
}
