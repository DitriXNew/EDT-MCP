/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.hierarchy;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;

import org.eclipse.core.resources.IFile;

import com._1c.g5.v8.dt.bsl.model.Module;

import com.ditrix.edt.mcp.server.tools.hierarchy.CallerExpansion.CallerNode;
import com.ditrix.edt.mcp.server.tools.hierarchy.CallerLocations.CallerInfo;
import com.ditrix.edt.mcp.server.tools.hierarchy.CallerLocations.UnresolvedCall;
import com.ditrix.edt.mcp.server.tools.hierarchy.HierarchyRequest.RequestArgs;
import com.ditrix.edt.mcp.server.utils.BslMethodRecovery;
import com.ditrix.edt.mcp.server.utils.BslModuleAddress;
import com.ditrix.edt.mcp.server.utils.BslModuleUtils;
import com.ditrix.edt.mcp.server.utils.CallGraphTraversal;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.ModuleAddressAnswer;
import com.ditrix.edt.mcp.server.utils.Pagination;

/** Renders direct and transitive caller diagnostics and results. */
public final class CallerReport
{
    private CallerReport()
    {
    }

    /**
     * The line for a transitive walk that reported no callers. A walk that did not complete (the
     * time or node budget ran out, a level was cut short, or something could not be read - for
     * example a budget consumed by a root retry while EDT restarted the project) must not read as
     * the negative answer "no callers".
     *
     * @param complete whether the walk was complete through its depth
     *            ({@link CallGraphTraversal.Result#isComplete()})
     * @return the line to render, without a trailing newline
     */
    public static String emptyTransitiveCallersLine(boolean complete, String modulePath, String methodName)
    {
        return complete
            ? noStaticCallersLine(modulePath, methodName)
            : "No callers were found, but the search did not complete (see 'Complete through depth' above), " //$NON-NLS-1$
                + "so this is NOT evidence that nothing calls this method - retry the call."; //$NON-NLS-1$
    }

    /**
     * The line for a complete caller search that found nothing, shared by the flat and the
     * transitive answers: it names the calls a static search cannot see and the next step.
     *
     * @param modulePath the module declaring the analyzed method
     * @param methodName the analyzed method
     * @return the line, without a trailing newline
     */
    public static String noStaticCallersLine(String modulePath, String methodName)
    {
        return "No static callers found. A call by name from a string (a background or scheduled job, " //$NON-NLS-1$
            + "an update handler, Execute or ExecuteConfigurationMethod) is not traced: search the code " //$NON-NLS-1$
            + "(search_in_code) for \"" + stringCallName(modulePath, methodName) //$NON-NLS-1$
            + "\" before concluding the method is unused. An extension interceptor " //$NON-NLS-1$
            + "(&Around/&Before/&After/&ChangeAndValidate) is run by the platform in place of or around " //$NON-NLS-1$
            + "its base method, so list the base method's callers instead."; //$NON-NLS-1$
    }

    /**
     * The scope line of every caller answer - flat, transitive and empty: the search covers only the
     * named project, and an extension or base project can hold callers.
     */
    public static final String OTHER_PROJECTS_LINE = "**Not searched:** other projects. find_references on " //$NON-NLS-1$
        + "the module's object lists references to it from other projects; a call inside an extension's own " //$NON-NLS-1$
        + "copy of the module (an interceptor's body) is found only by search_in_code on the extension project."; //$NON-NLS-1$

