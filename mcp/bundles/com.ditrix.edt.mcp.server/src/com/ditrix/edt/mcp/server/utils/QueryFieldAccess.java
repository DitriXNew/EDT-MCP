/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import org.eclipse.core.resources.IProject;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.ServiceReference;

import com.ditrix.edt.mcp.server.host.Log;

/**
 * EDT 2027.1 resolves the fields an extension inherits from its base configuration only for a
 * query resource that carries a field access context. Older EDT has no such context, so the
 * platform types are reached by name.
 */
final class QueryFieldAccess
{
    static final String SERVICE_TYPE =
        "com._1c.g5.v8.dt.ql.typesystem.services.IFieldAccessContextManagementService"; //$NON-NLS-1$
    private static final String CONTEXT_GETTER = "getFieldComputationContext"; //$NON-NLS-1$
    private static final String CONTEXT_SETTER = "setComputationContext"; //$NON-NLS-1$

    private QueryFieldAccess()
    {
        // Utility class
    }

    /** Gives the query resource the project's field access context; a no-op on EDT without one. */
    static void bind(Object queryResource, IProject project)
    {
        Bundle bundle = FrameworkUtil.getBundle(QueryFieldAccess.class);
        BundleContext context = bundle == null ? null : bundle.getBundleContext();
        if (context == null)
            return;
        ServiceReference<?> reference = context.getServiceReference(SERVICE_TYPE);
        if (reference == null)
            return;
        Object service = context.getService(reference);
        try
        {
            if (service != null)
                bind(queryResource, service, project);
        }
        finally
        {
            context.ungetService(reference);
        }
    }

    /** @return whether the context was set on the resource */
    static boolean bind(Object queryResource, Object service, IProject project)
    {
        try
        {
            Class<?> serviceType = Class.forName(SERVICE_TYPE, false, service.getClass().getClassLoader());
            Object accessContext =
                serviceType.getMethod(CONTEXT_GETTER, IProject.class).invoke(service, project);
            if (accessContext == null)
                return false;
            Method setter = setter(queryResource.getClass(), accessContext);
            if (setter == null)
            {
                Log.warning("The EDT query resource " + queryResource.getClass().getName() //$NON-NLS-1$
                    + " takes no field access context; inherited fields may be missing"); //$NON-NLS-1$
                return false;
            }
            setter.invoke(queryResource, accessContext);
            return true;
        }
        catch (InvocationTargetException e)
        {
            Log.warning("EDT refused the query field access context; inherited fields may be missing", //$NON-NLS-1$
                e.getCause());
        }
        catch (ReflectiveOperationException | IllegalArgumentException | LinkageError e)
        {
            Log.warning("The EDT query field access context is unreachable; inherited fields may be missing", //$NON-NLS-1$
                e);
        }
        return false;
    }

    private static Method setter(Class<?> resourceType, Object accessContext)
    {
        for (Method method : resourceType.getMethods())
        {
            if (CONTEXT_SETTER.equals(method.getName()) && method.getParameterCount() == 1
                && method.getParameterTypes()[0].isInstance(accessContext))
                return method;
        }
        return null;
    }
}
