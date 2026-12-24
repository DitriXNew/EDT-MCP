/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.hierarchy;

import java.util.Collection;
import java.util.Map;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;

import com._1c.g5.v8.dt.bsl.model.Invocation;
import com._1c.g5.v8.dt.bsl.model.Method;
import com.ditrix.edt.mcp.server.tools.hierarchy.CallerExpansion.Discovered;
import com.ditrix.edt.mcp.server.tools.hierarchy.CallerExpansion.Target;
import com.ditrix.edt.mcp.server.utils.BslCallTargetResolver;
import com.ditrix.edt.mcp.server.utils.BslSourceLocations;

/** Maps invocations to direct caller locations and unique traversal edges. */
final class CallerLocations
{
    private CallerLocations()
    {
    }

    /**
     * Builds a {@link CallerInfo} from a matched invocation (module path, containing method, line,
     * and a compacted call snippet).
     */
    static CallerInfo buildCallerInfo(Invocation inv, String modulePath, String methodName)
    {
        CallerInfo caller = new CallerInfo();
        caller.modulePath = modulePath;
        caller.line = BslSourceLocations.getStartLine(inv);
        caller.context = CallContext.of(inv);

        EObject container = inv.eContainer();
        while (container != null && !(container instanceof Method))
        {
            container = container.eContainer();
        }
        if (container instanceof Method)
        {
            caller.callerMethodName = ((Method)container).getName();
        }

        INode node = NodeModelUtils.findActualNodeFor(inv);
        if (node != null)
        {
            String text = node.getText();
            if (text != null)
            {
                text = InvocationText.stripCommentLines(text);
                if (text.length() > 100)
                {
                    text = InvocationText.smartTruncateCall(text, methodName);
                }
                caller.callCode = text;
            }
        }
        return caller;
    }

    /**
     * Records the method (or module-level code) that contains a matched invocation.
     * <p>
     * The accumulator is keyed by the (caller, TARGET) pair, not by the caller alone. One caller
     * that calls two different frontier methods is two edges - which is what running the two
     * single-hop searches separately would report - and collapsing them here would quietly change
     * both the witness parent and the re-convergence count. Repeated call sites from the same
     * caller to the SAME target still collapse into one edge, keeping the earliest line.
     *
     * @param inv the matched invocation
     * @param relToSrc the containing module's source-relative path
     * @param target the target this invocation resolved to
     * @param found the level's accumulator, keyed by discovered method
     */
    static void recordDiscovered(Invocation inv, String relToSrc, Target target,
        Map<String, Discovered> found)
    {
        EObject container = enclosingMethod(inv);

        int line = BslSourceLocations.getStartLine(inv);
        String key;
        String methodName = null;
        URI methodUri = null;
        if (container instanceof Method)
        {
            methodUri = EcoreUtil.getURI(container);
            methodName = ((Method)container).getName();
            key = methodUri.toString();
        }
        else
        {
            // Module-level code: there is no method to ask for the callers of, so this is a leaf.
            // Keyed distinctly from any resource URI so it can never collide with a real method.
            // NOT case-folded: relToSrc comes from the same workspace API every time, so folding
            // buys nothing and would merge two genuinely different modules on a case-sensitive
            // filesystem.
            key = "module-level:" + relToSrc; //$NON-NLS-1$
        }
        // A method whose NAME did not survive parsing cannot be searched for at the next level;
        // treat it as module-level code rather than emitting a target nothing can match.
        if (methodName == null || methodName.isEmpty())
        {
            methodName = null;
            methodUri = null;
        }

        // A target always carries a URI (expandCallers refuses to build one without), so the pair
        // key needs no fallback. NUL cannot occur in a workspace path or an encoded EMF URI, so it
        // is a separator the two halves can never forge between them.
        String edgeKey = key + '\u0000' + target.methodUri.toString();
        Discovered existing = found.get(edgeKey);
        if (existing != null)
        {
            keepEarliestLine(existing, line);
            return;
        }
        found.put(edgeKey, new Discovered(target.node, key, relToSrc, methodName, methodUri, line,
            container instanceof Method method && method.isExport()));
    }

    /**
     * A same-name call without a proven target.
     *
     * @param methodName the enclosing method, or {@code null} in a module body
     * @param receiver the call that gave the receiver its value, or {@code null}
     * @param namesTarget whether that call was given the name of a searched module
     */
    record UnresolvedCall(String modulePath, String methodName, int line, String receiver, boolean namesTarget)
    {
    }

    static UnresolvedCall unresolvedCall(Invocation inv, String modulePath,
        Collection<BslCallTargetResolver.Target> targets)
    {
        ReceiverHint hint = ReceiverHint.of(inv);
        boolean namesTarget = hint != null && targets.stream()
            .anyMatch(target -> hint.name().equalsIgnoreCase(InvocationText.extractModuleName(target.modulePath())));
        return new UnresolvedCall(modulePath, enclosingMethod(inv) instanceof Method method ? method.getName() : null,
            BslSourceLocations.getStartLine(inv), hint == null ? null : hint.text(), namesTarget);
    }

    static EObject enclosingMethod(Invocation inv)
    {
        EObject container = inv.eContainer();
        while (container != null && !(container instanceof Method))
        {
            container = container.eContainer();
        }
        return container;
    }

    private static void keepEarliestLine(Discovered existing, int line)
    {
        if (line > 0 && (existing.line <= 0 || line < existing.line))
        {
            existing.line = line;
        }
    }

    static class CallerInfo
    {
        String modulePath;
        String callerMethodName;
        int line;
        String callCode;
        String context = CallContext.NONE;
    }
}
