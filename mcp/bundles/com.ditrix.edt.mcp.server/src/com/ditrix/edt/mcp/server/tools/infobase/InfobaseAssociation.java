/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationReport.ACTION_CREATED;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationReport.ACTION_REGISTERED;

import java.nio.file.Files;
import java.nio.file.Path;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationContext;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.infobase.CreatedApplicationLookup.ApplicationReadBack;
import com.ditrix.edt.mcp.server.tools.infobase.CreatedApplicationLookup.BindingOutcome;
import com.ditrix.edt.mcp.server.utils.ApplicationDefaultChange;
import com.ditrix.edt.mcp.server.utils.InfobaseRegistration;
import com.e1c.g5.dt.applications.IApplicationManager;

/** Prepares a directory and associates a registered infobase with its project. */
final class InfobaseAssociation
{
    private InfobaseAssociation()
    {
    }

    /**
     * Prepares the infobase directory for the create/register step (step 4). For mode='register' this
     * is the read-only {@link #validateRegisterPath(Path)} check; for mode='create' it creates the
     * target directory ({@code Files.createDirectories}) at the SAME sequence point as before. Returns a
     * ready error tool-result JSON on the SAME early-return cases the inline code produced, else
     * {@code null}.
     */
    static String prepareInfobaseDirectory(Path infobaseDir, boolean register)
    {
        if (infobaseDir == null)
        {
            // Cluster registrations have no local database directory.
            return null;
        }
        if (register)
        {
            // mode=register: the infobase must already exist on disk; do NOT create it.
            return validateRegisterPath(infobaseDir);
        }
        // mode=create: create the target directory if it does not exist yet.
        try
        {
            Files.createDirectories(infobaseDir);
        }
        catch (Exception e)
        {
            return ToolResult.error("Cannot create infobase directory '" + infobaseDir //$NON-NLS-1$
                + "': " + e.getMessage()).toJson(); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Registers an EXISTING infobase with EDT (mode='register', step 6): adds the reference to EDT
     * directly via {@code IInfobaseManager.add} — a fast, synchronous EMF registration, no 1cv8 launch.
     * The {@code add} side effect stays inline here at the SAME sequence point. Returns a ready error
     * tool-result JSON on the SAME failure case the inline code produced, else {@code null}.
     */
    static String registerExistingInfobase(IInfobaseManager ibManager, InfobaseReference ibRef,
            String infobaseDir)
    {
        try
        {
            String duplicate = InfobaseRegistration.add(ibManager, ibRef);
            if (duplicate != null)
            {
                return ToolResult.error(duplicate).toJson();
            }
        }
        catch (Exception e)
        {
            Log.error("create_infobase: register failed for " + infobaseDir, e); //$NON-NLS-1$
            return ToolResult.error("Could not register the infobase at '" + infobaseDir //$NON-NLS-1$
                + "': " + e.getMessage() //$NON-NLS-1$
                + ". Check EDT launcher-list write permissions and retry.").toJson(); //$NON-NLS-1$
        }
        Log.info("create_infobase: registered existing infobase at " + infobaseDir); //$NON-NLS-1$
        return null;
    }

    /**
     * Associates the infobase with the project (step 7): the {@code associate} side effect stays inline
     * here at the SAME sequence point. Returns a ready error tool-result JSON on the SAME failure case
     * the inline code produced, else {@code null}.
     *
     * <p>A {@code null} return means only that {@code associate} did not throw — NOT that the project
     * now has the application. Whether the binding materialized is established later, by the read-back
     * in {@link InfobaseCreationResult#buildSuccessResult} (issue #412), so neither the log line nor the return value claims
     * more than that here.
     */
    static String associateInfobase(IInfobaseAssociationManager assocManager, IProject project,
            InfobaseReference ibRef, String infobaseDir, String projectName, boolean register,
            InfobaseAssociationContext associationContext)
    {
        try
        {
            InfobaseRegistration.associate(assocManager, project, ibRef, associationContext);
        }
        catch (Exception e)
        {
            Log.error("create_infobase: association failed for project " + projectName, e); //$NON-NLS-1$
            return ToolResult.error("Infobase at '" + infobaseDir //$NON-NLS-1$
                + "' was " + (register ? ACTION_REGISTERED : ACTION_CREATED) //$NON-NLS-1$
                + " but could not be associated with project '" + projectName //$NON-NLS-1$
                + "': " + e.getMessage() //$NON-NLS-1$
                + ". The database itself is intact - do not create it again.").toJson(); //$NON-NLS-1$
        }
        Log.info("create_infobase: associate() returned without error for project " //$NON-NLS-1$
            + projectName + " (the binding is verified by the read-back)"); //$NON-NLS-1$
        return null;
    }

    /**
     * Optionally sets the new infobase as the project's default application, using the application the
     * read-back actually FOUND (issue #412) instead of a second, earlier lookup of its own. Non-fatal:
     * returns a note to append to the message, or {@code null} when the default was set.
     *
     * <p>Every note here is about {@code setDefault} ONLY. The reason there is no application to set —
     * and whether that is even established — is reported by the caller, not blamed on this flag.
     *
     * <p><b>This write has a racing partner (#622).</b> {@code setDefaultApplication} is an
     * unconditional store, and EDT's own default-application RESOLUTION clears a default it finds
     * stale with an equally unconditional {@code setDefaultApplication(project, null)} remove — no
     * compare-and-set on either side. A bounded default-application read that somebody else
     * abandoned at its deadline keeps running and can land that clear AFTER this store, erasing
     * the default just set. So a caller that reported a default as "unknown" and then set one must
     * RE-READ it before trusting it; the window used to be microseconds inside a synchronous call
     * and now outlives the call that opened it.
     */
    static String applySetDefault(IApplicationManager appManager, IProject project,
            ApplicationReadBack readBack)
    {
        if (readBack.app == null)
        {
            Log.info("create_infobase: setDefault not applied - no application to set (" //$NON-NLS-1$
                + readBack.outcome + ")"); //$NON-NLS-1$
            return readBack.outcome == BindingOutcome.NOT_BOUND
                ? " setDefault was not applied: the project has no application for this infobase." //$NON-NLS-1$
                : " setDefault was not applied: the new application could not be read back - check " //$NON-NLS-1$
                    + "get_applications and set it manually."; //$NON-NLS-1$
        }
        try
        {
            ApplicationDefaultChange.write(appManager, project, readBack.app);
        }
        catch (Exception e)
        {
            // Non-fatal: the infobase was created and is bound; only the default-setting failed. Say so
            // instead of swallowing it — the failure was established, and the caller asked for it.
            Log.error("create_infobase: setDefault failed", e); //$NON-NLS-1$
            return " setDefault failed: " + e.getMessage() + " - set it manually or retry."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return null;
    }

    /**
     * Auto-generates a display name for a new infobase when none was supplied: EDT's
     * {@code IInfobaseManager.generateInfobaseName()}, falling back to {@code <projectName>_infobase}
     * on any failure. Read-only — name generation has no side effect on the infobase.
     */
    static String effectiveInfobaseName(IInfobaseManager ibManager, String projectName, String requested)
    {
        if (requested != null && !requested.isBlank())
        {
            return requested;
        }
        try
        {
            return ibManager.generateInfobaseName();
        }
        catch (Exception e)
        {
            return projectName + "_infobase"; //$NON-NLS-1$
        }
    }

    /**
     * Validates (read-only) that {@code infobaseDir} already contains a file infobase, for
     * mode='register'. Returns the SAME error tool-result JSON the inline check produced when no
     * {@code 1Cv8.1CD} is present, or {@code null} when the path is a valid existing file infobase.
     */
    static String validateRegisterPath(Path infobaseDir)
    {
        if (!Files.isDirectory(infobaseDir)
            || !Files.isRegularFile(infobaseDir.resolve("1Cv8.1CD"), java.nio.file.LinkOption.NOFOLLOW_LINKS)) //$NON-NLS-1$
        {
            return ToolResult.error("No file infobase found at '" + infobaseDir //$NON-NLS-1$
                + "' (expected a 1Cv8.1CD file). For mode='register' the path must point to an " //$NON-NLS-1$
                + "existing file infobase; use mode='create' to make a new one.").toJson(); //$NON-NLS-1$
        }
        return null;
    }
}
