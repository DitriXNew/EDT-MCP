/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.utils.MetadataPropertyValues.asString;

import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.UseAlwaysSupport;
import com.google.gson.JsonObject;

public final class FormBatchRules
{
    private FormBatchRules() { }

    /**
     * Refuses {@code useAlways} batched with an attribute retype: the checkboxes are validated against
     * the type the attribute has BEFORE the batch, so the retype must come first, in its own call.
     * Package-visible for the headless test.
     */
    public static String useAlwaysWithRetypeError(List<JsonObject> properties)
    {
        boolean useAlways = false;
        boolean retype = false;
        for (JsonObject prop : properties)
        {
            String name = prop == null ? null : asString(prop.get("name")); //$NON-NLS-1$
            useAlways = useAlways || UseAlwaysSupport.PROPERTY.equalsIgnoreCase(name);
            retype = retype || ModifyMetadataService.PROP_VALUE_TYPE.equalsIgnoreCase(name) || "type".equalsIgnoreCase(name); //$NON-NLS-1$
        }
        return useAlways && retype
            ? ToolResult.error("'" + UseAlwaysSupport.PROPERTY + "' cannot be combined with a 'type' / " //$NON-NLS-1$ //$NON-NLS-2$
                + "'valueType' change in one call: the checkboxes are checked against the attribute's " //$NON-NLS-1$
                + "current type. Change the type first, then set '" + UseAlwaysSupport.PROPERTY //$NON-NLS-1$
                + "' in a separate call.").toJson() //$NON-NLS-1$
            : null;
    }

    /**
     * Rejects a form-member modify that UNSAFELY combines a classifier change - a group's / field's /
     * decoration's {@code type}, or an ATTRIBUTE's {@code valueType}, each of which decides which
     * concrete {@code <extInfo>} EClass applies - with a
     * property that lives on that nested {@code <extInfo>}, in the SAME call. The extInfo props are
     * classified / validated against the PRE-change type's extInfo EClass (in {@link FormPropertyReceiver#resolveFormHolder}),
     * so applying both in one transaction is order-dependent and unsafe:
     * <ul>
     * <li>{@code type} first &rarr; {@link com.ditrix.edt.mcp.server.utils.FormItemPairing#ensureExtInfo} creates the NEW type's extInfo
     * EClass and the extInfo {@code eSet} throws {@link IllegalArgumentException} on a feature the new
     * EClass lacks (surfaced as an opaque "Failed to modify form member");</li>
     * <li>the extInfo prop first &rarr; the re-pairing replaces the holder it was just written to, so the
     * property is DISCARDED while still being reported as applied (and, before the re-pairing existed, a
     * stale-typed extInfo was force-exported onto a now-differently typed element - a silent
     * inconsistency EDT serialization rejects).</li>
     * </ul>
     * The {@code type} change must be a SEPARATE call so the extInfo is re-resolved against the new type.
     * Detection is fully reflective (the direct-vs-extInfo routing from {@link FormPropertyReceiver#resolveFormHolder} plus the
     * normalized property name); an mdclass object has no extInfo so this is a no-op there.
     * Package-visible so it is unit-testable headlessly. Returns a ready JSON error to reject, or
     * {@code null} when the batch is safe.
     */
    public static String formTypeExtInfoComboError(EObject member, List<JsonObject> properties)
    {
        int directTypeChanges = 0;
        String typeName = null;
        boolean hasExtInfoChange = false;
        for (JsonObject prop : properties)
        {
            String name = asString(FormMemberPreparation.normalizeFormProperty(member, prop).get("name")); //$NON-NLS-1$
            if (name == null || name.isEmpty())
            {
                continue;
            }
            if (FormPropertyReceiver.resolveFormHolder(member, name).onExtInfo)
            {
                hasExtInfoChange = true;
            }
            else if (isFormTypeProperty(name))
            {
                // BOTH spellings, because a form ATTRIBUTE has no `type` feature: normalizeFormProperty
                // has already rewritten its `type` to `valueType` by the time this reads the name, and a
                // guard that only knew the enum spelling let the attribute case straight through
                // (issue #369 review). A value type decides the ext-info exactly as an item's enum does.
                directTypeChanges++;
                typeName = name;
            }
        }
        if (directTypeChanges > 1)
        {
            // Each write rebuilds the ext-info, so an intermediate value would drop what the final
            // one keeps, while the retype gate and the guards judge a state the batch never reaches.
            return ToolResult.error("A form member's '" + typeName + "' can be set only ONCE per " //$NON-NLS-1$ //$NON-NLS-2$
                + "call: each write rebuilds its <extInfo>, so an intermediate value would drop what " //$NON-NLS-1$
                + "the final one keeps (a ValueList's item type, a Pages group's event handlers). " //$NON-NLS-1$
                + "Pass only the final value.").toJson(); //$NON-NLS-1$
        }
        boolean hasDirectTypeChange = directTypeChanges > 0;
        if (hasDirectTypeChange && hasExtInfoChange)
        {
            return ToolResult.error("Changing a form member's 'type' cannot be combined with a " //$NON-NLS-1$
                + "property that lives on its <extInfo> in the same call, because the 'type' decides " //$NON-NLS-1$
                + "which extInfo applies: on an ITEM that is a layout property (e.g. 'group' / " //$NON-NLS-1$
                + "'united' / 'showLeftMargin' / 'throughAlign' / 'currentRowUse' / 'representation'), " //$NON-NLS-1$
                + "on an ATTRIBUTE a type-specific one (e.g. a ValueList's 'itemValueType'). Change " //$NON-NLS-1$
                + "the 'type' first, then set the extInfo properties in a separate call.").toJson(); //$NON-NLS-1$
        }
        return null;
    }

    static boolean isFormTypeProperty(String name)
    {
        return "type".equalsIgnoreCase(name) || ModifyMetadataService.PROP_VALUE_TYPE.equalsIgnoreCase(name); //$NON-NLS-1$
    }
}
