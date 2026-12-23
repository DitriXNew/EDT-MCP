/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import static com.ditrix.edt.mcp.server.tools.impl.DeleteInfobaseTool.NAME;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.CONSENT_DELETE_FILES_SUFFIX;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.KEY_REGISTRATION_ID;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletion.MSG_FROM_PROJECT;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationContext;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.infobase.DatabaseFileOutcome.DbFileOutcome;
import com.ditrix.edt.mcp.server.tools.infobase.FileDeletionTarget.FileDeletionPlan;
import com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletionReport.IbIdentity;
import com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletionTarget.DeleteContext;
import com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletionTarget.TargetApplication;
import com.ditrix.edt.mcp.server.tools.infobase.SharedDatabaseCheck.SharedDatabase;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.InfobaseAccessSupport;
import com.ditrix.edt.mcp.server.utils.InfobaseBindings;
import com.ditrix.edt.mcp.server.utils.InfobaseRegistration;
import com.ditrix.edt.mcp.server.utils.StandaloneServerSupport;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;

/** Coordinates preview, consent and mutation under the captured project bindings. */
class InfobaseRemoval
{
    /** The caller's delete_infobase arguments, as validated by {@link InfobaseDeletion}. */
    record DeleteRequest(String projectName, String applicationId, String infobaseName, String registrationId,
        boolean deleteRegistration, boolean deleteDatabaseFiles, boolean confirm)
    {
    }

    /** Stands between the last check and the first removal; on its own it asks the person and goes on. */
    private DeletionConsent.Gate gate = target -> checkDestructiveConsent(target.name(), target.subtitle());

    /** @param replacement the gate this removal passes instead of asking and going on */
    InfobaseRemoval gatedBy(DeletionConsent.Gate replacement)
    {
        gate = replacement;
        return this;
    }

    /** The gate of this removal ({@link #gatedBy}). */
    DeletionConsent.Gate gate()
    {
        return gate;
    }

    String deleteInfobase(DeleteContext context, DeleteRequest request,
            Supplier<InfobaseAssociationContext> currentContext)
    {
        return captureBindings(context.appManager).run(() -> deleteWithBindings(context, request,
            currentContext), request.projectName(), false, true);
    }

    InfobaseBindings captureBindings(IApplicationManager manager)
    {
        return InfobaseBindings.capture(manager);
    }

    private String deleteWithBindings(DeleteContext context, DeleteRequest request,
            Supplier<InfobaseAssociationContext> currentContext)
    {
        String registrationId = request.registrationId();
        IProject project = context.project;
        IInfobaseManager ibManager = context.ibManager;
        InfobaseAssociationContext capturedContext;
        try
        {
            capturedContext = currentContext.get();
        }
        catch (Exception unavailable)
        {
            capturedContext = null;
        }
        final InfobaseAssociationContext associationContext = capturedContext;
        if (registrationId != null && !registrationId.isEmpty())
        {
            if (associationContext == null)
            {
                return InfobaseDeletionGuard.unavailableContextError();
            }
            return deleteRegistration(request.projectName(), request.infobaseName(), UUID.fromString(registrationId),
                ibManager, project, associationContext, request.confirm());
        }

        return deleteApplication(context, request, currentContext, associationContext);
    }

