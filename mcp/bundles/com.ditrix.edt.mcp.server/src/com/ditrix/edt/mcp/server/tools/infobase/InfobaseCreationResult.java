/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import static com.ditrix.edt.mcp.server.tools.infobase.CreatedApplicationLookup.pollForNewApplication;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseAssociation.applySetDefault;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.KEY_BOUND_TO_PROJECT;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationCredentials.putCredentialVerification;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationReport.ACTION_CREATED;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationReport.ACTION_REGISTERED;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationReport.concatNotes;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationReport.creationResult;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationReport.notBoundMessage;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationReport.notBoundResult;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationReport.unverifiedMessage;
import static com.ditrix.edt.mcp.server.tools.infobase.NewApplicationIdentity.isMatchingNewInfobaseApp;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.infobase.CreatedApplicationLookup.ApplicationReadBack;
import com.ditrix.edt.mcp.server.tools.infobase.CreatedApplicationLookup.BindingOutcome;
import com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationCredentials.CredentialStoreReport;
import com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationReport.ResultContext;
import com.ditrix.edt.mcp.server.utils.ApplicationDefaultChange;

/** Verifies a new association before updating the default application. */
final class InfobaseCreationResult
{
    private InfobaseCreationResult()
    {
    }

    /**
     * Reads back the applications for the project and builds the result for the file-infobase path.
     * Uses a short bounded re-poll to absorb the provision-delegate listener race that can keep the
     * new application invisible immediately after associate().
     *
     * <p>The report follows what the read-back ESTABLISHED (issue #412), instead of claiming the
     * infobase is "bound to project" unconditionally:
     * <ul>
     *   <li>{@link BindingOutcome#BOUND} — success, {@code boundToProject:true}, and
     *       {@code applicationId} whenever the platform gave the application one;</li>
     *   <li>{@link BindingOutcome#NOT_BOUND} — an ERROR carrying {@code boundToProject:false} and the
     *       full payload (what happened to the database, where it is, its name), because the database
     *       exists and the caller must not be told otherwise;</li>
     *   <li>{@link BindingOutcome#UNVERIFIED} — success WITHOUT {@code boundToProject}: a read that
     *       failed, a poll cut short by an interrupt, or an application whose identity could not be
     *       compared does not establish absence, and a false refusal costs more than a missing
     *       claim.</li>
     * </ul>
     *
     * <p>Package-visible so the unit tests can drive all three outcomes through a stubbed
     * {@link com.e1c.g5.dt.applications.IApplicationManager}.
     *
     * @param setDefault whether the caller asked for the new application to become the project default
     * @param credNote optional credentials note to append to the message ({@code null} = none)
     */
    static String buildSuccessResult(ResultContext rc, InfobaseReference ibRef, boolean setDefault,
            boolean register, String credNote)
    {
        return buildSuccessResult(rc, ibRef, setDefault, register,
            credNote == null ? null : new CredentialStoreReport(credNote, null));
    }

    static String buildSuccessResult(ResultContext rc, InfobaseReference ibRef, boolean setDefault,
            boolean register, CredentialStoreReport credentialStore)
    {
        return buildSuccessResult(rc, ibRef, setDefault, register, credentialStore, () -> { }, null);
    }

    static String buildSuccessResult(ResultContext rc, InfobaseReference ibRef, boolean setDefault,
            boolean register, CredentialStoreReport credentialStore, Runnable contextGuard,
            ApplicationDefaultChange defaultChange)
    {
        contextGuard.run();
        ApplicationReadBack readBack = pollForNewApplication(rc.appManager, rc.project,
            app -> isMatchingNewInfobaseApp(app, ibRef));

        contextGuard.run();
        String setDefaultNote = null;
        if (setDefault)
        {
            setDefaultNote = defaultChange != null && readBack.app != null
                ? defaultChange.applyAfterInfobaseWrite(readBack.app, contextGuard)
                : applySetDefault(rc.appManager, rc.project, readBack);
        }
        contextGuard.run();
        String note = concatNotes(setDefaultNote,
            credentialStore == null ? null : credentialStore.note);
        String verb = register ? ACTION_REGISTERED : ACTION_CREATED;
        String subject = "Infobase '" + rc.infobaseName + "' " + verb + " at '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + rc.location() + "'"; //$NON-NLS-1$

        if (readBack.outcome == BindingOutcome.NOT_BOUND)
        {
            ToolResult error = notBoundResult(rc, verb, readBack, subject,
                notBoundMessage(subject, rc.projectName, register) + note);
            putCredentialVerification(error, credentialStore);
            return error.toJson();
        }

        ToolResult result = creationResult(rc, verb, readBack, credentialStore);
        String newAppId = readBack.appId();

        String message;
        if (readBack.outcome == BindingOutcome.BOUND)
        {
            result.put(KEY_BOUND_TO_PROJECT, true);
            // The chaining advice needs an applicationId to chain WITH. It is present in every case
            // the platform gives the application an id (so this text is unchanged for real callers),
            // but a bound application without one cannot be handed to update_database yet.
            message = subject + " and bound to project '" + rc.projectName //$NON-NLS-1$
                + (newAppId != null
                    ? "'. Use update_database to push the configuration into the infobase." //$NON-NLS-1$
                    : "'. The read-back reported no id for the application - look it up with " //$NON-NLS-1$
                        + "get_applications before update_database."); //$NON-NLS-1$
        }
        else
        {
            // UNVERIFIED: boundToProject is deliberately ABSENT — we did not establish either answer.
            message = unverifiedMessage(subject, rc.projectName, readBack.unverifiedReason);
        }
        result.put(McpKeys.MESSAGE, message + note);

        return result.toJson();
    }
}
