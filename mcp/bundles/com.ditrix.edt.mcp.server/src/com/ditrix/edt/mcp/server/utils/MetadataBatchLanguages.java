// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.*;

import java.util.ArrayList;
import java.util.List;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.Language;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.google.gson.JsonObject;

/** Computes the language order after a batch of language edits. */
final class MetadataBatchLanguages
{
    private MetadataBatchLanguages() {}

    static List<String> declaredCodesAfterBatch(Configuration config, MdObject target,
        List<JsonObject> properties)
    {
        if (config == null || !(target instanceof Language) || properties == null)
        {
            return List.of();
        }
        String newCode = lastLanguageCode(properties);
        if (newCode == null)
        {
            return List.of();
        }
        return codesAfterRename(config, (Language)target, newCode);
    }

    private static List<String> codesAfterRename(Configuration config, Language target, String newCode)
    {
        List<String> codes = new ArrayList<>();
        boolean targetSeen = false;
        String defaultAfter = null;
        Language defaultLanguage = config.getDefaultLanguage();
        for (Language lang : config.getLanguages())
        {
            if (lang == null)
            {
                continue;
            }
            boolean isTarget = sameLanguage(lang, target);
            targetSeen |= isTarget;
            String code = isTarget ? newCode : lang.getLanguageCode();
            if (isDefaultLanguage(defaultLanguage, lang))
            {
                defaultAfter = code;
            }
            if (code != null && !code.isEmpty() && !codes.contains(code))
            {
                codes.add(code);
            }
        }
        orderLanguageCodes(codes, targetSeen, newCode, defaultAfter);
        return codes;
    }

    private static void orderLanguageCodes(List<String> codes, boolean targetSeen, String newCode, String defaultAfter)
    {
        if (!targetSeen && !codes.contains(newCode))
        {
            codes.add(newCode);
        }
        // The DEFAULT language's post-edit code goes FIRST: it is what a localized value with no
        // explicit 'language' must fall back to once the batch has renamed the old default code
        // away. Counting what is left cannot answer that - a second, untouched language leaves two
        // codes and neither of them is "the default" by position alone.
        if (defaultAfter != null && !defaultAfter.isEmpty() && codes.remove(defaultAfter))
        {
            codes.add(0, defaultAfter);
        }
    }

    private static String lastLanguageCode(List<JsonObject> properties)
    {
        String newCode = null;
        for (JsonObject prop : properties)
        {
            if ("languageCode".equalsIgnoreCase(MetadataPropertyValues.asString(prop.get("name")))) //$NON-NLS-1$ //$NON-NLS-2$
            {
                String value = MetadataPropertyValues.asString(prop.get(KEY_VALUE));
                if (value != null && !value.isEmpty())
                {
                    newCode = value;
                }
            }
        }
        return newCode;
    }

    /** Whether {@code lang} IS the configuration's default language (by identity, else by name). */
    static boolean isDefaultLanguage(Language defaultLanguage, Language lang)
    {
        if (defaultLanguage == null || lang == null)
        {
            return false;
        }
        return sameLanguage(defaultLanguage, lang);
    }

    private static boolean sameLanguage(Language first, Language second)
    {
        return first == second || first.getName() != null && first.getName().equals(second.getName());
    }
}
