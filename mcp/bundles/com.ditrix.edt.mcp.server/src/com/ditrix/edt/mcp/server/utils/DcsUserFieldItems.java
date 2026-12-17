/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsCommit.copy;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.PresentationResult;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.kindMustBe;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.presentation;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.arrayObject;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.bool;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.object;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.optionalString;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.requiredString;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsSections.missingHolderUpdate;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionUserFieldCase;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionUserFieldExpression;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionUserFields;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionUserFieldsCaseVariants;
import com._1c.g5.v8.dt.dcs.model.settings.DcsFactory;
import com._1c.g5.v8.dt.dcs.model.settings.UserField;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Builds expression and case user fields, validating their identity and kind before replacement. */
final class DcsUserFieldItems
{
    private static final String ITEMS = ".items["; //$NON-NLS-1$
    /** The {@code kind} of an expression user field (as opposed to {@code case}). */
    private static final String KIND_EXPRESSION = "expression"; //$NON-NLS-1$
    /** The {@code variants} member of a case user field: its conditional value alternatives. */
    private static final String KEY_CASE_VARIANTS = "variants"; //$NON-NLS-1$
    private static final String DETAIL_EXPRESSION = "detailExpression"; //$NON-NLS-1$
    private static final String DETAIL_EXPRESSION_PRESENTATION = "detailExpressionPresentation"; //$NON-NLS-1$
    private static final String TOTAL_EXPRESSION = "totalExpression"; //$NON-NLS-1$

    private DcsUserFieldItems() {}

    static String replace(JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, Version version, String at, int selected,
        DataCompositionUserFields holder)
    {
        String error;
        // Authoritative replacement, so the field is REBUILT from the body: applying over
        // the existing one let an omitted title, use flag, detailExpression or
        // totalExpression survive a replace that never mentioned them, which is an update
        // wearing a replace label. Same reasoning as the indexed selection item.
        UserField fresh = newUserField(body, at);
        if (fresh == null)
        {
            return parseScratch().userFieldKindError;
        }
        // A rebuilt field starts empty, so an omitted dataPath would silently produce a
        // user field with no data path at all rather than keeping the old one. Replace is
        // authoritative, which makes the identity the caller's responsibility to restate.
        if (!body.has(DcsWriter.KEY_DATA_PATH))
        {
            return "action='replace' at '" + at + "' must restate 'dataPath': a replacement " //$NON-NLS-1$ //$NON-NLS-2$
                + "is built from the body alone, so an omitted identity would clear it. " //$NON-NLS-1$
                + "Use action='update' to change properties without restating it."; //$NON-NLS-1$
        }
        error = apply(fresh, body, action, languages, version, at);
        if (error == null)
        {
            holder.getItems().set(selected, fresh);
        }
        return error;
    }

    static String append(DataCompositionUserFields holder, String action,
        DcsPresentationParser.LanguageContext languages, Version version, String path, JsonArray array, int i)
    {
        JsonObject itemBody = arrayObject(array, i, path + ".items"); //$NON-NLS-1$
        if (itemBody == null) return parseScratch().arrayObjectError;
        String kind = requiredString(itemBody, KEY_KIND, path + ITEMS + i + "]"); //$NON-NLS-1$
        if (parseScratch().stringError != null) return parseScratch().stringError;
        UserField item;
        if (KIND_EXPRESSION.equalsIgnoreCase(kind))
        {
            item = DcsFactory.eINSTANCE.createDataCompositionUserFieldExpression();
        }
        else if ("case".equalsIgnoreCase(kind)) //$NON-NLS-1$
        {
            item = DcsFactory.eINSTANCE.createDataCompositionUserFieldCase();
        }
        else
        {
            return "User-field kind '" + kind + "' at '" + path + ITEMS + i //$NON-NLS-1$ //$NON-NLS-2$
                + "]' is invalid. Use kind='expression' or kind='case'."; //$NON-NLS-1$
        }
        String error = apply(item, itemBody, action, languages, version,
            path + ITEMS + i + "]"); //$NON-NLS-1$
        if (error != null) return error;
        holder.getItems().add(item);
        return null;
    }

    /**
     * A fresh user field of the kind the body names, or {@code null} with {@code parseScratch().userFieldKindError}
     * set. Shared by append and by an authoritative replace so both build the same shapes from the
     * same kind vocabulary.
     */
    private static UserField newUserField(JsonObject body, String path)
    {
        parseScratch().userFieldKindError = null;
        String kind = requiredString(body, KEY_KIND, path);
        if (parseScratch().stringError != null)
        {
            parseScratch().userFieldKindError = parseScratch().stringError;
            return null;
        }
        if (KIND_EXPRESSION.equalsIgnoreCase(kind))
        {
            return DcsFactory.eINSTANCE.createDataCompositionUserFieldExpression();
        }
        if ("case".equalsIgnoreCase(kind)) //$NON-NLS-1$
        {
            return DcsFactory.eINSTANCE.createDataCompositionUserFieldCase();
        }
        parseScratch().userFieldKindError = "User-field kind '" + kind + "' at '" + path //$NON-NLS-1$ //$NON-NLS-2$
            + "' is invalid. Use kind='expression' or kind='case'."; //$NON-NLS-1$
        return null;
    }

