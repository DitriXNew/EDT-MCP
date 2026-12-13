/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

import com.ditrix.edt.mcp.server.utils.WorkmateGateway.GatewayException;

/** Reports API mismatches and distinguishes failures before and after dispatch. */
final class WorkmateFailures
{
    private WorkmateFailures()
    {
    }

    /**
     * The right failure for something that escaped an outer catch: after a request has gone
     * out, even an unexpected error must not be answered with a retry.
     *
     * @param dispatched whether a request had already been sent
     * @param detail what went wrong
     * @return the failure to throw
     */
    static GatewayException dispatchedOrPlainFailure(boolean dispatched, String detail)
    {
        return dispatched ? GatewayException.failedAfterDispatch(detail)
            : GatewayException.callFailed(detail);
    }

    /**
     * A failure that happened AFTER the request went out, phrased so it is not answered with a
     * blind retry: the turn had already started, and Workmate runs its tools inside it.
     *
     * @param firstTurn whether this was the conversation's first send
     * @param detail what went wrong
     * @return the failure to throw
     */
    static GatewayException dispatchedFailed(boolean firstTurn, String detail)
    {
        if (!firstTurn)
        {
            return continuationFailed(detail);
        }
        return GatewayException.failedAfterDispatch("1C:Workmate failed after its turn had " //$NON-NLS-1$
            + "already started (" + detail + "). That turn was running Workmate's tools, which " //$NON-NLS-1$ //$NON-NLS-2$
            + "change this project: inspect Workmate and the project before repeating the " //$NON-NLS-1$
            + "request."); //$NON-NLS-1$
    }

    /**
     * A failure of a CONTINUATION, phrased so it is not answered with a blind retry: the turns
     * before it have already run, possibly through Workmate's tools.
     *
     * @param detail what went wrong
     * @return the failure to throw
     */
    static GatewayException continuationFailed(String detail)
    {
        return GatewayException.failedAfterDispatch("1C:Workmate failed while continuing the " //$NON-NLS-1$
            + "conversation (" + detail + "). Earlier turns had already run and their tools may " //$NON-NLS-1$ //$NON-NLS-2$
            + "have changed the project: inspect Workmate and the project before repeating the " //$NON-NLS-1$
            + "request."); //$NON-NLS-1$
    }

    static String publicConstructorShapes(Class<?> type)
    {
        try
        {
            Constructor<?>[] constructors = type.getConstructors();
            if (constructors.length == 0)
            {
                return "none"; //$NON-NLS-1$
            }
            StringBuilder result = new StringBuilder();
            for (Constructor<?> constructor : constructors)
            {
                if (result.length() > 0)
                {
                    result.append(" | "); //$NON-NLS-1$
                }
                result.append(constructor.toGenericString());
            }
            return result.toString();
        }
        catch (RuntimeException | LinkageError e) // NOSONAR this text reports why the probe failed
        {
            return "unavailable (" + e.getClass().getSimpleName() + ')'; //$NON-NLS-1$
        }
    }

    static String publicMethodShapes(Class<?> type, String methodName)
    {
        try
        {
            StringBuilder result = new StringBuilder();
            for (Method method : type.getMethods())
            {
                if (methodName.equals(method.getName()))
                {
                    if (result.length() > 0)
                    {
                        result.append(" | "); //$NON-NLS-1$
                    }
                    result.append(method.toGenericString());
                }
            }
            return result.length() == 0 ? "none" : result.toString(); //$NON-NLS-1$
        }
        catch (RuntimeException | LinkageError e) // NOSONAR this text reports why the probe failed
        {
            return "unavailable (" + e.getClass().getSimpleName() + ')'; //$NON-NLS-1$
        }
    }

    static String rootCauseMessage(Throwable throwable)
    {
        Throwable cause = throwable;
        while (cause.getCause() != null && cause.getCause() != cause)
        {
            cause = cause.getCause();
        }
        String message = cause.getMessage();
        return message == null || message.isBlank()
            ? cause.getClass().getSimpleName() : message;
    }

    static String typeName(Object value)
    {
        return value == null ? "null" : value.getClass().getName(); //$NON-NLS-1$
    }
}
