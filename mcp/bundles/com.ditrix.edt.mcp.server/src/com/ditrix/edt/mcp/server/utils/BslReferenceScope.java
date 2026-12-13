/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.LinkedHashSet;
import java.util.Set;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Path;
import org.eclipse.emf.common.util.URI;
import org.eclipse.xtext.resource.IResourceDescription;
import org.eclipse.xtext.resource.IResourceDescriptions;
import org.eclipse.xtext.resource.IResourceServiceProvider;

import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.SearchDependenciesResult;

/** A complete set of indexed sources, or the reason a workspace-wide search is necessary. */
record BslReferenceScope(Set<URI> sourceResourceURIs, int projectCount, String failureReason)
{
    static BslReferenceScope failure(String reason)
    {
        return new BslReferenceScope(null, 0, reason);
    }

    boolean isScoped()
    {
        return sourceResourceURIs != null;
    }

    /**
     * Enumerates the scoped source set. The caller's monitor is polled before every index entry: a
     * bounded search (find_references' time budget) must be able to end here too, since two passes over
     * a large workspace index come before the finder walk. A cancellation is not a scope failure and is
     * never turned into the workspace-wide fallback - it propagates, so the caller can tell its own stop
     * from a foreign one (which it reports as an incomplete scan, failing closed).
     */
    static BslReferenceScope resolve(IResourceServiceProvider resourceServiceProvider,
        IProject baseProject, SearchDependenciesResult before, IProgressMonitor monitor)
    {
        if (resourceServiceProvider == null)
        {
            return failure("resource service provider is unavailable"); //$NON-NLS-1$
        }
        if (baseProject == null)
        {
            return failure("target project is unknown"); //$NON-NLS-1$
        }

        try
        {
            if (before == null || !before.isDetermined())
            {
                return failure("search dependencies could not be determined"); //$NON-NLS-1$
            }
            if (!before.isAllReady())
            {
                return failure("a search-scope project is not ready"); //$NON-NLS-1$
            }
            Set<String> projectNames = new LinkedHashSet<>(before.getProjectNames());

            // IReferenceFinder is implemented by Xtext's DelegatingReferenceFinder, whose indexData
            // field is injected as an unqualified IResourceDescriptions from this same provider's
            // injector. Resolve that public interface directly instead of depending on the concrete
            // findrefs type, whose package is restricted to Xtext friend bundles.
            IResourceDescriptions indexData = resourceServiceProvider.get(IResourceDescriptions.class);
            return stableSources(indexData, projectNames, monitor);
        }
        catch (OperationCanceledException e)
        {
            // A cancellation, not an undeterminable scope: widening to the whole workspace would turn
            // a stop into the slowest possible search, and would hide a foreign cancellation.
            throw e;
        }
        catch (RuntimeException e)
        {
            // Do not return the URIs accumulated before an iterator/provider failure: that would turn
            // an undeterminable scope into a partial search. The caller deliberately widens to all.
            return failure("scope enumeration failed: " + e.getClass().getSimpleName()); //$NON-NLS-1$
        }
    }

    private static BslReferenceScope stableSources(IResourceDescriptions indexData,
        Set<String> projectNames, IProgressMonitor monitor)
    {
        if (indexData == null)
        {
            return failure("Xtext index is unavailable"); //$NON-NLS-1$
        }

        BslReferenceScope first = enumerate(indexData, projectNames, monitor);
        if (!first.isScoped())
        {
            return first;
        }
        BslReferenceScope second = enumerate(indexData, projectNames, monitor);
        if (!second.isScoped())
        {
            return second;
        }
        if (!first.sourceResourceURIs.equals(second.sourceResourceURIs))
        {
            return failure(
                "Xtext index scoped resource set changed between consecutive enumerations"); //$NON-NLS-1$
        }

        // A READY BSL project can legitimately have no modules. Dependency snapshots have
        // already proved that every scoped project is settled, so an empty source set is complete;
        // project readiness, not an invented per-project resource-count rule, guards this case.
        return second;
    }

    private static BslReferenceScope enumerate(IResourceDescriptions indexData, Set<String> projectNames,
        IProgressMonitor monitor)
    {
        Iterable<IResourceDescription> descriptions = indexData.getAllResourceDescriptions();
        if (descriptions == null)
        {
            return failure("Xtext index enumeration is unavailable"); //$NON-NLS-1$
        }

        Set<URI> sources = new LinkedHashSet<>();
        for (IResourceDescription description : descriptions)
        {
            if (monitor != null && monitor.isCanceled())
            {
                throw new OperationCanceledException();
            }
            String reason = include(description, projectNames, sources);
            if (reason != null)
            {
                return failure(reason);
            }
        }
        return new BslReferenceScope(sources, projectNames.size(), null);
    }

    /** Returns a reason to reject the entire pass when a resource cannot be classified. */
    private static String include(IResourceDescription description, Set<String> projectNames, Set<URI> sources)
    {
        if (description == null || description.getURI() == null)
        {
            return "Xtext index returned an invalid resource description"; //$NON-NLS-1$
        }
        URI resourceURI = description.getURI();
        if (isKnownNonWorkspaceResource(resourceURI))
        {
            return null;
        }
        if (!resourceURI.isPlatformResource())
        {
            return "Xtext index contains an unclassifiable URI scheme: " + schemeForLog(resourceURI); //$NON-NLS-1$
        }
        if (projectNames.contains(platformResourceProjectName(resourceURI)))
        {
            sources.add(resourceURI);
        }
        return null;
    }

    private static String platformResourceProjectName(URI uri)
    {
        String platformString = uri.toPlatformString(true);
        if (platformString == null)
        {
            throw new IllegalArgumentException("Platform resource URI has no workspace path"); //$NON-NLS-1$
        }
        IPath path = Path.fromPortableString(platformString);
        if (path.segmentCount() == 0 || path.segment(0).isEmpty())
        {
            throw new IllegalArgumentException("Platform resource URI has no project segment"); //$NON-NLS-1$
        }
        return path.segment(0);
    }

    private static boolean isKnownNonWorkspaceResource(URI uri)
    {
        // Observed non-workspace entries in EDT's BSL index are platform types under v8:/... and
        // resources contributed by installed plug-ins under platform:/plugin/.... Neither can be an
        // IWorkspace resource. Every other form is unknown and therefore forces the complete fallback.
        return uri.isPlatformPlugin() || "v8".equalsIgnoreCase(uri.scheme()); //$NON-NLS-1$
    }

    private static String schemeForLog(URI uri)
    {
        String scheme = uri.scheme();
        return scheme != null && !scheme.isEmpty()
            ? "'" + scheme + "'" //$NON-NLS-1$ //$NON-NLS-2$
            : "<none>"; //$NON-NLS-1$
    }
}
