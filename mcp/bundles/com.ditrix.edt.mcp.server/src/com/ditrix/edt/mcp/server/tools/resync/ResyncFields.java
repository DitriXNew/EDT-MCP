/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.resync;

/** Resync request keys and row fields used across the export barrier. */
public final class ResyncFields
{
    private ResyncFields()
    {
    }

    /** Param: opt-in flag to remove dangling/orphaned references from Configuration.mdo. */
    public static final String KEY_CLEAN_DANGLING_REFERENCES = "cleanDanglingReferences"; //$NON-NLS-1$

    /** Param: opt-in flag to remove role-rights entries whose target is proven absent. */
    public static final String KEY_CLEAN_ORPHAN_ROLE_RIGHTS = "cleanOrphanRoleRights"; //$NON-NLS-1$

    /** Param: opt-in flag to force-export every top object instead of the missing subset. */
    public static final String KEY_FULL_EXPORT = "fullExport"; //$NON-NLS-1$

    /** Param: required confirmation that a {@code fullExport} may overwrite on-disk edits. */
    public static final String KEY_OVERWRITE_DISK_EDITS = "overwriteDiskEdits"; //$NON-NLS-1$

    /** Param: opt-in flag to schedule a full project revalidation after the export. */
    public static final String KEY_REVALIDATE = "revalidate"; //$NON-NLS-1$

    /** Param: FQNs of top objects or forms to re-save from the model without changing them. */
    public static final String KEY_OBJECTS = "objects"; //$NON-NLS-1$

    /** Result: the per-object outcome of a scoped re-save. */
    public static final String KEY_RESAVED = "resaved"; //$NON-NLS-1$

    /** Transit fields of a {@link #KEY_RESAVED} row: the file's state before the export. */
    public static final String PREVIOUS_MODIFIED = "previousModified"; //$NON-NLS-1$
    public static final String PREVIOUS_SIZE = "previousSize"; //$NON-NLS-1$

    /** Cap on how many FQNs are listed back in the JSON to keep responses bounded. */
    public static final int MAX_LISTED_FQNS = 500;
}
