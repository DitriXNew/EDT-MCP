/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com._1c.g5.v8.dt.dcs.model.settings.SettingsVariant;
import com._1c.g5.v8.dt.dcs.model.settings.UserField;

/** Protects references to user fields omitted from a replacement. */
final class DcsSettingsReferences
{
    private DcsSettingsReferences() {}

    /**
     * Refuses every settings mutation whose resulting tree omits an existing user-field identity
     * while retaining a node that still refers to it. Comparing the planned tree, rather than a
     * verb-specific body shape, covers exact renames, holder removal/replacement, and authoritative
     * replacement of a whole settings object with the same rule.
     */
    static String omittedUserFieldReferenceError(DataCompositionSettings existing,
        DataCompositionSettings retained, String settingsRootAddress)
    {
        if (existing == null || retained == null || settingsRootAddress == null
            || existing.getUserFields() == null)
        {
            return null;
        }
        Set<String> retainedIdentities = new LinkedHashSet<>();
        if (retained.getUserFields() != null)
        {
            for (UserField field : retained.getUserFields().getItems())
            {
                String identity = field.getDataPath();
                if (identity != null && !identity.isEmpty())
                {
                    retainedIdentities.add(identity);
                }
            }
        }

        return checkOmittedFields(existing, retained, settingsRootAddress, retainedIdentities);
    }

    private static String checkOmittedFields(DataCompositionSettings existing,
        DataCompositionSettings retained, String settingsRootAddress, Set<String> retainedIdentities)
    {
        List<UserField> existingFields = existing.getUserFields().getItems();
        for (int i = 0; i < existingFields.size(); i++)
        {
            String identity = existingFields.get(i).getDataPath();
            if (identity == null || identity.isEmpty() || retainedIdentities.contains(identity))
            {
                continue;
            }
            DcsAddress target = userFieldAddress(settingsRootAddress, i);
            String error = DcsMutationGuard.referenceError(retained, settingsRootAddress, target,
                TYPE_USER_FIELD, identity);
            if (error != null) return error;
        }
        return null;
    }

    static String omittedSchemaSettingsReferenceError(DataCompositionSchema existing,
        DataCompositionSettings retainedDefault, List<SettingsVariant> retainedVariants,
        String rootFqn)
    {
        String defaultAddress = DcsAddress.render(rootFqn,
            Collections.singletonList("defaultSettings")); //$NON-NLS-1$
        String error = omittedUserFieldReferenceError(existing.getDefaultSettings(),
            retainedDefault, defaultAddress);
        if (error != null) return error;

        for (SettingsVariant existingVariant : existing.getSettingsVariants())
        {
            String name = existingVariant.getName();
            if (name == null || name.isEmpty()) continue;
            List<Integer> matches = DcsVariantTargets.findVariants(retainedVariants, name);
            if (matches.size() == 1)
            {
                List<String> segments = new ArrayList<>(Arrays.asList("variants", name, "settings")); //$NON-NLS-1$ //$NON-NLS-2$
                String settingsAddress = DcsAddress.render(rootFqn, segments);
                error = omittedUserFieldReferenceError(existingVariant.getSettings(),
                    retainedVariants.get(matches.get(0).intValue()).getSettings(), settingsAddress);
                if (error != null) return error;
            }
        }
        return null;
    }

    private static DcsAddress userFieldAddress(String settingsRootAddress, int index)
    {
        DcsAddress.ParseResult parsed = DcsAddress.parse(settingsRootAddress);
        List<String> segments = new ArrayList<>(parsed.address().segments());
        segments.add("userFields"); //$NON-NLS-1$
        segments.add(KEY_ITEMS);
        segments.add(Integer.toString(index));
        return DcsAddress.parse(DcsAddress.render(parsed.address().rootFqn(), segments)).address();
    }

    static String schemaSettingsRootAddress(DcsAddress address, List<String> relative)
    {
        List<String> segments = address.segments();
        int prefixSize = segments.size() - relative.size();
        if (prefixSize <= 0)
        {
            return DcsAddress.render(address.rootFqn(),
                Collections.singletonList("defaultSettings")); //$NON-NLS-1$
        }
        return DcsAddress.render(address.rootFqn(), segments.subList(0, prefixSize));
    }

    static String dynamicListSettingsRootAddress(DcsAddress address)
    {
        return DcsAddress.render(address.rootFqn(), Collections.singletonList("listSettings")); //$NON-NLS-1$
    }
}
