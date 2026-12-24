// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.function.Supplier;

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
     * Drops the scopes EDT caches per project, as EDT does when a project starts; it rebuilds them on demand.
     * An extension module is linked through its base project's scopes too, so every project is covered.
     *
     * @param project any project of the workspace
     * @return whether the scopes were dropped
     */
    static boolean dropProjectScopes(IProject project)
    {
        return dropProjectScopes(project, () -> provider(BslModuleUtils.BSL_LOOKUP_URI));
    }

    static boolean dropProjectScopes(IProject project, Supplier<BslCachedScopeProvider> provider)
    {
        try
        {
            BslCachedScopeProvider scopes = provider.get();
            if (scopes == null)
            {
                return false;
            }
            for (IProject each : project.getWorkspace().getRoot().getProjects())
            {
                scopes.clearPropertyScopes(each);
                scopes.clearTypeItemsScopes(each);
            }
            return true;
        }
        catch (RuntimeException | LinkageError e)
        {
            Log.warning("BSL project scopes cannot be dropped on this EDT: " + e); //$NON-NLS-1$
            return false;
        }
    }
}
