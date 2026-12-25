/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.function.Consumer;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.common.util.URI;
import org.eclipse.xtext.resource.IReferenceDescription;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.ui.editor.findrefs.IReferenceFinder;
import org.eclipse.xtext.util.IAcceptor;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.CascadeEnvironment;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.SearchDependenciesResult;

/**
 * Runs the Xtext BSL reference finder over the target project and every open EDT project that depends
 * on it. The SEARCH dependency set includes both configuration extensions and linked external-object
 * projects because either can contain BSL references to the base configuration. This is deliberately
 * broader than the extension-only REFACTORING cascade/adopted-target set: external-object projects
 * reference base objects but do not adopt configuration objects.
 * <p>
 * Source URIs come from the Xtext index itself, so the scope stays aligned with every resource kind the
 * finder knows instead of guessing from a workspace file walk.
 * <p>
 * Extension sources cover two distinct cases. Searching them for the base EObject URI remains a
 * precaution: an adopted object has its own URI, so no direct cross-project BSL reference to that base
 * URI was observed in the fixture. The caller also adds adopted-copy URIs as targets, however, and the
 * fixture deliberately proves that an extension BSL usage of such a copy is found in this source scope.
 * <p>
 * The adopted-target extension set is derived from the SAME dependency snapshot as the source scope.
 * It is therefore a subset of the projects whose indexed resources are searched by construction: an
 * adopted target URI can never be paired with a scope that excludes its owning extension.
 * <p>
 * The scope optimization fails CLOSED: unless dependency discovery completes, every scoped project is
 * ready, and every indexed URI can be classified as either a workspace resource or a known
 * non-workspace resource, this helper calls {@link IReferenceFinder#findAllReferences} exactly as the
 * previous implementation did. A cancellation through the caller's monitor is the one exception: it is not
 * an undeterminable scope, so it propagates as {@link org.eclipse.core.runtime.OperationCanceledException}
 * from enumeration and from the finder alike. Membership and readiness are captured before index enumeration and
 * re-captured afterward; an observable change discards the scoped result. This is change DETECTION,
 * not an atomic snapshot.
 * <p>
 * The scoped URI set itself is enumerated twice in immediate succession through the same index path.
 * A difference detects resource movement between the passes, including an open-close-open project
 * transition that removed or restored indexed resources while the endpoint project snapshots agree.
 * This still does NOT make enumeration and the subsequent search atomic: a change entirely after the
 * second pass, or one that reverses within either single pass (or otherwise leaves both collected sets
 * identical), remains undetected. The Xtext index API available here exposes no generation/version
 * signal with which to establish anything stronger.
 * <p>
 * A successful fallback is therefore complete on the SOURCE side. A changed shared snapshot can still
 * make caller-supplied adopted TARGETS incomplete, which the returned stability signal preserves for
 * strict callers. This is load-bearing for {@code delete_metadata}: silently searching a partial source
 * or target set could turn a real reference into "no references" and leave it dangling. A slow complete
 * result is strictly preferable to a fast partial result, so the fallback must not be removed or
 * replaced with a partial scoped call.
 */
@SuppressWarnings("restriction")
public final class BslReferenceSearch
{
    private static final String UNKNOWN = "<unknown>"; //$NON-NLS-1$

    /** The two index operations used by the scope policy. */
    interface Finder
    {
        void findReferences(Iterable<URI> targets, Iterable<URI> sources,
            IAcceptor<IReferenceDescription> acceptor, IProgressMonitor monitor);

        void findAllReferences(Iterable<URI> targets, IAcceptor<IReferenceDescription> acceptor,
            IProgressMonitor monitor);
    }

    /** Keep Xtext's local-resource access argument null on both paths, as in the original EDT search. */
    private record XtextFinder(IReferenceFinder delegate) implements Finder
    {
        @Override
        public void findReferences(Iterable<URI> targets, Iterable<URI> sources,
            IAcceptor<IReferenceDescription> acceptor, IProgressMonitor monitor)
        {
            delegate.findReferences(targets, sources, null, acceptor, monitor);
        }

