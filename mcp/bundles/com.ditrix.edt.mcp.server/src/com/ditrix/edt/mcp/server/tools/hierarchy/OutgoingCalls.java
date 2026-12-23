/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.hierarchy;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.bsl.model.DynamicFeatureAccess;
import com._1c.g5.v8.dt.bsl.model.Expression;
import com._1c.g5.v8.dt.bsl.model.Invocation;
import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.Module;
import com._1c.g5.v8.dt.bsl.model.StaticFeatureAccess;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BslMethodDescription;
import com.ditrix.edt.mcp.server.utils.BslSourceLocations;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.utils.ProjectContext;

/** Aggregates outgoing targets by qualifier and method. */
public final class OutgoingCalls
{
    private OutgoingCalls()
    {
    }

    /** Qualifier token for an unqualified local call (methodAccess is a StaticFeatureAccess). */
    private static final String QUALIFIER_LOCAL = "(local)"; //$NON-NLS-1$

    /** Qualifier token for a chained/expression call whose source is not a StaticFeatureAccess. */
    private static final String QUALIFIER_EXPR = "(expr)"; //$NON-NLS-1$

    /**
     * Classifies an invocation's method access into the qualifier token used to aggregate outgoing
     * calls. Pinned semantics (guarded against NPE / ClassCastException):
     * <ul>
     * <li>an unqualified local call ({@code methodAccess} is a {@link StaticFeatureAccess}) →
     * {@code "(local)"};</li>
     * <li>a {@link DynamicFeatureAccess} whose {@code getSource()} is a {@link StaticFeatureAccess}
     * → that source's name (the qualifying object, e.g. {@code CommonModule});</li>
     * <li>a {@link DynamicFeatureAccess} whose source is a chained/other expression → {@code "(expr)"}.
     * </li>
     * </ul>
     * A {@code null} or unrecognized access yields {@code "(expr)"}.
     *
     * @param methodAccess the invocation's method access node (may be {@code null})
     * @return the qualifier token, never {@code null}
     */
    public static String qualifierKey(EObject methodAccess)
    {
        if (methodAccess instanceof StaticFeatureAccess)
        {
            return QUALIFIER_LOCAL;
        }
        if (methodAccess instanceof DynamicFeatureAccess)
        {
            Expression source = ((DynamicFeatureAccess)methodAccess).getSource();
            if (source instanceof StaticFeatureAccess)
            {
                String name = ((StaticFeatureAccess)source).getName();
                return name != null ? name : QUALIFIER_EXPR;
            }
            return QUALIFIER_EXPR;
        }
        return QUALIFIER_EXPR;
    }

    /**
     * True when a call qualifier flags an external service API, i.e. the resolved qualifier token
     * starts (case-insensitively) with {@code prefix}. This is a literal text match on the call
     * qualifier itself, not a resolved-module lookup. The synthetic tokens {@code "(local)"} and
     * {@code "(expr)"} never match (they cannot start with a real region name).
     *
     * @param qualifier the resolved qualifier token (from {@link #qualifierKey(EObject)})
     * @param prefix the external-API prefix to test against
     * @return true when the qualifier begins with the prefix (case-insensitive)
     */
    public static boolean isExtApi(String qualifier, String prefix)
    {
        if (qualifier == null || prefix == null || prefix.isEmpty())
        {
            return false;
        }
        if (QUALIFIER_LOCAL.equals(qualifier) || QUALIFIER_EXPR.equals(qualifier))
        {
            return false;
        }
        // Allocation-free, locale-independent case-insensitive prefix test. regionMatches returns
        // false when qualifier is shorter than prefix, matching the old startsWith semantics.
        return qualifier.regionMatches(true, 0, prefix, 0, prefix.length());
    }

    /**
     * The case-insensitive aggregation key for an outgoing target. BSL identifiers are
     * case-insensitive, so {@code Module.Method} and {@code module.method} fold to the same target
     * (the first-seen spelling is kept for display). Package-visible for headless unit tests.
     *
     * @param qualifier the qualifier token
     * @param method the called method name
     * @return the lower-cased {@code qualifier.method} key (Locale.ROOT)
     */
    public static String aggregationKey(String qualifier, String method)
    {
        return (qualifier + "." + method).toLowerCase(java.util.Locale.ROOT); //$NON-NLS-1$
    }

