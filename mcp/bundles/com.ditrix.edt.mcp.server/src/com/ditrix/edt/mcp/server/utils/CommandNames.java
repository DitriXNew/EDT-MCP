/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/** Canonical command FQNs and localized command kind tokens. */
final class CommandNames
{
    private CommandNames() { }

    private static final String STANDARD_COMMAND_TOKEN = "StandardCommand"; //$NON-NLS-1$

    private static final Set<String> STANDARD_COMMAND_TOKENS = new LinkedHashSet<>(java.util.Arrays.asList(
        "standardcommand", "standardcommands", //$NON-NLS-1$ //$NON-NLS-2$
        MetadataLanguageUtils.cp(0x0441, 0x0442, 0x0430, 0x043d, 0x0434, 0x0430, 0x0440, 0x0442, 0x043d, 0x0430,
            0x044f, 0x043a, 0x043e, 0x043c, 0x0430, 0x043d, 0x0434, 0x0430),
        MetadataLanguageUtils.cp(0x0441, 0x0442, 0x0430, 0x043d, 0x0434, 0x0430, 0x0440, 0x0442, 0x043d, 0x044b,
            0x0435, 0x043a, 0x043e, 0x043c, 0x0430, 0x043d, 0x0434, 0x044b)));

    /**
     * Canonicalizes a command FQN: the leading type token to its English singular, a
     * {@code StandardCommand} token and a nested kind token (e.g. {@code Command}) to English. Names
     * are kept verbatim.
     *
     * @param fqn the requested command FQN
     * @return the canonical form, or {@code null} for a blank / single-segment value
     */
    static String normalizeCommandFqn(String fqn)
    {
        if (fqn == null)
        {
            return null;
        }
        String[] parts = fqn.trim().split("\\.", -1); //$NON-NLS-1$
        if (parts.length < 2)
        {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++)
        {
            String part = parts[i].trim();
            if (i == 0)
            {
                String english = MetadataTypeUtils.toEnglishSingular(part);
                part = english != null ? english : part;
            }
            else if (i % 2 == 0)
            {
                part = canonicalKindToken(part);
            }
            if (i > 0)
            {
                sb.append('.');
            }
            sb.append(part);
        }
        return sb.toString();
    }

    private static String canonicalKindToken(String token)
    {
        if (STANDARD_COMMAND_TOKENS.contains(token.toLowerCase(Locale.ROOT)))
        {
            return STANDARD_COMMAND_TOKEN;
        }
        MetadataTypeUtils.NestedKindInfo kind = MetadataTypeUtils.resolveNestedKind(token);
        return kind != null ? kind.getEnglish() : token;
    }
}
