/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseAssociation.associateInfobase;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseAssociation.effectiveInfobaseName;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseAssociation.registerExistingInfobase;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseAssociation.validateRegisterPath;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationCredentials.storeSafely;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationResult.buildSuccessResult;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationServices.resolveCreationOperation;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseSetupContext.contextGuard;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseSetupContext.resolveCreateContext;

import java.nio.file.Path;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationContext;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.CreationOptions;
import com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.Credentials;
import com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationCredentials.CredentialStoreReport;
import com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationReport.ResultContext;
import com.ditrix.edt.mcp.server.tools.infobase.InfobaseSetupContext.ContextChangedException;
import com.ditrix.edt.mcp.server.tools.infobase.InfobaseSetupContext.CreateContext;
import com.ditrix.edt.mcp.server.utils.ApplicationDefaultChange;
import com.ditrix.edt.mcp.server.utils.InfobaseAccessSupport;
import com.ditrix.edt.mcp.server.utils.InfobaseBindings;
import com.ditrix.edt.mcp.server.utils.InfobaseRegistration;
import com.ditrix.edt.mcp.server.utils.InfobaseTarget;
import com.ditrix.edt.mcp.server.utils.PendingInterrupt;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Registers, associates and verifies one infobase under a captured project context. */
class InfobaseSetup
{
    /** Asked right before the first change; {@code false} changes nothing. */
    private BooleanSupplier commit = () -> true;

    /**
     * Refuses what the call can, then runs the rest as its job.
     *
     * @param projectName the project to bind to
     * @param target the infobase
     * @param options the creation options
     * @param job the call's job
     * @return the call's answer
     */
    static String prepareInfobase(String projectName, InfobaseTarget target, CreationOptions options, InfobaseJob job)
    {
        CreateContext context = resolveCreateContext(projectName);
        if (context.error != null)
        {
            return context.error;
        }
        InfobaseAssociationContext associationContext;
        try
        {
            associationContext = InfobaseRegistration.currentContext(context.project);
        }
        catch (Exception e)
        {
            return ToolResult.error("Could not resolve the project's current infobase context: " //$NON-NLS-1$
                + e.getClass().getSimpleName() + ". Ensure EDT platform-services are running.").toJson(); //$NON-NLS-1$
        }
        String refusal;
        if (options.register())
        {
            refusal = registerPathError(target);
        }
        else
        {
            refusal = resolveCreationOperation() == null ? InfobaseCreationJob.noPlatformError() : null;
        }
        if (refusal != null)
        {
            return refusal;
        }
        return job.run(steps -> new InfobaseSetup()
            .committing(() -> steps.commit("Creating or registering the infobase; " //$NON-NLS-1$
                + "not cancellable any more.")) //$NON-NLS-1$
            .prepareInfobase(context, associationContext, projectName, target, options,
                () -> InfobaseRegistration.currentContext(context.project)));
    }

    /** @param admission asked right before the first change; {@code false} changes nothing */
    InfobaseSetup committing(BooleanSupplier admission)
    {
        commit = admission;
        return this;
    }

    /** The infobase to register must exist on disk; a cluster infobase has no local directory to check. */
    private static String registerPathError(InfobaseTarget target)
    {
        return target.file() == null ? null : validateRegisterPath(target.file());
    }

    /** The provider seam keeps branch-change regressions on the production pipeline. */
    String prepareInfobase(CreateContext context, InfobaseAssociationContext associationContext,
            String projectName, InfobaseTarget target, CreationOptions options,
            Supplier<InfobaseAssociationContext> currentContext)
    {
        return captureBindings(context.appManager).run(() -> prepareWithBindings(context, associationContext,
            projectName, target, options, currentContext),
            projectName, options.setDefault(), false);
    }

    InfobaseBindings captureBindings(IApplicationManager manager)
    {
        return InfobaseBindings.capture(manager);
    }

    private String prepareWithBindings(CreateContext context, InfobaseAssociationContext associationContext,
            String projectName, InfobaseTarget target, CreationOptions options,
            Supplier<InfobaseAssociationContext> currentContext)
    {
        boolean setDefault = options.setDefault();
        boolean register = options.register();
        Runnable contextGuard = contextGuard(associationContext, currentContext);
        String infobaseName = effectiveInfobaseName(context.ibManager, projectName, options.infobaseName());
        String pathError = register ? registerPathError(target) : null;
        if (pathError != null)
        {
            return pathError;
        }
        InfobaseReference reference = target.reference(infobaseName);
        ResultContext resultContext = new ResultContext(projectName, target.file(), infobaseName,
            context.appManager, context.project, target.server());
        ApplicationDefaultChange defaultChange = setDefault
            ? captureDefaultChange(context.appManager, context.project) : null;
        String databaseError = register
            ? registerExistingInfobase(context.ibManager, reference, target.location(), commit)
            : createNewInfobase(reference, options.platform(), infobaseName, target.file());
        if (databaseError != null)
        {
            JsonObject failure = JsonParser.parseString(databaseError).getAsJsonObject();
            resultContext.putRegistrationIdentity(failure, reference);
            return failure.toString();
        }
        String result;
        try
        {
            contextGuard.run();
            // EDT's association listener can open a Designer session: persist access settings first.
            CredentialStoreReport credentialStore =
                storeCredentialsIfRequested(reference, options.credentials(), register);
            contextGuard.run();
            String error = associateInfobase(context.assocManager, context.project, reference,
                target.location(), projectName, register, associationContext);
            result = error == null
                ? buildSuccessResult(resultContext, reference, setDefault, register, credentialStore, contextGuard, defaultChange)
                : error;
            contextGuard.run();
        }
        catch (ContextChangedException contextFailure)
        {
            result = ToolResult.error("The project's infobase context changed or could not be verified " //$NON-NLS-1$
                + "during creation; refresh get_applications and retry in the intended branch.").toJson(); //$NON-NLS-1$
        }
        JsonObject json = JsonParser.parseString(result).getAsJsonObject();
        resultContext.putRegistrationIdentity(json, reference);
        if (!json.get("success").getAsBoolean()) //$NON-NLS-1$
        {
            return PendingInterrupt.setAside(() -> rollback(context, reference, associationContext, defaultChange,
                json, register, resultContext));
        }
        return json.toString();
    }

