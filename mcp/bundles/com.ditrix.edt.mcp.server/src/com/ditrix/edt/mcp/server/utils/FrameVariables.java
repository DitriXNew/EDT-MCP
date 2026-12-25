// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.Comparator;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.eclipse.core.runtime.Status;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.model.IStackFrame;
import org.eclipse.debug.core.model.IValue;
import org.eclipse.debug.core.model.IVariable;

import com._1c.g5.v8.dt.debug.core.model.IBslStackFrame;
import com._1c.g5.v8.dt.debug.core.model.IBslVariable;
import com._1c.g5.v8.dt.debug.core.model.IBslVariableFactory;
import com._1c.g5.v8.dt.debug.core.model.evaluation.EvaluationJob;
import com._1c.g5.v8.dt.debug.core.model.evaluation.IEvaluationListener;
import com._1c.g5.v8.dt.debug.core.model.evaluation.IEvaluationResult;
import com._1c.g5.v8.dt.debug.core.model.values.BslValuePath;
import com._1c.g5.v8.dt.debug.core.model.values.IBslValue;
import com._1c.g5.v8.dt.debug.model.calculations.CalculationResultObjData;

/**
 * Reads the variables of a suspended frame and the members of a value straight from the debugger.
 * <p>
 * The frame's own {@code getVariables()} is a cache made for the Variables view: right after a stop it
 * answers with a placeholder or with the values of the PREVIOUS stop, and an evaluation that a quick step
 * overtook leaves its value loading for good. So the locals are evaluated anew on every call.
 */
public final class FrameVariables
{
    private static final long POLL_MS = 25L;

    private static final IVariable[] NONE = new IVariable[0];

    /** EDT did not finish loading the variables in time. */
    public static final class StillEvaluatingException extends Exception
    {
        private static final long serialVersionUID = 1L;

        StillEvaluatingException(String what)
        {
            super("EDT is still evaluating " + what); //$NON-NLS-1$
        }
    }

    private FrameVariables()
    {
    }

    /**
     * Whether EDT can evaluate anything in this frame. In a stack that crosses a client/server call only
     * the frames of the stopped side can be read.
     *
     * @param frame a frame of a suspended thread
     * @return {@code false} for a frame of the other side
     */
    public static boolean isReadable(IStackFrame frame)
    {
        return !(frame instanceof IBslStackFrame bsl) || bsl.isEnabled();
    }

    /**
     * The frame's local variables as they are now.
     *
     * @param frame the suspended frame
     * @param deadline how long to wait
     * @return the variables, possibly none
     * @throws StillEvaluatingException if the debugger does not answer in time
     */
    public static IVariable[] locals(IStackFrame frame, BoundedJob.Deadline deadline)
        throws DebugException, InterruptedException, StillEvaluatingException
    {
        if (!(frame instanceof IBslStackFrame bsl))
        {
            IVariable[] variables = frame.getVariables();
            return variables == null ? NONE : variables;
        }
        CompletableFuture<IEvaluationResult> answer = new CompletableFuture<>();
        IEvaluationListener listener = answer::complete;
        new EvaluationJob(bsl, listener).schedule();
        try
        {
            return toVariables(bsl, answer.get(deadline.remainingMs(), TimeUnit.MILLISECONDS));
        }
        catch (TimeoutException e)
        {
            throw new StillEvaluatingException("local variables"); //$NON-NLS-1$
        }
        catch (ExecutionException e)
        {
            throw new IllegalStateException(e.getCause());
        }
    }

    private static IVariable[] toVariables(IBslStackFrame frame, IEvaluationResult answer) throws DebugException
    {
        if (!answer.isSuccess())
        {
            throw new DebugException(Status.error("EDT could not evaluate the local variables: " //$NON-NLS-1$
                + answer.getErrorMessage()));
        }
        CalculationResultObjData data = answer.getResult() == null ? null : answer.getResult().getCalculationResult();
        if (data == null)
        {
            return NONE;
        }
        IBslVariableFactory factory = frame.getDebugTarget().getVariablesFactory();
        return data.getValueOfContextPropInfo().stream()
            .sorted(Comparator.comparing(property -> property.getPropInfo().getPropName()))
            .map(property -> factory.createVariable(frame, property.getPropInfo(),
                new BslValuePath(property.getPropInfo().getPropName()), property.getValueInfo(), UUID.randomUUID(),
                UUID.randomUUID()))
            .toArray(IVariable[]::new);
    }

    /**
     * The members of a variable's value, which EDT loads when they are first asked for.
     *
     * @param parent the variable to expand
     * @param deadline how long to wait
     * @return the members, possibly none
     * @throws StillEvaluatingException if they are not there in time
     */
    public static IVariable[] members(IVariable parent, BoundedJob.Deadline deadline)
        throws DebugException, InterruptedException, StillEvaluatingException
    {
        while (true)
        {
            // The first read may start the load, so only a second one that finds nothing loading is final.
            if (loadedMembers(parent.getValue()) != null)
            {
                IVariable[] members = loadedMembers(parent.getValue());
                if (members != null)
                {
                    return members;
                }
            }
            long left = deadline.remainingMs();
            if (left <= 0L)
            {
                throw new StillEvaluatingException("the members of '" + parent.getName() + '\''); //$NON-NLS-1$
            }
            Thread.sleep(Math.min(left, POLL_MS));
        }
    }

    /**
     * Walks a dot-separated path of names from the frame's variables.
     *
     * @param locals the frame's variables
     * @param path the names, the first one a local variable
     * @param deadline how long to wait for the members on the way
     * @return the variable, or {@code null} if there is none by that path
     * @throws StillEvaluatingException if the members on the way are not there in time
     */
    public static IVariable resolve(IVariable[] locals, String path, BoundedJob.Deadline deadline)
        throws DebugException, InterruptedException, StillEvaluatingException
    {
        IVariable found = null;
        for (String name : path.split("\\.")) //$NON-NLS-1$
        {
            found = named(found == null ? locals : members(found, deadline), name);
            if (found == null)
            {
                return null;
            }
        }
        return found;
    }

    private static IVariable named(IVariable[] variables, String name) throws DebugException
    {
        for (IVariable variable : variables)
        {
            if (name.equalsIgnoreCase(variable.getName()))
            {
                return variable;
            }
        }
        return null;
    }

    /** @return the members, or {@code null} while EDT is loading them */
    private static IVariable[] loadedMembers(IValue value) throws DebugException
    {
        if (value == null)
        {
            return NONE;
        }
        // An indexed value learns its size only by loading: hasVariables() can start that and say false.
        IVariable[] members = value.hasVariables() ? value.getVariables() : NONE;
        if (value instanceof IBslValue bsl && bsl.isPending() || members != null && hasUnevaluatedRow(members))
        {
            return null;
        }
        return members == null ? NONE : members;
    }

    /** An indexed value fills its rows in the background: a row not read yet has no value path. */
    private static boolean hasUnevaluatedRow(IVariable[] variables)
    {
        for (IVariable variable : variables)
        {
            if (variable instanceof IBslVariable bsl && (bsl.getValue() == null || bsl.getValue().getPath() == null))
            {
                return true;
            }
        }
        return false;
    }
}
