/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.List;
import java.util.Locale;

import com.ditrix.edt.mcp.server.protocol.JsonNumbers;

/** Resolves an absolute or sibling-relative insertion index before mutating the source list. */
public final class FormMovePosition
{
    private FormMovePosition()
    {
    }


    /** Position spec prefixes (the integer / {@code first} / {@code last} forms have no prefix). */
    private static final String POS_FIRST = "first"; //$NON-NLS-1$
    private static final String POS_LAST = "last"; //$NON-NLS-1$
    private static final String POS_BEFORE = "before:"; //$NON-NLS-1$
    private static final String POS_AFTER = "after:"; //$NON-NLS-1$

    /**
     * Resolves a requested {@code position} into a 0-based insertion index in a destination list whose
     * sibling names are {@code destNames} (already EXCLUDING the moved item). The {@code first} /
     * {@code last} / {@code before:<name>} / {@code after:<name>} forms are name-relative; a plain
     * integer is the desired FINAL index as-is. Pure (no model dependency) so it is unit-testable.
     *
     * @param position the position spec, or {@code null} / blank / {@code last} for the end
     * @param destNames the destination sibling names in order (without the moved item)
     * @param movedName the moved item's name (a {@code before:}/{@code after:} reference to it is rejected)
     * @return the 0-based insertion index
     * @throws RuntimeException with a user-facing message on a malformed spec or unknown sibling
     */
    public static int resolveMovePosition(String position, List<String> destNames, String movedName)
    {
        if (position == null || position.isEmpty() || POS_LAST.equalsIgnoreCase(position))
        {
            return destNames.size();
        }
        if (POS_FIRST.equalsIgnoreCase(position))
        {
            return 0;
        }
        String lower = position.toLowerCase(Locale.ROOT);
        if (lower.startsWith(POS_BEFORE))
        {
            return indexOfSibling(destNames, position.substring(POS_BEFORE.length()).trim(), movedName);
        }
        if (lower.startsWith(POS_AFTER))
        {
            return indexOfSibling(destNames, position.substring(POS_AFTER.length()).trim(), movedName) + 1;
        }
        return numericPosition(position);
    }

    private static int numericPosition(String position)
    {
        Integer idx = JsonNumbers.parseIntegralInt(position);
        if (idx == null)
        {
            throw Refusals.argument("Invalid position '" + position //$NON-NLS-1$
                + "'. Expected an integer index, 'first', 'last', 'before:<name>' or 'after:<name>'."); //$NON-NLS-1$
        }
        if (idx.intValue() < 0)
        {
            throw Refusals.argument("Invalid position index '" + JsonNumbers.canonicalIntegerText(position) //$NON-NLS-1$
                + "': must be zero or positive."); //$NON-NLS-1$
        }
        return idx.intValue();
    }

    /** The 0-based index of {@code sibling} in {@code destNames} (case-insensitive), or throws. */
    private static int indexOfSibling(List<String> destNames, String sibling, String movedName)
    {
        if (sibling.isEmpty())
        {
            throw Refusals.argument("Position reference is missing a sibling name " //$NON-NLS-1$
                + "(use 'before:<name>' or 'after:<name>')."); //$NON-NLS-1$
        }
        if (sibling.equalsIgnoreCase(movedName))
        {
            throw Refusals.argument("Position cannot reference the moved item itself: '" //$NON-NLS-1$
                + sibling + "'."); //$NON-NLS-1$
        }
        for (int i = 0; i < destNames.size(); i++)
        {
            if (sibling.equalsIgnoreCase(destNames.get(i)))
            {
                return i;
            }
        }
        throw Refusals.argument("Sibling '" + sibling //$NON-NLS-1$
            + "' not found in the destination container."); //$NON-NLS-1$
    }
}
