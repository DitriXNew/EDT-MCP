/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.groups.ui;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.host.Log;

/** Cached access to EDT collection adapter methods. */
final class CollectionAdapterMethods
{
    private CollectionAdapterMethods() { }

    /**
     * Cache for getModelObjectName MethodHandles by class.
     */
    private static final Map<Class<?>, MethodHandle> MODEL_OBJECT_NAME_CACHE = new ConcurrentHashMap<>();

    /**
     * Cache for getParent MethodHandles by class.
     */
    private static final Map<Class<?>, MethodHandle> GET_PARENT_CACHE = new ConcurrentHashMap<>();

    /**
     * Marker for classes without the method.
     */
    private static final MethodHandle NO_METHOD = null;
    private static final Set<String> REPORTED_FAILURES = ConcurrentHashMap.newKeySet();

    private static void logInvocationFailure(Class<?> type, String method, Throwable failure) {
        if (REPORTED_FAILURES.add(type.getName() + "." + method)) {
            Log.error("Navigator adapter invocation failed: " + type.getName() + "." + method, failure);
        }
    }

    /**
     * Outcome of attempting the getModelObjectName MethodHandle invocation.
     * {@link #invoked} is true only when a handle existed and ran without throwing,
     * in which case {@link #value} (possibly null) is authoritative; otherwise the
     * caller must apply the fallback.
     */
    static final class HandleResult {
        final boolean invoked;
        final String value;

        private HandleResult(boolean invoked, String value) {
            this.invoked = invoked;
            this.value = value;
        }

        static HandleResult fallThrough() {
            return new HandleResult(false, null);
        }

        static HandleResult of(String value) {
            return new HandleResult(true, value);
        }
    }

    /**
     * Resolves the model object name via the cached/looked-up getModelObjectName
     * MethodHandle. Returns a {@link HandleResult} whose {@code invoked} flag is
     * false when there is no such method or the invocation throws, so the caller
     * can apply the IWorkbenchAdapter fallback; otherwise the (possibly null)
     * invocation result is authoritative.
     *
     * @param adapter the adapter to invoke the method on
     * @param clazz the adapter's runtime class (cache key)
     * @return the invocation outcome
     */
    static HandleResult invokeGetModelObjectName(Object adapter, Class<?> clazz) {
        MethodHandle mh = resolveModelObjectNameHandle(clazz);
        if (mh == null) {
            return HandleResult.fallThrough();
        }
        try {
            return HandleResult.of((String) mh.invoke(adapter));
        } catch (Error e) {
            throw e;
        } catch (Throwable e) {
            logInvocationFailure(clazz, "getModelObjectName", e);
            return HandleResult.fallThrough();
        }
    }

    /**
     * Returns the getModelObjectName MethodHandle for the given class, using the
     * cache. Negative results (no such method) are cached as null keys; positive
     * results are stored. ConcurrentHashMap forbids null values, so classes without
     * the method are simply re-looked-up rather than negatively cached.
     *
     * @param clazz the adapter class
     * @return the MethodHandle, or null if the class has no such method
     */
    private static MethodHandle resolveModelObjectNameHandle(Class<?> clazz) {
        // Check if we've already cached this class (including negative results)
        if (MODEL_OBJECT_NAME_CACHE.containsKey(clazz)) {
            // A non-null value is a usable handle; null means we tried before and
            // there's no method.
            return MODEL_OBJECT_NAME_CACHE.get(clazz);
        }
        // Cache miss - try to find and cache the method
        MethodHandle mh = findGetModelObjectNameMethod(clazz);
        if (mh != null) {
            MODEL_OBJECT_NAME_CACHE.put(clazz, mh);
        }
        // Don't cache null - ConcurrentHashMap doesn't allow null values
        // We'll just repeat the lookup for classes without the method
        return mh;
    }

    /**
     * Gets the parent EObject if this is a nested collection.
     */
    static EObject getParentEObject(Object adapter) {
        if (adapter == null) {
            return null;
        }

        Class<?> clazz = adapter.getClass();

        MethodHandle mh = GET_PARENT_CACHE.computeIfAbsent(clazz, CollectionAdapterMethods::findGetParentMethod);

        if (mh != null) {
            try {
                Object parent = mh.invoke(adapter, adapter);
                if (parent instanceof EObject) {
                    return (EObject) parent;
                }
            } catch (Error e) {
                throw e;
            } catch (Throwable e) {
                logInvocationFailure(clazz, "getParent", e);
            }
        }

        return null;
    }

    /**
     * Finds the getModelObjectName method and creates a MethodHandle.
     */
    private static MethodHandle findGetModelObjectNameMethod(Class<?> clazz) {
        try {
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            return lookup.findVirtual(clazz, "getModelObjectName", MethodType.methodType(String.class));
        } catch (NoSuchMethodException | IllegalAccessException e) {
            return NO_METHOD;
        }
    }

    /**
     * Finds the getParent method and creates a MethodHandle.
     */
    private static MethodHandle findGetParentMethod(Class<?> clazz) {
        try {
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            return lookup.findVirtual(clazz, "getParent",
                MethodType.methodType(Object.class, Object.class));
        } catch (NoSuchMethodException | IllegalAccessException e) {
            return NO_METHOD;
        }
    }

    /**
     * Clears the method caches. Useful for testing.
     */
    static void clearCaches() {
        MODEL_OBJECT_NAME_CACHE.clear();
        GET_PARENT_CACHE.clear();
        REPORTED_FAILURES.clear();
    }
}
