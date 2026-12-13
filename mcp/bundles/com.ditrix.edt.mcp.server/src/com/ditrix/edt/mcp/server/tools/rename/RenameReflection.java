/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.Objects;
import java.util.Set;

import org.eclipse.core.runtime.Platform;
import org.osgi.framework.Bundle;

import com.ditrix.edt.mcp.server.host.Log;

/** Locates EDT classes and reads reflective members across supported platform versions. */
final class RenameReflection
{
    private RenameReflection()
    {
    }

    private static final Set<String> WARNED_REFLECTION_MEMBERS = java.util.concurrent.ConcurrentHashMap.newKeySet();
    static Object getFieldValue(Object target, String fieldName)
    {
        if (target == null)
        {
            return null;
        }
        Exception failure = null;
        Class<?> type = target.getClass();
        while (type != null)
        {
            try
            {
                java.lang.reflect.Field field = type.getDeclaredField(fieldName);
                field.setAccessible(true); // NOSONAR reflective access is required (EDT internals, no Require-Bundle)
                return field.get(target);
            }
            catch (Exception e)
            {
                failure = e;
                type = type.getSuperclass();
            }
        }
        String memberName = target.getClass().getName() + "." + fieldName;
        if (WARNED_REFLECTION_MEMBERS.add(memberName))
        {
            Log.warning("Cannot read rename match member " + memberName + "; value is unknown: " + failure);
        }
        return null;
    }

    static Object invokeMethod(Object target, String methodName, Class<?>[] parameterTypes, Object... args)
        throws Exception // NOSONAR propagates checked exceptions across the reflective boundary by design
    {
        java.lang.reflect.Method method = findMethod(target.getClass(), methodName, parameterTypes);
        if (!method.canAccess(target))
        {
            method.setAccessible(true); // NOSONAR reflective access is required (EDT internals, no Require-Bundle)
        }
        return method.invoke(target, args);
    }

    static Class<?> getClassOrThrow(String className) throws ClassNotFoundException
    {
        try
        {
            return Class.forName(className);
        }
        catch (ClassNotFoundException e)
        {
            Bundle bundle = getOwningBundle(className);
            if (bundle != null)
            {
                return bundle.loadClass(className);
            }
            Log.warning("rename_metadata_object: no owning bundle mapping for class " + className); //$NON-NLS-1$
            throw e;
        }
    }

    private static Bundle getOwningBundle(String className)
    {
        String bundleId = null;
        if (className.startsWith("com._1c.g5.v8.dt.bsl.ui.")) //$NON-NLS-1$
        {
            bundleId = "com._1c.g5.v8.dt.bsl.ui"; //$NON-NLS-1$
        }
        else if (className.startsWith("com._1c.g5.v8.dt.bsl.bm.ui.")) //$NON-NLS-1$
        {
            bundleId = "com._1c.g5.v8.dt.bsl.bm.ui"; //$NON-NLS-1$
        }
        else if (className.startsWith("com._1c.g5.v8.dt.search.core.")) //$NON-NLS-1$
        {
            bundleId = "com._1c.g5.v8.dt.search.core"; //$NON-NLS-1$
        }
        else if (className.startsWith("com._1c.g5.v8.dt.internal.search.core.")) //$NON-NLS-1$
        {
            bundleId = "com._1c.g5.v8.dt.search.core"; //$NON-NLS-1$
        }
        else if (className.startsWith("com._1c.g5.v8.dt.core.platform.management.")) //$NON-NLS-1$
        {
            bundleId = "com._1c.g5.v8.dt.core"; //$NON-NLS-1$
        }
        if (bundleId == null)
        {
            return null;
        }
        Bundle bundle = Platform.getBundle(bundleId);
        if (bundle == null)
        {
            Log.warning("rename_metadata_object: Platform.getBundle returned null for " + bundleId); //$NON-NLS-1$
        }
        return bundle;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    static Object getEnumConstant(String className, String constantName) throws ClassNotFoundException
    {
        Class enumClass = getClassOrThrow(className);
        return Enum.valueOf(enumClass, constantName);
    }

    static Object arrayOf(Class<?> componentType, Object... values)
    {
        Object array = java.lang.reflect.Array.newInstance(componentType, values.length);
        for (int i = 0; i < values.length; i++)
        {
            java.lang.reflect.Array.set(array, i, values[i]);
        }
        return array;
    }

    static boolean isInstanceOf(Object value, String className)
    {
        try
        {
            return getClassOrThrow(className).isInstance(value);
        }
        catch (ClassNotFoundException e)
        {
            return false;
        }
    }

    static Object invokeNoArg(Object target, String methodName)
    {
        try
        {
            java.lang.reflect.Method method = findMethod(target.getClass(), methodName, new Class<?>[0]);
            if (!method.canAccess(target))
            {
                method.setAccessible(true); // NOSONAR reflective access is required (EDT internals, no Require-Bundle)
            }
            return method.invoke(target);
        }
        catch (Exception e)
        {
            String memberName = (target == null ? "null" : target.getClass().getName()) + "." + methodName;
            if (WARNED_REFLECTION_MEMBERS.add(memberName))
            {
                Log.warning("Cannot read rename match member " + memberName + "; value is unknown: " + e);
            }
            return null;
        }
    }

    private static java.lang.reflect.Method findMethod(Class<?> type, String methodName, Class<?>[] parameterTypes)
        throws NoSuchMethodException
    {
        Objects.requireNonNull(type);
        Class<?> current = type;
        while (current != null)
        {
            try
            {
                return current.getDeclaredMethod(methodName, parameterTypes);
            }
            catch (NoSuchMethodException e)
            {
                current = current.getSuperclass();
            }
        }
        for (Class<?> iface : type.getInterfaces())
        {
            try
            {
                return iface.getMethod(methodName, parameterTypes);
            }
            catch (NoSuchMethodException e)
            {
                // try next interface
            }
        }
        return type.getMethod(methodName, parameterTypes);
    }
}
