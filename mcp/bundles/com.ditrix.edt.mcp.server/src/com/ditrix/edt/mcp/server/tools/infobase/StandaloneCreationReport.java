/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import static com.ditrix.edt.mcp.server.tools.infobase.CreatedApplicationLookup.pollForNewApplication;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseAssociation.applySetDefault;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.KEY_APPLICATION_KIND;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.KEY_BOUND_TO_PROJECT;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.KIND_STANDALONE_SERVER;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationCredentials.putCredentialVerification;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationCredentials.storeStandaloneCredentialsIfRequested;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationReport.ACTION_CREATED;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationReport.ACTION_REGISTERED;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationReport.concatNotes;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationReport.creationResult;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationReport.notBoundMessage;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationReport.notBoundResult;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationReport.unverifiedMessage;
import static com.ditrix.edt.mcp.server.tools.infobase.NewApplicationIdentity.matchesApplicationType;

import java.nio.file.Path;

import com.ditrix.edt.mcp.server.utils.AllowedRoots;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.infobase.CreatedApplicationLookup.ApplicationReadBack;
import com.ditrix.edt.mcp.server.tools.infobase.CreatedApplicationLookup.BindingOutcome;
import com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.Credentials;
import com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationCredentials.CredentialStoreReport;
import com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationReport.ResultContext;
import com.ditrix.edt.mcp.server.tools.infobase.NewApplicationIdentity.MatchResult;
import com.ditrix.edt.mcp.server.utils.StandaloneServerSupport;
import com.e1c.g5.dt.applications.IApplication;

/** Reports the actual standalone server endpoint, application and access state. */
final class StandaloneCreationReport
{
    private StandaloneCreationReport()
    {
    }

    /**
     * Reads back the applications for the project, finds the new {@code wst-server} application, and
     * builds the result for the standalone-server path. Uses the same short bounded re-poll as the
     * file path to absorb the provision-delegate listener race, and the same three-way report
     * (issue #412): bound, measured absent (an ERROR that keeps the payload and the endpoint), or
     * unverified. Package-visible so the unit tests can drive all three outcomes.
     */
    static String buildStandaloneServerResult(ResultContext rc, int actualPort, String webUrl,
            boolean setDefault, boolean register, Credentials credentials)
    {
        // Read back the applications (bounded re-poll) and locate the just-created wst-server.
        ApplicationReadBack readBack = pollForNewApplication(rc.appManager, rc.project,
            app -> isMatchingNewServerApp(app, rc.infobaseName));

        // Optionally set the new standalone server as the project's default application. A wst-server
        // application is an ordinary IApplication, so the same setDefaultApplication API the file path
        // uses works here too. Non-fatal: the server itself is already created.
        String setDefaultNote = setDefault ? applySetDefault(rc.appManager, rc.project, readBack) : null;

        // Optionally store infobase connection credentials (issue #275): standaloneServer +
        // mode='register' ONLY — execute() already rejects credentials with mode='create'. Targets
        // the READ-BACK wst-server IApplication (not the FILE ibRef built earlier for the create
        // call) — InfobaseAccessSupport.storeCredentials(IApplication, ...) adapts IT to the
        // InfobaseReference that EDT's own launch path (ServerApplicationBehaviourDelegate) resolves.
        CredentialStoreReport credentialStore = register
            ? storeStandaloneCredentialsIfRequested(readBack.app, credentials) : null;

        String note = concatNotes(setDefaultNote,
            credentialStore == null ? null : credentialStore.note);
        String verb = register ? ACTION_REGISTERED : ACTION_CREATED;
        String subject = standaloneServerSubject(rc.infobaseName, rc.infobaseDir, register);

        // Same three-way report as the file path (issue #412): the standalone server surfaces through
        // the SAME provision-delegate listener, so it has the same "requested, never appeared" state.
        if (readBack.outcome == BindingOutcome.NOT_BOUND)
        {
            ToolResult error = notBoundResult(rc, verb, readBack, subject,
                notBoundMessage(subject, rc.projectName, register) + note)
                    .put(KEY_APPLICATION_KIND, KIND_STANDALONE_SERVER);
            putStandaloneEndpoint(error, actualPort, webUrl);
            putCredentialVerification(error, credentialStore);
            return error.toJson();
        }

        ToolResult result = creationResult(rc, verb, readBack, credentialStore)
            .put(KEY_APPLICATION_KIND, KIND_STANDALONE_SERVER);
        putStandaloneEndpoint(result, actualPort, webUrl);

        String message;
        if (readBack.outcome == BindingOutcome.BOUND)
        {
            result.put(KEY_BOUND_TO_PROJECT, true);
            message = buildStandaloneServerMessage(rc.projectName, subject, actualPort, webUrl,
                note.isEmpty() ? null : note, register);
        }
        else
        {
            // UNVERIFIED: boundToProject is deliberately ABSENT — we did not establish either answer.
            message = unverifiedMessage(standaloneServerSubjectWithEndpoint(subject, actualPort, webUrl),
                rc.projectName, readBack.unverifiedReason) + note;
        }
        result.put(McpKeys.MESSAGE, message);

        return result.toJson();
    }

