/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.hierarchy;

import java.util.Iterator;
import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.bsl.model.DynamicFeatureAccess;
import com._1c.g5.v8.dt.bsl.model.Expression;
import com._1c.g5.v8.dt.bsl.model.ForStatement;
import com._1c.g5.v8.dt.bsl.model.Invocation;
import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.SimpleStatement;
import com._1c.g5.v8.dt.bsl.model.StaticFeatureAccess;
import com._1c.g5.v8.dt.bsl.model.StringLiteral;
import com._1c.g5.v8.dt.bsl.model.UndefinedLiteral;
import com._1c.g5.v8.dt.bsl.model.util.BslUtil;

/**
 * The call that gave an unresolved receiver its value, e.g. {@code Common.CommonModule("Prices")}. Only what the
 * source says: what such a function returns for the name is not known here, so a hint never makes a call a match.
 *
 * @param text the call as the answer shows it
 * @param name the name passed to it
 */
record ReceiverHint(String text, String name)
{
    /**
     * @param call an unresolved call
     * @return the hint for {@code F("Name").M()}, or for {@code Var.M()} when every assignment to {@code Var} in the
     *         method is one and the same {@code F("Name")} or Undefined; otherwise {@code null}
     */
    static ReceiverHint of(Invocation call)
    {
        if (!(call.getMethodAccess() instanceof DynamicFeatureAccess access))
        {
            return null;
        }
        if (access.getSource() instanceof Invocation accessor)
        {
            return ofAccessor(accessor);
        }
        EObject method = CallerLocations.enclosingMethod(call);
        return access.getSource() instanceof StaticFeatureAccess variable && method instanceof Method
            ? ofAssignments(method, variable.getName()) : null;
    }

    private static ReceiverHint ofAssignments(EObject method, String variable)
    {
        ReceiverHint hint = null;
        for (Iterator<EObject> contents = method.eAllContents(); contents.hasNext();)
        {
            EObject next = contents.next();
            if (next instanceof ForStatement loop && names(loop.getVariableAccess(), variable))
            {
                return null;
            }
            if (!(next instanceof SimpleStatement statement) || statement.getRight() == null
                || !names(statement.getLeft(), variable) || statement.getRight() instanceof UndefinedLiteral)
            {
                continue;
            }
            ReceiverHint assigned =
                statement.getRight() instanceof Invocation accessor ? ofAccessor(accessor) : null;
            if (assigned == null || hint != null && !hint.sameAs(assigned))
            {
                return null;
            }
            hint = assigned;
        }
        return hint;
    }

    private boolean sameAs(ReceiverHint other)
    {
        return text.equalsIgnoreCase(other.text);
    }

    private static boolean names(Expression expression, String variable)
    {
        return expression instanceof StaticFeatureAccess access && variable != null
            && variable.equalsIgnoreCase(access.getName());
    }

    private static ReceiverHint ofAccessor(Invocation accessor)
    {
        String function = InvocationText.resolveInvocationName(accessor);
        if (function == null || accessor.getParams().size() != 1
            || !(accessor.getParams().get(0) instanceof StringLiteral literal))
        {
            return null;
        }
        List<String> content = BslUtil.getStringLiteralContent(literal, false);
        if (content == null || content.size() != 1 || !isObjectName(content.get(0)))
        {
            return null;
        }
        String owner = accessor.getMethodAccess() instanceof DynamicFeatureAccess access
            && access.getSource() instanceof StaticFeatureAccess qualifier ? qualifier.getName() + "." : ""; //$NON-NLS-1$ //$NON-NLS-2$
        return new ReceiverHint(owner + function + "(\"" + content.get(0) + "\")", content.get(0)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A name or a dotted name; any other literal is not repeated in the answer. Checked character by character, so a
     * long literal cannot overflow the stack the way a repeated regex group can.
     *
     * @param text the literal's content
     * @return {@code true} for {@code Name} or {@code Name.Name...}: each part a letter or {@code _} followed by
     *         letters, digits or {@code _}
     */
    static boolean isObjectName(String text)
    {
        boolean partStart = true;
        for (int c : text.codePoints().toArray())
        {
            if (c == '.' && !partStart)
            {
                partStart = true;
            }
            else if (Character.isLetter(c) || c == '_' || !partStart && isNumber(c))
            {
                partStart = false;
            }
            else
            {
                return false;
            }
        }
        return !partStart;
    }

    /** What {@code \p{N}} matches: a decimal digit, a letter number or another number. */
    private static boolean isNumber(int c)
    {
        int type = Character.getType(c);
        return type == Character.DECIMAL_DIGIT_NUMBER || type == Character.LETTER_NUMBER
            || type == Character.OTHER_NUMBER;
    }
}
