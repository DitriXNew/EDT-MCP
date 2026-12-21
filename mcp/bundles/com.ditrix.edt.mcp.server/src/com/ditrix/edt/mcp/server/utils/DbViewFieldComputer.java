/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.resource.IResourceServiceProvider;

import com._1c.g5.v8.dt.metadata.dbview.DbViewElement;
import com.ditrix.edt.mcp.server.host.Log;

/**
 * EDT's dynamic DBView field computer. Its interface lives in a different package in each
 * EDT release, so it is reached by name and never linked statically.
 */
public interface DbViewFieldComputer
{
    /** The interface name per EDT release, newest first. */
    List<String> PLATFORM_TYPES = List.of(
        "com._1c.g5.v8.dt.ql.typesystem.services.IDynamicDbViewFieldComputer", //$NON-NLS-1$
        "com._1c.g5.v8.dt.ql.typesystem.IDynamicDbViewFieldComputer"); //$NON-NLS-1$

    DbViewElement computeDbView(EObject table);

    List<DbViewElement> computeFieldsBySemanticObject(EObject table);

    /** The platform interface this EDT has, or {@code null} when it has neither. */
    static Class<?> platformType()
    {
        ClassLoader loader = DbViewFieldComputer.class.getClassLoader();
        for (String name : PLATFORM_TYPES)
        {
            try
            {
                return Class.forName(name, false, loader);
            }
            catch (ClassNotFoundException | LinkageError e)
            {
                // The next name belongs to another EDT release.
            }
        }
        return null;
    }

    /** The QL language's computer, or {@code null} when this EDT does not provide one. */
    static DbViewFieldComputer from(IResourceServiceProvider provider)
    {
        Class<?> type = platformType();
        if (type == null)
        {
            Log.warning("The EDT DBView field computer has none of the known names: " + PLATFORM_TYPES); //$NON-NLS-1$
            return null;
        }
        Object computer = provider.get(type);
        if (computer == null)
            return null;
        try
        {
            return new Reflective(computer, type.getMethod("computeDbView", EObject.class), //$NON-NLS-1$
                type.getMethod("computeFieldsBySemanticObject", EObject.class)); //$NON-NLS-1$
        }
        catch (NoSuchMethodException e)
        {
            Log.warning("The EDT DBView field computer " + type.getName() //$NON-NLS-1$
                + " lacks a method this plugin calls", e); //$NON-NLS-1$
            return null;
        }
    }

    /** Calls the platform computer through its own interface methods. */
    final class Reflective implements DbViewFieldComputer
    {
        private final Object computer;
        private final Method dbView;
        private final Method fields;

        Reflective(Object computer, Method dbView, Method fields)
        {
            this.computer = computer;
            this.dbView = dbView;
            this.fields = fields;
        }

        @Override
        public DbViewElement computeDbView(EObject table)
        {
            return (DbViewElement)call(dbView, table);
        }

        @Override
        @SuppressWarnings("unchecked")
        public List<DbViewElement> computeFieldsBySemanticObject(EObject table)
        {
            return (List<DbViewElement>)call(fields, table);
        }

        private Object call(Method method, EObject table)
        {
            try
            {
                return method.invoke(computer, table);
            }
            catch (InvocationTargetException e)
            {
                Throwable cause = e.getCause();
                if (cause instanceof RuntimeException runtime)
                    throw runtime;
                if (cause instanceof Error error)
                    throw error;
                throw new IllegalStateException(cause);
            }
            catch (IllegalAccessException e)
            {
                throw new IllegalStateException(e);
            }
        }
    }
}