    private String deleteApplication(DeleteContext context, DeleteRequest request,
        Supplier<InfobaseAssociationContext> currentContext, InfobaseAssociationContext associationContext)
    {
        String projectName = request.projectName();
        boolean deleteRegistration = request.deleteRegistration();
        boolean deleteDatabaseFiles = request.deleteDatabaseFiles();
        boolean confirm = request.confirm();
        IProject project = context.project;
        IApplicationManager appManager = context.appManager;
        IInfobaseAssociationManager assocManager = context.assocManager;
        IInfobaseManager ibManager = context.ibManager;
        // --- Find the target application ---
        TargetApplication target =
            InfobaseDeletionTarget.resolveTargetApplication(appManager, project, projectName, request.applicationId(),
                request.infobaseName());
        if (target.error != null)
        {
            return target.error;
        }
        IApplication targetApp = target.app;

        // Standalone-server (wst-server) applications: the inverse of
        // create_infobase applicationKind=standaloneServer. Handled by a dedicated path.
        String typeId = targetApp.getType() != null ? targetApp.getType().getId() : null;
        if (StandaloneServerSupport.WST_SERVER_APP_TYPE.equals(typeId))
        {
            return deleteStandaloneServer(projectName, project, appManager, targetApp,
                deleteRegistration, deleteDatabaseFiles, confirm);
        }

        if (associationContext == null)
        {
            return InfobaseDeletionGuard.unavailableContextError();
        }

        // Resolve the file-infobase target (cast-check, on-disk directory, shared-files guard) -
        // read-only. On a non-file/non-server application it carries the SAME refusal JSON.
        FileDeletionPlan ibPlan = FileDeletionTarget.resolveFileDeletionPlan(targetApp, project, appManager,
            deleteRegistration, deleteDatabaseFiles && (!confirm || gate.measures()));
        if (ibPlan.error != null)
        {
            return ibPlan.error;
        }

        // --- Confirm-preview gate ---
        if (!confirm)
        {
            return InfobaseDeletionReport.buildPreviewResult(
                new IbIdentity(projectName, ibPlan.resolvedId, ibPlan.resolvedName),
                deleteRegistration, deleteDatabaseFiles, ibPlan.dbDir, ibPlan.dbShared);
        }

        // Destructive-operation consent gate: the LAST check before the infobase is dissociated /
        // deregistered / its files removed. On REJECT nothing is mutated.
        return InfobaseDeletionGuard.afterConsent(associationContext, currentContext,
            () -> gate.pass(new DeletionConsent.Target(ibPlan.resolvedName, "This dissociates infobase '" //$NON-NLS-1$
            + ibPlan.resolvedName + MSG_FROM_PROJECT + projectName + "'" //$NON-NLS-1$
            + (deleteRegistration ? " and deregisters it from the EDT infobases list" : "") //$NON-NLS-1$ //$NON-NLS-2$
                + (deleteDatabaseFiles ? CONSENT_DELETE_FILES_SUFFIX : "."), //$NON-NLS-1$
                Arrays.asList(associationContext, ibPlan.resolvedId, ibPlan.dbDir, registrationKey(ibPlan.ibRef)))),
            () -> performFileInfobaseDeletion(projectName, project, assocManager, ibManager,
                deleteDatabaseFiles, ibPlan, associationContext));
    }

    /** What a launcher registration points at: its UUID and its address. */
    private static List<Object> registrationKey(InfobaseReference reference)
    {
        if (reference == null)
        {
            return List.of();
        }
        String address =
            reference.getConnectionString() == null ? null : reference.getConnectionString().asConnectionString();
        return Arrays.asList(reference.getUuid(), address);
    }

    /** The UUID is an explicit global target, not an application ID or a project-ownership claim. */
    String deleteStandaloneServer(String projectName, IProject project, IApplicationManager appManager,
            IApplication targetApp, boolean deleteRegistration, boolean deleteDatabaseFiles, boolean confirm)
    {
        return StandaloneDeletion.deleteStandaloneServer(this, projectName, project, appManager, targetApp,
            new StandaloneDeletion.DeleteOptions(deleteRegistration, deleteDatabaseFiles, confirm));
    }

