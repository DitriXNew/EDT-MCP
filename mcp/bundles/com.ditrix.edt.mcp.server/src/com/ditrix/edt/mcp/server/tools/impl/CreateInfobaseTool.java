/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.KEY_ACCESS;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.KEY_APPLICATIONS;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.KEY_APPLICATION_KIND;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.KEY_BOUND_TO_PROJECT;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.KEY_INFOBASE_FILE;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.KEY_INFOBASE_NAME;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.KEY_INFOBASE_REF;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.KEY_INFOBASE_SERVER;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.KEY_USER;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.KEY_VERIFICATION;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.KEY_VERIFICATION_REASON;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.KIND_INFOBASE;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.KIND_STANDALONE_SERVER;

import java.util.Map;

import com.ditrix.edt.mcp.server.utils.AllowedRoots;
import com.ditrix.edt.mcp.server.utils.LocationScrubber;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation;

/**
 * Creates a new FILE infobase (1C:Enterprise database) and binds it to a configuration
 * project so it appears as an application in {@code get_applications}.
 *
 * <p>The two steps below are two separate FACTS, and the second one is not implied by the first:
 * {@code associate} returning without an exception does not mean the project has the application.
 * The tool therefore reads the applications back and reports what that read-back established —
 * bound, measured absent (an error that still says the database exists), or unverified (issue #412).
 *
 * <p>The operation decomposes into two distinct steps:
 * <ol>
 *   <li>Create the infobase on disk via {@code IInfobaseCreationOperation} (which shells out to
 *       the 1C thick client {@code 1cv8 CREATEINFOBASE}) — requires a registered 1C platform
 *       runtime. This step runs in a background Eclipse Job with a bounded timeout (120 s).</li>
 *   <li>Associate the infobase with the project via {@code IInfobaseAssociationManager.associate},
 *       which causes {@code InfobaseApplicationProvisionDelegate} to surface a new
 *       {@code IInfobaseApplication} of type {@code com.e1c.g5.dt.applications.type.infobase}.</li>
 * </ol>
 *
 * <p><strong>Unattended-safety:</strong> the create operation runs entirely in a background Job;
 * no SWT / UI-thread code is executed. A fast platform-availability probe fires before the Job
 * is submitted — if no 1C platform runtime is registered the tool fails immediately with an
 * actionable message instead of hanging.
 *
 * <p>Creates file infobases or registers existing file/cluster infobases. Cluster registration
 * uses EDT's typed server reference; EDT may connect while associating when a runtime is installed.
 */
