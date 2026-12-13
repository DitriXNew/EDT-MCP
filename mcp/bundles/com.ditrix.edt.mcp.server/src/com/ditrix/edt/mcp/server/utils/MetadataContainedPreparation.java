// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.*;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.QName;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector.PropertyInfo;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Prepares contained values, XDTO package lists and schedules. */
public final class MetadataContainedPreparation
{
    private MetadataContainedPreparation() { }

    /**
     * Validates a {@code MCORE_VALUE_LIST} property and queues an ordered replacement. Configuration
     * XDTO-package targets are reduced to BM ids here; only ids and namespace strings cross into the
     * write phase, where the actual ReferenceValue/StringValue objects are created.
     */
    static String prepareMcoreValueList(MetadataScope scope, String name, JsonObject prop,
        PropertyInfo info, List<PreparedChange> out)
    {
        McoreValueListPreparation prepared = buildMcoreValueListValue(name, prop.get(KEY_VALUE), scope);
        if (prepared.error != null)
        {
            return prepared.error;
        }
        out.add(MetadataCollectionChanges.mcoreValueList(info.feature, prepared.values));
        return null;
    }

    public static McoreValueListPreparation buildMcoreValueListValue(String propertyName, JsonElement raw,
        MetadataScope scope)
    {
        McoreValueListBuilder.Result built = McoreValueListBuilder.build(raw, scope);
        if (built.error != null)
        {
            return McoreValueListPreparation.failed(ToolResult.error("Invalid mcore Value list for " //$NON-NLS-1$
                + "property '" + propertyName + "': " + built.error).toJson()); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return prepareResolvedMcoreValueList(built.items);
    }

    /** Reduces resolved entries to namespace strings and BM ids before leaving the read transaction. */
    public static McoreValueListPreparation prepareResolvedMcoreValueList(
        List<McoreValueListBuilder.Item> items)
    {
        List<McoreValuePreparation> reduced = new ArrayList<>();
        for (McoreValueListBuilder.Item item : items)
        {
            if (item.referenceTarget != null)
            {
                reduced.add(McoreValuePreparation.reference(
                    ((IBmObject)item.referenceTarget).bmGetId()));
            }
            else
            {
                reduced.add(McoreValuePreparation.namespace(item.namespaceUri));
            }
        }
        return McoreValueListPreparation.ok(reduced);
    }

    /**
     * Validates either supported QName wire form and queues a detached mcore QName for attachment in
     * the existing write transaction. Both members/sides are required and must be non-empty.
     */
    static String prepareQName(String name, JsonObject prop, PropertyInfo info,
        List<PreparedChange> out)
    {
        JsonElement raw = prop.get(KEY_VALUE);
        if (MetadataPropertyValues.isMissingOrEmptyString(raw))
        {
            return requireValueError(name);
        }
        ContainedValuePreparation prepared = buildQNameValue(name, raw);
        if (prepared.error != null)
        {
            return prepared.error;
        }
        out.add(MetadataValueChanges.scalar(info.feature, prepared.value));
        return null;
    }

    /**
     * Validates a ScheduledJob's {@code schedule} (issue #1145) into a detached plan; the external top
     * object is attached and filled in the write transaction. An adopted job is refused in v1: EDT's
     * adopted-property state of an external property is unmeasured.
     */
    static String prepareSchedule(EObject target, JsonObject prop, PropertyInfo info, List<PreparedChange> out)
    {
        if (ExtensionServices.isAdopted(target))
        {
            return ToolResult.error("Setting 'schedule' on an adopted ScheduledJob is not supported yet; " //$NON-NLS-1$
                + "set it in the base configuration.").toJson(); //$NON-NLS-1$
        }
        try
        {
            out.add(MetadataValueChanges.schedule(info.feature, ScheduledJobScheduleSupport.parse(prop.get(KEY_VALUE))));
            return null;
        }
        catch (IllegalArgumentException e)
        {
            return ToolResult.error(e.getMessage()).toJson();
        }
    }

    public static ContainedValuePreparation buildQNameValue(String propertyName, JsonElement raw)
    {
        if (raw != null && raw.isJsonObject())
        {
            JsonObject object = raw.getAsJsonObject();
            if (object.size() != 2 || !object.has("name") || !object.has("nsUri")) //$NON-NLS-1$ //$NON-NLS-2$
            {
                return invalidQName(propertyName, raw,
                    "the object form requires exactly the 'name' and 'nsUri' members"); //$NON-NLS-1$
            }
            String name = MetadataPropertyValues.strictString(object.get("name")); //$NON-NLS-1$
            String nsUri = MetadataPropertyValues.strictString(object.get("nsUri")); //$NON-NLS-1$
            if (MetadataPropertyValues.isBlank(name) || MetadataPropertyValues.isBlank(nsUri))
            {
                return invalidQName(propertyName, raw,
                    "the object form requires non-empty string members 'name' and 'nsUri'"); //$NON-NLS-1$
            }
            return qnameValue(name, nsUri);
        }
        return compactQName(propertyName, raw);
    }

    private static ContainedValuePreparation compactQName(String propertyName, JsonElement raw)
    {
        if (raw != null && raw.isJsonPrimitive() && raw.getAsJsonPrimitive().isString())
        {
            String compact = raw.getAsString();
            int close = compact.indexOf('}');
            if (!compact.startsWith("{") || close <= 1 || close == compact.length() - 1) //$NON-NLS-1$
            {
                return invalidQName(propertyName, raw,
                    "the compact form must be '{nsUri}name' with a non-empty namespace URI and name"); //$NON-NLS-1$
            }
            String nsUri = compact.substring(1, close);
            String name = compact.substring(close + 1);
            if (MetadataPropertyValues.isBlank(name) || MetadataPropertyValues.isBlank(nsUri))
            {
                return invalidQName(propertyName, raw,
                    "the compact form must be '{nsUri}name' with a non-empty namespace URI and name"); //$NON-NLS-1$
            }
            return qnameValue(name, nsUri);
        }
        return invalidQName(propertyName, raw,
            "the value is neither a QName object nor a compact string"); //$NON-NLS-1$
    }

    private static ContainedValuePreparation qnameValue(String name, String nsUri)
    {
        QName qname = McoreFactory.eINSTANCE.createQName();
        qname.setName(name);
        qname.setNsUri(nsUri);
        return ContainedValuePreparation.ok(qname);
    }

    static ContainedValuePreparation invalidQName(String propertyName, JsonElement raw,
        String reason)
    {
        String value = raw == null || raw.isJsonNull() ? "null" : raw.toString(); //$NON-NLS-1$
        return ContainedValuePreparation.failed(ToolResult.error("Invalid QName value for property '" //$NON-NLS-1$
            + propertyName + "': " + value + "; " + reason + ". Use either " //$NON-NLS-1$ //$NON-NLS-2$
            + "{\"name\":\"string\",\"nsUri\":\"http://www.w3.org/2001/XMLSchema\"} or " //$NON-NLS-1$
            + "\"{http://www.w3.org/2001/XMLSchema}string\".").toJson()); //$NON-NLS-1$
    }
}
