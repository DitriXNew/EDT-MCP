// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonArrayArguments;
import com.ditrix.edt.mcp.server.protocol.JsonNumbers;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.base.AbstractMetadataWriteTool;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.ditrix.edt.mcp.server.utils.AdoptedMappingModel;
import com.ditrix.edt.mcp.server.utils.AdoptedMappingPlan;
import com.ditrix.edt.mcp.server.utils.AdoptedMappingWriter;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.BuildUtils;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Atomically changes the mapping state of adopted objects and their adopted members. */
public class SetExtensionObjectMappingTool extends AbstractMetadataWriteTool
{
    private static final String OPERATION = "operation"; //$NON-NLS-1$
    private static final String OBJECT_FQNS = "objectFqns"; //$NON-NLS-1$
    private static final String CONFIRM = "confirm"; //$NON-NLS-1$
    private static final String OFFSET = "offset"; //$NON-NLS-1$
    private static final String SKIPPED = "skipped"; //$NON-NLS-1$
    private static final String VERIFICATION_STATE = "verificationState"; //$NON-NLS-1$
    private static final String CHANGED = "changed"; //$NON-NLS-1$

    public static final String NAME = "set_extension_object_mapping"; //$NON-NLS-1$
    private static final long VERIFICATION_BUDGET_MS = 5000L;
    private static final String NOTHING_CHANGED = " Nothing was changed."; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Disable UUID checks or relink adopted extension " //$NON-NLS-1$
            + "objects and their members to the current base " //$NON-NLS-1$
            + "by name in one atomic call (Designer: disable check / " //$NON-NLS-1$
                + "keep name, change mapping). Call once WITHOUT " //$NON-NLS-1$
            + "confirm to preview, then with confirm=true and expectedHash=contentHash to apply. " //$NON-NLS-1$
            + "Full parameters and examples: call get_tool_guide('set_extension_object_mapping')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME, "Extension project.", true) //$NON-NLS-1$
            .enumProperty(OPERATION, "Mapping operation.", true, "disable", //$NON-NLS-1$ //$NON-NLS-2$
                "relink") //$NON-NLS-1$
            .stringArrayProperty(OBJECT_FQNS,
                "Adopted objects and their members; omit for all. TYPE tokens: en/ru.") //$NON-NLS-1$
            .booleanProperty(CONFIRM,
                "Default false: preview only. true applies the preview.") //$NON-NLS-1$
            .stringProperty("expectedHash", //$NON-NLS-1$
                "Required with confirm=true: contentHash from preview.") //$NON-NLS-1$
            .integerProperty(OFFSET, "Rows to skip; default 0.") //$NON-NLS-1$
            .integerProperty(McpKeys.LIMIT, "Page size; default 100, range 1..500.") //$NON-NLS-1$
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the call succeeded.", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(McpKeys.ACTION, "preview, changed or unchanged.") //$NON-NLS-1$
            .booleanProperty("confirmationRequired", "Present on previews.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("project", "Extension project.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(OPERATION, "Requested operation.") //$NON-NLS-1$
            .property("baseProject", "Current runtime base, or null.", //$NON-NLS-1$ //$NON-NLS-2$
                Map.of("type", List.of("string", "null"))) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .booleanProperty("baseAvailable", "Whether base metadata was read.") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty("keepMappingByIds", //$NON-NLS-1$
                "Root mapping setting; never changed here.") //$NON-NLS-1$
            .stringProperty("contentHash", "Full plan hash; independent of pagination.") //$NON-NLS-1$ //$NON-NLS-2$
            .objectProperty("totals", "covered, change, unchanged and skipped counts.") //$NON-NLS-1$ //$NON-NLS-2$
            .objectProperty(SKIPPED, "Counts by skip reason.") //$NON-NLS-1$
            .objectArrayProperty("rows", //$NON-NLS-1$
                "Plan page: fqn, state, link, to, result, reason when skipped.") //$NON-NLS-1$
            .integerProperty(OFFSET, "Requested offset.") //$NON-NLS-1$
            .integerProperty(McpKeys.LIMIT, "Requested limit.") //$NON-NLS-1$
            .integerProperty("total", "Full plan size.") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty("hasMore", "Whether another page exists.") //$NON-NLS-1$ //$NON-NLS-2$
            .objectProperty("written", //$NON-NLS-1$
                "Changed objects and file owners; at most 50 owners plus truncated.") //$NON-NLS-1$
            .stringProperty(VERIFICATION_STATE,
                "verified, pending or failed after a commit.") //$NON-NLS-1$
            .stringProperty("exported", "completed after observed disk-export drain.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringArrayProperty("warnings", "Applicable consequences.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringArrayProperty("next", "Follow-up calls.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("message", "Status.") //$NON-NLS-1$ //$NON-NLS-2$
            .build();
    }

    @Override
    protected String validateRequest(Map<String, String> params)
    {
        String missing = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME, OPERATION);
        if (missing != null)
        {
            JsonObject error = JsonParser.parseString(missing).getAsJsonObject();
            return refusal(error.get(McpKeys.ERROR).getAsString()
                + ". Pass projectName and operation (disable or relink)."); //$NON-NLS-1$
        }
        try
        {
            request(params);
            return null;
        }
        catch (RuntimeException failure)
        {
            return refusal(PlatformFailures.describe(failure));
        }
    }

    private static Request request(Map<String, String> params)
    {
        String project = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME).trim();
        String operation = JsonUtils.extractStringArgument(params, OPERATION);
        boolean confirm = JsonUtils.extractBooleanArgument(params, CONFIRM, false);
        String expected = JsonUtils.extractStringArgument(params, "expectedHash"); //$NON-NLS-1$
        List<String> fqns = JsonArrayArguments.extractArrayArgument(params, OBJECT_FQNS);
        Integer offset = params.containsKey(OFFSET)
            ? JsonNumbers.parseIntegralInt(params.get(OFFSET)) : Integer.valueOf(0);
        Integer limit = params.containsKey(McpKeys.LIMIT)
            ? JsonNumbers.parseIntegralInt(params.get(McpKeys.LIMIT))
            : Integer.valueOf(Pagination.DEFAULT_LIMIT);
        if (!AdoptedMappingPlan.DISABLE.equals(operation) && !AdoptedMappingPlan.RELINK.equals(operation))
        {
            throw new IllegalArgumentException("Unknown operation '" + operation //$NON-NLS-1$
                + "'; use disable or relink."); //$NON-NLS-1$
        }
        if (offset == null || offset < 0 || limit == null || limit < 1 || limit > AdoptedMappingPlan.PAGE_LIMIT)
        {
            throw new IllegalArgumentException("Invalid offset/limit: '" //$NON-NLS-1$
                + params.get(OFFSET) + "'/'" //$NON-NLS-1$
                + params.get(McpKeys.LIMIT) + "'. Use offset >= 0 and limit in 1..500."); //$NON-NLS-1$
        }
        if (confirm && (expected == null || expected.isBlank()))
        {
            throw new IllegalArgumentException("Pass expectedHash from the preview (contentHash)."); //$NON-NLS-1$
        }
        validateObjectFqns(params);
        return new Request(project, operation, fqns == null ? List.of() : fqns, confirm, expected, offset, limit);
    }

