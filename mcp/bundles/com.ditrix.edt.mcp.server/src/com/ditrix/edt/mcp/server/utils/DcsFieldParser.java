/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.isStringMember;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.nonEmptyString;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.stringMember;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaJson.stringMembersError;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.FieldPlan;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.RolePlan;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaPlan.UseRestrictionResult;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaTokens.boolMember;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaTokens.enumTokens;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaTokens.intMember;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaTokens.resolveEnum;
import static com.ditrix.edt.mcp.server.utils.DcsWriter.*;

import com._1c.g5.v8.dt.dcs.model.common.DataCompositionPeriodType;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Parses dataset fields, titles and role flags shared by schema plans. */
final class DcsFieldParser
{
    private DcsFieldParser() {}

    private static final String ERR_FIELD_ROLE = "A field role ("; //$NON-NLS-1$
    private static final String ROLE_DIMENSION = "dimension"; //$NON-NLS-1$
    private static final String ROLE_MAIN = "main"; //$NON-NLS-1$
    private static final String ROLE_REQUIRED = "required"; //$NON-NLS-1$
    private static final String ROLE_IGNORE_NULL = "ignoreNullValues"; //$NON-NLS-1$
    private static final String ROLE_DIMENSION_ATTRIBUTE = "dimensionAttribute"; //$NON-NLS-1$
    private static final String ROLE_ACCOUNT = "account"; //$NON-NLS-1$
    private static final String ROLE_BALANCE = "balance"; //$NON-NLS-1$
    private static final String ROLE_PERIOD_TYPE = "periodType"; //$NON-NLS-1$
    private static final String ROLE_PERIOD_NUMBER = "periodNumber"; //$NON-NLS-1$

