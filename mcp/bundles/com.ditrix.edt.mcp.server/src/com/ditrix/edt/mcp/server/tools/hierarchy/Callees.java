/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.hierarchy;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.function.BiFunction;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;

import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BslMethodDescription;
import com.ditrix.edt.mcp.server.utils.BslSourceLocations;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.utils.ProjectContext;

/** Reads and formats the invocations in a single method. */
final class Callees
{
    private Callees()
    {
    }

    /**
     * Finds all callees from the specified method by traversing its AST, then appends the method's
     * extension-interception footer: a {@code ProceedWithCall} row is listed by its own name, and the
     * footer names the core method and annotation it proceeds to.
     */
    static String findCallees(java.util.function.BiFunction<IProject, String, Module> moduleLoader,
        String projectName, IFile moduleFile, String methodName, int limit,
        BiFunction<Module, Method, String> interceptionFooter)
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

        Method method = BslMethodDescription.findMethod(module, methodName);
        if (method == null)
        {
            return ToolResult.error(CallerReport.missingMethod(module, moduleFile, methodName)).toJson();
        }

        // Traverse AST of this method to find invocations
        List<CalleeInfo> callees = new ArrayList<>();
        int totalInvocations = 0;

        Iterator<EObject> iter = method.eAllContents();
        while (iter.hasNext())
        {
            EObject obj = iter.next();

            String calledName = InvocationText.resolveInvocationName(obj);

            if (calledName != null && !calledName.isEmpty())
            {
                totalInvocations++;

                if (callees.size() < limit)
                {
                    callees.add(buildCalleeInfo(obj, calledName));
                }
            }
        }

        return formatCalleesOutput(CallerReport.moduleLabel(moduleFile), methodName, callees, totalInvocations)
            + Objects.toString(interceptionFooter.apply(module, method), ""); //$NON-NLS-1$
    }

    /**
     * Builds a {@link CalleeInfo} for a matched invocation node: records the called method name and
     * line, then attaches a compacted call snippet from the node's source text. Extracted from
     * {@link #findCallees}.
     *
     * @param obj the invocation AST node
     * @param calledName the resolved called method name
     * @return the populated callee info
     */
    private static CalleeInfo buildCalleeInfo(EObject obj, String calledName)
    {
        CalleeInfo callee = new CalleeInfo();
        callee.calledMethodName = calledName;
        callee.line = BslSourceLocations.getStartLine(obj);
        callee.context = CallContext.of(obj);

        // Get source text around the invocation
        INode node = NodeModelUtils.findActualNodeFor(obj);
        if (node != null)
        {
            String text = node.getText();
            if (text != null)
            {
                text = InvocationText.stripCommentLines(text);
                if (text.length() > 100)
                {
                    text = InvocationText.smartTruncateCall(text, calledName);
                }
                callee.callCode = text;
            }
        }
        return callee;
    }

    // ========== Bounded caller searches (all depths) ==========

    private static String formatCalleesOutput(String moduleLabel, String methodName,
                                        List<CalleeInfo> callees, int totalInvocations)
    {
        StringBuilder sb = new StringBuilder();
        sb.append("## Call Hierarchy: ").append(moduleLabel).append(" :: ").append(methodName).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        sb.append("**Direction:** Callees (what this method calls)\n"); //$NON-NLS-1$
        sb.append("**Total calls found:** ").append(totalInvocations); //$NON-NLS-1$
        sb.append(Pagination.truncationNotice(callees.size(), totalInvocations));
        sb.append("\n\n"); //$NON-NLS-1$

        if (callees.isEmpty())
        {
            sb.append("No calls found in this method.\n"); //$NON-NLS-1$
            return sb.toString();
        }

        sb.append("| # | Called Method | Line | Call Code | Context |\n"); //$NON-NLS-1$
        sb.append("|---|--------------|------|-----------|---------|\n"); //$NON-NLS-1$

        int idx = 1;
        for (CalleeInfo callee : callees)
        {
            sb.append("| ").append(idx++); //$NON-NLS-1$
            sb.append(" | ").append(MarkdownUtils.escapeForTable(callee.calledMethodName)); //$NON-NLS-1$
            sb.append(" | ").append(callee.line > 0 ? String.valueOf(callee.line) : "-"); //$NON-NLS-1$ //$NON-NLS-2$
            sb.append(" | `").append(MarkdownUtils.escapeForTable( //$NON-NLS-1$
                callee.callCode != null ? callee.callCode : "-")).append("` | ") //$NON-NLS-1$ //$NON-NLS-2$
                .append(callee.context).append(" |\n"); //$NON-NLS-1$
        }

        return sb.toString();
    }

    // ========== Outgoing (aggregated targets) ==========

    private static class CalleeInfo
    {
        String calledMethodName;
        int line;
        String callCode;
        String context = CallContext.NONE;
    }
}
