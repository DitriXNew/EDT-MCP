/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;

/** Constructs Xtext rename contexts and binds version-specific searcher collaborators. */
final class RenameSearchers
{
    private RenameSearchers()
    {
    }

    /** Reflective method name: Guice injector instance lookup. */
    static final String GET_INSTANCE = "getInstance"; //$NON-NLS-1$

    static Object getBslInjector() throws Exception // NOSONAR propagates checked exceptions across the reflective boundary by design
    {
        Class<?> activatorClass = RenameReflection.getClassOrThrow("com._1c.g5.v8.dt.bsl.ui.internal.BslActivator"); //$NON-NLS-1$
        Object activator = activatorClass.getMethod(GET_INSTANCE).invoke(null);
        return activatorClass.getMethod("getInjector", String.class).invoke(activator, //$NON-NLS-1$
            "com._1c.g5.v8.dt.bsl.Bsl"); //$NON-NLS-1$
    }

    static Object getSearchCoreInjector() throws Exception // NOSONAR propagates checked exceptions across the reflective boundary by design
    {
        Class<?> pluginClass = RenameReflection.getClassOrThrow("com._1c.g5.v8.dt.internal.search.core.SearchCorePlugin"); //$NON-NLS-1$
        Object plugin = pluginClass.getMethod("getDefault").invoke(null); //$NON-NLS-1$
        return pluginClass.getMethod("getInjector").invoke(plugin); //$NON-NLS-1$
    }

    static Object createRenameElementContext(MdObject targetObject) throws Exception
    {
        Class<?> contextClass = RenameReflection.getClassOrThrow(
            "com._1c.g5.v8.dt.bsl.bm.ui.refactoring.ConfigurationObjectRenameElementContext"); //$NON-NLS-1$
        java.lang.reflect.Constructor<?> constructor = contextClass.getDeclaredConstructor(
            RenameReflection.getClassOrThrow("org.eclipse.emf.common.util.URI"), //$NON-NLS-1$
            RenameReflection.getClassOrThrow("org.eclipse.emf.ecore.EClass"), //$NON-NLS-1$
            RenameReflection.getClassOrThrow("com._1c.g5.v8.bm.core.IBmObject")); //$NON-NLS-1$
        constructor.setAccessible(true); // NOSONAR reflective access is required (EDT internals, no Require-Bundle)
        return constructor.newInstance(EcoreUtil.getURI(targetObject), targetObject.eClass(), targetObject);
    }

    /**
     * Every non-null field value of an object, superclasses included. Used to gather a
     * platform collaborator POOL without naming the fields: EDT injects them, and which ones exist
     * varies by build.
     */
    static List<Object> reflectiveFieldValues(Object target)
    {
        List<Object> values = new ArrayList<>();
        Class<?> type = target == null ? null : target.getClass();
        while (type != null && type != Object.class)
        {
            for (java.lang.reflect.Field field : type.getDeclaredFields())
            {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers()))
                {
                    continue;
                }
                try
                {
                    field.setAccessible(true); // NOSONAR reflective access is required (EDT internals)
                    Object value = field.get(target);
                    if (value != null)
                    {
                        values.add(value);
                    }
                }
                catch (Exception e) // NOSONAR an inaccessible field simply is not a collaborator
                {
                    // skip it and read the next field
                }
            }
            type = type.getSuperclass();
        }
        return values;
    }

    /**
     * Builds a {@code TextSearcher} by binding constructor parameters BY TYPE from a pool of
     * collaborators, rather than by pinning one positional signature.
     * <p>
     * The constructor is not stable across EDT builds - {@code search.core} 13.0.0 declares seven
     * parameters, 14.0.0 the same seven plus a trailing {@code IDerivedDataManagerProvider}, and the
     * eight-parameter shape this code once pinned (a {@code boolean} second) matches neither - and
     * we compile against the target platform while running on the user's EDT, so neither a typed
     * call nor a fixed reflective signature is safe. Widest satisfiable constructor wins; the search
     * string fills the sole {@link String} parameter and a {@code boolean} defaults to false.
     *
     * @param textSearcherClass the resolved {@code TextSearcher} class
     * @param searchString the text to search for
     * @param collaborators candidate argument values, tried by assignability
     * @return the constructed searcher
     * @throws ReflectiveOperationException when no constructor can be satisfied - a real failure
     *             that must surface, never a silent fallback to "no matches"
     */
    static Object newTextSearcher(Class<?> textSearcherClass, String searchString,
        List<Object> collaborators) throws ReflectiveOperationException
    {
        java.lang.reflect.Constructor<?>[] candidates = textSearcherClass.getConstructors();
        java.util.Arrays.sort(candidates,
            (left, right) -> right.getParameterCount() - left.getParameterCount());
        StringBuilder rejected = new StringBuilder();
        for (java.lang.reflect.Constructor<?> candidate : candidates)
        {
            Object[] args = bindByType(candidate.getParameterTypes(), searchString, collaborators);
            if (args != null)
            {
                return candidate.newInstance(args);
            }
            rejected.append(rejected.length() == 0 ? "" : ", ").append(candidate.getParameterCount())
                .append(" params");
        }
        throw new NoSuchMethodException("No TextSearcher constructor could be satisfied from the "
            + collaborators.size() + " collaborators EDT exposed (tried: " + rejected
            + "). The platform signature changed again - re-read it from the running EDT's "
            + "com._1c.g5.v8.dt.search.core jar, not from decompiled sources of another build.");
    }

    /** Arguments for one constructor, or {@code null} when a parameter cannot be satisfied. */
    private static Object[] bindByType(Class<?>[] parameterTypes, String searchString,
        List<Object> collaborators)
    {
        Object[] args = new Object[parameterTypes.length];
        boolean stringUsed = false;
        for (int i = 0; i < parameterTypes.length; i++)
        {
            Class<?> parameterType = parameterTypes[i];
            if (!stringUsed && parameterType == String.class)
            {
                args[i] = searchString;
                stringUsed = true;
            }
            else if (parameterType == boolean.class || parameterType == Boolean.class)
            {
                args[i] = Boolean.FALSE;
            }
            else
            {
                Object match = collaboratorFor(parameterType, collaborators);
                if (match == null)
                {
                    return null; // NOSONAR null = constructor cannot be satisfied, caller skips it
                }
                args[i] = match;
            }
        }
        return stringUsed ? args : null;
    }

    private static Object collaboratorFor(Class<?> parameterType, List<Object> collaborators)
    {
        for (Object candidate : collaborators)
        {
            if (parameterType.isInstance(candidate))
            {
                return candidate;
            }
        }
        return null;
    }
}