    /** Refuses an objectFqns argument that is present but not a nonempty array of nonblank strings. */
    private static void validateObjectFqns(Map<String, String> params)
    {
        if (params.containsKey(OBJECT_FQNS))
        {
            try
            {
                var array = JsonParser.parseString(params.get(OBJECT_FQNS));
                if (!array.isJsonArray() || array.getAsJsonArray().isEmpty()
                    || array.getAsJsonArray().asList().stream().anyMatch(value -> !value.isJsonPrimitive()
                        || !value.getAsJsonPrimitive().isString() || value.getAsString().isBlank()))
                {
                    throw new IllegalArgumentException("Expected nonempty string array"); //$NON-NLS-1$
                }
            }
            catch (RuntimeException failure)
            {
                throw new IllegalArgumentException("Invalid objectFqns='" + params //$NON-NLS-1$
                    .get(OBJECT_FQNS)
                    + "'. Pass a nonempty array of metadata FQNs, or omit " //$NON-NLS-1$
                        + "objectFqns for all adopted objects.", failure); //$NON-NLS-1$
            }
        }
    }

    record Request(String project, String operation, List<String> objectFqns, boolean confirm,
        String expectedHash, int offset, int limit)
    {
    }

    interface Platform extends AutoCloseable
    {
        AdoptedMappingPlan plan();

