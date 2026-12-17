/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.*;

import java.time.Instant;
import java.util.Map;

import org.eclipse.emf.ecore.EReference;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.Session;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.MetadataAutoSort;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataOrdering;
import com.ditrix.edt.mcp.server.utils.MetadataRegistration;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.QueryValidationJobs;
import com.google.gson.JsonObject;

/** Reports project lock conflicts, registration and autosort after metadata creation. */
public final class CreationLifecycle
{
    private CreationLifecycle() {}

    /** This is a same-project candidate, not verified ownership of the Configuration lock. */
    public static String activeValidationHint(QueryValidationJobs jobs, String projectName)
    {
        var job = jobs.runningForProject(projectName);
        return job == null ? "" : "\nA validate_query job for this project is still active (started " //$NON-NLS-1$ //$NON-NLS-2$
            + Instant.ofEpochMilli(job.getStartedAtMs()) + "). It may be holding a read lock. " //$NON-NLS-1$
            + "Check get_job_status for jobId '" + job.getId() + "' before retrying."; //$NON-NLS-1$
    }

    public static String describeCreateFailure(String message, String projectName, QueryValidationJobs jobs)
    {
        // Only the top-level Configuration write is diagnosed here. Other writers can lock
        // different resources or scopes; the same-project read job is a candidate, not proof.
        if (message != null && message.contains("failed to lock resource") //$NON-NLS-1$
            && message.contains("\"Configuration\"") && message.contains("for writing")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return message + activeValidationHint(jobs, projectName);
        }
        return message;
    }

    public static String afterCreate(Map<String, String> params, String result,
        java.util.function.BiFunction<String, String, MetadataAutoSort.Notice> autosort)
    {
        if (ToolResult.isErrorPayload(result))
        {
            return result;
        }
        try
        {
            JsonObject body = com.google.gson.JsonParser.parseString(result).getAsJsonObject();
            String fqn = Session.resultMember(body, "fqn");
            MetadataAutoSort.Notice notice = fqn == null ? null
                : autosort.apply(JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME), fqn);
            return notice == null ? result : notice.annotate(result);
        }
        catch (Exception e)
        {
            return ToolResult.errorAfterMutation("Metadata was created, but its autosort policy could not be reported: "
                + Session.failure(e) + ". Inspect the collection with sort_metadata mode=list before retrying.").toJson();
        }
    }

    public static String afterExport(Map<String, String> params, String result, boolean drainEstablished)
    {
        if (HostKind.current() != HostKind.HEADLESS
            || ToolResult.isErrorPayload(result)) return result;
        JsonObject body = com.google.gson.JsonParser.parseString(result).getAsJsonObject();
        String fqn = Session.resultMember(body, "fqn");
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String[] parts = fqn == null ? new String[0] : fqn.split("\\.");
        if (parts.length != 2 || MetadataTypeUtils.getConfigReferenceName(parts[0]) == null) return result;
        if (!drainEstablished || MetadataRegistration.verify(projectName,
            "src/Configuration/Configuration.mdo", "Configuration", fqn)
            != MetadataRegistration.State.PRESENT)
        {
            return ToolResult.errorAfterMutation("Metadata '" + fqn + "' was created, but Configuration.mdo "
                + "does not confirm its registration on disk. Run resync_to_disk for project '" + projectName
                + "' and inspect the registration before retrying or committing.").put("fqn", fqn).toJson();
        }
        return result;
    }

    public static MetadataAutoSort.Notice createdAutosortNotice(CreateMetadataService service,
        String projectName, String fqn)
    {
        if (!MetadataAutoSort.isInstalled())
        {
            return null;
        }
        ResolvedProject ctx = service.new Session().resolve(projectName, fqn);
        if (ctx.hasError())
        {
            throw new IllegalStateException(ctx.error);
        }
        if (ctx.scope.isExternalObjects())
        {
            return null;
        }
        BmModelResolver.Resolution bm = BmModelResolver.resolve(ctx.project);
        if (!bm.isAvailable())
        {
            throw new IllegalStateException(bm.actionableError(TOOL_NAME, "Read the created object before retrying."));
        }
        MetadataAutoSort.Settings autosort = MetadataAutoSort.forProject(ctx.project);
        return BmTransactions.read(bm.getModel(), "CreatedMetadataAutosort", (tx, pm) ->
            creationNotice(tx.toTransactionObject(ctx.config), fqn, autosort));
    }

    public static MetadataAutoSort.Notice creationNotice(Configuration config, String fqn, MetadataAutoSort.Settings autosort)
    {
        if (MetadataNodeResolver.resolveAddress(MetadataScope.ofConfiguration(config), fqn, false) == null)
        {
            return null;
        }
        var destination = MetadataOrdering.destination(config, fqn);
        EReference ref = destination.collections().get(0);
        return autosort.forCollection(ref).notice(
            MetadataOrdering.collectionAddress(destination.owner(), ref), MetadataAutoSort.CREATED);
    }
}