        @Override
        public void findAllReferences(Iterable<URI> targets, IAcceptor<IReferenceDescription> acceptor,
            IProgressMonitor monitor)
        {
            delegate.findAllReferences(targets, null, acceptor, monitor);
        }
    }

    private final IResourceServiceProvider provider;
    private final Finder finder;
    private final Consumer<Runnable> workspaceRead;

    BslReferenceSearch(IResourceServiceProvider provider, Finder finder)
    {
        this(provider, finder, Runnable::run);
    }

    private BslReferenceSearch(IResourceServiceProvider provider, Finder finder, Consumer<Runnable> workspaceRead)
    {
        this.provider = provider;
        this.finder = finder;
        this.workspaceRead = workspaceRead;
    }

    /**
     * This search for a caller that holds no model read. EDT's walk over the whole workspace index opens a model
     * read of its own and leaves it open when the walk is stopped, so the fallback runs inside {@code read}.
     */
    BslReferenceSearch withWorkspaceRead(Consumer<Runnable> read)
    {
        return new BslReferenceSearch(provider, finder, read);
    }

    /** Bind the finder and index to the same BSL injector. A missing finder means an incomplete scan. */
    static BslReferenceSearch from(IResourceServiceProvider provider)
    {
        IReferenceFinder delegate = provider == null ? null : provider.get(IReferenceFinder.class);
        return delegate == null ? null : new BslReferenceSearch(provider, new XtextFinder(delegate));
    }

    IResourceServiceProvider provider()
    {
        return provider;
    }

    /**
     * Finds references using a project-complete source scope when it can be proven, or the complete
     * workspace index otherwise. Both paths are logged at INFO so a slow fallback is diagnosable.
     *
     * @param resourceServiceProvider the BSL resource service provider
     * @param finder the BSL reference finder obtained from the same provider
     * @param baseProject the project that owns the target, or {@code null} when it is unknown
     * @param targetURIs URIs of the target object and its produced types
     * @param acceptor reference-description consumer
     * @param monitor progress monitor for the Xtext scan
     */
    public static void findReferences(IResourceServiceProvider resourceServiceProvider,
        IReferenceFinder finder, IProject baseProject, Iterable<URI> targetURIs,
        IAcceptor<IReferenceDescription> acceptor, IProgressMonitor monitor)
    {
        SearchDependenciesResult before =
            ProjectStateChecker.determineSearchDependencies(baseProject);
        findReferences(resourceServiceProvider, finder, baseProject, targetURIs, acceptor, monitor, before);
    }

    /**
     * Uses the caller's dependency snapshot so adopted TARGET extensions are a subset of the SOURCE
     * projects enumerated here by construction. The returned stability flag lets a caller reject
     * target augmentation derived from a snapshot that changed during enumeration; either source path
     * itself remains complete because instability forces the workspace-wide fallback.
     *
     * @return whether the supplied dependency snapshot still matched after source enumeration
     */
    public static boolean findReferences(IResourceServiceProvider resourceServiceProvider,
        IReferenceFinder finder, IProject baseProject, Iterable<URI> targetURIs,
        IAcceptor<IReferenceDescription> acceptor, IProgressMonitor monitor,
        SearchDependenciesResult before)
    {
        return new BslReferenceSearch(resourceServiceProvider, new XtextFinder(finder))
            .findReferences(baseProject, targetURIs, acceptor, monitor, before);
    }

    /** Searches only {@code modules}: a head start, never proof that no other module refers to the targets. */
    void findReferencesIn(Collection<URI> modules, Iterable<URI> targetURIs,
        IAcceptor<IReferenceDescription> acceptor, IProgressMonitor monitor)
    {
        finder.findReferences(targetURIs, modules, acceptor, monitor);
    }