        void apply(AdoptedMappingPlan plan);

        void export(AdoptedMappingPlan plan);

        void verify(AdoptedMappingPlan plan);

        default BuildUtils.DerivedDataState awaitVerification(long timeoutMs)
        {
            return BuildUtils.DerivedDataState.COMPUTED;
        }

        default void report()
        {
        }

        @Override
        default void close()
        {
        }
    }

    protected Platform platform(Request request)
    {
        AdoptedMappingModel model = new AdoptedMappingModel(request.project(), request.operation(),
            request.objectFqns());
        return new Platform()
        {
            @Override
            public AdoptedMappingPlan plan()
            {
                return model.replan();
            }

            @Override
            public void apply(AdoptedMappingPlan plan)
            {
                AdoptedMappingWriter.apply(model, plan);
            }

            @Override
            public void export(AdoptedMappingPlan plan)
            {
                model.export(plan);
            }

            @Override
            public void verify(AdoptedMappingPlan plan)
            {
                AdoptedMappingWriter.verify(plan, model::readback);
            }

            @Override
            public BuildUtils.DerivedDataState awaitVerification(long timeoutMs)
            {
                return model.awaitVerification(timeoutMs);
            }

            @Override
            public void close()
            {
                model.close();
            }
        };
    }

    @Override
    protected Invocation invocation()
    {
        return new Invocation()
        {
            private AdoptedMappingPlan written;

            @Override
            public String execute(Map<String, String> params, BoundedJob.CallEvidence call)
            {
                return executeMapping(params, call, plan -> written = plan);
            }

            @Override
            public String afterExport(Map<String, String> params, String result)
            {
                return written == null ? result : verifyAfterExport(request(params), written, result);
            }
        };
    }

    @Override
    protected String executeOnUiThread(Map<String, String> params)
    {
        return executeOnUiThread(params, new BoundedJob.CallEvidence());
    }

    @Override
    protected String executeOnUiThread(Map<String, String> params, BoundedJob.CallEvidence call)
    {
        return executeMapping(params, call, ignored -> { });
    }

    private String executeMapping(Map<String, String> params, BoundedJob.CallEvidence call,
        Consumer<AdoptedMappingPlan> committedPlan)
    {
        String invalid = validateRequest(params);
        if (invalid != null)
        {
            return invalid;
        }
        boolean committed = false;
        try (Platform platform = platform(request(params)))
        {
            Request request = request(params);
            AdoptedMappingPlan plan = platform.plan();
            boolean unchanged = plan.changedCount() == 0;
            if (request.confirm() && !plan.contentHash().equals(request.expectedHash()))
            {
                return refusal("The plan changed since the preview; expectedHash no " //$NON-NLS-1$
                    + "longer matches. Call without " //$NON-NLS-1$
                    + "confirm to see the current plan."); //$NON-NLS-1$
            }
            String action = actionOf(request.confirm(), unchanged);
            if (request.confirm() && !unchanged)
            {
                if (!call.enter())
                {
                    return refusal("The call was revoked before the mapping write; preview again."); //$NON-NLS-1$
                }
                try
                {
                    platform.apply(plan);
                    committed = true;
                    committedPlan.accept(plan);
                }
                finally
                {
                    call.returned();
                }
                platform.export(plan);
            }
            else
            {
                WriteScope.recordNothingQueued();
            }
            reportQuietly(platform);
            return response(request, plan, action);
        }
        catch (RuntimeException | Error failure) // NOSONAR a failure after a recorded write must be reported as such
        {
            String detail = PlatformFailures.describe(failure);
            if (failure instanceof AdoptedMappingWriter.UncertainWriteException)
            {
                return ToolResult
                    .errorWithUnknownMutationOutcome("EDT did not confirm the mapping transaction: " //$NON-NLS-1$
                    + detail + ". Inspect get_metadata_details and the files before retrying.").toJson(); //$NON-NLS-1$
            }
            return committed
                ? ToolResult.errorAfterMutation("Mapping committed, but verification/export failed: " //$NON-NLS-1$
                + detail + ". Inspect get_metadata_details and preview again before retrying.").toJson() //$NON-NLS-1$
                : WriteScope.markCurrentErrorAfterRecordedWrite(refusal(detail));
        }
    }