    /**
     * Aggregates the distinct outgoing call targets of a scope. When {@code methodName} is given the
     * scope is that method's AST (mirroring {@link Callees#findCallees}); when it is omitted the scope is
     * the whole module's AST (mirroring the invocation walk of {@link CallHierarchyService#findCallers} /
     * {@link DirectCallers#scanCandidateInvocations}). Each {@link Invocation} is classified via
     * {@link #qualifierKey(EObject)} and aggregated by {@code qualifier + "." + method} into a
     * first-seen-ordered map: {@code count} is the number of call sites and {@code firstLine} is the
     * smallest start line across those sites.
     *
     * @param projectName the EDT project
     * @param moduleFile the resolved module file
     * @param methodName the scoping method name, or {@code null}/blank for the whole module
     * @param extApiPrefix the literal external-API qualifier prefix (case-insensitive)
     * @param limit the maximum number of distinct rows to render
     * @param interceptionFooter the extension-interception footer appended for a single-method scope
     * @return the rendered Markdown, or a {@link ToolResult#error} JSON string on failure
     */
    static String findOutgoing(java.util.function.BiFunction<IProject, String, Module> moduleLoader,
        String projectName, IFile moduleFile, String methodName,
        String extApiPrefix, int limit, BiFunction<Module, Method, String> interceptionFooter)
    {
        ProjectContext ctx = ProjectContext.of(projectName);
        if (!ctx.exists())
        {
            return ToolResult.error(ProjectContext.notFoundMessage(projectName)).toJson();
        }
        IProject project = ctx.project();

        Module module = moduleLoader.apply(project, CallHierarchyService.sourcePathOf(moduleFile));
        if (module == null)
        {
            return CandidateModules.moduleLoadFailure(moduleFile);
        }

        boolean scoped = methodName != null && !methodName.trim().isEmpty();
        EObject scope;
        String footer = null;
        if (scoped)
        {
            Method method = BslMethodDescription.findMethod(module, methodName);
            if (method == null)
            {
                return ToolResult.error(CallerReport.missingMethod(module, moduleFile, methodName)).toJson();
            }
            scope = method;
            footer = interceptionFooter.apply(module, method);
        }
        else
        {
            scope = module;
        }

        String moduleLabel = CallerReport.moduleLabel(moduleFile);
        Map<String, OutgoingTarget> targets = aggregateOutgoing(scope, extApiPrefix, moduleLabel, projectName);

        return formatOutgoingOutput(moduleLabel, scoped ? methodName : null,
            new ArrayList<>(targets.values()), limit) + Objects.toString(footer, ""); //$NON-NLS-1$
    }

    /**
     * Walks a scope's AST and aggregates every {@link Invocation} into distinct outgoing targets,
     * keyed by {@code qualifier + "." + method} in first-seen order. A per-file parse failure never
     * aborts the aggregation: it is logged and the targets collected so far are returned (mirroring
     * the candidate-scan resilience of {@link CallHierarchyService#findCallers}). Extracted from {@link #findOutgoing}
     * to keep that method's complexity in check.
     *
     * @param scope the AST root to walk (a single method or the whole module)
     * @param extApiPrefix the literal external-API qualifier prefix (case-insensitive)
     * @param moduleLabel the module's address, used only for the failure log message
     * @param projectName the project whose restart evidence protects the partial-result catch
     * @return the first-seen-ordered map of aggregated targets (possibly empty, never {@code null})
     */
    private static Map<String, OutgoingTarget> aggregateOutgoing(EObject scope, String extApiPrefix,
        String moduleLabel, String projectName)
    {
        // First-seen-ordered aggregation keyed by qualifier + "." + method.
        Map<String, OutgoingTarget> targets = new LinkedHashMap<>();
        try
        {
            for (Iterator<EObject> iter = scope.eAllContents(); iter.hasNext();)
            {
                EObject obj = iter.next();
                if (obj instanceof Invocation)
                {
                    accumulateOutgoing((Invocation)obj, extApiPrefix, targets);
                }
            }
        }
        catch (Exception e)
        {
            CandidateModules.rethrowIfContextRestart(e, projectName);
            // Per-file parse failure must never abort the aggregation; log and continue with what
            // was collected so far (mirrors the candidate-scan resilience of findCallers).
            Log.warning("Failed to walk module for outgoing calls " + moduleLabel //$NON-NLS-1$
                + ": " + e.getMessage()); //$NON-NLS-1$
        }
        return targets;
    }

