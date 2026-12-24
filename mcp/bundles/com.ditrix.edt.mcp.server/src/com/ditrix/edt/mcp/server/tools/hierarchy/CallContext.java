/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.hierarchy;

import java.util.LinkedHashSet;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.bsl.model.LoopStatement;
import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.TryExceptStatement;
import com._1c.g5.v8.dt.bsl.model.WhileStatement;

/**
 * The control-flow context of a call site, read from the statements that enclose it within its
 * method: {@code loop} (a loop body, or a {@code While} condition, which runs on every pass),
 * {@code try} and {@code except}. A {@code For} / {@code For Each} header runs once, so a call there
 * is not marked. Transactions are not inferred: they are opened by ordinary calls, not by syntax.
 */
final class CallContext
{
    /** The cell value of a call site with no enclosing loop or Try block. */
    static final String NONE = "-"; //$NON-NLS-1$

    private CallContext()
    {
    }

    /**
     * The marks of {@code call}, comma-separated in the order loop, try, except, or {@link #NONE}.
     *
     * @param call the invocation node (may be {@code null})
     * @return the context cell value, never {@code null}
     */
    static String of(EObject call)
    {
        boolean loop = false;
        boolean tryBlock = false;
        boolean exceptBlock = false;
        EObject child = call;
        EObject parent = call == null ? null : call.eContainer();
        while (parent != null && !(parent instanceof Method))
        {
            if (parent instanceof LoopStatement statement && (statement.getStatements().contains(child)
                || parent instanceof WhileStatement whileStatement && whileStatement.getPredicate() == child))
            {
                loop = true;
            }
            else if (parent instanceof TryExceptStatement statement)
            {
                tryBlock |= statement.getTryStatements().contains(child);
                exceptBlock |= statement.getExceptStatements().contains(child);
            }
            child = parent;
            parent = parent.eContainer();
        }
        Set<String> marks = new LinkedHashSet<>();
        if (loop)
        {
            marks.add("loop"); //$NON-NLS-1$
        }
        if (tryBlock)
        {
            marks.add("try"); //$NON-NLS-1$
        }
        if (exceptBlock)
        {
            marks.add("except"); //$NON-NLS-1$
        }
        return marks.isEmpty() ? NONE : String.join(", ", marks); //$NON-NLS-1$
    }
}
