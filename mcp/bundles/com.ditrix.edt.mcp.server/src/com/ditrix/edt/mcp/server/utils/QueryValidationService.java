/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.xtext.EcoreUtil2;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.resource.XtextResource;
import org.eclipse.xtext.service.OperationCanceledError;
import org.eclipse.xtext.ui.resource.IResourceSetProvider;
import org.eclipse.xtext.util.CancelIndicator;
import org.eclipse.xtext.validation.CheckMode;
import org.eclipse.xtext.validation.IResourceValidator;
import org.eclipse.xtext.validation.Issue;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.metadata.dbview.DbViewElement;
import com._1c.g5.v8.dt.metadata.dbview.Table;
import com._1c.g5.v8.dt.ql.dcs.resource.QlDcsResource;
import com._1c.g5.v8.dt.ql.model.AbstractQuerySchemaTable;
import com._1c.g5.v8.dt.ql.model.AbstractQuerySchemaSource;
import com._1c.g5.v8.dt.ql.model.CommonExpression;
import com._1c.g5.v8.dt.ql.model.MultiPartCommonExpression;
import com._1c.g5.v8.dt.ql.model.QuerySchemaOperator;
import com._1c.g5.v8.dt.ql.model.QuerySchemaTable;
import com._1c.g5.v8.dt.ql.model.QuerySchemaNestedQuery;
import com._1c.g5.v8.dt.ql.model.QuerySchemaTempTableDescription;
import com._1c.g5.v8.dt.ql.model.UnresolvedDbView;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** Native QL validation shared by the read tool and query-bearing writers. */
public class QueryValidationService
{
    private static final String ERROR_2 = "ERROR"; //$NON-NLS-1$
    private static final String WARNING_2 = "WARNING"; //$NON-NLS-1$

    static final String INHERITED_CHECK_TIMED_OUT = "Time ran out while checking fields inherited from the base "
        + "configuration, so a missing-field error may be false. Split the query into smaller steps and retry.";

    private static final URI LOOKUP = URI.createURI("/nopr/mcp_validation.qldcs"); //$NON-NLS-1$
    public static final int MAX_FUNCTION_DEPTH = 16;
    static final int VALIDATION_SECONDS = 30;

    public enum State { VALID, INVALID, PARTIAL }

    /** Native QL reads run on the calling thread inside a BM read boundary. */
    public Result validate(IProject project, String queryText, boolean dcsMode)
    {
        return validate(project, queryText, dcsMode, CancelIndicator.NullImpl);
    }

    /** Adds the read tool's cancellation to the native validation budget. */
    public Result validate(IProject project, String queryText, boolean dcsMode, CancelIndicator cancellation)
    {
        Budget budget = new Budget(cancellation);
        if (budget.isCanceled()) return canceled(dcsMode);
        Result refusal = precheck(queryText, dcsMode);
        if (refusal != null) return refusal;
        AtomicReference<Result> result = new AtomicReference<>();
        Runnable work = () ->
        {
            try
            {
                var manager = EdtAccess.projects().getBmModelManager();
                IV8Project v8Project = ExtensionOriginUtils.resolveV8Project(project);
                IBmModel model = BmModelResolver.resolveDtProject(
                    v8Project == null ? null : v8Project.getDtProject(), manager).getModel();
                if (budget.isCanceled())
                {
                    result.set(canceled(dcsMode));
                    return;
                }
                Result validation = model == null
                    ? Result.unavailable(dcsMode, "BM model is unavailable for project '" + project.getName()
                        + "'. Check list_projects, wait for project loading and retry.")
                    : BmTransactions.read(model, "ValidateQuery", (tx, monitor) ->
                        validateNative(project, v8Project, queryText, dcsMode, budget, monitor));
                // Includes BM unwind and resource cleanup time, not just validator.validate().
                result.set(budget.finish(validation, dcsMode));
            }
            catch (OperationCanceledError | OperationCanceledException e)
            {
                result.set(canceled(dcsMode));
            }
            catch (RuntimeException e)
            {
                result.set(budget.isCanceled() ? canceled(dcsMode)
                    : Result.unavailable(dcsMode, "Native query validation failed: "
                        + e.getMessage() + ". Wait for project loading and retry validate_query."));
            }
        };
        dispatch(work);
        return result.get();
    }

