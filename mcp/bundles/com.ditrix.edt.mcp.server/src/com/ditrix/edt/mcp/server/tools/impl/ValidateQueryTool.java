/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.xtext.util.CancelIndicator;

import com.ditrix.edt.mcp.server.execution.ServerAccess;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.execution.ActiveToolCall;
import com.ditrix.edt.mcp.server.utils.BslModuleText;
import com.ditrix.edt.mcp.server.utils.SavedModuleSource;
import com.ditrix.edt.mcp.server.utils.ModuleAddressAnswer;
import com.ditrix.edt.mcp.server.utils.ModuleAddressArguments;
import com.ditrix.edt.mcp.server.utils.ModuleAddressSchema;
import com.ditrix.edt.mcp.server.utils.ModuleQueryExtractor;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.QueryValidationService;
import com.ditrix.edt.mcp.server.utils.QueryValidationJobs;

/**
 * Tool to validate 1C:Enterprise query language (QL) text in the context of a project.
 * Uses Xtext QL infrastructure to parse and validate query text, returning syntax and
 * semantic errors with line numbers and messages.
 */
public class ValidateQueryTool implements IMcpTool
{
    private static final String ISSUES = "issues"; //$NON-NLS-1$

    public static final String NAME = QueryValidationJobs.TOOL;
    
    private static final long TIMEOUT_MS = TimeUnit.SECONDS.toMillis(30);
    private static final String PROJECT_NAME = "projectName"; //$NON-NLS-1$
    private static final String QUERY_TEXT = "queryText"; //$NON-NLS-1$
    private static final String DCS_MODE = "dcsMode"; //$NON-NLS-1$
    private static final String METHOD = "method";
    private static final String INCLUDE_FIELDS = "includeFields"; //$NON-NLS-1$
    private final QueryValidationService validator;

    public ValidateQueryTool()
    {
        this(new QueryValidationService());
    }

    ValidateQueryTool(QueryValidationService validator)
    {
        this.validator = validator;
    }

    @Override
    public String getName()
    {
        return NAME;
    }
    
