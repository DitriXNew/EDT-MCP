// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.common.util.URI;
import org.eclipse.xtext.resource.IResourceServiceProvider;

import com._1c.g5.v8.dt.bsl.scoping.BslCachedScopeProvider;
import com.ditrix.edt.mcp.server.host.Log;

/** Access to the name scopes EDT caches while it links BSL modules. */
public final class BslScopeCaches
{
    private BslScopeCaches()
    {
    }

    /**
     * @param uri the URI of a BSL module
     * @return EDT's scope cache, or {@code null} when the BSL services are not available
     */
    public static BslCachedScopeProvider provider(URI uri)
    {
        IResourceServiceProvider services = IResourceServiceProvider.Registry.INSTANCE.getResourceServiceProvider(uri);
        return services == null ? null : services.get(BslCachedScopeProvider.class);
    }

    /**
     * Drops the scopes EDT caches for a project, as EDT does when the project starts; it rebuilds them on demand.
     * A dependent project's modules are linked through its base project's scopes too, so those are dropped as well.
     *
     * @param project the project that owns the module
     * @return whether the scopes were dropped
     */
    static boolean dropProjectScopes(IProject project)
    {
        return dropProjectScopes(project, ExtensionOriginUtils::resolveBaseProject,
            () -> provider(BslModuleUtils.BSL_LOOKUP_URI));
    }

    static boolean dropProjectScopes(IProject project, UnaryOperator<IProject> baseOf,
        Supplier<BslCachedScopeProvider> provider)
    {
        try
        {
            BslCachedScopeProvider scopes = provider.get();
            if (scopes == null)
            {
                return false;
            }
            drop(scopes, project);
            IProject base = baseOf.apply(project);
            if (base != null)
            {
                drop(scopes, base);
            }
            return true;
        }
        catch (RuntimeException | LinkageError e)
        {
            Log.warning("BSL project scopes cannot be dropped on this EDT: " + e); //$NON-NLS-1$
            return false;
        }
    }

    private static void drop(BslCachedScopeProvider scopes, IProject project)
    {
        scopes.clearPropertyScopes(project);
        scopes.clearTypeItemsScopes(project);
    }
}