    /**
     * Aggregates a single {@link Invocation} into the shared {@code targets} map: resolves the called
     * method name (skipping non-invocations / unnamed accesses), classifies the qualifier, then bumps
     * the matching {@link OutgoingTarget}'s count and shrinks its {@code firstLine} to the smallest
     * positive start line seen. Extracted from {@link #findOutgoing} to flatten its aggregation loop.
     *
     * @param inv the invocation to fold in
     * @param extApiPrefix the literal external-API qualifier prefix (case-insensitive)
     * @param targets the first-seen-ordered accumulator (appended to / updated, never reassigned)
     */
    private static void accumulateOutgoing(Invocation inv, String extApiPrefix,
        Map<String, OutgoingTarget> targets)
    {
        // Reuse the frozen resolveInvocationName (it re-derives the method access from the
        // Invocation) rather than a duplicate name-resolver; classify the qualifier separately.
        String method = InvocationText.resolveInvocationName(inv);
        if (method == null || method.isEmpty())
        {
            return;
        }
        String qualifier = qualifierKey(inv.getMethodAccess());
        int line = BslSourceLocations.getStartLine(inv);

        String key = aggregationKey(qualifier, method);
        OutgoingTarget target = targets.get(key);
        if (target == null)
        {
            target = new OutgoingTarget();
            target.qualifier = qualifier;
            target.method = method;
            target.count = 0;
            target.firstLine = line;
            target.extApi = isExtApi(qualifier, extApiPrefix);
            targets.put(key, target);
        }
        target.count++;
        // firstLine = smallest POSITIVE start line across the call sites. getStartLine() returns
        // 0 when a node has no line info; 0 must not win the min (it renders as '-', like
        // callers/callees), so only positive lines lower firstLine.
        if (line > 0 && (target.firstLine <= 0 || line < target.firstLine))
        {
            target.firstLine = line;
        }
    }

    /**
     * Renders the aggregated outgoing-call targets as Markdown. The heading names the module and,
     * only when the scope is a single method, appends {@code " :: <method>"}. Distinct rows are
     * clamped to {@code limit}; the total-distinct count and truncation notice are computed against
     * the full set before clamping.
     *
     * @param moduleLabel the analyzed module's address
     * @param methodName the scoping method name, or {@code null} for a module-wide scope
     * @param targets the aggregated distinct targets in first-seen order
     * @param limit the maximum number of rows to render
     * @return the rendered Markdown
     */
    private static String formatOutgoingOutput(String moduleLabel, String methodName,
        List<OutgoingTarget> targets, int limit)
    {
        int totalDistinct = targets.size();
        int shown = Math.min(totalDistinct, limit);

        StringBuilder sb = new StringBuilder();
        sb.append("## Outgoing Calls: ").append(moduleLabel); //$NON-NLS-1$
        if (methodName != null && !methodName.isEmpty())
        {
            sb.append(" :: ").append(methodName); //$NON-NLS-1$
        }
        sb.append("\n\n"); //$NON-NLS-1$
        sb.append("**Direction:** Outgoing calls (aggregated targets)\n"); //$NON-NLS-1$
        sb.append("**Total distinct targets:** ").append(totalDistinct); //$NON-NLS-1$
        sb.append(Pagination.truncationNotice(shown, totalDistinct));
        sb.append("\n\n"); //$NON-NLS-1$

        if (targets.isEmpty())
        {
            sb.append("No outgoing calls found.\n"); //$NON-NLS-1$
            return sb.toString();
        }

        sb.append("| Qualifier | Method | Count | First line | ExtAPI |\n"); //$NON-NLS-1$
        sb.append("|-----------|--------|-------|------------|--------|\n"); //$NON-NLS-1$

        int rendered = 0;
        for (OutgoingTarget target : targets)
        {
            if (rendered >= shown)
            {
                break;
            }
            rendered++;
            sb.append("| ").append(MarkdownUtils.escapeForTable(target.qualifier)); //$NON-NLS-1$
            sb.append(" | ").append(MarkdownUtils.escapeForTable(target.method)); //$NON-NLS-1$
            sb.append(" | ").append(MarkdownUtils.escapeForTable(String.valueOf(target.count))); //$NON-NLS-1$
            sb.append(" | ").append(target.firstLine > 0 ? String.valueOf(target.firstLine) : "-"); //$NON-NLS-1$ //$NON-NLS-2$
            sb.append(" | ").append(MarkdownUtils.escapeForTable(target.extApi ? "yes" : "-")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            sb.append(" |\n"); //$NON-NLS-1$
        }

        return sb.toString();
    }

    // ========== Data structures ==========

    /**
     * One aggregated outgoing-call target: a distinct {@code qualifier.method} pair with the number
     * of call sites and the smallest start line across them.
     */
    private static class OutgoingTarget
    {
        String qualifier;
        String method;
        int count;
        int firstLine;
        boolean extApi;
    }
}