    @Override
    public String getDescription()
    {
        return "Check a 1C query or stored BSL query literals for syntax and metadata-reference errors. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('validate_query')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return ModuleAddressSchema.addModule(JsonSchemaBuilder.object()
            .stringProperty(PROJECT_NAME,
                "EDT project name (required).", true) //$NON-NLS-1$
            .stringProperty(QUERY_TEXT,
                "Full 1C query text, e.g. 'SELECT Ref FROM Catalog.Products'. Pass exactly one of queryText or "
                    + "fqn (a stored module, whose query literals are validated)."), false)
            .stringProperty(METHOD,
                "Procedure/function name (case-insensitive); only with fqn. Omit to scan the whole module.")
            .booleanProperty(DCS_MODE,
                "true for Data Composition System queries (allows DCS-specific syntax). Default: false.") //$NON-NLS-1$
            .booleanProperty(INCLUDE_FIELDS,
                "Include availableFields per source. Default: only when the query is not VALID.")
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return ModuleAddressSchema.addAnswerFields(JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the operation succeeded", true)) //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty("valid", "true only for complete validation without errors") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("validationState", "VALID, INVALID, or PARTIAL")
            .booleanProperty("validationComplete", "Whether all sources and native checks resolved")
            .objectArrayProperty("unresolvedSources", "Unresolved source names and reasons")
            .objectArrayProperty("sources", "Native source resolution; bilingual availableFields when requested or not VALID")
            .booleanProperty(DCS_MODE, "Whether DCS validation mode was used") //$NON-NLS-1$
            .stringProperty("validationScope", "Project and metadata scope used for validation") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty("errorCount", "Number of ERROR-severity issues") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty("warningCount", "Number of WARNING-severity issues") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty("infoCount", "Number of INFO-severity issues") //$NON-NLS-1$ //$NON-NLS-2$
            .objectArrayProperty(ISSUES,
                "Validation issues; each has severity, message, optional line/column/offset") //$NON-NLS-1$
            .objectArrayProperty("queries", "Validated literals: method, module line/column, shared verdict and module-mapped issues")
            .objectArrayProperty("skipped", "Keyword-leading literals refused by extraction: method, line/column, reason")
            .integerProperty("foundCount", "Number of standalone query literals validated")
            .integerProperty("skippedCount", "Number of keyword-leading literals skipped")
            .stringProperty("message", "Empty-result explanation and queryText fallback")
            .stringProperty(ToolResult.KEY_NOTE, "Unsaved editor changes excluded from module validation")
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
        String projectName = JsonUtils.extractStringArgument(params, PROJECT_NAME);
        String queryText = JsonUtils.extractStringArgument(params, QUERY_TEXT);
        String fqn = JsonUtils.extractStringArgument(params, McpKeys.FQN);
        String moduleType = JsonUtils.extractStringArgument(params, McpKeys.MODULE_TYPE);
        String method = JsonUtils.extractStringArgument(params, METHOD);
        boolean dcsMode = JsonUtils.extractBooleanArgument(params, DCS_MODE, false);
        Boolean includeFields = includeFieldsArgument(params);

        String err = JsonUtils.requireArguments(params, PROJECT_NAME);
        if (err != null)
        {
            return err;
        }
        boolean hasModule = fqn != null && !fqn.isBlank();
        String combinationError = argumentCombinationError(queryText, fqn, moduleType, method, hasModule);
        if (combinationError != null)
        {
            return combinationError;
        }
        
        // Find the project
        ProjectContext ctx = ProjectContext.of(projectName);
        String projectError = projectError(ctx, projectName);
        if (projectError != null)
        {
            return projectError;
        }

        IFile moduleFile = null;
        if (hasModule)
        {
            ModuleAddressArguments.Outcome target = ModuleAddressArguments.read(params, ctx,
                ModuleAddressArguments.Need.EXISTING_FILE);
            if (!target.ok())
            {
                return target.errorJson();
            }
            moduleFile = target.module().file();
        }
        IFile module = moduleFile;
        var server = ServerAccess.current();
        ActiveToolCall call = server == null ? null : server.getExecutingToolCall();
        var progress = hasModule ? new ModuleProgress(ModuleAddressAnswer.ofFile(module), dcsMode) : null;
        return validateWithDeadline(QueryValidationJobs.shared(), TIMEOUT_MS, ctx.project().getName(),
            () -> call != null && call.isResponseDelivered(), cancel -> hasModule
                ? doValidateModule(ctx.project(), module, method, dcsMode, cancel, progress, includeFields)
                : doValidateQuery(ctx.project(), queryText, dcsMode, cancel, includeFields), progress);
    }

    /** The includeFields argument: null when absent or empty, else its boolean value. */
    private static Boolean includeFieldsArgument(Map<String, String> params)
    {
        String rawFields = params == null ? null : params.get(INCLUDE_FIELDS);
        return rawFields == null || rawFields.isEmpty() ? null
            : JsonUtils.extractBooleanArgument(params, INCLUDE_FIELDS, false);
    }

    /** The error for a queryText/fqn/moduleType/method combination that cannot be validated, or null. */
    private static String argumentCombinationError(String queryText, String fqn, String moduleType, String method,
        boolean hasModule)
    {
        if (method != null && !hasModule)
        {
            return ToolResult.error("method requires fqn, the object whose module declares it. Pass fqn (and moduleType "
                + "when the object has several modules), or remove method to validate queryText.").toJson();
        }
        if (moduleType != null && !hasModule)
        {
            return ToolResult.error("moduleType requires fqn, the object that owns the module. Pass fqn, "
                + "or remove moduleType to validate queryText.").toJson();
        }
        boolean hasQuery = queryText != null && !queryText.isEmpty();
        if (queryText != null && fqn != null || hasQuery == hasModule)
        {
            return ToolResult.error("Pass exactly one of queryText or fqn. Use queryText for a complete query, "
                + "or fqn (+ moduleType) for the query literals of a stored module; list_modules lists them.").toJson();
        }
        if (method != null && method.isBlank())
        {
            return ToolResult.error("method must be a non-blank procedure/function name. "
                + "Use get_module_structure to choose a name or omit method to scan the module.").toJson();
        }
        return null;
    }