    private String rollback(CreateContext context, InfobaseReference reference, InfobaseAssociationContext associationContext,
        ApplicationDefaultChange defaultChange, JsonObject json, boolean register, ResultContext resultContext)
    {
        ApplicationDefaultChange.Restoration defaultRestoration = defaultChange == null
            ? ApplicationDefaultChange.Restoration.NOT_CHANGED : defaultChange.restore();
        boolean retainDefault = defaultRestoration == ApplicationDefaultChange.Restoration.UNVERIFIED
            || defaultRestoration == ApplicationDefaultChange.Restoration.PENDING;
        // Retain the application handle if we cannot establish whether it is still default.
        // Removing it now would create the very stale-default pointer compensation must avoid.
        InfobaseRegistration.Rollback rollback = retainDefault
            ? new InfobaseRegistration.Rollback(false, false, false)
            : InfobaseRegistration.rollback(context.assocManager, context.ibManager, context.project,
                reference, associationContext, this::clearRegistrationCredentials);
        String message = json.get(McpKeys.ERROR).getAsString() + " " + rollback.message() //$NON-NLS-1$
            + (register ? "" : " The newly created database files were kept; inspect them before retrying create."); //$NON-NLS-1$ //$NON-NLS-2$
        ToolResult failed = ToolResult.error(message);
        InfobaseCreationReport.copyFailureFields(json, failed);
        resultContext.putLocation(failed);
        rollback.put(failed);
        if (defaultRestoration != ApplicationDefaultChange.Restoration.NOT_CHANGED)
        {
            failed.put("defaultRollback", defaultRestoration.name()); //$NON-NLS-1$
            failed.put("defaultWriteInProgress", //$NON-NLS-1$
                defaultRestoration == ApplicationDefaultChange.Restoration.PENDING);
            if (retainDefault)
            {
                failed.put("rollbackCompleted", false); //$NON-NLS-1$
                failed.put(McpKeys.ERROR, json.get(McpKeys.ERROR).getAsString()
                    + (defaultRestoration == ApplicationDefaultChange.Restoration.PENDING
                        ? " Default restoration is still in progress: an admitted native write may complete after this response. The owned application, association, registration and database files were retained. Wait for EDT's default-restoration operation to finish, or restart EDT if it is stuck, before inspecting/changing the default or retrying cleanup from the original branch." //$NON-NLS-1$
                        : " Default restoration could not be verified. The owned application, association, registration and database files were retained; inspect the project's default in EDT, then retry cleanup from the original branch.")); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        // A created database is kept whatever the rollback removed.
        return register ? failed.toJson() : MutationMarkers.markErrorAfterMutation(failed.toJson());
    }

    ApplicationDefaultChange captureDefaultChange(IApplicationManager manager, IProject project)
    {
        return ApplicationDefaultChange.capture(manager, project);
    }

    /** Clear through the shared bounded credential operation before removing the UUID handle. */
    void clearRegistrationCredentials(InfobaseReference reference,
            InfobaseAccessSupport.CredentialWriteGuard guard) throws Exception
    {
        InfobaseAccessSupport.clearCredentials(reference, guard);
    }

    /**
     * Stores infobase connection credentials on the freshly-built {@code ibRef} when the caller
     * supplied any of {@code user}/{@code password}/{@code access} (#194), returning the note and
     * three-state verification to add to the create result — or {@code null} when no credentials
     * were requested. Credential storage never fails the
     * infobase creation itself (the base is already created; whether it is BOUND is established
     * later, by the read-back).
     *
     * @param ibRef the new infobase reference (the access-settings key)
     * @param credentials the requested connection credentials (any field may be {@code null}/empty)
     * @param register {@code true} for mode='register' (an existing base that already has users),
     *            {@code false} for mode='create' (a brand-new empty base with no users yet)
     * @return the note and verification, or {@code null} when no credentials were requested
     */
    CredentialStoreReport storeCredentialsIfRequested(InfobaseReference ibRef,
            Credentials credentials,
            boolean register)
    {
        if (!credentials.any())
        {
            return null;
        }
        return storeSafely((publish, writeCommitted, writeAllowed) -> publish.accept(
            InfobaseAccessSupport.storeCredentials(ibRef, credentials.user,
                credentials.password, InfobaseAccessSupport.parseAccess(credentials.access),
                writeCommitted, writeAllowed)),
            credentials, register);
    }

    String createNewInfobase(InfobaseReference ibRef, String platform, String infobaseName, Path infobaseDir)
    {
        return InfobaseCreationJob.createDatabase(ibRef, platform, infobaseName, infobaseDir, commit);
    }
}
