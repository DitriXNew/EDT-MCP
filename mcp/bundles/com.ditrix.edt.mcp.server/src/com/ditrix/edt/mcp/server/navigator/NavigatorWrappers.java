/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.navigator;

import java.lang.reflect.Method;

import com.ditrix.edt.mcp.server.host.Log;

/** Reflective access to optional object wrappers in different EDT versions. */
final class NavigatorWrappers
{
    private NavigatorWrappers() { }

    private static final ClassValue<java.util.Set<String>> REFLECTION_FAILURES = new ClassValue<>() {
        @Override
        protected java.util.Set<String> computeValue(Class<?> type) {
            return java.util.concurrent.ConcurrentHashMap.newKeySet();
        }
    };

    /** Reports each failing optional accessor once, preserving target Errors. */
    static void logReflectionFailureOnce(Object target, String method, Exception failure) {
        Throwable cause = failure instanceof java.lang.reflect.InvocationTargetException invocation
            ? invocation.getCause() : failure;
        if (cause instanceof Error error) {
            throw error;
        }
        if (REFLECTION_FAILURES.get(target.getClass()).add(method)) {
            Log.error("Failed to invoke " + target.getClass().getName() + "." + method, failure);
        }
    }

    static Object read(Object element, String methodName) {
        try {
            Method method = element.getClass().getMethod(methodName);
            return method.invoke(element);
        } catch (NoSuchMethodException e) {
            // This accessor is optional.
        } catch (IllegalAccessException | java.lang.reflect.InvocationTargetException | SecurityException e) {
            logReflectionFailureOnce(element, methodName, e);
        }
        return null;
    }
}
