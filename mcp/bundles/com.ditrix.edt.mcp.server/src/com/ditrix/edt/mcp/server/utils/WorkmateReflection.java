/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import com.ditrix.edt.mcp.server.utils.WorkmateGateway.GatewayException;

/** Looks up and invokes Workmate members with consistent compatibility errors. */
final class WorkmateReflection
{
    private static final String WAS_NOT_FOUND_OR_IS = "' was not found or is not public"; //$NON-NLS-1$
    private static final String FIELD = "field '"; //$NON-NLS-1$

    private WorkmateReflection()
    {
    }

    static Method requireMethod(Class<?> type, String name, Class<?>... parameterTypes)
        throws GatewayException
    {
        try
        {
            return type.getMethod(name, parameterTypes);
        }
        catch (NoSuchMethodException | SecurityException e)
        {
            throw GatewayException.incompatible("method '" + type.getName() + "." + name //$NON-NLS-1$ //$NON-NLS-2$
                + signature(parameterTypes) + WAS_NOT_FOUND_OR_IS);
        }
    }

    static Constructor<?> requireConstructor(Class<?> type, String displayName, // NOSONAR loaded reflectively, real type unknown at compile time
        Class<?>... parameterTypes) throws GatewayException
    {
        try
        {
            return type.getConstructor(parameterTypes);
        }
        catch (NoSuchMethodException | SecurityException e)
        {
            throw GatewayException.incompatible("constructor '" + displayName //$NON-NLS-1$
                + WAS_NOT_FOUND_OR_IS);
        }
    }

    static Field requirePrivateField(Class<?> type, String name) throws GatewayException
    {
        try
        {
            Field field = type.getDeclaredField(name);
            field.setAccessible(true); // NOSONAR Workmate exposes no public API for this state
            return field;
        }
        catch (NoSuchFieldException | RuntimeException e)
        {
            throw GatewayException.incompatible(FIELD + type.getName() + "." + name //$NON-NLS-1$
                + "' was not found or could not be accessed"); //$NON-NLS-1$
        }
    }

    /** Assigns a public field by name, so a Workmate model object can be built reflectively. */
    static void setField(Class<?> type, Object target, String name, Object value)
        throws GatewayException
    {
        Field field = requirePublicField(type, name);
        try
        {
            field.set(target, value); // NOSONAR Workmate model classes are known only reflectively
        }
        catch (IllegalAccessException | IllegalArgumentException e)
        {
            throw GatewayException.incompatible(FIELD + type.getName() + '.' + name
                + "' could not be set: " + e.getMessage()); //$NON-NLS-1$
        }
    }

    static Field requirePublicField(Class<?> type, String name) throws GatewayException
    {
        try
        {
            return type.getField(name);
        }
        catch (NoSuchFieldException | SecurityException e)
        {
            throw GatewayException.incompatible(FIELD + type.getName() + "." + name //$NON-NLS-1$
                + WAS_NOT_FOUND_OR_IS);
        }
    }

    static Object invoke(Method method, Object target, Object... arguments)
        throws GatewayException
    {
        try
        {
            return method.invoke(target, arguments);
        }
        catch (IllegalAccessException e)
        {
            throw GatewayException.incompatible("method '" + method.getDeclaringClass().getName() //$NON-NLS-1$
                + "." + method.getName() + "' could not be accessed"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        catch (InvocationTargetException e)
        {
            throw GatewayException.callFailed(WorkmateFailures.rootCauseMessage(e));
        }
    }

    static Object create(Constructor<?> constructor, Object... arguments)
        throws GatewayException
    {
        try
        {
            return constructor.newInstance(arguments);
        }
        catch (InstantiationException | IllegalAccessException e)
        {
            throw GatewayException.incompatible("constructor '" //$NON-NLS-1$
                + constructor.getDeclaringClass().getName() + "' could not be invoked"); //$NON-NLS-1$
        }
        catch (InvocationTargetException e)
        {
            throw GatewayException.callFailed(WorkmateFailures.rootCauseMessage(e));
        }
    }

    static Object readField(Field field, Object target) throws GatewayException
    {
        try
        {
            return field.get(target);
        }
        catch (IllegalAccessException e)
        {
            throw GatewayException.incompatible(FIELD + field.getDeclaringClass().getName()
                + "." + field.getName() + "' could not be accessed"); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    private static String signature(Class<?>[] parameterTypes)
    {
        StringBuilder result = new StringBuilder("("); //$NON-NLS-1$
        for (int i = 0; i < parameterTypes.length; i++)
        {
            if (i > 0)
            {
                result.append(',');
            }
            result.append(parameterTypes[i].getSimpleName());
        }
        return result.append(')').toString();
    }
}
