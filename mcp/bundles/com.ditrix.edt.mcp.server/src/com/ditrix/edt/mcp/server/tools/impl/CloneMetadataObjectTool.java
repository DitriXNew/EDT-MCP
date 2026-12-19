/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.JsonArrayArguments;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.base.AbstractMetadataCloneTool;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneProblems;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneProjects;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneVerification;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CrossCloneProjects;
import com.ditrix.edt.mcp.server.tools.metadata.clone.LocalCloneProject;
import com.ditrix.edt.mcp.server.utils.CloneCallEvidence;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.MetadataClonePlan;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.eclipse.core.resources.IProject;

/** Previewed, native EDT cloning of one configuration top object. */
public class CloneMetadataObjectTool extends AbstractMetadataCloneTool
{
    private static final String NEW_NAME = "newName";
    private static final String CONFIRM = "confirm";
    private static final String EXPECTED_HASH = "expectedHash";
    private static final String TRANSFER = "transfer";

    public static final String NAME = "clone_metadata_object";

    /** The optional destination project of a cross-project clone (issue #933 PR-3). */
    public static final String TARGET_PROJECT_NAME = "targetProjectName";

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Clone one metadata object with EDT's native paste semantics. Call once without confirm to preview, "
            + "then repeat the same newName and transfer selection with confirm=true and expectedHash. "
            + "Code text stays unchanged; incoming relations transfer only when selected. "
            + "Full parameters and examples: call get_tool_guide('clone_metadata_object').";
    }

    @Override
    public String getInputSchema()
    {
        JsonObject schema = JsonParser.parseString(JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME, "Configuration or extension project of the source (an extension's own "
                + "objects only); the clone stays here unless targetProjectName is set", true)
            .stringProperty(TARGET_PROJECT_NAME, "Another configuration or extension project to clone into; omit to "
                + "clone inside projectName. No transfer; references missing there are refused")
            .stringProperty("fqn", "Top Catalog, Document, Report, DataProcessor, Constant, Enum, InformationRegister, "
                + "ScheduledJob, non-global CommonModule, Role, CommonForm, ExchangePlan, CommonTemplate, "
                + "CommonCommand, FunctionalOption or CommonPicture FQN. "
                + "Only the TYPE token may be Russian/English; "
                + "Name is a programmatic identifier, not a synonym", true)
            .stringProperty(NEW_NAME, "Unused 1C identifier; omit for EDT's automatic free name")
            .booleanProperty(CONFIRM, "Default false: preview only. True requires expectedHash from the same preview scope")
            .stringProperty(EXPECTED_HASH, "contentHash from preview; required with confirm=true")
            .objectArrayProperty(TRANSFER, "Default []: keep incoming relations unchanged. Select {kind:'subsystem'|"
                + "'roleRights', owner:'Subsystem.X'|'Role.Y'} and preview that selection before confirming")
            .build()).getAsJsonObject();
        JsonObject item = JsonParser.parseString(JsonSchemaBuilder.object()
            .enumProperty("kind", "Relation to replicate", true, "subsystem", "roleRights")
            .stringProperty("owner", "Owner FQN from incomingRelations with transferSupport=supported", true)
            .build()).getAsJsonObject();
        item.addProperty("additionalProperties", false);
        schema.getAsJsonObject("properties").getAsJsonObject(TRANSFER).add("items", item);
        return GsonProvider.toJson(schema);
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the operation succeeded", true)
            .enumProperty("action", "Preview or applied native clone", "preview", "cloned")
            .stringProperty("sourceFqn", "Canonical source FQN")
            .stringProperty("fqn", "Actual created FQN, present after cloning")
            .stringProperty(TARGET_PROJECT_NAME, "Destination project of a cross-project clone")
            .stringArrayProperty("missingReferences", "On a cross-project refusal: referenced objects the destination "
                + "lacks")
            .stringProperty("contentHash", "Preview token covering source, disk, destination names and selected owners")
            .stringProperty("namePolicy", "callerSupplied or edtAutomatic")
            .objectArrayProperty("incomingRelations", "Incoming references grouped by kind; each has owner and transferSupport")
            .booleanProperty("referenceScanComplete", "Whether the indexed incoming reference scan was complete")
            .booleanProperty("supported", "Whether this source passed clone validation")
            .objectArrayProperty("resources", "Source file inventory, or destination files with expected hashes after cloning")
            .objectArrayProperty("codeReferences", "Literal source-name occurrences in copied text files: file and 1-based line")
            .objectArrayProperty("transferred", "Explicit relation selections applied")
            .objectArrayProperty("selectedTransfers", "Explicit selections included in this preview scope")
            .objectArrayProperty("notCopied", "Incoming relations left on the source")
            .integerProperty("modelObjects", "Number of owned model nodes inventoried")
            .stringProperty("codeReferencePolicy", "preserveText; no semantic BSL/query rewriting")
            .stringProperty("incomingReferencePolicy", "explicitSelection")
            .stringProperty("roleMembershipPolicy", "platformDefaultsExceptSelectedRows")
            .stringProperty("subsystemMembershipPolicy", "selectedOnly")
            .booleanProperty("persisted", "True only after export drain and resource verification")
            .stringProperty("warning", "Runtime acceptance limits and partial-result recovery advice")
            .stringArrayProperty(WriteScope.RESULT_MEMBER, WriteScope.OUTPUT_SCHEMA_DESCRIPTION)
            .build();
    }

    @Override
    protected String validateRequest(Map<String, String> params)
    {
        String required = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME, "fqn");
        if (required != null)
        {
            return required;
        }
        String error = MetadataClonePlan.requestError(JsonUtils.extractStringArgument(params, "fqn"),
            JsonUtils.extractStringArgument(params, NEW_NAME),
            JsonUtils.extractBooleanArgument(params, CONFIRM, false),
            JsonUtils.extractStringArgument(params, EXPECTED_HASH), params.get(TRANSFER));
        if (error == null)
        {
            error = CloneProjects.targetRequestError(JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME),
                params.containsKey(TARGET_PROJECT_NAME), JsonUtils.extractStringArgument(params, TARGET_PROJECT_NAME),
                JsonArrayArguments.extractObjectArray(params, TRANSFER));
        }
        return error == null ? null : ToolResult.error(error).toJson();
    }

    @Override
    protected String beforeUiThreadOrError(Map<String, String> params)
    {
        return CloneProjects.exportGateError(JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME),
            JsonUtils.extractStringArgument(params, TARGET_PROJECT_NAME));
    }

    @Override
    protected String executeClone(Map<String, String> params, CloneCallEvidence evidence)
        throws Exception
    {
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String fqn = MetadataTypeUtils.normalizeFqn(JsonUtils.extractStringArgument(params, "fqn"));
        String newName = JsonUtils.extractStringArgument(params, NEW_NAME);
        boolean confirm = JsonUtils.extractBooleanArgument(params, CONFIRM, false);
        String expectedHash = JsonUtils.extractStringArgument(params, EXPECTED_HASH);
        List<JsonObject> transfer = JsonArrayArguments.extractObjectArray(params, TRANSFER);
        ProjectContext ctx = resolveProjectAndScope(projectName);
        if (ctx.hasError())
        {
            return ctx.error;
        }
        if (EdtAccess.projects().getV8ProjectManager() == null)
        {
            return ToolResult.error("EDT's project manager is unavailable. Wait for the project to load "
                + "or restart EDT, then preview again.").toJson();
        }
        if (ctx.scope.isExternalObjects())
        {
            return ToolResult.error("Project '" + projectName + "' is an external-objects project. "
                + "Use list_projects and select a configuration or extension project; external-objects projects "
                + "are unsupported by clone_metadata_object.").toJson();
        }
        String target = JsonUtils.extractStringArgument(params, TARGET_PROJECT_NAME);
        if (CloneProjects.crossProject(projectName, target))
        {
            return executeIntoProject(ctx, target, fqn, newName, confirm, expectedHash, evidence);
        }
        return LocalCloneProject.execute(ctx.project, projectName,
            new LocalCloneProject.CloneSubject(fqn, newName, transfer), confirm, expectedHash, evidence);
    }

    private String executeIntoProject(ProjectContext source, String targetName, String fqn, String newName,
        boolean confirm, String expectedHash, CloneCallEvidence evidence) throws Exception
    {
        String projectName = source.project.getName();
        String reload = com.ditrix.edt.mcp.server.utils.ProjectStateChecker.checkoutReloadErrorOrNull(targetName);
        if (reload != null)
        {
            return ToolResult.error(reload).toJson();
        }
        ProjectContext target = resolveProjectAndScope(targetName);
        if (target.hasError())
        {
            return target.error;
        }
        if (target.scope.isExternalObjects())
        {
            return ToolResult.error("Project '" + targetName + "' is an external-objects project. Use list_projects "
                + "and pass a configuration or extension project as targetProjectName; external-objects projects are "
                + "unsupported by clone_metadata_object.").toJson();
        }
        return new CrossCloneProjects(source.project, target.project, projectName, targetName, fqn, newName,
            confirm, expectedHash, evidence).execute();
    }

    @Override
    protected String refreshAfterExportAwait(Map<String, String> params, String result, boolean drainEstablished)
    {
        JsonObject response = JsonParser.parseString(result).getAsJsonObject();
        if (!"cloned".equals(resultString(response, "action")))
        {
            return result;
        }
        String fqn = resultString(response, "fqn");
        String warning = resultString(response, "warning");
        if (!drainEstablished)
        {
            return CloneProblems.partial(fqn, "export completion is unobservable", warning);
        }
        // The clone lives in the destination of a cross-project clone, which the result names.
        String target = resultString(response, TARGET_PROJECT_NAME);
        JsonArray references = new JsonArray();
        try
        {
            String failure = CloneVerification.verifyCommittedClone(response,
                Map.of(fqn, resultString(response, "cloneModelHash")), resultString(response, "configurationFile"),
                resultString(response, "sourceFqn"), references, reason -> CloneProblems.partial(fqn, reason, warning),
                cloneVerification(target != null ? target : JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME)));
            if (failure != null)
            {
                return failure;
            }
            response.remove("cloneModelHash");
            response.remove("configurationFile");
            response.remove("collection");
            response.add("codeReferences", references);
            response.addProperty("persisted", true);
            return GsonProvider.toJson(response);
        }
        catch (Exception e)
        {
            return CloneProblems.partial(fqn, unwrapCauseMessage(e), warning);
        }
    }

    protected CloneVerification.Verification cloneVerification(String projectName)
    {
        IProject project = com.ditrix.edt.mcp.server.utils.ProjectContext.of(projectName).project();
        return CloneVerification.verificationForProject(project);
    }

}