public class CreateInfobaseTool implements IMcpTool
{
    /** MCP tool name. */
    public static final String NAME = "create_infobase"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Create a file infobase or register an existing file/cluster infobase and bind it to an EDT project. " //$NON-NLS-1$
            + "EDT may open a Designer connection during binding when a runtime is installed. " //$NON-NLS-1$
            + "Passing user/password/access STORES those credentials in EDT's infobase settings - " //$NON-NLS-1$
            + "the secret PERSISTS beyond this call and is reused by later connections. Parameters and " //$NON-NLS-1$
            + "examples: get_tool_guide('create_infobase')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT configuration project to bind the new infobase to (required).", true) //$NON-NLS-1$
            .enumProperty("mode", //$NON-NLS-1$
                "'create' (default) = make a new file infobase at infobaseFile (launches the 1C " //$NON-NLS-1$
                + "platform); 'register' = add an EXISTING infobase at infobaseFile or " //$NON-NLS-1$
                + "infobaseServer + infobaseRef " //$NON-NLS-1$
                + "(no platform launch). With applicationKind='standaloneServer', mode='register' " //$NON-NLS-1$
                + "wraps an EXISTING file infobase (a 1Cv8.1CD must be present) with a standalone " //$NON-NLS-1$
                + "server instead of creating a new one.", //$NON-NLS-1$
                "create", "register") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(KEY_INFOBASE_FILE, AllowedRoots.describe(
                "File-infobase directory. Required unless infobaseServer + infobaseRef are given")) //$NON-NLS-1$
            .stringProperty(KEY_INFOBASE_SERVER,
                "Existing cluster address, e.g. localhost:1541. Requires infobaseRef and mode='register'; " //$NON-NLS-1$
                + "mutually exclusive with infobaseFile. Does not create a server database.") //$NON-NLS-1$
            .stringProperty(KEY_INFOBASE_REF,
                "Existing infobase name on infobaseServer. Server registration requires " //$NON-NLS-1$
                + "applicationKind='infobase'; web URLs and connection strings are not accepted.") //$NON-NLS-1$
            .stringProperty(KEY_INFOBASE_NAME,
                "Display name for the new infobase. If omitted, a name is auto-generated by EDT.") //$NON-NLS-1$
            .stringProperty("platform", //$NON-NLS-1$
                "1C platform version mask to use for creation (e.g. '8.3.25'). If omitted, EDT " //$NON-NLS-1$
                + "resolves the best available installed version automatically.") //$NON-NLS-1$
            .booleanProperty("setDefault", //$NON-NLS-1$
                "Set the new infobase as the default application for the project after creation " //$NON-NLS-1$
                + "(default false).") //$NON-NLS-1$
            .enumProperty(KEY_APPLICATION_KIND,
                "'infobase' (default) = a file infobase or existing cluster infobase; " //$NON-NLS-1$
                + "'standaloneServer' = an autonomous (standalone) server that creates and serves a " //$NON-NLS-1$
                + "new file infobase and exposes a web URL for HTTP testing (requires a registered 1C " //$NON-NLS-1$
                + "standalone-server runtime, platform >= 8.3.23). With mode='register' the server " //$NON-NLS-1$
                + "instead wraps an EXISTING file infobase (a 1Cv8.1CD must be present at infobaseFile) " //$NON-NLS-1$
                + "rather than creating a new one. The web port is auto-allocated by " //$NON-NLS-1$
                + "EDT and reported back as 'port'/'webUrl' in the result.", //$NON-NLS-1$
                KIND_INFOBASE, KIND_STANDALONE_SERVER)
            .stringProperty(KEY_USER,
                "Infobase connection user to store so update_database / launch can authenticate " //$NON-NLS-1$
                + "the update agent (issue #194). Selects an EXISTING user; most useful with " //$NON-NLS-1$
                + "mode='register' (the existing base already has users). Omit to store no credentials. " //$NON-NLS-1$
                + "Accepted for applicationKind='infobase', and for applicationKind='standaloneServer' " //$NON-NLS-1$
                + "with mode='register'; rejected for a newly created standalone server " //$NON-NLS-1$
                + "(mode='create').") //$NON-NLS-1$
            .stringProperty("password", //$NON-NLS-1$
                "Password for 'user'. Optional; default empty (demo bases use an empty password). " //$NON-NLS-1$
                + "Same applicationKind/mode restriction as 'user'.") //$NON-NLS-1$
            .enumProperty(KEY_ACCESS,
                "Authentication kind for the stored credentials: 'INFOBASE' (default, 1C user auth) " //$NON-NLS-1$
                + "or 'OS'. Credentials are stored when ANY of user/password/access is given; " //$NON-NLS-1$
                + "access='OS' on its own stores OS-authentication settings (no 1C user/password). " //$NON-NLS-1$
                + "Applies to applicationKind='infobase' (a file infobase), and to " //$NON-NLS-1$
                + "applicationKind='standaloneServer' with mode='register'; rejected for " //$NON-NLS-1$
                + "a newly created standalone server (mode='create').", //$NON-NLS-1$
                "INFOBASE", "OS") //$NON-NLS-1$ //$NON-NLS-2$
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the operation succeeded", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(McpKeys.ACTION, "'created' (mode=create) or 'registered' (mode=register).") //$NON-NLS-1$
            .stringProperty(KEY_APPLICATION_KIND,
                "'infobase' or 'standaloneServer' — the kind of application created.") //$NON-NLS-1$
            .stringProperty(McpKeys.PROJECT, "Name of the configuration project.") //$NON-NLS-1$
            .stringProperty(KEY_INFOBASE_FILE, "The infobase directory, as '<root>/<path>'.") //$NON-NLS-1$
            .stringProperty(KEY_INFOBASE_SERVER, "Registered cluster address; server infobases only.") //$NON-NLS-1$
            .stringProperty(KEY_INFOBASE_REF, "Registered cluster infobase name; server infobases only.") //$NON-NLS-1$
            .stringProperty(KEY_INFOBASE_NAME, "Display name of the created infobase.") //$NON-NLS-1$
            .stringProperty("webUrl", //$NON-NLS-1$
                "applicationKind='standaloneServer' only: the infobase web URL for HTTP testing. " //$NON-NLS-1$
                + "Best-effort: absent if EDT could not resolve the URL (the server is still created).") //$NON-NLS-1$
            .integerProperty("port", //$NON-NLS-1$
                "applicationKind='standaloneServer' only: the ACTUAL web port EDT allocated, parsed " //$NON-NLS-1$
                + "from the resolved webUrl (the endpoint is read from EDT's configuration, not " //$NON-NLS-1$
                + "probed). Absent if webUrl could not be resolved.") //$NON-NLS-1$
            .objectArrayProperty(KEY_APPLICATIONS,
                "Applications bound to the project after creation (same shape as get_applications). " //$NON-NLS-1$
                + "Lists the applications the read-back could read; an application whose properties " //$NON-NLS-1$
                + "could not be read is left out, and - unless the new application was already " //$NON-NLS-1$
                + "matched - makes boundToProject absent. The key itself is omitted when the " //$NON-NLS-1$
                + "applications could not be listed at all.") //$NON-NLS-1$
            .booleanProperty(KEY_BOUND_TO_PROJECT,
                "Whether the infobase actually appeared as an application of the project, as " //$NON-NLS-1$
                + "ESTABLISHED by the read-back that follows the association. true = the application " //$NON-NLS-1$
                + "is there (applicationId is echoed whenever the platform gave it one). false = the " //$NON-NLS-1$
                + "read-back completed and the " //$NON-NLS-1$
                + "application is NOT there, so the call is reported as an error - the database " //$NON-NLS-1$
                + "itself still exists (see 'action' and 'infobaseFile'). ABSENT = the applications " //$NON-NLS-1$
                + "could not be compared (the read failed, the call was interrupted before the poll " //$NON-NLS-1$
                + "budget was spent, or an application's identity was unreadable), so the binding " //$NON-NLS-1$
                + "is unverified: call get_applications to confirm it.") //$NON-NLS-1$
            .stringProperty(McpKeys.APPLICATION_ID,
                "ID of the newly created application (for chaining into update_database).") //$NON-NLS-1$
            .stringProperty("registrationId", //$NON-NLS-1$
                "Fresh global launcher UUID for a file/cluster infobase, also returned on failed registration rollback. " //$NON-NLS-1$
                + "Use with exact infobaseName for explicit delete_infobase registration cleanup; not an applicationId.") //$NON-NLS-1$
            .enumProperty(KEY_VERIFICATION,
                "Credential read-back outcome when credentials were requested: verified, " //$NON-NLS-1$
                    + "mismatched, or not_verifiable.", //$NON-NLS-1$
                "verified", "mismatched", "not_verifiable") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .stringProperty(KEY_VERIFICATION_REASON,
                "Why credential read-back mismatched or could not prove a stored entry exists.") //$NON-NLS-1$
            .stringProperty(McpKeys.MESSAGE, "Human-readable status message.") //$NON-NLS-1$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.JSON;
    }

    /**
     * {@code create_infobase} launches the 1C platform / standalone-server runtime and reads the
     * project's applications back, either of which can open an infobase connection and raise EDT's
     * access-settings dialog — so it opts into the auth-dialog-suppressor scope (issue #270).
     */
    @Override
    public boolean connectsToInfobase()
    {
        return true;
    }

    @Override
    public String execute(Map<String, String> params)
    {
        // Answers name a location by its Allowed root, never by the folder.
        return LocationScrubber.scrubAnswer(executeInRoots(params));
    }

    private String executeInRoots(Map<String, String> params)
    {
        return InfobaseCreation.execute(params);
    }
}
