/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

/** Which text matches of the old name a rename changes: the {@code textOccurrences} values. */
public enum RenameTextPolicy
{
    /** Every text match but the ordinary words, {@link RenameTextOccurrences#KIND_WORD}. */
    QUALIFIED("qualified"), //$NON-NLS-1$
    /** Every text match EDT finds, as its rename dialog does. */
    INCLUDE("include"), //$NON-NLS-1$
    /** No text match. */
    EXCLUDE("exclude"); //$NON-NLS-1$

    public static final RenameTextPolicy DEFAULT = QUALIFIED;

    private final String id;

    RenameTextPolicy(String id)
    {
        this.id = id;
    }

    /** The value on the wire and in the signed plan. */
    public String id()
    {
        return id;
    }

    /** The policy with this wire value, or {@code null}. */
    static RenameTextPolicy of(String id)
    {
        for (RenameTextPolicy policy : values())
        {
            if (policy.id.equals(id))
            {
                return policy;
            }
        }
        return null;
    }

    /** Whether the policy itself switches off a change of this kind; a non-text kind never is. */
    boolean skips(String kind)
    {
        return RenameTextOccurrences.isText(kind)
            && (this == EXCLUDE || this == QUALIFIED && RenameTextOccurrences.KIND_WORD.equals(kind));
    }
}