    /** The error for a project that does not exist or is closed, or null. */
    private static String projectError(ProjectContext ctx, String projectName)
    {
        if (!ctx.exists())
        {
            return ToolResult.error(ProjectContext.notFoundMessage(projectName)).toJson();
        }
        if (!ctx.isOpen())
        {
            return ToolResult.error("Project is closed: " + projectName).toJson(); //$NON-NLS-1$
        }
        return null;
    }

    /** Waits for the whole tool, not for each literal separately. Writer preflight stays synchronous. */
    static String validateWithDeadline(QueryValidationJobs jobs, long timeoutMs, String projectName,
        BooleanSupplier responseDelivered, Function<CancelIndicator, String> work)
    {
        return validateWithDeadline(jobs, timeoutMs, projectName, responseDelivered, work, null);
    }

    static String validateWithDeadline(QueryValidationJobs jobs, long timeoutMs, String projectName,
        BooleanSupplier responseDelivered, Function<CancelIndicator, String> work, ModuleProgress progress)
    {
        try
        {
            QueryValidationJobs.Result result = jobs.run(projectName, timeoutMs, responseDelivered, work);
            if (result.response() != null)
            {
                return result.response();
            }
            if (result.jobId() != null)
            {
                return incomplete(progress, "Query validation did not finish in time or was interrupted. " //$NON-NLS-1$
                    + "Cancellation was requested, but EDT may still hold a read lock until the worker exits. " //$NON-NLS-1$
                    + "Check get_job_status for jobId '" + result.jobId() + "' before retrying."); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return incomplete(progress, "Query validation did not return a result before timeout or cancellation."); //$NON-NLS-1$
        }
        catch (QueryValidationJobs.CapacityException e)
        {
            return incomplete(progress, "No query validation slot is available. Detached validation still occupies "
                + "capacity. Check get_job_status for job IDs: " + String.join(", ", e.blockingJobIds()) + ".");
        }
        catch (RejectedExecutionException e)
        {
            return incomplete(progress, "Query validation could not start: " + e.getMessage());
        }
        catch (RuntimeException e)
        {
            return ToolResult.error("Native query validation failed: " + e.getMessage()).toJson(); //$NON-NLS-1$
        }
    }

    private static String incomplete(ModuleProgress progress, String message)
    {
        ToolResult result = ToolResult.error(message);
        return (progress == null ? result : progress.populate(result).put("validationComplete", false)).toJson();
    }

    String doValidateQuery(IProject project, String queryText, boolean dcsMode, CancelIndicator cancel)
    {
        return doValidateQuery(project, queryText, dcsMode, cancel, null);
    }

    String doValidateQuery(IProject project, String queryText, boolean dcsMode, CancelIndicator cancel,
        Boolean includeFields)
    {
        return validator.validate(project, queryText, dcsMode, cancel).toJson(includeFields);
    }

    String doValidateModule(IProject project, IFile file, String method, boolean dcsMode,
        CancelIndicator cancel)
    {
        return doValidateModule(project, file, method, dcsMode, cancel,
            new ModuleProgress(ModuleAddressAnswer.ofFile(file), dcsMode));
    }

    String doValidateModule(IProject project, IFile file, String method, boolean dcsMode,
        CancelIndicator cancel, ModuleProgress progress)
    {
        return doValidateModule(project, file, method, dcsMode, cancel, progress, null);
    }

    String doValidateModule(IProject project, IFile file, String method, boolean dcsMode,
        CancelIndicator cancel, ModuleProgress progress, Boolean includeFields)
    {
        return SavedModuleSource.noteUnsavedEditors(() -> validateSavedModule(project, file, method, dcsMode,
            cancel, progress, includeFields));
    }

    private String validateSavedModule(IProject project, IFile file, String method, boolean dcsMode,
        CancelIndicator cancel, ModuleProgress progress, Boolean includeFields)
    {
        String label = ModuleAddressAnswer.ofFile(file).label();
        try
        {
            if (!file.exists())
                return ToolResult.error("Module '" + label
                    + "' has no source file. Use list_modules to choose a stored module.").toJson();
            SavedModuleSource.readingSavedFile(file);
            return validateModuleText(project, BslModuleText.readFileText(file), method, dcsMode, cancel, progress,
                includeFields);
        }
        catch (Exception e)
        {
            return ToolResult.error(moduleReadError(label, e)).toJson();
        }
    }

    /** The extractor's refusals already name the queryText fallback; name it once, not twice. */
    static String moduleReadError(String moduleLabel, Exception e)
    {
        String message = "Could not read query literals from module '" + moduleLabel + "': " + e.getMessage();
        return e.getMessage() != null && e.getMessage().contains(QUERY_TEXT) ? message
            : message + ". Check read_module_source or pass queryText directly.";
    }

    String validateModuleText(IProject project, ModuleAddressAnswer module, String source, String method,
        boolean dcsMode, CancelIndicator cancel)
    {
        return validateModuleText(project, source, method, dcsMode, cancel, new ModuleProgress(module, dcsMode),
            null);
    }

    String validateModuleText(IProject project, String source, String method,
        boolean dcsMode, CancelIndicator cancel, ModuleProgress progress, Boolean includeFields)
    {
        boolean available = true;
        for (var literal : ModuleQueryExtractor.extract(source, method))
        {
            if (cancel.isCanceled())
            {
                return incomplete(progress, "Module query validation was interrupted."); //$NON-NLS-1$
            }
            Map<String, Object> entry = literal.location();
            if (literal.reason() != null)
            {
                entry.put("reason", literal.reason());
                progress.addSkipped(entry);
                continue;
            }
            var validation = validator.validate(project, literal.queryText(), dcsMode, cancel);
            if (cancel.isCanceled())
            {
                return incomplete(progress, "Module query validation was interrupted.");
            }
            available &= validation.available();
            Map<String, Object> values = new LinkedHashMap<>(validation.values(includeFields));
            @SuppressWarnings("unchecked")
            var issues = (List<Map<String, Object>>)values.get(ISSUES);
            values.put(ISSUES, issues.stream().map(literal::mapIssue).toList());
            entry.putAll(values);
            progress.addQuery(entry);
        }
        ToolResult result = available ? ToolResult.success()
            : ToolResult.error("Native query validation was unavailable for some literals. "
                + "Check each incompleteReason, wait for project loading and retry.");
        progress.populate(result);
        if (progress.queries.isEmpty())
            result.put("message", progress.skipped.isEmpty() ? "no query literal found. Pass queryText to validate a query directly."
                : "No standalone query literal validated. Check skipped reasons or pass queryText directly.");
        return result.toJson();
    }

    static final class ModuleProgress
    {
        private final ModuleAddressAnswer module;
        private final boolean dcsMode;
        private final List<Map<String, Object>> queries = new ArrayList<>();
        private final List<Map<String, Object>> skipped = new ArrayList<>();

        ModuleProgress(ModuleAddressAnswer module, boolean dcsMode)
        {
            this.module = module;
            this.dcsMode = dcsMode;
        }

        synchronized void addQuery(Map<String, Object> entry) { queries.add(entry); }
        synchronized void addSkipped(Map<String, Object> entry) { skipped.add(entry); }

        synchronized ToolResult populate(ToolResult result)
        {
            module.toMap().forEach(result::put);
            return result.put(DCS_MODE, dcsMode)
                .put("queries", List.copyOf(queries)).put("skipped", List.copyOf(skipped))
                .put("foundCount", queries.size()).put("skippedCount", skipped.size());
        }
    }
}
