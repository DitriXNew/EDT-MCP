// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.*;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.FormAttribute;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector.PropertyInfo;
import com.google.gson.JsonObject;

/** Validates scalar, localized and form-specific properties. */
public final class MetadataScalarPreparation
{
    private MetadataScalarPreparation() { }

    public static String prepareBoolean(String name, String value, PropertyInfo info,
        List<PreparedChange> out)
    {
        Boolean b = MetadataPropertyValues.parseBoolean(value);
        if (b == null)
        {
            return ToolResult.error("'" + value + "' is not a valid boolean for '" + name //$NON-NLS-1$ //$NON-NLS-2$
                + "'. Use true or false.").toJson(); //$NON-NLS-1$
        }
        out.add(MetadataValueChanges.scalar(info.feature, b));
        return null;
    }

    /**
     * Validates a form attribute's {@code useAlways} checkboxes (issue #661) against the platform's data
     * tree and EDT's checkbox rule, before anything is written, and appends the prepared change.
     */
    static String prepareUseAlways(EObject target, JsonObject prop,
        PropertyInfo info, List<PreparedChange> out)
    {
        if (!(target instanceof FormAttribute))
        {
            return ToolResult.error("'" + UseAlwaysSupport.PROPERTY + "' is set on a form attribute " //$NON-NLS-1$ //$NON-NLS-2$
                + "('...Form.<Form>.Attribute.<Name>').").toJson(); //$NON-NLS-1$
        }
        FormAttribute attribute = (FormAttribute)target;
        List<UseAlwaysSupport.Request> requests = new ArrayList<>();
        String err = UseAlwaysSupport.parse(attribute.getName(), prop.get(KEY_VALUE), requests);
        List<UseAlwaysSupport.Plan> plans = new ArrayList<>();
        if (err == null)
        {
            err = UseAlwaysSupport.plan(formOf(attribute), attribute, requests, plans);
        }
        if (err != null)
        {
            return ToolResult.error(err).toJson();
        }
        out.add(MetadataFormChanges.useAlways(info.feature, plans));
        return null;
    }

    public static String prepareFieldList(EObject target, String name, JsonObject prop, PropertyInfo info,
        List<PreparedChange> out)
    {
        List<String> fieldIds = new ArrayList<>();
        String refusal = FieldListSupport.resolve(target, info.feature, name, prop.get(KEY_VALUE), fieldIds);
        if (refusal != null)
        {
            return ToolResult.error(refusal).toJson();
        }
        out.add(MetadataFormChanges.fieldList(info.feature, fieldIds));
        return null;
    }

    public static EObject formOf(EObject member)
    {
        EObject current = member;
        while (current != null && !(current instanceof Form))
        {
            current = current.eContainer();
        }
        return current;
    }

    public static String prepareInteger(String name, String value, PropertyInfo info,
        List<PreparedChange> out)
    {
        Integer i = MetadataPropertyValues.parseInteger(value);
        if (i == null)
        {
            return ToolResult.error("'" + value + "' is not a valid integer for '" + name //$NON-NLS-1$ //$NON-NLS-2$
                + "'.").toJson(); //$NON-NLS-1$
        }
        out.add(MetadataValueChanges.scalar(info.feature, i));
        return null;
    }

    /**
     * Validates a {@code LONG} property value and, on success, appends the prepared scalar change as
     * a {@link Long}. Returns an actionable JSON error when the value is fractional or outside the
     * signed 64-bit range, or {@code null} on success.
     */
    static String prepareLong(String name, String value, PropertyInfo info,
        List<PreparedChange> out)
    {
        Long l = MetadataPropertyValues.parseLong(value);
        if (l == null)
        {
            return ToolResult.error("'" + value + "' is not a valid 64-bit integer for '" + name //$NON-NLS-1$ //$NON-NLS-2$
                + "'. Use a whole number from " + Long.MIN_VALUE + " to " + Long.MAX_VALUE + ".").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        out.add(MetadataValueChanges.scalar(info.feature, l));
        return null;
    }

    /**
     * Validates a plain {@code STRING} property (the default value kind) and, on success, appends
     * the prepared scalar change (with the yo-normalization applied) to {@code out}. Returns a
     * JSON error on a missing value, or {@code null} on success. Extracted verbatim from
     * {@link #prepare}.
     */
    static String prepareUuid(String name, String value, PropertyInfo info, List<PreparedChange> out)
    {
        if (value != null)
        {
            try
            {
                UUID uuid = (UUID)EcoreUtil.createFromString(((EAttribute)info.feature).getEAttributeType(), value);
                if (uuid.toString().equalsIgnoreCase(value))
                {
                    out.add(MetadataValueChanges.scalar(info.feature, uuid));
                    return null;
                }
            }
            catch (IllegalArgumentException e)
            {
                // Reject input that the UUID factory cannot parse.
            }
        }
        return ToolResult.error("Invalid UUID '" + value + "' for '" + name
            + "'. Use the 8-4-4-4-12 hexadecimal form, for example 2bc60566-bc4b-4562-93c5-42512dd76d2f. "
            + "Any random UUID can be used as a fresh value.").toJson();
    }

    static String prepareString(String name, String value, PropertyInfo info,
        List<PreparedChange> out, MdNameNormalizer.Report normReport)
    {
        if (value == null || value.isEmpty())
        {
            return requireValueError(name);
        }
        out.add(MetadataValueChanges.scalar(info.feature,
            MetadataPropertyValues.normalizeStringPropertyValue(name, value, normReport)));
        return null;
    }

    /**
     * Validates a {@code LOCALIZED_STRING} property (resolving its synonym language code) and, on
     * success, appends the prepared localized change to {@code out}. Returns a JSON error on failure,
     * or {@code null} on success. Read-only: it only builds and queues the change (no model mutation).
     */
    static String prepareLocalized(PrepareContext ctx, String name, String value, JsonObject prop,
        PropertyInfo info, List<PreparedChange> out, MdNameNormalizer.Report normReport)
    {
        if (value == null || value.isEmpty())
        {
            return requireValueError(name);
        }
        String code;
        try
        {
            // Validate against what the configuration will declare AFTER this batch: an edit that
            // sets a Language's 'languageCode' and a localized value under it must not reject its own
            // second half, and one that RENAMES a code must not accept the code it removes.
            code = ctx.scope.resolveSynonymLanguage(value,
                MetadataPropertyValues.asString(prop.get("language")), "'" + name + "'", ctx.declaredAfterBatch); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        catch (IllegalArgumentException e)
        {
            return ToolResult.error(e.getMessage()).toJson();
        }
        out.add(MetadataValueChanges.localized(info.feature, code, normReport.apply(name, value)));
        return null;
    }

    static String prepareDouble(String name, String value, PropertyInfo info, List<PreparedChange> out)
    {
        try
        {
            double number = new java.math.BigDecimal(value == null ? "" : value.trim()).doubleValue();
            if (Double.isFinite(number))
            {
                out.add(MetadataValueChanges.scalar(info.feature, number));
                return null;
            }
        }
        catch (NumberFormatException invalid)
        {
            // Use the same refusal for malformed and out-of-range values.
        }
        return ToolResult.error("'" + value + "' is invalid for '" + name
            + "'. Supply a finite number, e.g. 90.5.").toJson();
    }
}