    private String deleteRegistration(String projectName, String name, UUID registrationId,
            IInfobaseManager manager, IProject project, InfobaseAssociationContext context, boolean confirm)
    {
        if (manager == null)
        {
            return ToolResult.error("IInfobaseManager is unavailable; inspect the EDT launcher list. Nothing was deleted.").toJson(); //$NON-NLS-1$
        }
        try
        {
            InfobaseReference reference = InfobaseRegistration.findCleanupRegistration(manager, registrationId, name);
            InfobaseReference captured = org.eclipse.emf.ecore.util.EcoreUtil.copy(reference);
            if (!confirm)
            {
                return InfobaseDeletionReport.registrationResult(projectName, name, registrationId, false).toJson();
            }
            return InfobaseDeletionGuard.afterConsent(context, () -> InfobaseRegistration.currentContext(project),
                () -> gate.pass(new DeletionConsent.Target(name,
                    "This clears credentials and removes the exact GLOBAL launcher registration " //$NON-NLS-1$
                        + registrationId + "; the database files are untouched.", //$NON-NLS-1$
                    Arrays.asList(context, registrationKey(captured)))),
                () -> {
                    try
                    {
                        InfobaseRegistration.cleanupRegistration(manager, captured,
                            InfobaseAccessSupport::clearCredentials, () -> {
                                if (!InfobaseDeletionGuard.contextMatches(context, () -> InfobaseRegistration.currentContext(project)))
                                {
                                    throw new IllegalStateException("The project's infobase context changed; request a new preview."); //$NON-NLS-1$
                                }
                            });
                        return InfobaseDeletionReport.registrationResult(projectName, name, registrationId, true).toJson();
                    }
                    catch (Exception e)
                    {
                        return ToolResult.error("Registration cleanup was not completed: " + e.getClass().getSimpleName() //$NON-NLS-1$
                            + ". Inspect the launcher entry and secure storage, then retry the same registrationId; " //$NON-NLS-1$
                            + "no replacement entry is selected.").put(KEY_REGISTRATION_ID, registrationId.toString()).toJson(); //$NON-NLS-1$
                    }
                });
        }
        catch (Exception e)
        {
            return ToolResult.error("Could not resolve registrationId and infobaseName: " + e.getMessage() //$NON-NLS-1$
                + " Use the UUID returned by create_infobase; nothing was deleted.") //$NON-NLS-1$
                .put(KEY_REGISTRATION_ID, registrationId.toString()).toJson();
        }
    }

    /**
     * Performs the file-infobase deletion (confirm already granted): dissociate, optional
     * deregister, optional on-disk file deletion — every destructive call stays INLINE at the same
     * point under the same guards. Extracted verbatim from {@link #deleteInfobase}; the early-returns
     * (dissociate failure, deregister partial-failure) return the SAME JSON in the SAME case.
     */
    private String performFileInfobaseDeletion(String projectName, IProject project,
            IInfobaseAssociationManager assocManager, IInfobaseManager ibManager,
            boolean deleteDatabaseFiles, FileDeletionPlan plan, InfobaseAssociationContext associationContext)
    {
        final InfobaseReference ibRef = plan.ibRef;
        final IbIdentity id = new IbIdentity(projectName, plan.resolvedId, plan.resolvedName);
        final Path dbDir = plan.dbDir;
        final SharedDatabase dbShared = plan.dbShared;

        // --- Perform deletion ---
        Log.info("delete_infobase: dissociating '" + id.resolvedName //$NON-NLS-1$
            + "' from project " + projectName); //$NON-NLS-1$

        // Step 1: dissociate from the project (removes the infobase Application).
        try
        {
            assocManager.dissociate(project, ibRef, associationContext);
        }
        catch (Exception e)
        {
            Log.error("delete_infobase: dissociate failed", e); //$NON-NLS-1$
            return ToolResult.error("Failed to dissociate infobase '" + id.resolvedName //$NON-NLS-1$
                + MSG_FROM_PROJECT + projectName + "': " + e.getMessage()).toJson(); //$NON-NLS-1$
        }

        // Step 2: optionally deregister from the global EDT infobases list. A non-null result is the
        // partial-failure JSON returned as-is (the database files are then KEPT); null = continue.
        String deregisterFailed = deregisterFileInfobase(ibManager, plan.registrationSnapshot, id,
            new DbFileOutcome(deleteDatabaseFiles, dbDir, false, dbShared), plan.deleteRegistration,
            () -> {
                if (!InfobaseDeletionGuard.contextMatches(associationContext, () -> InfobaseRegistration.currentContext(project)))
                {
                    throw new IllegalStateException("The project's infobase context changed; request a new preview."); //$NON-NLS-1$
                }
            });
        if (deregisterFailed != null)
        {
            return deregisterFailed;
        }

        // Step 3: optionally delete the infobase database files from disk (IRREVERSIBLE).
        // Skip when the same on-disk database is still referenced by other workspace projects —
        // deleting it would break those projects (a file infobase can be shared).
        boolean dbFilesDeleted = InfobaseDirectory.deleteIfUnshared(deleteDatabaseFiles, dbDir, dbShared);

        Log.info("delete_infobase: done, resolvedId=" + id.resolvedId //$NON-NLS-1$
            + " (dbFilesDeleted=" + dbFilesDeleted + ")"); //$NON-NLS-1$ //$NON-NLS-2$

        return InfobaseDeletionReport.buildDeleteSuccessResult(id, plan.deleteRegistration,
            plan.registrationSnapshot == null ? null : plan.registrationSnapshot.getUuid(),
            new DbFileOutcome(deleteDatabaseFiles, dbDir, dbFilesDeleted, dbShared));
    }

