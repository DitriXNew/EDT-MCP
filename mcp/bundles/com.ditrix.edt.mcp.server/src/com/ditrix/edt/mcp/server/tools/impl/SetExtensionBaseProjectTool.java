// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.extension.BaseProjectChange;
import com.ditrix.edt.mcp.server.tools.extension.BaseProjectJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;

/**
 * Changes the base configuration project of an existing extension, as EDT's project editor does: one
 * {@code IDependentProjectManager.setParent} call. EDT rewrites {@code DT-INF/PROJECT.PMF} and restarts the
 * extension; adopted objects, their UUIDs and the applications stay as they are.
 *
 * See {@link BaseProjectChange} for the preview, update and restart protocol and {@link BaseProjectJobs} for its job.
 */
public class SetExtensionBaseProjectTool implements IMcpTool
{
    public static final String NAME = "set_extension_base_project"; //$NON-NLS-1$

    static final String KEY_BASE_PROJECT_NAME = "baseProjectName"; //$NON-NLS-1$
    static final String KEY_CONFIRM = "confirm"; //$NON-NLS-1$

    /** Input key: how long a confirmed call waits for the change before it answers with its job. */
    static final String KEY_WAIT_SECONDS = "waitSeconds"; //$NON-NLS-1$

    static final int DEFAULT_WAIT_SECONDS = 20;

    static final int MAX_WAIT_SECONDS = 45;

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Change the base configuration project of an existing extension project, as EDT's project editor " //$NON-NLS-1$
            + "does: EDT rewrites DT-INF/PROJECT.PMF and restarts the extension. Call once WITHOUT confirm to " //$NON-NLS-1$
            + "preview (adopted objects with no counterpart in the new base, which applications update_database " //$NON-NLS-1$
            + "would then target), then again with confirm=true to apply; an unfinished change returns a jobId - " //$NON-NLS-1$
            + "poll get_job_status, do not call again. Nothing is adopted, removed or " //$NON-NLS-1$
            + "re-linked. Full parameters and examples: call get_tool_guide('set_extension_base_project')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME, "Extension project whose base project changes.", true) //$NON-NLS-1$
            .stringProperty(KEY_BASE_PROJECT_NAME, "Open configuration project that becomes the base.", true) //$NON-NLS-1$
            .booleanProperty(KEY_CONFIRM, "true = apply; default false = preview only (no change).") //$NON-NLS-1$
            .integerProperty(KEY_WAIT_SECONDS, "Per-call wait of a confirmed change, default 20, integer 0..45; expiry " //$NON-NLS-1$
                + "does not cancel the change", 0, MAX_WAIT_SECONDS) //$NON-NLS-1$
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the operation succeeded", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(McpKeys.ACTION, "'preview' (nothing changed), 'changed' or 'unchanged'.") //$NON-NLS-1$
            .booleanProperty("confirmationRequired", "true on a preview; absent otherwise.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(McpKeys.PROJECT, "The extension project.") //$NON-NLS-1$
            .stringProperty("previousBase", "The base project before the change (from the manifest when EDT cannot resolve it).") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("baseProject", "The requested (preview) or new base project.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("manifestBase", "Base-Project read from DT-INF/PROJECT.PMF after the call.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("restart", "'completed' or 'pending' (still restarting; do not call again); only when changed.") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty("keepMappingByIds", "The extension root's keepMappingToExtendedConfigurationObjectsByIDs.") //$NON-NLS-1$ //$NON-NLS-2$
            .objectProperty("adopted", //$NON-NLS-1$
                "Adopted objects against the base: total, linked, matchedByName, uuidDiffers, missing, rows[{fqn,pair}], " //$NON-NLS-1$
                + "truncated; or unavailable (reason) instead of the counts.") //$NON-NLS-1$
            .objectProperty("applications", //$NON-NLS-1$
                "before/after: {owner, ids[]} of the applications update_database would target, or unavailable (reason).") //$NON-NLS-1$
            .stringArrayProperty("warnings", "Consequences to check; only the applicable ones.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringArrayProperty("next", "Suggested follow-up calls.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(BackgroundJobPolling.KEY_JOB_ID, "Only while the change still runs: poll get_job_status with it.") //$NON-NLS-1$
            .stringProperty("status", "'running' while the change still runs; absent otherwise.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(McpKeys.MESSAGE, "Human-readable status message.") //$NON-NLS-1$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.JSON;
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String missing = JsonUtils.requireArgument(params, McpKeys.PROJECT_NAME);
        if (missing == null)
        {
            missing = JsonUtils.requireArgument(params, KEY_BASE_PROJECT_NAME, BaseProjectChange.BASE_DISCOVERY_HINT);
        }
        if (missing != null)
        {
            return missing;
        }
        Integer waitSeconds = BackgroundJobPolling.readWaitSeconds(params, KEY_WAIT_SECONDS, DEFAULT_WAIT_SECONDS,
            MAX_WAIT_SECONDS);
        if (waitSeconds == null)
        {
            return BackgroundJobPolling.waitSecondsError(KEY_WAIT_SECONDS, params.get(KEY_WAIT_SECONDS),
                DEFAULT_WAIT_SECONDS, MAX_WAIT_SECONDS);
        }
        return BaseProjectJobs.run(JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME).trim(),
            JsonUtils.extractStringArgument(params, KEY_BASE_PROJECT_NAME).trim(),
            JsonUtils.extractBooleanArgument(params, KEY_CONFIRM, false), waitSeconds.intValue());
    }
}