    /**
     * The missing-method refusal of the hierarchy tools: on a project that declares a base configuration, it adds
     * that the module there is a copy holding only the extension's own methods, and where to ask instead.
     */
    static String missingMethod(Module module, IFile moduleFile, String methodName)
    {
        String refusal = BslMethodRecovery.missingMethodForAnalysis(module, moduleFile, moduleLabel(moduleFile),
            methodName);
        String base = ExtensionOriginUtils.declaredBaseProjectName(moduleFile.getProject());
        return base == null ? refusal : refusal + "\n" + baseModuleHint(base, methodName) + "\n"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The clause {@link #missingMethod} adds on a project with a base configuration. */
    public static String baseModuleHint(String baseProject, String methodName)
    {
        return "This project's copy of the module holds only its own methods. If '" + methodName //$NON-NLS-1$
            + "' is defined in the base configuration's module, ask again with projectName='" + baseProject //$NON-NLS-1$
            + "'; a call to it inside this copy is found only by search_in_code on this project."; //$NON-NLS-1$
    }

    /** The name a string call uses: {@code Module.Method} for a common module, else a placeholder. */
    private static String stringCallName(String modulePath, String methodName)
    {
        BslModuleAddress address = BslModuleAddress.ofPath(modulePath);
        List<String> owner = address == null ? List.of() : address.ownerSegments();
        String module = owner.size() == 2
            && MetadataTypeUtils.MetadataTypeInfo.COMMON_MODULE.getEnglishSingular().equals(owner.get(0))
            ? owner.get(1) : BslModuleAddress.Kind.MODULE.token();
        return module + "." + methodName; //$NON-NLS-1$
    }

    /**
     * How an answer names a module: its {@code fqn} + {@code moduleType} pair.
     *
     * @param sourcePath the module's path relative to the project's {@code src} folder
     * @return the module's answer
     */
    public static ModuleAddressAnswer moduleAnswer(String sourcePath)
    {
        return ModuleAddressAnswer.ofPath(BslModuleUtils.SOURCE_FOLDER + '/' + sourcePath);
    }

    /**
     * @param moduleFile a module file
     * @return its label, e.g. {@code CommonModule.Calc Module}
     */
    static String moduleLabel(IFile moduleFile)
    {
        return ModuleAddressAnswer.ofFile(moduleFile).label();
    }

    /** The {@code fqn} and {@code moduleType} cells of a caller row, escaped; {@code - | -} when unknown. */
    private static String moduleCells(String sourcePath)
    {
        if (sourcePath == null)
        {
            return "- | -"; //$NON-NLS-1$
        }
        String[] cells = moduleAnswer(sourcePath).markdownCells();
        return MarkdownUtils.escapeForTable(cells[0]) + " | " + MarkdownUtils.escapeForTable(cells[1]); //$NON-NLS-1$
    }

    /**
     * Renders a transitive caller walk: one row per unique CALLER - a method, or a module body
     * when the call sits outside any method - with the level it was reached at and the row that led
     * there.
     * <p>
     * The header is the honest part. It separates two different facts that a single "truncated"
     * would blur: a walk that finished knows how many callers there are, while a walk cut by the
     * node or time budget does not know and cannot - the callers it never expanded may have any
     * number of callers behind them.
     *
     * @param modulePath the module declaring the analyzed method
     * @param methodName the analyzed method, as its module declares it
     * @param request the normalized request (for the effective and requested depth, and the budget)
     * @param result the finished traversal
     * @return the rendered Markdown
     */
    static String formatTransitiveCallersOutput(String modulePath, String methodName,
        RequestArgs request, CallGraphTraversal.Result result)
    {
        List<CallGraphTraversal.Node> nodes = result.getNodes();

        StringBuilder sb = new StringBuilder();
        sb.append("## Call Hierarchy (transitive): ").append(moduleAnswer(modulePath).label()) //$NON-NLS-1$
            .append(" :: ").append(methodName).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("**Direction:** Callers (who calls this method), transitive\n"); //$NON-NLS-1$
        sb.append("**Depth:** ").append(request.depth); //$NON-NLS-1$
        if (request.requestedDepth > HierarchyRequest.MAX_DEPTH)
        {
            sb.append(" (requested ").append(request.requestedDepth) //$NON-NLS-1$
                .append(", clamped to max ").append(HierarchyRequest.MAX_DEPTH).append(')'); //$NON-NLS-1$
        }
        sb.append('\n');
        // "Callers", not "methods": a module body is a real caller and gets a row, so calling
        // these methods would misname what the number counts.
        sb.append("**Unique callers:** ").append(nodes.size()).append('\n'); //$NON-NLS-1$

        String incomplete = describeIncompleteness(request, result);
        sb.append("**Complete through depth ").append(request.depth).append(":** ") //$NON-NLS-1$ //$NON-NLS-2$
            .append(incomplete == null ? "yes" : "no - " + incomplete).append('\n'); //$NON-NLS-1$ //$NON-NLS-2$

        appendCoverage(sb, result, nodes);

        if (nodes.isEmpty())
        {
            sb.append(emptyTransitiveCallersLine(result.isComplete(), modulePath, methodName)).append('\n');
            return sb.toString();
        }

        sb.append("| # | Level | fqn | moduleType | Method | Line | Via # | Flags |\n"); //$NON-NLS-1$
        sb.append("|---|-------|-----|------------|--------|------|-------|-------|\n"); //$NON-NLS-1$
        return appendTransitiveCallers(nodes, sb);
    }

    private static void appendCoverage(StringBuilder sb, CallGraphTraversal.Result result,
        List<CallGraphTraversal.Node> nodes)
    {
        int atDepthLimit = countFlagged(nodes, CallGraphTraversal.NodeFlag.DEPTH_LIMIT);
        if (atDepthLimit > 0)
        {
            sb.append("**Left unexpanded at the depth limit:** ").append(atDepthLimit) //$NON-NLS-1$
                .append(" (raise depth to look further up)\n"); //$NON-NLS-1$
        }
        if (result.getRepeatEdges() > 0)
        {
            sb.append("**Repeat edges collapsed:** ").append(result.getRepeatEdges()) //$NON-NLS-1$
                .append(" (the graph re-converges; nothing was lost)\n"); //$NON-NLS-1$
        }
        sb.append("**Not covered:** static invocations only - a call made dynamically " //$NON-NLS-1$
            + "(Execute/Eval, a handler named by string, platform dispatch) is invisible here, " //$NON-NLS-1$
            + "so even a complete result does not prove nothing else calls this method.\n"); //$NON-NLS-1$
        sb.append(OTHER_PROJECTS_LINE).append("\n\n"); //$NON-NLS-1$
    }

    private static String appendTransitiveCallers(List<CallGraphTraversal.Node> nodes, StringBuilder sb)
    {
        for (CallGraphTraversal.Node node : nodes)
        {
            CallerNode payload = (CallerNode)node.getPayload();
            sb.append("| ").append(node.getIndex() + 1); //$NON-NLS-1$
            sb.append(" | ").append(node.getLevel()); //$NON-NLS-1$
            sb.append(" | ").append(moduleCells(payload.modulePath)); //$NON-NLS-1$
            sb.append(" | ").append(MarkdownUtils.escapeForTable( //$NON-NLS-1$
                payload.methodName != null ? payload.methodName : "(module level)")); //$NON-NLS-1$
            sb.append(" | ").append(payload.line > 0 ? String.valueOf(payload.line) : "-"); //$NON-NLS-1$ //$NON-NLS-2$
            sb.append(" | ").append(node.getParentIndex() >= 0 //$NON-NLS-1$
                ? String.valueOf(node.getParentIndex() + 1) : "-"); //$NON-NLS-1$
            sb.append(" | ").append(MarkdownUtils.escapeForTable(flagLabel(node.getFlag()))); //$NON-NLS-1$
            sb.append(" |\n"); //$NON-NLS-1$
        }
        return sb.toString();
    }

    /**
     * Describes, in one phrase, why a walk may be missing real callers - or {@code null} when it is
     * not. Reaching the requested depth is deliberately NOT a reason: the caller asked for that
     * depth, the boundary rows say so themselves, and calling that "incomplete" would train an agent
     * to ignore the word.
     *
     * @param request the normalized request (for the budget value to name)
     * @param result the finished traversal
     * @return the reason phrase, or {@code null} when the walk was complete through its depth
     */
    private static String describeIncompleteness(RequestArgs request, CallGraphTraversal.Result result)
    {
        if (result.isComplete())
        {
            return null;
        }
        List<String> reasons = new ArrayList<>();
        if (result.isBudgetExhausted())
        {
            reasons.add("the node budget (limit=" + request.limit //$NON-NLS-1$
                + ") cut the WALK itself, so the true number of callers is unknown, not merely unshown"); //$NON-NLS-1$
        }
        reasons.addAll(searchGapReasons(result.getDiagnostics(),
            result.isTimedOut() || result.isSearchCutShort()));
        return String.join("; ", reasons); //$NON-NLS-1$
    }

    static List<String> searchGapReasons(CallGraphTraversal.Diagnostics diag, boolean cutShort)
    {
        List<String> reasons = new ArrayList<>();
        if (cutShort)
        {
            reasons.add("the " + (CallerExpansion.TRANSITIVE_TIME_BUDGET_MS / 1000) //$NON-NLS-1$
                + "s time budget cut the search, so the true number of callers is unknown"); //$NON-NLS-1$
        }
        if (diag.isEnumerationFailed())
        {
            reasons.add("listing the project's sources failed, so an unknown part of it was never searched"); //$NON-NLS-1$
        }
        if (diag.getUnreadableFiles() > 0)
        {
            reasons.add(diag.getUnreadableFiles() + " source file(s) could not be read"); //$NON-NLS-1$
        }
        if (diag.getUnloadableModules() > 0)
        {
            reasons.add(diag.getUnloadableModules() + " module(s) could not be parsed"); //$NON-NLS-1$
        }
        if (diag.getSyntaxErrorModules() > 0)
        {
            reasons.add(diag.getSyntaxErrorModules() + " module(s) have a syntax error, so a call inside them" //$NON-NLS-1$
                + " may be missing from the syntax tree this search walks (listed below)"); //$NON-NLS-1$
        }
        if (diag.getUnparsedModules() > 0)
        {
            reasons.add(diag.getUnparsedModules() + " module(s) have no parse result, so it is unknown whether" //$NON-NLS-1$
                + " all their calls were searched (listed below)"); //$NON-NLS-1$
        }
        if (diag.getUnresolvedCalls() > 0)
        {
            reasons.add(semanticGapReason(diag.getUnresolvedCalls()));
        }
        return reasons;
    }

    /**
     * Counts the nodes carrying a given flag.
     *
     * @param nodes the result nodes
     * @param flag the flag to count
     * @return the number of matching nodes
     */
    private static int countFlagged(List<CallGraphTraversal.Node> nodes, CallGraphTraversal.NodeFlag flag)
    {
        int count = 0;
        for (CallGraphTraversal.Node node : nodes)
        {
            if (node.getFlag() == flag)
            {
                count++;
            }
        }
        return count;
    }

    /**
     * The wire label for a node flag.
     *
     * @param flag the flag, or {@code null} when the node was expanded normally
     * @return the label, never {@code null}
     */
    private static String flagLabel(CallGraphTraversal.NodeFlag flag)
    {
        if (flag == null)
        {
            return "-"; //$NON-NLS-1$
        }
        switch (flag)
        {
        case DEPTH_LIMIT:
            return "depth-limit"; //$NON-NLS-1$
        case NODE_BUDGET:
            return "budget"; //$NON-NLS-1$
        case TIME_LIMIT:
            return "time-limit"; //$NON-NLS-1$
        case NOT_EXPANDABLE:
            return "no-method"; //$NON-NLS-1$
        case RECURSIVE:
            return "recursive"; //$NON-NLS-1$
        default:
            return "-"; //$NON-NLS-1$
        }
    }

    // ========== Helper methods ==========

    public static String semanticGapReason(int count)
    {
        return count + " same-name call(s) could not be resolved; static callers may be missing (listed below)"; //$NON-NLS-1$
    }

    /** The most rows {@link #gapTables} prints per table; the rest is counted. */
    static final int GAP_ROWS = 20;

    /**
     * The tables naming what a caller search could not settle, after the callers at every depth.
     *
     * @param unresolved the same-name calls without a proven target
     * @param unverified the source-relative path of each module without a verified parse, and why
     * @return the tables, or an empty string when there is nothing to name
     */
    static String gapTables(Collection<UnresolvedCall> unresolved, Map<String, BslMethodRecovery.ParseGap> unverified)
    {
        StringBuilder sb = new StringBuilder();
        if (!unresolved.isEmpty())
        {
            sb.append("\n**Unresolved same-name calls:** any of these may be a caller. 'Receiver set by' is what the " //$NON-NLS-1$
                + "method's text assigns to the receiver: a hint, not a resolved target.\n\n"); //$NON-NLS-1$
            sb.append(MarkdownUtils.tableHeader("fqn", "moduleType", "Method", "Line", "Receiver set by")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            // Likely callers first, so that the cap does not hide them.
            appendGapRows(sb, unresolved.stream().sorted(Comparator.comparing(call -> !call.namesTarget())).toList(),
                call -> gapRow(call.modulePath(), call.methodName() == null ? "(module level)" : call.methodName(), //$NON-NLS-1$
                    call.line() > 0 ? String.valueOf(call.line()) : "-", //$NON-NLS-1$
                    call.receiver() == null ? "-" : call.receiver())); //$NON-NLS-1$
        }
        if (!unverified.isEmpty())
        {
            sb.append("\n**Modules that may hold unseen calls:**\n\n"); //$NON-NLS-1$
            sb.append(MarkdownUtils.tableHeader("fqn", "moduleType", "Cause")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            appendGapRows(sb, List.copyOf(unverified.entrySet()), entry -> {
                BslMethodRecovery.SyntaxIssue syntax = entry.getValue().syntax();
                return gapRow(entry.getKey(), syntax == null ? "no parse result" //$NON-NLS-1$
                    : "syntax error at line " + syntax.line()); //$NON-NLS-1$
            });
        }
        return sb.toString();
    }

    private static <T> void appendGapRows(StringBuilder sb, List<T> rows, Function<T, String> row)
    {
        rows.stream().limit(GAP_ROWS).map(row).forEach(sb::append);
        if (rows.size() > GAP_ROWS)
        {
            sb.append("\nand ").append(rows.size() - GAP_ROWS).append(" more\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    private static String gapRow(String modulePath, String... cells)
    {
        return MarkdownUtils.tableRow(Stream.concat(Stream.of(moduleAnswer(modulePath).markdownCells()),
            Stream.of(cells)).toArray(String[]::new));
    }

    static String formatCallersOutput(String modulePath, String methodName,
                                        List<CallerInfo> callers, int totalReferences, String incompleteReason,
                                        boolean stoppedAtLimit)
    {
        StringBuilder sb = new StringBuilder();
        sb.append("## Call Hierarchy: ").append(moduleAnswer(modulePath).label()).append(" :: ").append(methodName).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        sb.append("**Direction:** Callers (who calls this method)\n"); //$NON-NLS-1$
        sb.append("**Total references found:** "); //$NON-NLS-1$
        if (stoppedAtLimit)
        {
            sb.append("at least ").append(totalReferences) //$NON-NLS-1$
                .append(" (the search stopped once the row limit was reached, so the true total is unknown; pass " //$NON-NLS-1$
                    + HierarchyRequest.KEY_EXACT_TOTAL + "=true for the exact count)"); //$NON-NLS-1$
        }
        else
        {
            sb.append(totalReferences).append(Pagination.truncationNotice(callers.size(), totalReferences));
        }
        sb.append("\n"); //$NON-NLS-1$
        sb.append(OTHER_PROJECTS_LINE).append("\n\n"); //$NON-NLS-1$

        if (!incompleteReason.isEmpty())
        {
            sb.append("**Complete:** no - ").append(incompleteReason) //$NON-NLS-1$
                .append("\n\n"); //$NON-NLS-1$
        }
        if (callers.isEmpty())
        {
            sb.append(incompleteReason.isEmpty() ? noStaticCallersLine(modulePath, methodName)
                : "No callers were found, but the search is incomplete; retry the call.").append('\n'); //$NON-NLS-1$
            return sb.toString();
        }

        sb.append("| # | fqn | moduleType | Method | Line | Call Code | Context |\n"); //$NON-NLS-1$
        sb.append("|---|-----|------------|--------|------|-----------|---------|\n"); //$NON-NLS-1$

        int idx = 1;
        for (CallerInfo caller : callers)
        {
            sb.append("| ").append(idx++); //$NON-NLS-1$
            sb.append(" | ").append(moduleCells(caller.modulePath)); //$NON-NLS-1$
            sb.append(" | ").append(MarkdownUtils.escapeForTable( //$NON-NLS-1$
                caller.callerMethodName != null ? caller.callerMethodName : "-")); //$NON-NLS-1$
            sb.append(" | ").append(caller.line > 0 ? String.valueOf(caller.line) : "-"); //$NON-NLS-1$ //$NON-NLS-2$
            sb.append(" | `").append(MarkdownUtils.escapeForTable( //$NON-NLS-1$
                caller.callCode != null ? caller.callCode : "-")).append("` | ") //$NON-NLS-1$ //$NON-NLS-2$
                .append(caller.context).append(" |\n"); //$NON-NLS-1$
        }

        return sb.toString();
    }
}
