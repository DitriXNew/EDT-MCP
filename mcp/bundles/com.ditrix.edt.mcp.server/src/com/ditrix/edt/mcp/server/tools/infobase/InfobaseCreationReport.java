/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import static com.ditrix.edt.mcp.server.tools.infobase.CreatedApplicationLookup.READ_BACK_MAX_POLLS;
import static com.ditrix.edt.mcp.server.tools.infobase.CreatedApplicationLookup.READ_BACK_POLL_DELAY_MS;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.KEY_APPLICATIONS;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.KEY_BOUND_TO_PROJECT;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.KEY_INFOBASE_FILE;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.KEY_INFOBASE_NAME;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.KEY_INFOBASE_REF;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.KEY_INFOBASE_SERVER;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationCredentials.putCredentialVerification;

import java.nio.file.Path;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.utils.AllowedRoots;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.infobase.CreatedApplicationLookup.ApplicationReadBack;
import com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationCredentials.CredentialStoreReport;
import com.ditrix.edt.mcp.server.utils.ServerInfobaseTarget;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.google.gson.JsonObject;

/** Renders the creation outcome and any application read-back limitations. */
final class InfobaseCreationReport
{
    private InfobaseCreationReport()
    {
    }

    /** {@code action} value (and message verb) for mode='create'. */
    static final String ACTION_CREATED = "created"; //$NON-NLS-1$

    /** {@code action} value (and message verb) for mode='register'. */
    static final String ACTION_REGISTERED = "registered"; //$NON-NLS-1$

    /**
     * Immutable parameter-object bundling the identity + read-back inputs shared by the success-result
     * builders ({@link InfobaseCreationResult#buildSuccessResult} and {@link StandaloneCreationReport#buildStandaloneServerResult}): the project
     * name/handle, the infobase directory and display name, and the {@link IApplicationManager} used
     * for the application read-back. Keeps those builders under the parameter-count threshold without
     * changing what they compute. Package-visible so the unit tests can drive the result builders.
     */
    static final class ResultContext
    {
        final String projectName;
        final Path infobaseDir;
        final String infobaseName;
        final IApplicationManager appManager;
        final IProject project;
        final ServerInfobaseTarget serverTarget;

        ResultContext(String projectName, Path infobaseDir, String infobaseName,
                IApplicationManager appManager, IProject project)
        {
            this(projectName, infobaseDir, infobaseName, appManager, project, null);
        }

        ResultContext(String projectName, Path infobaseDir, String infobaseName,
                IApplicationManager appManager, IProject project, ServerInfobaseTarget serverTarget)
        {
            this.projectName = projectName;
            this.infobaseDir = infobaseDir;
            this.infobaseName = infobaseName;
            this.appManager = appManager;
            this.project = project;
            this.serverTarget = serverTarget;
        }

        String location()
        {
            return serverTarget == null ? shownDir() : serverTarget.presentation();
        }

        private String shownDir()
        {
            return AllowedRoots.displayOr(infobaseDir.toAbsolutePath(), String.valueOf(infobaseDir.getFileName()));
        }

        void putLocation(ToolResult result)
        {
            if (serverTarget == null)
            {
                result.put(KEY_INFOBASE_FILE, shownDir());
            }
            else
            {
                result.put(KEY_INFOBASE_SERVER, serverTarget.server())
                    .put(KEY_INFOBASE_REF, serverTarget.infobase());
            }
        }

        /** Include the exact cleanup address even when registration or association failed. */
        void putRegistrationIdentity(JsonObject result, InfobaseReference reference)
        {
            result.addProperty("registrationId", reference.getUuid().toString()); //$NON-NLS-1$
            result.addProperty("project", projectName); //$NON-NLS-1$
            result.addProperty(KEY_INFOBASE_NAME, infobaseName);
            if (serverTarget == null)
            {
                result.addProperty(KEY_INFOBASE_FILE, shownDir());
            }
            else
            {
                result.addProperty(KEY_INFOBASE_SERVER, serverTarget.server());
                result.addProperty(KEY_INFOBASE_REF, serverTarget.infobase());
            }
        }
    }

    /**
     * Builds the ERROR result for {@link com.ditrix.edt.mcp.server.tools.infobase.CreatedApplicationLookup.BindingOutcome#NOT_BOUND}: the infobase exists but the project
     * has no application for it. The payload is deliberately kept (issue #412) — {@code action} says
     * what happened to the DATABASE, {@code infobaseFile}/{@code infobaseName} say which one, and
     * {@code applications} is the evidence — so that "this failed" can never be read as "nothing
     * happened".
     *
     * @param subject what happened to the database, for the log line
     * @param errorText the full error text (the not-bound wording plus any setDefault/credentials
     *            notes); it is carried as {@code error}, which is also what the client shows as text —
     *            no second {@code message} copy to drift from it
     */
    static ToolResult notBoundResult(ResultContext rc, String verb,
            ApplicationReadBack readBack, String subject, String errorText)
    {
        Log.error("create_infobase: " + subject //$NON-NLS-1$
            + " but no application appeared for project " + rc.projectName //$NON-NLS-1$
            + " within the read-back budget", null); //$NON-NLS-1$
        ToolResult result = ToolResult.error(errorText)
            .put(McpKeys.ACTION, verb)
            .put(McpKeys.PROJECT, rc.projectName)
            .put(KEY_INFOBASE_NAME, rc.infobaseName)
            .put(KEY_BOUND_TO_PROJECT, false);
        rc.putLocation(result);
        putApplications(result, readBack);
        return result;
    }

