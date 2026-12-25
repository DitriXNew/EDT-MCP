/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.BslLoadDiagnostics.moduleLoadStatus;
import static com.ditrix.edt.mcp.server.utils.BslLoadDiagnostics.uriExists;
import static com.ditrix.edt.mcp.server.utils.BslModuleFiles.resolveModuleFile;
import static com.ditrix.edt.mcp.server.utils.BslModuleUtils.BSL_LOOKUP_URI;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.xtext.resource.IResourceServiceProvider;

import com._1c.g5.v8.dt.bm.xtext.BmAwareResourceSetProvider;
import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.host.Log;

public final class BslModuleModels
{
    private BslModuleModels()
    {
    }

    /**
     * Loads the BSL Module EMF model of the file {@link BslModuleFiles#resolveModuleFile} finds for
     * {@code modulePath}, so "where is the module" has one answer for both.
     *
     * @param project the EDT project
     * @param modulePath path from the source folder, e.g. "CommonModules/MyModule/Module.bsl",
     *                   or an absolute filesystem path of a workspace file
     * @return loaded Module or null if not found
     */
    public static Module loadModule(IProject project, String modulePath)
    {
        return loadModule(project, modulePath, false, true);
    }

    /**
     * Same as {@link #loadModule(IProject, String)} except that the transient EDT context-restart
     * failure ({@link PlatformFailures#restartReason(Throwable, String)}) is rethrown instead of being
     * logged and turned into {@code null}. For tools that run under
     * {@code ReadToolExecution.dispatchReadTool}: the rethrown failure reaches the dispatcher,
     * which retries the read once. Every other failure behaves exactly as in
     * {@link #loadModule(IProject, String)} (logged, {@code null}). Tools without that dispatcher
     * must keep using {@link #loadModule(IProject, String)}, whose null-on-failure contract they
     * rely on.
     *
     * @param project the EDT project
     * @param modulePath path from the source folder or an absolute filesystem path
     * @return loaded Module or null if not found
     * @throws RuntimeException the context-restart failure, unchanged
     */
    public static Module loadModuleOrThrowOnRestart(IProject project, String modulePath)
    {
        return loadModule(project, modulePath, true, true);
    }

    /**
     * As {@link #loadModule(IFile)}, but a context-restart failure is rethrown, as in
     * {@link #loadModuleOrThrowOnRestart(IProject, String)}.
     *
     * @param file the module file
     * @return loaded Module or null if not found
     * @throws RuntimeException the context-restart failure, unchanged
     */
    public static Module loadModuleOrThrowOnRestart(IFile file)
    {
        return loadModule(file, true, true);
    }

    /** Bulk indexing does not emit an INFO entry for each module. */
    public static Module loadModuleForIndex(IProject project, String modulePath)
    {
        return loadModule(project, modulePath, false, false);
    }

    /** As above, for a bulk scan which already resolved the exact workspace file. */
    public static Module loadModuleForIndex(IFile file)
    {
        return loadModule(file, false, false);
    }

    private static Module loadModule(IProject project, String modulePath, boolean rethrowRestart, boolean logLoad)
    {
        IFile file = resolveModuleFile(project, modulePath);
        if (file == null)
        {
            Log.warning("BSL module not found in the workspace: " + modulePath); //$NON-NLS-1$
            return null;
        }
        return loadModule(file, rethrowRestart, logLoad);
    }

    /**
     * Loads the BSL Module EMF model of a workspace file via BmAwareResourceSetProvider.
     * Tries ServiceTracker first, falls back to IResourceServiceProvider (Guice injector).
     *
     * @param file the module file
     * @return loaded Module or null if not found
     */
    public static Module loadModule(IFile file)
    {
        return loadModule(file, false, true);
    }

    private static Module loadModule(IFile file, boolean rethrowRestart, boolean logLoad)
    {
        IProject project = file.getProject();
        // Try to obtain BmAwareResourceSetProvider
        BmAwareResourceSetProvider resourceSetProvider = EdtAccess.projects().getResourceSetProvider();

        // Fallback: obtain via IResourceServiceProvider (Guice injector) —
        // BmAwareResourceSetProvider may not be registered as OSGi service
        if (resourceSetProvider == null)
        {
            if (logLoad) { Log.info("BmAwareResourceSetProvider not found via ServiceTracker, trying IResourceServiceProvider"); } //$NON-NLS-1$
            try
            {
                IResourceServiceProvider rsp =
                    IResourceServiceProvider.Registry.INSTANCE.getResourceServiceProvider(BSL_LOOKUP_URI);
                if (rsp != null)
                {
                    resourceSetProvider = rsp.get(BmAwareResourceSetProvider.class);
                }
            }
            catch (Exception e)
            {
                Log.error("Failed to get BmAwareResourceSetProvider via IResourceServiceProvider", e); //$NON-NLS-1$
            }
        }

        if (resourceSetProvider == null)
        {
            Log.warning("BmAwareResourceSetProvider not available (neither ServiceTracker nor IResourceServiceProvider)"); //$NON-NLS-1$
            return null;
        }

        BmAwareResourceSetProvider resourceSets = resourceSetProvider;
        URI uri = moduleUri(file);
        if (logLoad) { Log.info("Loading BSL module: " + uri.toString()); } //$NON-NLS-1$
        return readModule(() -> resourceSet(resourceSets, project), uri, rethrowRestart, project.getName(),
            ProjectRestartEvidence::forProject, () -> BslScopeCaches.dropProjectScopes(project));
    }