    private static Result precheck(String queryText, boolean dcsMode)
    {
        int depth = QueryFunctionDepth.maximum(queryText);
        return depth > MAX_FUNCTION_DEPTH
            ? Result.unavailable(dcsMode, "Query function nesting depth " + depth
                + " exceeds the limit " + MAX_FUNCTION_DEPTH
                + ". Move steps into temporary tables or intermediate fields, then retry validation. "
                + "Writes are refused because this query cannot be validated safely.") : null;
    }

    /** No SWT service is used by the QL resource provider or validator. */
    protected void dispatch(Runnable work)
    {
        work.run();
    }

    protected long nanoTime() { return System.nanoTime(); }

    final class Budget implements CancelIndicator
    {
        private final long started = nanoTime();
        private final CancelIndicator cancellation;
        private IProgressMonitor monitor;
        private boolean retryTimedOut;

        Budget(CancelIndicator cancellation)
        {
            this.cancellation = cancellation;
        }

        private boolean requested()
        {
            return Thread.currentThread().isInterrupted() || cancellation.isCanceled()
                || (monitor != null && monitor.isCanceled());
        }

        private boolean expired()
        {
            return nanoTime() - started >= java.util.concurrent.TimeUnit.SECONDS.toNanos(VALIDATION_SECONDS);
        }

        @Override public boolean isCanceled()
        {
            return requested() || expired();
        }

        Result finish(Result validation, boolean mode)
        {
            return requested() || (!retryTimedOut && expired()) ? canceled(mode) : validation;
        }
    }

    private static Result canceled(boolean mode)
    {
        return Result.unavailable(mode, "Query validation exceeded " + VALIDATION_SECONDS
            + " s or was interrupted. Move steps into temporary tables or intermediate fields, "
            + "then retry validate_query. Writes are refused until validation completes.");
    }

    private static String validationScope(QlDcsResource resource, IV8Project v8Project)
    {
        String scope = "Project '" + resource.getDtProject().getName() + "'";
        if (v8Project instanceof IExtensionProject extension)
        {
            if (!resource.isParentScopeAware()) return scope + " (extension; parent scope disabled)";
            // EDT's parent-scope flag and parent handle do not certify loaded base metadata.
            IProject base = extension.getParentProject();
            return scope + (base == null ? " (extension; base scope unavailable)"
                : " (extension; base configuration '" + base.getName()
                    + "' requested, availability not verified)");
        }
        return scope;
    }