    /**
     * Clear credentials and verify launcher removal before permitting database-file deletion.
     * Failures retain a retry handle and preserve the previously measured shared-file outcome.
     */
    String deregisterFileInfobase(IInfobaseManager ibManager, InfobaseReference ibRef,
            IbIdentity id, DbFileOutcome db, boolean deleteRegistration, Runnable contextGuard)
    {
        if (deleteRegistration && ibRef != null)
        {
            if (ibManager == null)
            {
                Log.error("delete_infobase: IInfobaseManager not available; " //$NON-NLS-1$
                    + "infobase was dissociated but NOT deregistered from the list", null); //$NON-NLS-1$
                return InfobaseDeletionReport.buildDeregisterFailedResult(id, db,
                    new IllegalStateException("IInfobaseManager unavailable"), ibRef); //$NON-NLS-1$
            }
            else
            {
                try
                {
                    InfobaseRegistration.cleanupRegistration(ibManager, ibRef, this::clearRegistrationCredentials,
                        contextGuard);
                }
                catch (Exception e)
                {
                    Log.warning("delete_infobase: registration cleanup failed after dissociation: " //$NON-NLS-1$
                        + e.getClass().getSimpleName());
                    // Non-fatal: return success but note the partial deletion. We deliberately do NOT
                    // delete the database files here even if requested — deregistration failed, so the
                    // safe choice is to leave the data and say so explicitly (schema-consistent).
                    return InfobaseDeletionReport.buildDeregisterFailedResult(id, db, e, ibRef);
                }
            }
        }
        return null;
    }

    /** Native bounded cleanup; overridden only by tests that provide a controlled access manager. */
    protected void clearRegistrationCredentials(InfobaseReference reference,
            InfobaseAccessSupport.CredentialWriteGuard guard) throws Exception
    {
        InfobaseAccessSupport.clearCredentials(reference, guard);
    }

    /**
     * Destructive-operation consent gate shared by both deletion paths (file infobase + standalone
     * server): builds a {@link ConsentPreview} naming the single target and asks
     * {@link DestructiveConsentGate}. Returns the ready error JSON on a non-ALLOW verdict (REJECT: the
     * human declined; TIMEOUT: nobody answered within the gate's bounded wait — see
     * {@link DestructiveConsentGate#consentDeniedMessage}) — the caller returns it and mutates nothing
     * — or {@code null} on ALLOW to continue. Headless / env-bypass / non-ASK never block. This is the
     * LAST check before the deletion.
     *
     * @param targetName the resolved infobase / server display name (the single top-name)
     * @param subtitle a human-readable description of what will be removed
     * @return the decline/timeout error JSON on a non-ALLOW verdict, or {@code null} on ALLOW
     */
    String checkDestructiveConsent(String targetName, String subtitle)
    {
        ConsentPreview preview = new ConsentPreview("Delete infobase", subtitle, 1, //$NON-NLS-1$
            java.util.Collections.singletonList(targetName));
        DestructiveConsentGate.ConsentDecision consentDecision =
            DestructiveConsentGate.getInstance().requireConsent(NAME, preview);
        if (consentDecision != DestructiveConsentGate.ConsentDecision.ALLOW)
        {
            return ToolResult.error(DestructiveConsentGate.consentDeniedMessage(consentDecision, NAME)).toJson();
        }
        return null;
    }
}