    private static ResourceSet resourceSet(BmAwareResourceSetProvider provider, IProject project)
    {
        ResourceSet resourceSet = provider.get(project);
        if (resourceSet == null)
        {
            Log.warning("ResourceSet is null for project: " + project.getName()); //$NON-NLS-1$
            return null;
        }
        SavedModuleSource.readSavedText(resourceSet);
        return resourceSet;
    }

    /**
     * Reads a module and repairs the one failure that waiting does not cure: EDT caches a project's scopes for all
     * its modules, and scopes cached from a finished index build have no index left, so every load fails until EDT
     * drops them. The scopes are dropped here and the module is read once more in a new resource set.
     *
     * @param resourceSets gives a new resource set, or {@code null} when there is none
     * @param dropScopes drops EDT's cached project scopes and tells whether it could
     * @return the module or null
     */
    static Module readModule(Supplier<ResourceSet> resourceSets, URI uri, boolean rethrowRestart,
        String scopeProject, UnaryOperator<String> evidence, BooleanSupplier dropScopes)
    {
        ResourceSet resourceSet = resourceSets.get();
        if (resourceSet == null)
        {
            return null;
        }
        try
        {
            return moduleIn(resourceSet, uri);
        }
        catch (RuntimeException e)
        {
            // HotSpot drops the stack of an NPE that keeps repeating; a needless drop costs one more load.
            boolean brokenScopes = PlatformFailures.isContextRestartArtifact(e) || PlatformFailures.isStacklessNpe(e);
            if (!brokenScopes || !dropScopes.getAsBoolean())
            {
                return failedRead(resourceSet, uri, rethrowRestart, scopeProject, evidence, e);
            }
        }
        Log.info("EDT's cached BSL scopes had no index; dropped them and reading again: " + uri); //$NON-NLS-1$
        ResourceSet fresh = resourceSets.get();
        return fresh == null ? null : readModule(fresh, uri, rethrowRestart, scopeProject, evidence);
    }

    /**
     * Reads the module resource {@code uri} from {@code resourceSet}. A failure of
     * {@code getResource} is logged and answered with {@code null}, except the context-restart
     * artifact when {@code rethrowRestart} is set: that one escapes unchanged so a retrying caller
     * can see it.
     *
     * @param resourceSet the resource set to load from
     * @param uri the module URI
     * @param rethrowRestart whether a context-restart failure is rethrown instead of swallowed
     * @return the module or null
     */
    static Module readModule(ResourceSet resourceSet, URI uri, boolean rethrowRestart)
    {
        return readModule(resourceSet, uri, rethrowRestart, null, name -> null);
    }

    /**
     * Scoped load seam. Inside a dispatcher the classifier checks only its captured requested/base
     * names on this host thread, including retained evidence on the single retry. The file's owner
     * cannot widen that scope. Without a dispatcher it checks only the file's owning project:
     * resolving a base inside a UI/BM catch could acquire EDT locks.
     */
    static Module readModule(ResourceSet resourceSet, URI uri, boolean rethrowRestart,
        String scopeProject, UnaryOperator<String> evidence)
    {
        try
        {
            return moduleIn(resourceSet, uri);
        }
        catch (RuntimeException e)
        {
            return failedRead(resourceSet, uri, rethrowRestart, scopeProject, evidence, e);
        }
    }

    private static Module moduleIn(ResourceSet resourceSet, URI uri)
    {
        Resource resource = resourceSet.getResource(uri, true);
        if (resource == null)
        {
            Log.warning("Resource is null for URI: " + uri); //$NON-NLS-1$
            return null;
        }
        if (resource.getContents().isEmpty())
        {
            Log.warning("Resource contents empty for URI: " + uri); //$NON-NLS-1$
            return null;
        }
        EObject root = resource.getContents().get(0);
        if (root instanceof Module module)
        {
            return module;
        }
        Log.warning("Resource root is " + root.getClass().getName() + ", not Module for: " + uri); //$NON-NLS-1$ //$NON-NLS-2$
        return null;
    }

    private static Module failedRead(ResourceSet resourceSet, URI uri, boolean rethrowRestart, String scopeProject,
        UnaryOperator<String> evidence, RuntimeException failure)
    {
        if (rethrowRestart && PlatformFailures.restartReason(failure, scopeProject,
            name -> ProjectRestartEvidence.inReadScope(name, evidence)) != null)
        {
            throw failure;
        }
        Log.log(moduleLoadStatus(uriExists(resourceSet, uri), uri, failure));
        return null;
    }

    /**
     * The URI of a module file, built from the file's own full path (encoded, so Cyrillic paths
     * load), whichever top-level folder it lives in.
     *
     * @param file the module file
     * @return its platform resource URI
     */
    static URI moduleUri(IFile file)
    {
        return URI.createPlatformResourceURI(file.getFullPath().toString(), true);
    }
}