    /** Reports optional diagnostics, which cannot undo a verified mutation or replace its result. */
    private static void reportQuietly(Platform platform)
    {
        try
        {
            platform.report();
        }
        catch (RuntimeException | Error ignored) // NOSONAR optional diagnostics cannot undo a verified mutation
        {
            // Optional diagnostics cannot undo a verified mutation or replace its result.
        }
    }

    /** Runs off SWT and outside any BM transaction; delayed read jobs own and close their own services. */
    protected String verifyAfterExport(Request request, AdoptedMappingPlan plan, String result)
    {
        if (ToolResult.isErrorPayload(result))
        {
            return result;
        }
        AtomicBoolean verified = new AtomicBoolean();
        long budgetMs = Math.max(1L, verificationBudgetMs());
        try
        {
            BoundedJob.Result read = BoundedJob.run(NAME + ": committed readback", budgetMs, //$NON-NLS-1$
                monitor -> {
                    try (Platform platform = platform(request))
                    {
                        if (platform.awaitVerification(Math.max(1L, budgetMs - budgetMs / 5L))
                            == BuildUtils.DerivedDataState.COMPUTED)
                        {
                            platform.verify(plan);
                            verified.set(true);
                        }
                    }
                });
            if (read.getFailure() != null)
            {
                return verificationFailure(PlatformFailures.describe(read.getFailure()));
            }
            if (read.getOutcome() != BoundedJob.Outcome.COMPLETED || !verified.get())
            {
                return ToolResult.errorAfterMutation("Mapping committed; verification is pending. " //$NON-NLS-1$
                    + "Wait for EDT derived data, inspect get_metadata_details, " //$NON-NLS-1$
                    + "then preview again before retrying.") //$NON-NLS-1$
                    .put(VERIFICATION_STATE, "pending").toJson(); //$NON-NLS-1$
            }
            JsonObject response = JsonParser.parseString(result).getAsJsonObject();
            response.addProperty(VERIFICATION_STATE, "verified"); //$NON-NLS-1$
            return GsonProvider.toJson(response);
        }
        catch (RuntimeException | Error failure)
        {
            return verificationFailure(PlatformFailures.describe(failure));
        }
    }

    protected long verificationBudgetMs()
    {
        return VERIFICATION_BUDGET_MS;
    }

    private static String verificationFailure(String detail)
    {
        return ToolResult.errorAfterMutation("Mapping committed, but readback failed: " + detail //$NON-NLS-1$
            + ". Inspect get_metadata_details and preview again before retrying.") //$NON-NLS-1$
            .put(VERIFICATION_STATE, "failed").toJson(); //$NON-NLS-1$
    }

    private static String refusal(String message)
    {
        return ToolResult.error(message.endsWith("Nothing was changed.") ? message : message //$NON-NLS-1$
            + NOTHING_CHANGED)
            .toJson();
    }

