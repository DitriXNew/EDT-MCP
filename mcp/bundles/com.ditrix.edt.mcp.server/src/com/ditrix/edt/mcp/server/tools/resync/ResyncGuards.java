/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.resync;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** Rejects conflicting or unconfirmed writes before any project lookup. */
public final class ResyncGuards
{
    private ResyncGuards()
    {
    }

    public static String validate(Map<String, String> params, List<String> objects, boolean fullExport,
        boolean cleanDangling, boolean cleanOrphanRights, boolean overwriteDiskEdits)
    {
        if (params.get(ResyncFields.KEY_OBJECTS) != null)
        {
            String objectsError = objectsGuardError(objects, fullExport, cleanDangling, cleanOrphanRights,
                overwriteDiskEdits);
            if (objectsError != null)
            {
                return objectsError;
            }
        }
        // Guard is an early-return BEFORE any BM read (unattended-safe): an unconfirmed fullExport
        // is rejected without touching the model. Only gates fullExport - the default missing-only
        // resync and cleanDanglingReferences paths are unaffected.
        return fullExportGuardError(fullExport, overwriteDiskEdits);
    }

    /**
     * The confirm guard for {@code fullExport}: a full export re-serializes EVERY
     * {@code .mdo} from the in-memory model and would OVERWRITE any edits made
     * directly on disk, so it must be explicitly confirmed with
     * {@code overwriteDiskEdits=true}. Returns the JSON error to short-circuit
     * the resync request with when a {@code fullExport} was requested without
     * that confirmation, otherwise {@code null} (the call proceeds).
     * <p>
     * Pure and package-private so the gate can be unit-tested headlessly. It is a
     * pre-BM early return, so an unconfirmed {@code fullExport} never touches the
     * model (unattended-safe). Only {@code fullExport} is gated: the default
     * missing-only resync and the {@code cleanDanglingReferences} path both pass
     * {@code fullExport=false} and are never blocked.
     *
     * @param fullExport whether a full export of every top object was requested
     * @param overwriteDiskEdits whether the caller confirmed overwriting on-disk edits
     * @return the JSON error when the guard rejects, otherwise {@code null}
     */
    public static String fullExportGuardError(boolean fullExport, boolean overwriteDiskEdits)
    {
        if (fullExport && !overwriteDiskEdits)
        {
            return ToolResult.error("fullExport=true rewrites EVERY .mdo and Form.form from the in-memory " //$NON-NLS-1$
                + "model and would overwrite on-disk edits, including values EDT dropped on load; " //$NON-NLS-1$
                + "pass overwriteDiskEdits=true to confirm.").toJson(); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * The pre-model refusals of a scoped re-save: an empty list, a combination with another write
     * mode, or a missing {@code overwriteDiskEdits} confirmation. Pure, so it is unit-testable.
     *
     * @param objects the requested FQNs ({@code null} when the parameter was present but unreadable)
     * @param fullExport whether a full export was requested too
     * @param cleanDangling whether the dangling cleanup was requested too
     * @param cleanOrphanRights whether the orphaned role-rights cleanup was requested too
     * @param overwriteDiskEdits whether the caller confirmed overwriting on-disk edits
     * @return the JSON error, or {@code null} when the re-save may proceed
     */
    public static String objectsGuardError(List<String> objects, boolean fullExport, boolean cleanDangling,
        boolean cleanOrphanRights, boolean overwriteDiskEdits)
    {
        if (objects == null || objects.isEmpty())
        {
            return ToolResult.error("objects is empty: name at least one FQN to re-save (e.g. " //$NON-NLS-1$
                + "['Catalog.Goods.Form.ItemForm']), or omit objects for the default resync.").toJson(); //$NON-NLS-1$
        }
        List<String> others = new ArrayList<>();
        if (fullExport)
        {
            others.add(ResyncFields.KEY_FULL_EXPORT);
        }
        if (cleanDangling)
        {
            others.add(ResyncFields.KEY_CLEAN_DANGLING_REFERENCES);
        }
        if (cleanOrphanRights)
        {
            others.add(ResyncFields.KEY_CLEAN_ORPHAN_ROLE_RIGHTS);
        }
        if (!others.isEmpty())
        {
            return ToolResult.error("objects cannot be combined with " + String.join(", ", others) //$NON-NLS-1$ //$NON-NLS-2$
                + ": call resync_to_disk once with objects only, and separately for the other mode.").toJson(); //$NON-NLS-1$
        }
        if (!overwriteDiskEdits)
        {
            return ToolResult.error("objects re-saves " + objects //$NON-NLS-1$
                + " from the in-memory model and overwrites their files, including on-disk edits and " //$NON-NLS-1$
                + "values EDT dropped on load (check a form first with validate_form_model); pass " //$NON-NLS-1$
                + "overwriteDiskEdits=true to confirm.").toJson(); //$NON-NLS-1$
        }
        return null;
    }
}
