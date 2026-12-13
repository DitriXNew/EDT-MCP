/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormElementWriter.Kind;
import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Maps English and Russian singular and plural form member tokens to their kind. */
public final class FormKindTokens
{
    private FormKindTokens()
    {
    }

    /**
     * Whether a kind token addresses an attribute COLUMN (English or Russian, case-insensitive) - the
     * leaf of a {@code ...Attribute.Table.Column.Name} FQN (issue #295).
     *
     * @param token the raw kind token from the FQN
     * @return {@code true} for Column / Columns / kolonka / kolonki
     */
    public static boolean isColumnToken(String token)
    {
        // Answered by the SAME token table every other kind is resolved through, not by a private
        // list of literals - the anti-drift seam #342 introduced for exactly this class of predicate
        // (a spelling the catalogue gained and a predicate did not became an address the tool
        // documents and then refuses).
        return kindForToken(token) == Kind.COLUMN;
    }

    /** Whether a kind token addresses an event Handler (English or Russian, case-insensitive). */
    public static boolean isHandlerToken(String token)
    {
        return FormMemberAddress.isNestedKind(token, "Handler"); //$NON-NLS-1$
    }

    /**
     * The FQN kind tokens accepted for each {@link Kind}: the English spelling(s) and the Russian
     * one, all lowercase (the form {@link #kindForToken} normalizes its input to). THE single source
     * of both the lookup and {@link #tokensForKind}, so what is accepted and what is exported cannot
     * drift apart.
     */
    private static final Map<Kind, List<String>> KIND_TOKENS;

    /** Reverse index of {@link #KIND_TOKENS}: lowercase token -&gt; the kind it addresses. */
    private static final Map<String, Kind> KIND_BY_TOKEN;

    static
    {
        Map<Kind, List<String>> tokens = new EnumMap<>(Kind.class);
        // Singular AND plural, in BOTH languages. The bilingual alias catalogue this addressing is
        // advertised through (MetadataTypeUtils' nested kinds) accepts all four spellings of every
        // form kind, so accepting fewer here made the tool reject an address it documents:
        // '...Form.ItemForm.Fields.Price' resolved the element by name and was then rejected on its
        // KIND, sending a real field to objectsNotFound. MetadataTypeUtilsTest pins the two
        // catalogues against each other in BOTH directions so they cannot drift again.
        tokens.put(Kind.ATTRIBUTE, tokenList("attribute", FEATURE_ATTRIBUTES, //$NON-NLS-1$
            RU_ATTRIBUTE, RU_ATTRIBUTES));
        tokens.put(Kind.COMMAND, tokenList("command", "commands", RU_COMMAND, RU_COMMANDS)); //$NON-NLS-1$ //$NON-NLS-2$
        tokens.put(Kind.GROUP, tokenList(FEATURE_GROUP, "groups", RU_GROUP, RU_GROUPS)); //$NON-NLS-1$
        tokens.put(Kind.DECORATION, tokenList("decoration", "decorations", //$NON-NLS-1$ //$NON-NLS-2$
            RU_DECORATION, RU_DECORATIONS));
        tokens.put(Kind.FIELD, tokenList("field", "fields", RU_FIELD, RU_FIELDS)); //$NON-NLS-1$ //$NON-NLS-2$
        tokens.put(Kind.BUTTON, tokenList("button", "buttons", RU_BUTTON, RU_BUTTONS)); //$NON-NLS-1$ //$NON-NLS-2$
        tokens.put(Kind.TABLE, tokenList("table", "tables", RU_TABLE, RU_TABLES)); //$NON-NLS-1$ //$NON-NLS-2$
        // A COLUMN is a DATA kind, not a visual one - it is the leaf of '...Attribute.T.Column.C'
        // (issue #295) - but it is addressed by the same token grammar, so it belongs in the same
        // table rather than in a predicate of its own (issue #295 review / #342 merge).
        tokens.put(Kind.COLUMN, tokenList("column", FEATURE_COLUMNS, RU_COLUMN, RU_COLUMNS)); //$NON-NLS-1$
        // A PARAMETER is the form's other NON-item data member, alongside attributes and
        // commands: it lives in the form's own parameters containment, never in the items tree
        // (issue #396).
        tokens.put(Kind.PARAMETER, tokenList("parameter", FEATURE_PARAMETERS, //$NON-NLS-1$
            RU_PARAMETER, RU_PARAMETERS));
        Map<String, Kind> byToken = new HashMap<>();
        for (Map.Entry<Kind, List<String>> entry : tokens.entrySet())
        {
            for (String token : entry.getValue())
            {
                byToken.put(token, entry.getKey());
            }
        }
        KIND_TOKENS = Collections.unmodifiableMap(tokens);
        KIND_BY_TOKEN = Collections.unmodifiableMap(byToken);
    }

    /** One kind's accepted tokens, lowercased and made immutable. */
    private static List<String> tokenList(String... tokens)
    {
        List<String> lower = new ArrayList<>(tokens.length);
        for (String token : tokens)
        {
            lower.add(token.toLowerCase(Locale.ROOT));
        }
        return Collections.unmodifiableList(lower);
    }

    /**
     * Resolves a form-member FQN kind token (English or Russian, case-insensitive) to a {@link Kind},
     * or {@code null} if it is not a supported form-element kind.
     */
    public static Kind kindForToken(String token)
    {
        // Locale.ROOT, not the default locale: under a Turkish/Azeri locale the default lowercasing
        // turns the 'I' of 'FIELD' into a DOTLESS lowercase i, which matches no catalogue key.
        // That used to be harmless (an unknown token still fell through to the by-name item
        // search); since the kind became decisive it would REJECT a valid address (issue #343).
        return token == null ? null : KIND_BY_TOKEN.get(token.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * The FQN kind tokens this writer accepts for {@code kind} - every spelling
     * {@link #kindForToken} resolves to it, English and Russian, lowercase.
     *
     * <p>Exported so a consistency test can walk {@link Kind#values()} and assert the bilingual
     * coverage of EVERY kind against {@code MetadataTypeUtils}' nested-kind alias catalogue (the one
     * the marker-location filter translates a form address with). A hand-written list of kinds
     * cannot notice a kind added later; walking the enum can.</p>
     *
     * @param kind the kind, may be {@code null}
     * @return the accepted tokens (never {@code null}; empty for an unknown kind)
     */
    public static List<String> tokensForKind(Kind kind)
    {
        List<String> tokens = kind == null ? null : KIND_TOKENS.get(kind);
        return tokens == null ? Collections.<String> emptyList() : tokens;
    }
}
