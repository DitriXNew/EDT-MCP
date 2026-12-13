/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import com._1c.g5.v8.dt.metadata.common.AccountType;

/** Matches bilingual account type names using exact tokens. */
final class PredefinedAccountTypes
{
    private PredefinedAccountTypes()
    {
    }

    // The Russian AccountType aliases, built from lowercase Unicode code points so this source stays
    // ASCII (the same non-UTF-8 Tycho-build guard the Russian FQN kind tokens above use). Matched by
    // EXACT (trimmed, lower-cased) token, NEVER contains() - see RU_ACTIVE / RU_PASSIVE below.
    private static final String RU_ACTIVE =
        MetadataLanguageUtils.cp(0x0430, 0x043a, 0x0442, 0x0438, 0x0432, 0x043d, 0x044b, 0x0439);

    private static final String RU_PASSIVE =
        MetadataLanguageUtils.cp(0x043f, 0x0430, 0x0441, 0x0441, 0x0438, 0x0432, 0x043d, 0x044b, 0x0439);

    /**
     * The accepted {@code accountType} tokens, mapped by their EXACT (trimmed, lower-cased) spelling to
     * the platform {@link AccountType} enum literal. Bilingual: the English enum tokens plus the Russian
     * account-type names (built via {@code \\uXXXX} code points). Matched by exact key, never by
     * {@code contains()} (a {@code contains} match would let "activepassivextra" resolve to a real type).
     */
    private static final Map<String, AccountType> ACCOUNT_TYPE_TOKENS = buildAccountTypeTokens();

    private static Map<String, AccountType> buildAccountTypeTokens()
    {
        Map<String, AccountType> m = new LinkedHashMap<>();
        m.put("active", AccountType.ACTIVE); //$NON-NLS-1$
        m.put(RU_ACTIVE, AccountType.ACTIVE);
        m.put("passive", AccountType.PASSIVE); //$NON-NLS-1$
        m.put(RU_PASSIVE, AccountType.PASSIVE);
        m.put("active_passive", AccountType.ACTIVE_PASSIVE); //$NON-NLS-1$
        m.put("activepassive", AccountType.ACTIVE_PASSIVE); //$NON-NLS-1$
        m.put(RU_ACTIVE + "/" + RU_PASSIVE, AccountType.ACTIVE_PASSIVE); //$NON-NLS-1$
        m.put(RU_ACTIVE + RU_PASSIVE, AccountType.ACTIVE_PASSIVE);
        return m;
    }

    /** Resolves an {@code accountType} token to the platform enum, EXACT (never contains()), or {@code null}. */
    static AccountType resolveAccountType(String token)
    {
        if (token == null)
        {
            return null;
        }
        return ACCOUNT_TYPE_TOKENS.get(token.trim().toLowerCase(Locale.ROOT));
    }
}