    static String apply(UserField field, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, Version version, String path) // NOSONAR DCS callers thread the version through; dropping it cascades
    {
        String expectedKind = field instanceof DataCompositionUserFieldExpression ? KIND_EXPRESSION : "case"; //$NON-NLS-1$
        String kindError = kindMustBe(body, path, expectedKind);
        if (kindError != null) return kindError;
        String members;
        if (field instanceof DataCompositionUserFieldExpression)
        {
            members = JsonUtils.unknownMemberError(body, path, KEY_KIND, KEY_USE, DcsWriter.KEY_DATA_PATH, KEY_TITLE,
                DETAIL_EXPRESSION, DETAIL_EXPRESSION_PRESENTATION, TOTAL_EXPRESSION,
                "totalExpressionPresentation"); //$NON-NLS-1$
        }
        else
        {
            members = JsonUtils.unknownMemberError(body, path, KEY_KIND, KEY_USE, DcsWriter.KEY_DATA_PATH, KEY_TITLE, KEY_CASE_VARIANTS);
        }
        if (members != null) return members;
        String propertiesError = applyUserFieldProperties(field, body, languages, path);
        if (propertiesError != null) return propertiesError;
        if (field instanceof DataCompositionUserFieldExpression)
        {
            return applyExpressionMembers(field, body, path);
        }
        else if (body.has(KEY_CASE_VARIANTS))
        {
            return applyCaseVariants(field, body, action, languages, path);
        }
        return null;
    }

    private static String applyExpressionMembers(UserField field, JsonObject body, String path)
    {
        DataCompositionUserFieldExpression expression = (DataCompositionUserFieldExpression)field;
        String[] membersToSet = {DETAIL_EXPRESSION, DETAIL_EXPRESSION_PRESENTATION,
            TOTAL_EXPRESSION, "totalExpressionPresentation"}; //$NON-NLS-1$
        for (String member : membersToSet)
        {
            if (!body.has(member)) continue;
            String value = optionalString(body, member, path);
            if (parseScratch().stringError != null) return parseScratch().stringError;
            if (DETAIL_EXPRESSION.equals(member)) expression.setDetailExpression(value);
            else if (DETAIL_EXPRESSION_PRESENTATION.equals(member))
                expression.setDetailExpressionPresentation(value);
            else if (TOTAL_EXPRESSION.equals(member)) expression.setTotalExpression(value);
            else expression.setTotalExpressionPresentation(value);
        }
        return null;
    }

    private static String applyCaseVariants(UserField field, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        JsonObject value = object(body, KEY_CASE_VARIANTS, path);
        if (value == null) return parseScratch().objectError;
        DataCompositionUserFieldCase caseField = (DataCompositionUserFieldCase)field;
        String missing = missingHolderUpdate(action, caseField.getVariants(),
            path + ".variants"); //$NON-NLS-1$
        if (missing != null) return missing;
        DataCompositionUserFieldsCaseVariants variants = ACTION_REPLACE.equals(action) ? null
            : copy(caseField.getVariants());
        if (variants == null) variants = DcsFactory.eINSTANCE.createDataCompositionUserFieldsCaseVariants();
        String error = DcsUserFieldVariants.apply(variants, value, action, languages,
            path + ".variants"); //$NON-NLS-1$
        if (error != null) return error;
        caseField.setVariants(variants);
        return null;
    }

    private static String applyUserFieldProperties(UserField field, JsonObject body,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        if (body.has(KEY_USE))
        {
            Boolean use = bool(body, KEY_USE, path);
            if (use == null) return parseScratch().booleanError;
            field.setUse(use.booleanValue());
        }
        if (body.has(DcsWriter.KEY_DATA_PATH))
        {
            String value = requiredString(body, DcsWriter.KEY_DATA_PATH, path);
            if (parseScratch().stringError != null) return parseScratch().stringError;
            field.setDataPath(value);
        }
        if (body.has(KEY_TITLE))
        {
            PresentationResult value = presentation(body.get(KEY_TITLE), languages, path + ".title"); //$NON-NLS-1$
            if (value.error != null) return value.error;
            field.setTitle(value.value);
        }
        return null;
    }
}