    /**
     * Adds the standalone server's endpoint to a result: the ACTUAL auto-allocated port (only when it
     * could be resolved from the web URL — the requested/hint port is never echoed, EDT ignores it for
     * a FILE-backed standalone server) and the web URL itself. Also carried on the not-bound error, so
     * a caller keeps the endpoint of a server that was registered but has no project application.
     * Resolved, not probed: the URL is what EDT configured, not proof that anything answers on it.
     */
    static void putStandaloneEndpoint(ToolResult result, int actualPort, String webUrl)
    {
        if (actualPort > 0)
        {
            result.put("port", actualPort); //$NON-NLS-1$
        }
        if (webUrl != null)
        {
            result.put("webUrl", webUrl); //$NON-NLS-1$
        }
    }

    /**
     * Whether the application is the JUST-created standalone server, identified by the wst-server type
     * plus an exact name match against the new infobase — NOT merely the first wst-server app, which
     * could be a pre-existing standalone server already bound to this project. Read-only.
     */
    static MatchResult isMatchingNewServerApp(IApplication app, String infobaseName)
    {
        MatchResult byType = matchesApplicationType(app, StandaloneServerSupport.WST_SERVER_APP_TYPE);
        if (byType != MatchResult.MATCH)
        {
            return byType; // A readable, different type is a real miss; an unreadable one is not.
        }
        String name = app.getName();
        if (name == null)
        {
            return MatchResult.UNDECIDABLE; // The other half of this identity could not be read.
        }
        return infobaseName.equals(name) ? MatchResult.MATCH : MatchResult.NO_MATCH;
    }

    /**
     * What happened to the DATABASE on the standalone-server path, without any claim about the project
     * binding: for mode='create' the server CREATED a new infobase, for mode='register' it was
     * REGISTERED over the EXISTING one (no new database was written). The binding clause is added by
     * the caller only when the read-back established it (issue #412).
     */
    static String standaloneServerSubject(String infobaseName, Path infobaseDir, boolean register)
    {
        return register
            ? "Registered a standalone server over the existing infobase '" + infobaseName //$NON-NLS-1$
                + "' at '" + AllowedRoots.displayOr(infobaseDir.toAbsolutePath(), infobaseName) + "'" //$NON-NLS-1$ //$NON-NLS-2$
            : "Standalone server for infobase '" + infobaseName //$NON-NLS-1$
                + "' created at '" + AllowedRoots.displayOr(infobaseDir.toAbsolutePath(), infobaseName) + "'"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The same subject plus the resolved endpoint, so the unverified-binding wording still reports the
     * ACTUAL auto-allocated web port and URL (the registration happened even when the project binding
     * could not be read back). The endpoint is the one EDT resolved, not one this tool probed.
     */
    static String standaloneServerSubjectWithEndpoint(String subject, int actualPort, String webUrl)
    {
        return subject
            + (actualPort > 0 ? " (web port " + actualPort + ")" : "") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + (webUrl != null ? ", web URL " + webUrl : ""); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Builds the human-readable status message for the standalone-server result when the read-back
     * ESTABLISHED the binding (read-only string assembly). Appends {@code note} (the setDefault and
     * credentials notes, already joined) when non-null.
     */
    static String buildStandaloneServerMessage(String projectName, String subject,
            int actualPort, String webUrl, String note, boolean register)
    {
        String lead = subject
            + (register ? " and bound it to project '" : " and bound to project '") //$NON-NLS-1$ //$NON-NLS-2$
            + projectName + "'"; //$NON-NLS-1$
        return lead
            + (actualPort > 0 ? " (web port " + actualPort + ")" : "") + "." //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            + (webUrl != null ? " Web URL for HTTP testing: " + webUrl + "." : "") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + " To load the configuration, use the coordinated launch flow (launch or " //$NON-NLS-1$
            + "run_yaxunit_tests with updateBeforeLaunch=true) rather than a bare update_database, " //$NON-NLS-1$
            + "which would start the server in RUN mode." //$NON-NLS-1$
            + (note != null ? note : ""); //$NON-NLS-1$
    }
}