    static ToolResult creationResult(ResultContext context, String verb,
            ApplicationReadBack readBack, CredentialStoreReport credentials)
    {
        ToolResult result = ToolResult.success().put(McpKeys.ACTION, verb)
            .put(McpKeys.PROJECT, context.projectName).put(KEY_INFOBASE_NAME, context.infobaseName);
        context.putLocation(result);
        putApplications(result, readBack);
        putCredentialVerification(result, credentials);
        String id = readBack.appId();
        return id == null ? result : result.put(McpKeys.APPLICATION_ID, id);
    }

    /**
     * Echoes the applications the read-back saw — and OMITS the key entirely when no read produced a
     * snapshot at all. An empty array would say "the project has no applications", which is a claim
     * a failed read never made.
     */
    static void putApplications(ToolResult result, ApplicationReadBack readBack)
    {
        if (readBack.appsArray != null)
        {
            result.put(KEY_APPLICATIONS, readBack.appsArray);
        }
    }

    /**
     * The {@link com.ditrix.edt.mcp.server.tools.infobase.CreatedApplicationLookup.BindingOutcome#NOT_BOUND} wording: both facts (the database is there, the application
     * is not), what it blocks, and what to do next. It does NOT offer {@code delete_infobase} as the
     * cure — that tool resolves its target only among the project's applications, so it cannot address
     * an infobase that has none.
     */
    static String notBoundMessage(String subject, String projectName, boolean register)
    {
        return subject + ", but it did NOT appear as an application of project '" + projectName //$NON-NLS-1$
            + "': the association was requested and raised no error, yet the project's applications " //$NON-NLS-1$
            + "were read back " + READ_BACK_MAX_POLLS + " times over " //$NON-NLS-1$ //$NON-NLS-2$
            + (READ_BACK_MAX_POLLS - 1) * READ_BACK_POLL_DELAY_MS
            + " ms, and the last read compared every one of them without finding it. " //$NON-NLS-1$
            + (register
                ? "The existing database is untouched. " //$NON-NLS-1$
                : "The database files were created and are intact - do NOT create them again. ") //$NON-NLS-1$
            + "Nothing can target this infobase until its application appears: update_database / " //$NON-NLS-1$
            + "create_launch_config / launch address an application by applicationId, and " //$NON-NLS-1$
            + "this infobase has none. Call " //$NON-NLS-1$
            + "get_applications('" + projectName //$NON-NLS-1$
            + "') to re-check (applications surface asynchronously); if it stays absent, check the " //$NON-NLS-1$
            + "EDT error log - the registration completed, but the project's application provider " //$NON-NLS-1$
            + "did not surface it."; //$NON-NLS-1$
    }

    /**
     * The {@link com.ditrix.edt.mcp.server.tools.infobase.CreatedApplicationLookup.BindingOutcome#UNVERIFIED} wording: the binding was neither confirmed nor refuted. It
     * claims nothing about the application, states the actual reason the read-back settled nothing
     * (a failed read and an interrupted poll are different, and only one of them leaves a log entry),
     * and names the one call that settles it.
     */
    static String unverifiedMessage(String subject, String projectName, String reason)
    {
        return subject + ". The association with project '" + projectName //$NON-NLS-1$
            + "' was requested and raised no error, but " + reason //$NON-NLS-1$
            + ", so the binding is UNVERIFIED - this call did not establish whether the application " //$NON-NLS-1$
            + "is there. Call get_applications('" + projectName //$NON-NLS-1$
            + "') to confirm it before chaining into update_database / create_launch_config / " //$NON-NLS-1$
            + "launch."; //$NON-NLS-1$
    }

    /** Joins the two optional message notes, either of which may be {@code null}. */
    static String concatNotes(String first, String second)
    {
        return (first != null ? first : "") + (second != null ? second : ""); //$NON-NLS-1$ //$NON-NLS-2$
    }

    static void copyFailureFields(JsonObject json, ToolResult failed)
    {
        for (var entry : json.entrySet())
        {
            if (!entry.getKey().equals("error") && !entry.getKey().equals("message")) //$NON-NLS-1$ //$NON-NLS-2$
            {
                failed.put(entry.getKey(), entry.getValue());
            }
        }
    }
}