    /** The response's {@code action}: {@code preview} without confirm, else whether the plan changed anything. */
    private static String actionOf(boolean confirm, boolean unchanged)
    {
        if (!confirm)
        {
            return "preview"; //$NON-NLS-1$
        }
        return unchanged ? "unchanged" : CHANGED; //$NON-NLS-1$
    }

    static String response(Request request, AdoptedMappingPlan plan, String action)
    {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (AdoptedMappingPlan.Row row : plan.page(request.offset(), request.limit()))
        {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("fqn", row.ref().fqn()); //$NON-NLS-1$
            data.put("state", row.ref().state()); //$NON-NLS-1$
            data.put("link", row.link()); //$NON-NLS-1$
            data.put("to", row.to()); //$NON-NLS-1$
            data.put("result", row.result()); //$NON-NLS-1$
            if (row.reason() != null)
            {
                data.put("reason", row.reason()); //$NON-NLS-1$
            }
            rows.add(data);
        }
        long skipped = plan.skipped().values().stream().mapToLong(Long::longValue).sum();
        List<String> warnings = new ArrayList<>();
        List<String> next = new ArrayList<>();
        if (!plan.context().baseAvailable())
        {
            warnings.add("Base metadata is unavailable; disable does not require the base."); //$NON-NLS-1$
        }
        if (AdoptedMappingPlan.DISABLE.equals(plan.operation()) && plan.context().keepMappingByIds())
        {
            warnings.add("Objects adopted from now on get a UUID link again. Set " //$NON-NLS-1$
                + "keepMappingToExtendedConfigurationObjectsByIDs=false for a base-agnostic extension."); //$NON-NLS-1$
            next.add("modify_metadata({projectName:'" + request.project() //$NON-NLS-1$
                + "',fqn:'Configuration',properties:" //$NON-NLS-1$
                + "[{name:'keepMappingToExtendedConfigurationObjectsByIDs',value:false}]})"); //$NON-NLS-1$
        }
        if (AdoptedMappingPlan.RELINK.equals(plan.operation()))
        {
            warnings.add("Relink binds matching adopted objects by ID to base '" //$NON-NLS-1$
                + plan.context().baseProject() + "'."); //$NON-NLS-1$
        }
        if (CHANGED.equals(action))
        {
            warnings.add("EDT markers refresh after clean_project on this extension."); //$NON-NLS-1$
            next.add("clean_project({projectName:'" + request.project() + "'})"); //$NON-NLS-1$ //$NON-NLS-2$
            next.add("get_project_errors({projectName:'" + request.project() + "'})"); //$NON-NLS-1$ //$NON-NLS-2$
            next.add("export_configuration_to_xml({projectName:'" + request.project() //$NON-NLS-1$
                + "',outputPath:'<path>'})"); //$NON-NLS-1$
        }
        ToolResult result = ToolResult.success().put(McpKeys.ACTION, action).put("project", //$NON-NLS-1$
            request.project())
            .put(OPERATION, plan.operation()).put("baseProject", //$NON-NLS-1$
                plan.context().baseProject() == null
                ? JsonNull.INSTANCE : plan.context().baseProject())
            .put("baseAvailable", plan.context().baseAvailable()).put("keepMappingByIds", //$NON-NLS-1$ //$NON-NLS-2$
                plan.context().keepMappingByIds())
            .put("contentHash", plan.contentHash()).put("totals", //$NON-NLS-1$ //$NON-NLS-2$
                Map.of("covered", plan.rows().size(), //$NON-NLS-1$
                "change", plan.changedCount(), SKIPPED, skipped, //$NON-NLS-1$
                "unchanged", plan.rows().size() - plan.changedCount() - skipped)) //$NON-NLS-1$
            .put(SKIPPED, plan.skipped()).put("rows", rows).put(OFFSET, //$NON-NLS-1$
                request.offset())
            .put(McpKeys.LIMIT, request.limit()).put("total", plan.rows().size()) //$NON-NLS-1$
            .put("hasMore", (long)request.offset() + rows.size() < plan.rows().size()) //$NON-NLS-1$
            .put("warnings", warnings).put("next", next).put("message", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                "Mapping plan " + action + "."); //$NON-NLS-1$ //$NON-NLS-2$
        return previewResult(plan, action, result);
    }