    private Result validateNative(IProject project, IV8Project v8Project, String text, boolean dcsMode,
        Budget budget, IProgressMonitor monitor)
    {
        budget.monitor = monitor;
        XtextResource resource = null;
        try
        {
            if (budget.isCanceled()) return canceled(dcsMode);
            IResourceServiceProvider provider =
                IResourceServiceProvider.Registry.INSTANCE.getResourceServiceProvider(LOOKUP);
            if (provider == null)
                return Result.unavailable(dcsMode, "QL language support is unavailable. Install the EDT QL plugin.");
            IResourceSetProvider sets = provider.get(IResourceSetProvider.class);
            IResourceValidator validator = provider.get(IResourceValidator.class);
            DbViewFieldComputer computer = DbViewFieldComputer.from(provider);
            if (sets == null || validator == null || computer == null)
                return Result.unavailable(dcsMode, "Native QL services are unavailable. Reopen the project and retry.");
            ResourceSet set = sets.get(project);
            URI uri = URI.createPlatformResourceURI("/" + project.getName()
                + "/mcp_validate_query_" + UUID.randomUUID() + ".qldcs", true);
            resource = (XtextResource)set.createResource(uri);
            if (!(resource instanceof QlDcsResource))
                return Result.unavailable(dcsMode, "EDT did not create a QlDcs resource. Install QL language support.");
            QlDcsResource ql = (QlDcsResource)resource;
            // Bind the own index separately from the parent-scope union, before parsing.
            ql.setDtProject(v8Project.getDtProject());
            ql.setParentScopeAware(true);
            QueryFieldAccess.bind(ql, project);
            ql.addOptions(QlDcsResource.DCS_VALIDATION_MODE_OPTION, dcsMode);
            ql.setPreComputeAnnounceAlias(dcsMode);
            String scope = validationScope(ql, v8Project);
            if (budget.isCanceled()) return canceled(dcsMode);
            try (var input = new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)))
            {
                resource.load(input, null);
            }
            Result inspected = inspect(resource, validator, computer, dcsMode, budget);
            return inspected.available() ? new Result(inspected, scope) : inspected;
        }
        catch (OperationCanceledError | OperationCanceledException e)
        {
            return canceled(dcsMode);
        }
        catch (Exception e)
        {
            if (budget.isCanceled()) return canceled(dcsMode);
            return Result.unavailable(dcsMode, "Native query validation failed: " + e.getMessage()
                + ". Reopen the project and retry validate_query.");
        }
        finally
        {
            budget.monitor = null;
            if (resource != null)
            {
                ResourceSet set = resource.getResourceSet();
                try { resource.unload(); }
                finally { if (set != null) set.getResources().remove(resource); }
            }
        }
    }

    /** Keep parser diagnostics and native validator issues separately observable. */
    static Result inspect(XtextResource resource, IResourceValidator validator,
        DbViewFieldComputer computer, boolean dcsMode)
    {
        return inspect(resource, validator, computer, dcsMode, CancelIndicator.NullImpl);
    }

    static Result inspect(XtextResource resource, IResourceValidator validator,
        DbViewFieldComputer computer, boolean dcsMode, CancelIndicator indicator)
    {
        if (indicator.isCanceled()) return canceled(dcsMode);
        // Validation installs derived state before the source census.
        List<Issue> nativeIssues = validator.validate(resource, CheckMode.ALL, indicator);
        if (indicator.isCanceled()) return canceled(dcsMode);

        List<Source> sources = new ArrayList<>();
        var all = resource.getAllContents();
        while (all.hasNext())
        {
            if (indicator.isCanceled()) return canceled(dcsMode);
            Source source = sourceOf(all.next(), computer);
            if (source != null)
                sources.add(source);
        }
        Result first = diagnostics(resource, nativeIssues, dcsMode, indicator, sources);
        if (!first.available() || nativeIssues.isEmpty()) return first;
        return retried(new Pass(resource, validator, computer, dcsMode, indicator), nativeIssues, sources, first);
    }

    /** One inspection's inputs, shared by its first verdict and the projected-reference retry. */
    private record Pass(XtextResource resource, IResourceValidator validator, DbViewFieldComputer computer,
        boolean dcsMode, CancelIndicator indicator)
    {
    }

    /** The query source an AST node declares, or null when the node declares none. */
    private static Source sourceOf(EObject object, DbViewFieldComputer computer)
    {
        if (object instanceof QuerySchemaTable)
            return inspectSource((QuerySchemaTable)object, computer);
        if (object instanceof QuerySchemaTempTableDescription parameter)
            return new Source(parameter,
                parameter.getTable() == null ? "<missing parameter>" : "&" + parameter.getTable().getName(),
                "External table parameter has no statically known field schema.", List.of(), null);
        if (object instanceof QuerySchemaNestedQuery nested)
        {
            var view = nested.getQuery() == null ? null : nested.getQuery().getDbViewByThis();
            return snapshotSource(nested, "<subquery> " + nested.getAlias(), view,
                view == null ? null : new ArrayList<>(view.getFields()));
        }
        return null;
    }

    /**
     * The projected-reference retry after a first verdict with native issues: the second verdict when it is
     * available, the first when the retry changed nothing, or the first with a timeout warning when the retry
     * exhausted the deadline.
     */
    private static Result retried(Pass pass, List<Issue> nativeIssues, List<Source> sources, Result first)
    {
        XtextResource resource = pass.resource();
        boolean dcsMode = pass.dcsMode();
        CancelIndicator indicator = pass.indicator();
        try
        {
            var second = ProjectedReferenceRetry.retry(resource, nativeIssues, pass.validator(), pass.computer(),
                indicator);
            if (!indicator.isCanceled())
            {
                if (second == nativeIssues) return first;
                var result = diagnostics(resource, second, dcsMode, indicator, sources);
                if (result.available()) return result;
            }
        }
        catch (OperationCanceledError | OperationCanceledException e)
        {
            if (!indicator.isCanceled()) throw e;
        }
        // The optional pass can exhaust the deadline after the first verdict is complete.
        if (indicator instanceof Budget budget && !budget.requested() && budget.expired())
        {
            budget.retryTimedOut = true;
            List<Problem> problems = new ArrayList<>(first.issues);
            problems.add(new Problem(WARNING_2, INHERITED_CHECK_TIMED_OUT, -1, -1, -1, "validator", null, false));
            return new Result(dcsMode, problems, first.sources, null);
        }
        return canceled(dcsMode);
    }

    private static Result diagnostics(XtextResource resource, List<Issue> nativeIssues, boolean dcsMode,
        CancelIndicator indicator, List<Source> sources)
    {
        List<Problem> problems = new ArrayList<>();
        if (!dcsMode && resource.getParseResult() != null)
        {
            var root = resource.getParseResult().getRootNode();
            for (var leaf : root.getLeafNodes())
            {
                if (indicator.isCanceled()) return canceled(false);
                if (!leaf.isHidden() && leaf.getLength() == 1 && "{".equals(leaf.getText()))
                {
                    var position = NodeModelUtils.getLineAndColumn(root, leaf.getOffset());
                    problems.add(new Problem(ERROR_2, "DCS braces require dcsMode=true. Remove the braces for a plain query.",
                        position.getLine(), position.getColumn(), leaf.getOffset(), "validator", "dcs-braces", false));
                    break;
                }
            }
        }
        for (Resource.Diagnostic diagnostic : resource.getErrors())
            problems.add(new Problem(ERROR_2, diagnostic.getMessage(), diagnostic.getLine(),
                diagnostic.getColumn(), -1, "resource", null, false));
        for (Resource.Diagnostic diagnostic : resource.getWarnings())
            problems.add(new Problem(WARNING_2, diagnostic.getMessage(), diagnostic.getLine(),
                diagnostic.getColumn(), -1, "resource", null, false));
        for (Issue issue : nativeIssues)
        {
            if (indicator.isCanceled()) return canceled(dcsMode);
            EObject object = issue.getUriToProblem() == null ? null
                : resource.getEObject(issue.getUriToProblem().fragment());
            boolean incomplete = !issue.isSyntaxError()
                && dependsOnUnresolvedSource(object, issue.getCode(), sources);
            problems.add(new Problem(issue.getSeverity().name(), issue.getMessage(),
                issue.getLineNumber() == null ? -1 : issue.getLineNumber(),
                issue.getColumn() == null ? -1 : issue.getColumn(),
                issue.getOffset() == null ? -1 : issue.getOffset(), "validator", issue.getCode(), incomplete));
        }
        return indicator.isCanceled() ? canceled(dcsMode) : new Result(dcsMode, problems,
            sources.stream().map(Source::detached).toList(), null);
    }

    private static Source inspectSource(QuerySchemaTable source, DbViewFieldComputer computer)
    {
        AbstractQuerySchemaTable table = source.getTable();
        String name = table == null ? "<missing source>" : table.getFullTableName();
        DbViewElement view = null;
        try
        {
            view = table == null ? null : computer.computeDbView(table);
            if (view == null || view.eIsProxy() || view instanceof UnresolvedDbView || !(view instanceof Table))
                return new Source(source, name, "EDT could not resolve a native table DBView.", List.of(), null);
            List<DbViewElement> fields = computer.computeFieldsBySemanticObject(table);
            return snapshotSource(source, name, view, fields);
        }
        catch (RuntimeException e)
        {
            return new Source(source, name, "Native DBView computation failed: " + e.getMessage(), List.of(),
                view == null ? null : view.eClass().getName());
        }
    }

    private static Source snapshotSource(AbstractQuerySchemaSource source, String name,
        DbViewElement view, List<DbViewElement> fields)
    {
        String kind = view == null ? null : view.eClass().getName();
        if (fields == null || fields.isEmpty())
            return new Source(source, name, "EDT did not compute the available DBView fields.", List.of(), kind);
        List<Map<String, String>> names = new ArrayList<>();
        for (DbViewElement field : fields)
        {
            if (field == null || field.eIsProxy() || field instanceof UnresolvedDbView)
                return new Source(source, name, "EDT returned an unresolved DBView field.", names, kind);
            Map<String, String> pair = new LinkedHashMap<>();
            pair.put("name", field.getName());
            pair.put("nameRu", field.getNameRu());
            names.add(pair);
        }
        return new Source(source, name, null, names, kind);
    }

    /** Only native lookup diagnostics with a proven dependency lose their error verdict. */
    static boolean dependsOnUnresolvedSource(EObject object, String code, List<Source> sources)
    {
        if (!("Table not found".equals(code) || "Field not found".equals(code))) return false;
        for (Source source : sources)
        {
            if (source.reason != null && source.dbView == null && dependsOn(object, source))
            {
                return true;
            }
        }
        return false;
    }

    /** Whether a native lookup diagnostic on {@code object} may be caused by one unresolved source. */
    private static boolean dependsOn(EObject object, Source source)
    {
        if (object instanceof AbstractQuerySchemaTable && EcoreUtil2.isAncestor(source.semantic, object))
        {
            return true;
        }
        if (!(object instanceof CommonExpression expression))
        {
            return false;
        }
        QuerySchemaOperator operator = EcoreUtil2.getContainerOfType(object, QuerySchemaOperator.class);
        if (operator == null || operator != EcoreUtil2.getContainerOfType(source.semantic, QuerySchemaOperator.class))
        {
            return false;
        }
        if (expression instanceof MultiPartCommonExpression)
        {
            CommonExpression root = expression;
            while (root instanceof MultiPartCommonExpression part)
            {
                root = part.getSourceTable();
            }
            String qualifier = root.getContent();
            String tableName = source.semantic instanceof QuerySchemaTable table
                && table.getTable() != null ? table.getTable().getTableName() : null;
            return qualifier != null && (qualifier.equalsIgnoreCase(source.semantic.getAlias())
                || qualifier.equalsIgnoreCase(tableName)
                || expression.getFullContent().regionMatches(true, 0, source.name + ".", 0, //$NON-NLS-1$
                    source.name.length() + 1));
        }
        // An unqualified field may belong to the unresolved source, even in a join.
        return true;
    }

    public record Problem(String severity, String message, int line, int column, int offset,
        String origin, String code, boolean incomplete)
    {
        Map<String, Object> wire()
        {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("severity", incomplete ? WARNING_2 : severity);
            value.put("message", message);
            value.put("origin", origin);
            if (code != null) value.put("code", code);
            if (line > 0) value.put("line", line);
            if (column > 0) value.put("column", column);
            if (offset >= 0) value.put("offset", offset);
            if (incomplete)
            {
                value.put("validationIncomplete", true);
                value.put("nativeSeverity", severity);
            }
            return value;
        }
    }

    static final class Source
    {
        final AbstractQuerySchemaSource semantic;
        final String name;
        final String reason;
        final List<Map<String, String>> fields;
        final String dbView;
        /** Source offset, read while the AST is live (adapters are gone after unload); -1 if unknown. */
        final int offset;

        Source(AbstractQuerySchemaSource semantic, String name, String reason, List<Map<String, String>> fields,
            String dbView)
        {
            this(semantic, name, reason, fields, dbView, offsetOf(semantic));
        }

        private Source(AbstractQuerySchemaSource semantic, String name, String reason,
            List<Map<String, String>> fields, String dbView, int offset)
        {
            this.semantic = semantic;
            this.name = name;
            this.reason = reason;
            this.fields = fields;
            this.dbView = dbView;
            this.offset = offset;
        }

        private static int offsetOf(AbstractQuerySchemaSource semantic)
        {
            var node = semantic == null ? null : NodeModelUtils.getNode(semantic);
            return node == null ? -1 : node.getOffset();
        }

        /** Plain-value copy without the AST reference, safe to keep after the resource is unloaded. */
        Source detached()
        {
            return new Source(null, name, reason, fields, dbView, offset);
        }

        Map<String, Object> wire(boolean includeFields)
        {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("source", name);
            value.put("resolution", reason == null ? "RESOLVED" : "UNRESOLVED");
            if (reason != null) value.put("reason", reason);
            if (dbView != null) value.put("dbView", dbView);
            if (includeFields) value.put("availableFields", fields);
            if (offset >= 0) value.put("offset", offset);
            return value;
        }
    }

    public static final class Result
    {
        private final boolean dcsMode;
        private final List<Problem> issues;
        private final List<Source> sources;
        private final String failure;
        private final String validationScope;

        private Result(Result result, String validationScope)
        {
            this.dcsMode = result.dcsMode;
            this.issues = result.issues;
            this.sources = result.sources;
            this.failure = result.failure;
            this.validationScope = validationScope;
        }

        Result(boolean dcsMode, List<Problem> issues, List<Source> sources, String failure)
        {
            this.dcsMode = dcsMode;
            this.issues = List.copyOf(issues);
            this.sources = List.copyOf(sources);
            this.failure = failure;
            this.validationScope = null;
        }

        static Result unavailable(boolean mode, String reason)
        {
            return new Result(mode, List.of(), List.of(), reason);
        }

        public State state()
        {
            if (issues.stream().anyMatch(i -> !i.incomplete && ERROR_2.equals(i.severity))) return State.INVALID;
            return complete() ? State.VALID : State.PARTIAL;
        }

        public boolean complete() { return failure == null && sources.stream().noneMatch(s -> s.reason != null); }
        public boolean available() { return failure == null; }

        public Map<String, Object> values()
        {
            return values(null);
        }

        /**
         * @param includeFields {@code null} = default: {@code availableFields} only when the query is not VALID;
         *     {@code true}/{@code false} force them on/off
         */
        public Map<String, Object> values(Boolean includeFields)
        {
            boolean fields = includeFields != null ? includeFields : state() != State.VALID;
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("valid", state() == State.VALID);
            result.put("validationState", state().name());
            result.put("validationComplete", complete());
            result.put("dcsMode", dcsMode);
            if (validationScope != null) result.put("validationScope", validationScope);
            result.put("errorCount", issues.stream().filter(i -> !i.incomplete && ERROR_2.equals(i.severity)).count());
            result.put("warningCount", issues.stream().filter(i -> i.incomplete || WARNING_2.equals(i.severity)).count());
            result.put("infoCount", issues.stream().filter(i -> !i.incomplete && "INFO".equals(i.severity)).count());
            result.put("issues", issues.stream().map(Problem::wire).toList());
            result.put("sources", sources.stream().map(s -> s.wire(fields)).toList());
            result.put("unresolvedSources",
                sources.stream().filter(s -> s.reason != null).map(s -> s.wire(fields)).toList());
            if (failure != null) result.put("incompleteReason", failure);
            return result;
        }

        public String toJson()
        {
            return toJson(null);
        }

        public String toJson(Boolean includeFields)
        {
            ToolResult result = failure == null ? ToolResult.success() : ToolResult.error(failure);
            values(includeFields).forEach(result::put);
            return result.toJson();
        }
    }
}