    boolean findReferences(IProject baseProject, Iterable<URI> targetURIs,
        IAcceptor<IReferenceDescription> acceptor, IProgressMonitor monitor, SearchDependenciesResult before)
    {
        return findReferences(baseProject, targetURIs, acceptor, monitor, before, CascadeEnvironment.DEFAULT);
    }

    /**
     * Package-visible environment seam for headless membership/readiness change tests.
     */
    void findReferences(IProject baseProject, Iterable<URI> targetURIs,
        IAcceptor<IReferenceDescription> acceptor, IProgressMonitor monitor,
        CascadeEnvironment environment)
    {
        SearchDependenciesResult before =
            ProjectStateChecker.determineSearchDependencies(baseProject, environment);
        findReferences(baseProject, targetURIs, acceptor, monitor, before, environment);
    }

    /** Package-visible seam proving that a caller-supplied target snapshot is not sampled again. */
    boolean findReferences(IProject baseProject, Iterable<URI> targetURIs,
        IAcceptor<IReferenceDescription> acceptor, IProgressMonitor monitor,
        SearchDependenciesResult before, CascadeEnvironment environment)
    {
        BslReferenceScope scope = BslReferenceScope.resolve(provider, baseProject, before, monitor);
        SearchDependenciesResult afterEnumeration =
            ProjectStateChecker.determineSearchDependencies(baseProject, environment);
        boolean stable = before != null && before.hasSameSnapshot(afterEnumeration);
        if (before != null && before.isDetermined() && !stable)
        {
            // Even if source enumeration already selected a fallback, the caller's adopted targets
            // came from the older snapshot and must not be reported as proven complete.
            scope = BslReferenceScope.failure(
                "search dependency membership, extension kind, or readiness changed during enumeration"); //$NON-NLS-1$
        }

        String projectName = safeProjectName(baseProject);
        if (scope.isScoped())
        {
            Log.info("BSL reference scan: using scoped Xtext index search for project '" //$NON-NLS-1$
                + projectName + "' (" + scope.projectCount() + " project(s), " //$NON-NLS-1$ //$NON-NLS-2$
                + scope.sourceResourceURIs().size() + " indexed resource(s))."); //$NON-NLS-1$
            finder.findReferences(targetURIs, new ArrayList<>(scope.sourceResourceURIs()), acceptor, monitor);
            return stable && stillStableAfterSearch(baseProject, before, environment);
        }

        Log.info("BSL reference scan: scoped source enumeration unavailable for project '" //$NON-NLS-1$
            + projectName + "' (" + scope.failureReason() //$NON-NLS-1$
            + "); using complete workspace Xtext index fallback."); //$NON-NLS-1$
        workspaceRead.accept(() -> finder.findAllReferences(targetURIs, acceptor, monitor));
        return stable && stillStableAfterSearch(baseProject, before, environment);
    }

    /**
     * Re-proves the snapshot once the finder has RUN. The scoped URI list is frozen before the search
     * starts, so a project or indexed module joining while the finder works is absent from it; the
     * fallback enumerates for itself but still searches the adopted TARGET set captured earlier. In
     * both cases a change spanning the search means completeness was not proven, so the caller must
     * treat the scan as incomplete rather than as "found nothing".
     */
    private static boolean stillStableAfterSearch(IProject baseProject,
        SearchDependenciesResult before, CascadeEnvironment environment)
    {
        return before != null && before.hasSameSnapshot(
            ProjectStateChecker.determineSearchDependencies(baseProject, environment));
    }

    private static String safeProjectName(IProject project)
    {
        if (project == null)
        {
            return UNKNOWN;
        }
        try
        {
            String name = project.getName();
            return name != null ? name : UNKNOWN;
        }
        catch (RuntimeException e)
        {
            // Logging must not prevent the complete fallback after scope resolution failed.
            return UNKNOWN;
        }
    }
}
