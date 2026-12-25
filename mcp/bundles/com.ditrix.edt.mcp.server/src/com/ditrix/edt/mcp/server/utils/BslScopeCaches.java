// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.common.util.URI;
import org.eclipse.xtext.diagnostics.ExceptionDiagnostic;
import org.eclipse.xtext.naming.QualifiedName;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.resource.XtextResource;
import org.eclipse.xtext.scoping.IScope;

import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.Module;
import com._1c.g5.v8.dt.bsl.scoping.BslCachedScopeProvider;
import com._1c.g5.v8.dt.bsl.scoping.BslCachedScopeProvider.BslCachedScopeType;
import com._1c.g5.v8.dt.mcore.util.Environments;
import com.ditrix.edt.mcp.server.host.Log;

/** Access to the name scopes EDT caches while it links BSL modules. */
public final class BslScopeCaches
{
    /** No BSL identifier has a space, so the lookup reads the index and finds nothing. */
    private static final QualifiedName ABSENT_NAME = QualifiedName.create("no such name"); //$NON-NLS-1$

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

    /**
     * Drops the cached scopes of a project and its base when one of them has no index left; healthy scopes are kept.
     * Call it before an editor opens: a module linked through such a scope is not linked again after the drop.
     *
     * @param project the project that owns the module
     * @return whether scopes without an index were found and dropped
     */
    public static boolean dropScopesWithoutIndex(IProject project)
    {
        return dropScopesWithoutIndex(project, ExtensionOriginUtils::resolveBaseProject,
            () -> provider(BslModuleUtils.BSL_LOOKUP_URI));
    }

    static boolean dropScopesWithoutIndex(IProject project, UnaryOperator<IProject> baseOf,
        Supplier<BslCachedScopeProvider> provider)
    {
        try
        {
            BslCachedScopeProvider scopes = provider.get();
            if (scopes == null)
            {
                return false;
            }
            IProject base = baseOf.apply(project);
            if (!hasScopeWithoutIndex(scopes, project) && (base == null || !hasScopeWithoutIndex(scopes, base)))
            {
                return false;
            }
            Log.info("EDT's cached BSL scopes had no index; dropping them: " + project.getName()); //$NON-NLS-1$
            return dropProjectScopes(project, name -> base, () -> scopes);
        }
        catch (RuntimeException | LinkageError e)
        {
            Log.warning("BSL project scopes cannot be checked on this EDT: " + e); //$NON-NLS-1$
            return false;
        }
    }

    /**
     * Whether an open module was linked through scopes without an index. EDT keeps the failure and the module's own
     * scopes until the module is linked again, also after the project's scopes are dropped.
     *
     * @param resource the open module; read it under the document's lock
     * @return whether the module has to be linked again
     */
    public static boolean isLinkedWithoutIndex(XtextResource resource)
    {
        return resource != null && isLinkedWithoutIndex(resource, () -> provider(resource.getURI()));
    }

    static boolean isLinkedWithoutIndex(XtextResource resource, Supplier<BslCachedScopeProvider> provider)
    {
        try
        {
            if (resource.getErrors().stream().anyMatch(
                error -> error instanceof ExceptionDiagnostic failed && isLostIndex(failed.getException())))
            {
                return true;
            }
            BslCachedScopeProvider scopes = provider.get();
            return scopes != null && !resource.getContents().isEmpty()
                && resource.getContents().get(0) instanceof Module module && hasScopeWithoutIndex(scopes, module);
        }
        catch (RuntimeException | LinkageError e)
        {
            Log.warning("The scopes of an open BSL module cannot be checked: " + e); //$NON-NLS-1$
            return false;
        }
    }

    private static boolean hasScopeWithoutIndex(BslCachedScopeProvider scopes, Module module)
    {
        Set<Environments> environments = new HashSet<>();
        environments.add(module.environments());
        for (Method method : module.allMethods())
        {
            environments.add(method.environments());
        }
        return environments.stream().anyMatch(
            env -> hasNoIndex(scopes.getScope(module, env, BslCachedScopeType.DELEGATE_LAZY_SCOPE_PROPERTY))
                || hasNoIndex(scopes.getScope(module, env, BslCachedScopeType.DELEGATE_LAZY_SCOPE_METHOD)));
    }

    private static boolean hasScopeWithoutIndex(BslCachedScopeProvider scopes, IProject project)
    {
        return hasNoIndex(scopes.getPropertyScope(project)) || hasNoIndex(scopes.getTypeItemScope(project));
    }

    private static boolean hasNoIndex(IScope scope)
    {
        if (scope == null)
        {
            return false;
        }
        try
        {
            scope.getElements(ABSENT_NAME).iterator().hasNext();
            return false;
        }
        catch (RuntimeException e)
        {
            return isLostIndex(e);
        }
    }

    /** The same signature {@link BslModuleModels} repairs on; any other failure is not a lost index. */
    private static boolean isLostIndex(Throwable failure)
    {
        return PlatformFailures.isContextRestartArtifact(failure) || PlatformFailures.isStacklessNpe(failure);
    }

    private static void drop(BslCachedScopeProvider scopes, IProject project)
    {
        scopes.clearPropertyScopes(project);
        scopes.clearTypeItemsScopes(project);
    }
}
