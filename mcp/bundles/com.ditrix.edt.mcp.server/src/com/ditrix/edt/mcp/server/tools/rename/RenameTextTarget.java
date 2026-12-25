/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;

/**
 * The rename target as text can spell it: its old name, and what has to stand before the name (or, for a
 * common module, after it) for the text to name this target and not just contain the same word.
 */
final class RenameTextTarget
{
    private static final String COMMON_MODULE = "CommonModule"; //$NON-NLS-1$

    private final String name;
    /** The kind token of the address, right before the name: a type for a top object. */
    private final String kind;
    /** The name of the object or member that holds a member; {@code null} for a top object. */
    private final String owner;

    /** @param fqn the normalized address of the target: {@code Type.Name}, then {@code .Kind.Name} pairs */
    RenameTextTarget(String fqn)
    {
        String[] segments = fqn.split("\\."); //$NON-NLS-1$
        int last = segments.length - 1;
        name = segments[last];
        kind = last > 0 ? segments[last - 1] : ""; //$NON-NLS-1$
        owner = last > 2 ? segments[last - 2] : null;
    }

    /** Whether the old name stands at {@code offset}, ignoring case. */
    boolean isAt(String text, int offset)
    {
        return offset >= 0 && text.regionMatches(true, offset, name, 0, name.length());
    }

    /** Whether the name at {@code offset} is written as part of the target's own dotted name. */
    boolean isQualifiedAt(String text, int offset)
    {
        String before = tokenBefore(text, offset);
        if (owner == null)
        {
            return kind.equalsIgnoreCase(leadingType(before)) || COMMON_MODULE.equalsIgnoreCase(kind)
                && before.isEmpty() && isMemberAccess(text, offset + name.length());
        }
        return owner.equalsIgnoreCase(before)
            || isSameKind(before) && owner.equalsIgnoreCase(tokenBefore(text, offset - before.length() - 1));
    }

    /**
     * The metadata type a token starts with, in either language: a type or a collection as it is written
     * ({@code Catalog}, {@code Catalogs}) or a type derived from it ({@code CatalogRef}). The longest type wins,
     * so {@code DocumentJournalRef} is a journal, not a document.
     */
    private static String leadingType(String token)
    {
        String type = null;
        for (int end = token.length(); end > 0 && type == null; end--)
        {
            type = MetadataTypeUtils.toEnglishSingular(token.substring(0, end));
        }
        return type;
    }

    private boolean isSameKind(String token)
    {
        MetadataTypeUtils.NestedKindInfo known = MetadataTypeUtils.resolveNestedKind(token);
        return kind.equalsIgnoreCase(token) || known != null && known == MetadataTypeUtils.resolveNestedKind(kind);
    }

    /** The identifier joined to {@code offset} by a dot, or an empty string. */
    private static String tokenBefore(String text, int offset)
    {
        int end = offset - 1;
        if (end < 0 || text.charAt(end) != '.')
        {
            return ""; //$NON-NLS-1$
        }
        int start = end;
        while (start > 0 && isNamePart(text.charAt(start - 1)))
        {
            start--;
        }
        return text.substring(start, end);
    }

    private static boolean isMemberAccess(String text, int end)
    {
        return end + 1 < text.length() && text.charAt(end) == '.' && isNamePart(text.charAt(end + 1))
            && !Character.isDigit(text.charAt(end + 1));
    }

    private static boolean isNamePart(char value)
    {
        return Character.isLetterOrDigit(value) || value == '_';
    }
}
