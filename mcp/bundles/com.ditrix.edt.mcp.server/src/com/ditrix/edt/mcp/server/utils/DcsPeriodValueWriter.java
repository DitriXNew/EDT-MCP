/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.EnumResult;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsEnums.enumValue;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import org.eclipse.emf.common.util.Enumerator;

import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.StandardBeginningDate;
import com._1c.g5.v8.dt.mcore.StandardBeginningDateValue;
import com._1c.g5.v8.dt.mcore.StandardBeginningDateVariant;
import com._1c.g5.v8.dt.mcore.StandardPeriod;
import com._1c.g5.v8.dt.mcore.StandardPeriodValue;
import com._1c.g5.v8.dt.mcore.StandardPeriodVariant;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Converts standard periods and beginning dates from settings values. */
final class DcsPeriodValueWriter
{
    private DcsPeriodValueWriter() {}

    /** StandardPeriod holds the variant (Custom by default) and optional platform date bounds. */
    static ValueResult standardPeriodValue(JsonElement raw, String path)
    {
        String at = path + ".value"; //$NON-NLS-1$
        if (raw == null || !raw.isJsonObject())
        {
            return ValueResult.failure("Standard-period ValueSpec at '" + path //$NON-NLS-1$
                + "' needs an object in 'value': {variant?, startDate?, endDate?}."); //$NON-NLS-1$
        }
        JsonObject body = raw.getAsJsonObject();
        String members = JsonUtils.unknownMemberError(body, at, KEY_VARIANT, KEY_START_DATE, KEY_END_DATE);
        if (members != null) return ValueResult.failure(members);
        EnumResult<StandardPeriodVariant> variant = variant(body, at, StandardPeriodVariant.values(),
            StandardPeriodVariant.CUSTOM);
        if (variant.error != null) return ValueResult.failure(variant.error);
        DateResult start = optionalDate(body, KEY_START_DATE, at);
        if (start.error != null) return ValueResult.failure(start.error);
        DateResult end = optionalDate(body, KEY_END_DATE, at);
        if (end.error != null) return ValueResult.failure(end.error);
        StandardPeriod period = McoreFactory.eINSTANCE.createStandardPeriod();
        period.setVariant(variant.value);
        if (start.value != null) period.setStartDate(start.value);
        if (end.value != null) period.setEndDate(end.value);
        StandardPeriodValue value = McoreFactory.eINSTANCE.createStandardPeriodValue();
        value.setValue(period);
        return ValueResult.success(value);
    }

    /**
     * {@code {kind:'standardBeginningDate', value:{variant?, date?}}}: the platform's
     * StandardBeginningDate - a variant (Custom when omitted) and the optional custom date.
     */
    static ValueResult standardBeginningDateValue(JsonElement raw, String path)
    {
        String at = path + ".value"; //$NON-NLS-1$
        if (raw == null || !raw.isJsonObject())
        {
            return ValueResult.failure("Standard-beginning-date ValueSpec at '" + path //$NON-NLS-1$
                + "' needs an object in 'value': {variant?, date?}."); //$NON-NLS-1$
        }
        JsonObject body = raw.getAsJsonObject();
        String members = JsonUtils.unknownMemberError(body, at, KEY_VARIANT, KEY_DATE);
        if (members != null) return ValueResult.failure(members);
        EnumResult<StandardBeginningDateVariant> variant = variant(body, at,
            StandardBeginningDateVariant.values(), StandardBeginningDateVariant.CUSTOM);
        if (variant.error != null) return ValueResult.failure(variant.error);
        DateResult date = optionalDate(body, KEY_DATE, at);
        if (date.error != null) return ValueResult.failure(date.error);
        StandardBeginningDate beginning = McoreFactory.eINSTANCE.createStandardBeginningDate();
        beginning.setVariant(variant.value);
        if (date.value != null) beginning.setDate(date.value);
        StandardBeginningDateValue value = McoreFactory.eINSTANCE.createStandardBeginningDateValue();
        value.setValue(beginning);
        return ValueResult.success(value);
    }

    /** A platform-enum member of a standard period or beginning date; omitted or null means the model default. */
    private static <T extends Enum<T> & Enumerator> EnumResult<T> variant(JsonObject body, String path,
        T[] values, T fallback)
    {
        if (!body.has(KEY_VARIANT) || body.get(KEY_VARIANT).isJsonNull())
        {
            return EnumResult.success(fallback);
        }
        return enumValue(body, KEY_VARIANT, path, values);
    }

    /** An optional platform date literal member; omitted or null leaves the date unset. */
    private static DateResult optionalDate(JsonObject body, String member, String path)
    {
        JsonElement raw = body.get(member);
        if (raw == null || raw.isJsonNull()) return new DateResult(null, null);
        if (!raw.isJsonPrimitive() || !raw.getAsJsonPrimitive().isString())
        {
            return new DateResult(null, "Member '" + path + "." + member //$NON-NLS-1$ //$NON-NLS-2$
                + "' must be a platform date literal string such as '2026-01-31T23:59:59'."); //$NON-NLS-1$
        }
        try
        {
            return new DateResult(com._1c.g5.v8.dt.mcore.util.Date.fromString(raw.getAsString()), null);
        }
        catch (IllegalArgumentException e)
        {
            return new DateResult(null, "Member '" + path + "." + member + "' value '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + raw.getAsString() + "' is not a platform date. Pass whole seconds without a zone, " //$NON-NLS-1$
                + "e.g. '2026-01-31T23:59:59'."); //$NON-NLS-1$
        }
    }

    private record DateResult(com._1c.g5.v8.dt.mcore.util.Date value, String error)
    {
    }
}