    static FieldParseResult parseField(JsonObject entry, String where,
        DcsPresentationParser.LanguageContext languages)
    {
        String unknown = JsonUtils.unknownMemberError(entry, where, KEY_DATA_PATH, KEY_FIELD, KEY_NAME,
            KEY_TITLE, KEY_ROLE, KEY_USE_RESTRICTION, KEY_VALUE_TYPE, KEY_APPEARANCE,
            KEY_ATTRIBUTE_USE_RESTRICTION, KEY_PRESENTATION_EXPRESSION, KEY_ORDER_EXPRESSIONS,
            KEY_IN_HIERARCHY_DATA_SET, KEY_IN_HIERARCHY_DATA_SET_PARAMETER,
            KEY_AVAILABLE_VALUES, KEY_INPUT_PARAMETERS);
        if (unknown != null)
        {
            return FieldParseResult.failed(unknown);
        }
        String stringError = stringMembersError(entry, "A field", where, KEY_DATA_PATH, //$NON-NLS-1$
            KEY_FIELD, KEY_NAME);
        if (stringError != null) return FieldParseResult.failed(stringError);
        String dataPath = nonEmptyString(entry, KEY_DATA_PATH);
        if (dataPath == null)
        {
            return FieldParseResult.failed("A field (" + where + ") needs a non-empty 'dataPath'."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        // 'field' is the source query column; fall back to the payload's 'name' alias, else the dataPath.
        String field = nonEmptyString(entry, KEY_FIELD);
        if (field == null)
        {
            field = nonEmptyString(entry, KEY_NAME);
        }
        TitleResult title = parseTitle(entry, where, languages);
        if (title.error != null)
        {
            return FieldParseResult.failed(title.error);
        }
        RoleResult role = parseRole(entry, where);
        if (role.error != null)
        {
            return FieldParseResult.failed(role.error);
        }
        UseRestrictionResult restriction = DcsSchemaParser.parseUseRestriction(entry, where);
        if (restriction.error != null)
        {
            return FieldParseResult.failed(restriction.error);
        }
        return FieldParseResult.ok(new FieldPlan(dataPath, field, title.plan, role.plan,
            restriction.plan, entry.deepCopy()));
    }

    /**
     * Parses an optional {@code title}: a plain string (a language-neutral value) or an object
     * {@code {code:text}} (a localized string keyed by language code). Absent -> a {@code null} plan.
     */
    static TitleResult parseTitle(JsonObject entry, String where,
        DcsPresentationParser.LanguageContext languages)
    {
        if (!entry.has(KEY_TITLE) || entry.get(KEY_TITLE).isJsonNull())
        {
            return TitleResult.ok(null);
        }
        DcsPresentationParser.ParseResult parsed = DcsPresentationParser.parse(entry.get(KEY_TITLE),
            languages, where + "." + KEY_TITLE); //$NON-NLS-1$
        return parsed.isSuccess() ? TitleResult.ok(parsed.plan()) : TitleResult.failed(parsed.error());
    }

    /**
     * Parses an optional structured field {@code role}: an object of boolean flags ({@code dimension} /
     * {@code main} / {@code required} / {@code ignoreNullValues} / {@code dimensionAttribute} /
     * {@code account} / {@code balance}) plus an optional {@code periodType} enum
     * (Main / Additional / Specify) and a {@code periodNumber}. Absent -> a {@code null} plan; present but
     * with no recognized key -> an actionable error.
     */
    private static RoleResult parseRole(JsonObject entry, String where)
    {
        if (!entry.has(KEY_ROLE) || entry.get(KEY_ROLE).isJsonNull())
        {
            return RoleResult.ok(null);
        }
        JsonElement element = entry.get(KEY_ROLE);
        if (!element.isJsonObject())
        {
            return RoleResult.failed(ERR_FIELD_ROLE + where + ") must be an object of flags, e.g. " //$NON-NLS-1$
                + "{dimension:true}."); //$NON-NLS-1$
        }
        JsonObject roleObj = element.getAsJsonObject();
        String unknown = JsonUtils.unknownMemberError(roleObj, where + "." + KEY_ROLE, ROLE_DIMENSION, ROLE_MAIN, //$NON-NLS-1$
            ROLE_REQUIRED, ROLE_IGNORE_NULL, ROLE_DIMENSION_ATTRIBUTE, ROLE_ACCOUNT, ROLE_BALANCE,
            ROLE_PERIOD_TYPE, ROLE_PERIOD_NUMBER);
        if (unknown != null)
        {
            return RoleResult.failed(unknown);
        }
        RolePlan role = new RolePlan();
        role.dimension = boolMember(roleObj, ROLE_DIMENSION);
        role.main = boolMember(roleObj, ROLE_MAIN);
        role.required = boolMember(roleObj, ROLE_REQUIRED);
        role.ignoreNullValues = boolMember(roleObj, ROLE_IGNORE_NULL);
        role.dimensionAttribute = boolMember(roleObj, ROLE_DIMENSION_ATTRIBUTE);
        role.account = boolMember(roleObj, ROLE_ACCOUNT);
        role.balance = boolMember(roleObj, ROLE_BALANCE);
        role.periodNumber = intMember(roleObj, ROLE_PERIOD_NUMBER);
        return validateRole(roleObj, role, where);
    }

    private static RoleResult validateRole(JsonObject roleObj, RolePlan role, String where)
    {
        for (String booleanKey : new String[] {ROLE_DIMENSION, ROLE_MAIN, ROLE_REQUIRED,
            ROLE_IGNORE_NULL, ROLE_DIMENSION_ATTRIBUTE, ROLE_ACCOUNT, ROLE_BALANCE})
        {
            if (roleObj.has(booleanKey) && boolMember(roleObj, booleanKey) == null)
            {
                return RoleResult.failed(ERR_FIELD_ROLE + where + ") '" + booleanKey //$NON-NLS-1$
                    + "' must be true or false."); //$NON-NLS-1$
            }
        }
        if (roleObj.has(ROLE_PERIOD_NUMBER) && role.periodNumber == null)
        {
            return RoleResult.failed(ERR_FIELD_ROLE + where + ") 'periodNumber' must be an integer."); //$NON-NLS-1$
        }
        return parsePeriodType(roleObj, role, where);
    }

    private static RoleResult parsePeriodType(JsonObject roleObj, RolePlan role, String where)
    {
        if (roleObj.has(ROLE_PERIOD_TYPE) && !roleObj.get(ROLE_PERIOD_TYPE).isJsonNull())
        {
            if (!isStringMember(roleObj, ROLE_PERIOD_TYPE))
                return RoleResult.failed(ERR_FIELD_ROLE + where //$NON-NLS-1$
                    + ") 'periodType' must be a string naming one of " //$NON-NLS-1$
                    + enumTokens(DataCompositionPeriodType.values()) + "."); //$NON-NLS-1$
            role.periodType = resolveEnum(DataCompositionPeriodType.values(),
                stringMember(roleObj, ROLE_PERIOD_TYPE));
            if (role.periodType == null)
            {
                return RoleResult.failed(ERR_FIELD_ROLE + where + ") 'periodType' must be one of " //$NON-NLS-1$
                    + enumTokens(DataCompositionPeriodType.values()) + "; got '" //$NON-NLS-1$
                    + stringMember(roleObj, ROLE_PERIOD_TYPE) + "'."); //$NON-NLS-1$
            }
        }
        if (role.isEmpty())
        {
            return RoleResult.failed(ERR_FIELD_ROLE + where + ") needs at least one of 'dimension', " //$NON-NLS-1$
                + "'main', 'required', 'ignoreNullValues', 'dimensionAttribute', 'account', 'balance', " //$NON-NLS-1$
                + "'periodType' or 'periodNumber'."); //$NON-NLS-1$
        }
        return RoleResult.ok(role);
    }

    /** The outcome of parsing a field (a resolved {@link FieldPlan} or a ready error). */
    static final class FieldParseResult
    {
        final FieldPlan plan;
        final String error;

        private FieldParseResult(FieldPlan plan, String error)
        {
            this.plan = plan;
            this.error = error;
        }

        static FieldParseResult ok(FieldPlan plan)
        {
            return new FieldParseResult(plan, null);
        }

        static FieldParseResult failed(String error)
        {
            return new FieldParseResult(null, error);
        }
    }

    /** The outcome of parsing a title (a shared presentation plan, possibly {@code null}, or an error). */
    static final class TitleResult
    {
        final DcsPresentationParser.Plan plan;
        final String error;

        private TitleResult(DcsPresentationParser.Plan plan, String error)
        {
            this.plan = plan;
            this.error = error;
        }

        static TitleResult ok(DcsPresentationParser.Plan plan)
        {
            return new TitleResult(plan, null);
        }

        static TitleResult failed(String error)
        {
            return new TitleResult(null, error);
        }
    }

    /** The outcome of parsing a role (a resolved {@link RolePlan}, possibly {@code null}, or an error). */
    private static final class RoleResult
    {
        final RolePlan plan;
        final String error;

        private RoleResult(RolePlan plan, String error)
        {
            this.plan = plan;
            this.error = error;
        }

        static RoleResult ok(RolePlan plan)
        {
            return new RoleResult(plan, null);
        }

        static RoleResult failed(String error)
        {
            return new RoleResult(null, error);
        }
    }
}