    private static String previewResult(AdoptedMappingPlan plan, String action, ToolResult result)
    {
        if ("preview".equals(action)) //$NON-NLS-1$
        {
            result.put("confirmationRequired", true); //$NON-NLS-1$
        }
        if (CHANGED.equals(action))
        {
            List<String> owners = plan.fileOwners();
            result.put("written", Map.of("objects", plan.changedCount(), //$NON-NLS-1$ //$NON-NLS-2$
                "files", owners.stream().limit(50).toList(), //$NON-NLS-1$
                "truncated", owners.size() > 50)); //$NON-NLS-1$
        }
        return result.toJson();
    }

    @Override
    protected String preMutationRefusal(String message)
    {
        return refusal(message);
    }

    private static String markPlainRefusal(String result)
    {
        if (!ToolResult.isErrorPayload(result))
        {
            return result;
        }
        JsonObject error = JsonParser.parseString(result).getAsJsonObject();
        if (!error.has("mutationCommitted") && !error.has("mutationOutcomeUnknown")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            String message = error.get(McpKeys.ERROR).getAsString();
            if (!message.endsWith("Nothing was changed.")) //$NON-NLS-1$
            {
                error.addProperty(McpKeys.ERROR, message + NOTHING_CHANGED);
            }
        }
        return GsonProvider.toJson(error);
    }

    @Override
    protected String uiThreadBoundError(Map<String, String> params, long timeoutMs, BoundedJob.Outcome outcome)
    {
        String result = super.uiThreadBoundError(params, timeoutMs, outcome);
        return uiThreadBoundOutcomeMayHaveMutated(params, outcome) ? result : markPlainRefusal(result);
    }

    @Override
    protected long uiThreadBoundMs(Map<String, String> params)
    {
        return 60_000L;
    }

    @Override
    protected boolean uiThreadBoundOutcomeMayHaveMutated(Map<String, String> params, BoundedJob.Outcome outcome)
    {
        return JsonUtils.extractBooleanArgument(params, CONFIRM, false)
            && super.uiThreadBoundOutcomeMayHaveMutated(params, outcome);
    }

    @Override
    protected String refreshAfterExportAwait(Map<String, String> params, String result, boolean drainEstablished)
    {
        JsonObject response = JsonParser.parseString(result).getAsJsonObject();
        if (response.has(McpKeys.ACTION)
            && CHANGED.equals(response.get(McpKeys.ACTION).getAsString()))
        {
            if (!drainEstablished)
            {
                return ToolResult.errorAfterMutation("Mapping committed, but disk export was not " //$NON-NLS-1$
                    + "observed. " //$NON-NLS-1$
                    + "Inspect the extension files and preview again before retrying.").toJson(); //$NON-NLS-1$
            }
            response.addProperty("exported", "completed"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return GsonProvider.toJson(response);
    }

    @Override
    protected String awaitDiskExport(Map<String, String> params, String result, WriteScope scope)
    {
        try
        {
            String observed = scope.hasRecordedWriteOrExport() ? result : markPlainRefusal(result);
            return super.awaitDiskExport(params, observed, scope);
        }
        catch (RuntimeException | Error failure) // NOSONAR a failure after a recorded write must be reported as such
        {
            String message = "Could not finish mapping export: " + PlatformFailures.describe(failure) //$NON-NLS-1$
                + ". Inspect the project and preview again."; //$NON-NLS-1$
            return scope.markErrorAfterRecordedWrite(scope.hasRecordedWriteOrExport()
                ? ToolResult.errorAfterMutation(message).toJson() : refusal(message));
        }
    }
}
