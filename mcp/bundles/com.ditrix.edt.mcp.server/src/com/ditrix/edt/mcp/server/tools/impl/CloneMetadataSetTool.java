/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.JsonArrayArguments;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.base.AbstractMetadataCloneTool;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneProblems;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneProjects;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetProjects;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetValidation;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneTemplateSet;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneVerification;
import com.ditrix.edt.mcp.server.utils.CloneCallEvidence;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.PrefixRename;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Previewed, native EDT cloning of a set of configuration top objects into another project, with an optional
 * prefix swap. The copier of EDT moves one object at a time and keeps links between the objects pointing at the
 * source, so this tool copies every member with a rename hook and then retargets the links inside the set.
 */
public class CloneMetadataSetTool extends AbstractMetadataCloneTool
{
    private static final String KEY_PERSISTED = "persisted"; //$NON-NLS-1$
    private static final String CONFIRM = "confirm"; //$NON-NLS-1$
    private static final String EXPECTED_HASH = "expectedHash"; //$NON-NLS-1$

    public static final String NAME = "clone_metadata_set";

    /** The most objects one set may hold. */
    public static final int MAX_OBJECTS = 100;

    public static final String FQNS = "fqns";
    public static final String FROM_PREFIX = "fromPrefix";
    public static final String TO_PREFIX = "toPrefix";
    public static final String TARGET_PROJECT_NAME = "targetProjectName"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Clone a set of metadata objects into another project with EDT's native copy, optionally swapping a "
            + "name prefix. Call without confirm to preview the plan, then repeat the same arguments with "
            + "confirm=true and expectedHash. Every token starting with fromPrefix is rewritten in module text, "
            + "strings and model strings; links between the objects follow. "
            + "Full parameters and examples: call get_tool_guide('clone_metadata_set').";
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME, "Configuration or extension project of the source (an extension's "
                + "own objects only)", true)
            .stringProperty(TARGET_PROJECT_NAME, "Another configuration or extension project to clone into", true)
            .stringArrayProperty(FQNS, "1.." + MAX_OBJECTS + " top object FQNs (Catalog, Document, Report, "
                + "DataProcessor, Constant, Enum, InformationRegister, ScheduledJob, non-global CommonModule, Role, "
                + "CommonForm, ExchangePlan, CommonTemplate, CommonCommand, FunctionalOption, CommonPicture), or only "
                + "owned templates Type.Owner.Template.Name. Only the TYPE tokens may be Russian/English; Name is a "
                + "programmatic identifier", true)
            .stringProperty(FROM_PREFIX, "Name prefix in the source, for example Old_; only with toPrefix")
            .stringProperty(TO_PREFIX, "New prefix replacing fromPrefix; only with fromPrefix")
            .booleanProperty(CONFIRM, "Default false: preview only. True requires expectedHash from the same preview")
            .stringProperty(EXPECTED_HASH, "contentHash from preview; required with confirm=true")
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the operation succeeded", true)
            .enumProperty("action", "Preview or applied clone", "preview", "cloned")
            .stringProperty(McpKeys.PROJECT_NAME, "Source project")
            .stringProperty(TARGET_PROJECT_NAME, "Destination project")
            .stringProperty(FROM_PREFIX, "Prefix replaced in names and text")
            .stringProperty(TO_PREFIX, "Prefix put in its place")
            .stringProperty("contentHash", "Preview token covering the members, the destination and the rewrite plan")
            .objectArrayProperty("objects", "Per object: sourceFqn, fqn (the created FQN after cloning), renamed")
            .objectProperty("renames", "Plan counters: memberNames, modelStrings, moduleFiles, moduleTokens")
            .objectArrayProperty("moduleRewrites", "Source module files with replacements: file, tokens")
            .objectArrayProperty("unmatchedPrefixedNames", "Prefixed names in text that belong to no object of the "
                + "set: name, newName, file, line. They must exist in the destination under the new name")
            .booleanProperty("unmatchedTruncated", "True when unmatchedPrefixedNames lists only the first entries")
            .stringArrayProperty("missingReferences", "On a refusal: objects the destination lacks")
            .stringArrayProperty("addToSet", "On a refusal: source objects with the prefix to add to fqns")
            .objectArrayProperty("resources", "Destination files with expected hashes after cloning")
            .booleanProperty(KEY_PERSISTED, "True only after export drain and resource verification")
            .stringProperty("warning", "Limits of the clone and partial-result recovery advice")
            .stringArrayProperty(WriteScope.RESULT_MEMBER, WriteScope.OUTPUT_SCHEMA_DESCRIPTION)
            .build();
    }

    // ------------------------------------------------------------------ request

    @Override
    protected String validateRequest(Map<String, String> params)
    {
        String required = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME, TARGET_PROJECT_NAME, FQNS);
        if (required != null)
        {
            return required;
        }
        String error = CloneSetValidation.requestError(JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME),
            JsonUtils.extractStringArgument(params, TARGET_PROJECT_NAME),
            JsonArrayArguments.extractArrayArgument(params, FQNS),
            new CloneSetValidation.RequestedPrefixes(params.containsKey(FROM_PREFIX),
                JsonUtils.extractStringArgument(params, FROM_PREFIX), params.containsKey(TO_PREFIX),
                JsonUtils.extractStringArgument(params, TO_PREFIX)),
            JsonUtils.extractBooleanArgument(params, CONFIRM, false),
            JsonUtils.extractStringArgument(params, EXPECTED_HASH));
        return error == null ? null : ToolResult.error(error).toJson();
    }

    @Override
    protected String beforeUiThreadOrError(Map<String, String> params)
    {
        return CloneProjects.exportGateError(JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME),
            JsonUtils.extractStringArgument(params, TARGET_PROJECT_NAME));
    }

    @Override
    protected boolean reportsWrittenObjectMarkers()
    {
        return true;
    }

    /** Every exported object is a clone except the {@code Configuration} root that registers them. */
    @Override
    protected List<String> writtenObjectSlice(Map<String, String> params, List<String> exportedFqns)
    {
        List<String> slice = new ArrayList<>();
        for (String fqn : exportedFqns)
        {
            if (!"Configuration".equals(fqn))
            {
                slice.add(fqn);
            }
        }
        return slice;
    }

    @Override
    protected String executeClone(Map<String, String> params, CloneCallEvidence evidence)
        throws Exception
    {
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String targetName = JsonUtils.extractStringArgument(params, TARGET_PROJECT_NAME);
        List<String> fqns = new ArrayList<>();
        // validateRequest has already refused a call without fqns.
        for (String fqn : Objects.requireNonNull(JsonArrayArguments.extractArrayArgument(params, FQNS)))
        {
            fqns.add(MetadataTypeUtils.normalizeFqn(fqn));
        }
        String from = JsonUtils.extractStringArgument(params, FROM_PREFIX);
        String to = JsonUtils.extractStringArgument(params, TO_PREFIX);
        CloneSetPlan.Request request = new CloneSetPlan.Request(fqns, from == null ? PrefixRename.NONE : new PrefixRename(from, to),
            JsonUtils.extractBooleanArgument(params, CONFIRM, false),
            JsonUtils.extractStringArgument(params, EXPECTED_HASH));
        return CloneSetProjects.execute(projectName, targetName, request, evidence);
    }

    @Override
    protected String refreshAfterExportAwait(Map<String, String> params, String result, boolean drainEstablished)
    {
        JsonObject response = JsonParser.parseString(result).getAsJsonObject();
        if (!"cloned".equals(resultString(response, "action")))
        {
            return result;
        }
        String warning = resultString(response, "warning");
        if (response.has(CloneTemplateSet.TEMPLATE_OWNERS))
        {
            return verifiedTemplates(response, warning, drainEstablished);
        }
        Map<String, String> hashes = new LinkedHashMap<>();
        response.getAsJsonObject("cloneModelHashes").entrySet()
            .forEach(entry -> hashes.put(entry.getKey(), entry.getValue().getAsString()));
        List<String> fqns = new ArrayList<>(hashes.keySet());
        if (!drainEstablished)
        {
            return CloneProblems.partialSet(fqns, "export completion is unobservable", warning, true)
                .toJson();
        }
        String failure = CloneVerification.verifyCommittedClone(response, hashes,
            resultString(response, "configurationFile"), null, null,
            reason -> CloneProblems.partialSet(fqns, reason, warning, true).toJson(),
            cloneVerification(resultString(response, TARGET_PROJECT_NAME)));
        if (failure != null)
        {
            return failure;
        }
        response.remove("cloneModelHashes");
        response.remove("configurationFile");
        response.addProperty(KEY_PERSISTED, true);
        return GsonProvider.toJson(response);
    }

    private String verifiedTemplates(JsonObject response, String warning, boolean drainEstablished)
    {
        List<String> fqns = new ArrayList<>();
        response.getAsJsonArray("objects").forEach(entry -> fqns.add(entry.getAsJsonObject().get("fqn").getAsString()));
        String failure = drainEstablished ? CloneVerification.verifyCommittedResources(response,
            reason -> CloneProblems.partialSet(fqns, reason, warning, true).toJson(),
            cloneVerification(resultString(response, TARGET_PROJECT_NAME)))
            : CloneProblems.partialSet(fqns, "export completion is unobservable", warning, true).toJson();
        if (failure != null)
        {
            return failure;
        }
        response.remove(CloneTemplateSet.TEMPLATE_OWNERS);
        response.remove(CloneVerification.REGISTRATIONS);
        response.addProperty(KEY_PERSISTED, true);
        return GsonProvider.toJson(response);
    }

    protected CloneVerification.Verification cloneVerification(String projectName)
    {
        return CloneVerification.verificationForProject(
            com.ditrix.edt.mcp.server.utils.ProjectContext.of(projectName).project());
    }
}
