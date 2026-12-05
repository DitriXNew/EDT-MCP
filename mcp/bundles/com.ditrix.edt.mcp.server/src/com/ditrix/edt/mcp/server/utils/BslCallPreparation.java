/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.util.CancelIndicator;

import com._1c.g5.v8.dt.bm.xtext.BmAwareResourceSetProvider;
import com._1c.g5.v8.dt.bsl.model.DynamicFeatureAccess;
import com._1c.g5.v8.dt.bsl.model.Invocation;
import com._1c.g5.v8.dt.bsl.model.Module;
import com._1c.g5.v8.dt.bsl.resource.BslResource;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.HostKind;
import com.ditrix.edt.mcp.server.utils.BslCallTargetResolver.ResolvedCall;
import com.ditrix.edt.mcp.server.utils.BslCallTargetResolver.SemanticTargets;

/**
 * Request-local preparation of dynamic calls missing native semantic targets. Host read slices
 * collect snapshots; the calling worker prepares isolated resources in separate BM read boundaries.
 * Only immutable identities survive those boundaries. Shared/editor resources are never prepared.
 */
public final class BslCallPreparation
{
    record Snapshot(URI uri, String hash) { }
    record Site(int offset, int length, String name) { }

    private final BslCallTargetResolver resolver;
    private final Set<Snapshot> pending = new LinkedHashSet<>();
    private final Set<Snapshot> attempted = new HashSet<>();
    private final Map<Snapshot, Map<Site, SemanticTargets>> prepared = new HashMap<>();

    public BslCallPreparation(BslCallTargetResolver resolver)
    {
        this.resolver = resolver;
    }

    /** Inside the ordinary host/BM slice, after the text prefilter. */
    public void collect(Module module, Set<String> foldedNames, BooleanSupplier expired)
    {
        Snapshot snapshot = snapshot(module);
        if (snapshot == null || attempted.contains(snapshot) || pending.contains(snapshot))
        {
            return;
        }
        for (var contents = module.eAllContents(); contents.hasNext() && !stopped(expired);)
        {
            if (contents.next() instanceof Invocation invocation
                && invocation.getMethodAccess() instanceof DynamicFeatureAccess access
                && access.getName() != null && foldedNames.contains(access.getName().toLowerCase(Locale.ROOT))
                && !resolver.resolve(invocation, expired).hasSemanticTarget())
            {
                pending.add(snapshot);
                return;
            }
        }
    }

    /** Outside all host slices: never queue a linking job or wait for one under the UI/BM lock. */
    public void preparePending(IProject project, BooleanSupplier expired)
    {
        Thread worker = Thread.currentThread();
        BooleanSupplier canceled = () -> expired.getAsBoolean() || worker.isInterrupted();
        var read = ProjectRestartEvidence.propagateReadScope(work ->
            ReadToolExecution.readModel(project, "Prepare BSL caller types", //$NON-NLS-1$
                () -> { work.run(); return null; }));
        runPending(canceled, BslCallPreparation::isUiThread, snapshot -> {
            var result = new AtomicReference<Map<Site, SemanticTargets>>(Map.of());
            read.accept(() -> result.set(prepareModule(project, snapshot, canceled)));
            return result.get();
        });
    }

    void runPending(BooleanSupplier expired, BooleanSupplier uiThread,
        Function<Snapshot, Map<Site, SemanticTargets>> prepare)
    {
        if (pending.isEmpty() || stopped(expired) || uiThread.getAsBoolean())
        {
            return;
        }
        for (Snapshot snapshot : List.copyOf(pending))
        {
            if (stopped(expired))
            {
                return;
            }
            pending.remove(snapshot);
            attempted.add(snapshot);
            // Actual cancellation/restarts propagate; unsupported preparation stays unresolved.
            try
            {
                Map<Site, SemanticTargets> result = prepare.apply(snapshot);
                if (!stopped(expired))
                {
                    prepared.put(snapshot, Map.copyOf(result));
                }
            }
            catch (RuntimeException failure)
            {
                if (Thread.currentThread().isInterrupted() || (failure instanceof OperationCanceledException
                    && !expired.getAsBoolean()) || PlatformFailures.restartReason(failure, null) != null)
                {
                    throw failure;
                }
                Activator.logWarning("BSL caller preparation unavailable: " + failure); //$NON-NLS-1$
            }
            catch (LinkageError failure)
            {
                Activator.logWarning("BSL caller preparation unsupported: " + failure); //$NON-NLS-1$
            }
        }
    }

    /** Called once per candidate scan, so hashing remains linear in module size, not call count. */
    public PreparedCalls preparedCalls(Module module)
    {
        return new PreparedCalls(prepared.getOrDefault(snapshot(module), Map.of()));
    }

    /** Slice-local lookup view. It retains detached evidence, never the module passed above. */
    public final class PreparedCalls
    {
        private final Map<Site, SemanticTargets> calls;

        private PreparedCalls(Map<Site, SemanticTargets> calls)
        {
            this.calls = calls;
        }

        public ResolvedCall resolve(Invocation invocation, BooleanSupplier expired)
        {
            ResolvedCall fast = resolver.resolve(invocation, expired);
            if (fast.hasSemanticTarget() || stopped(expired))
            {
                return fast;
            }
            Site site = site(invocation);
            SemanticTargets targets = site == null ? null : calls.get(site);
            return targets == null ? fast : fast.withSemantics(targets);
        }
    }

    private Map<Site, SemanticTargets> prepareModule(IProject project, Snapshot snapshot, BooleanSupplier expired)
    {
        // Check again after BM admission, including when the task executes on a different thread.
        if (stopped(expired) || isUiThread())
        {
            return Map.of();
        }
        var services = IResourceServiceProvider.Registry.INSTANCE.getResourceServiceProvider(snapshot.uri());
        var provider = services == null ? null : services.get(BmAwareResourceSetProvider.class);
        if (provider == null)
        {
            return Map.of();
        }
        return prepareResource(snapshot, provider.get(project), expired);
    }

    Map<Site, SemanticTargets> prepareResource(Snapshot snapshot, ResourceSet resources, BooleanSupplier expired)
    {
        CancelIndicator cancel = () -> expired.getAsBoolean() || Thread.currentThread().isInterrupted();
        try
        {
            if (stopped(expired))
            {
                return Map.of();
            }
            Resource created = resources.createResource(snapshot.uri());
            if (!(created instanceof BslResource resource))
            {
                return Map.of();
            }
            configure(resource, cancel);
            resource.load(resources.getLoadOptions());
            if (stopped(expired) || resource.getContents().isEmpty()
                || !(resource.getContents().get(0) instanceof Module module)
                || !snapshot.equals(snapshot(module)) || BslMethodRecovery.isParseUnverified(resource))
            {
                return Map.of();
            }
            resource.resolveLazyCrossReferences(cancel);
            Map<Site, SemanticTargets> result = new HashMap<>();
            // Cache all dynamic sites in this prepared snapshot for later BFS frontiers. The
            // resource is prepared once, regardless of how many target names/levels visit it.
            for (var contents = module.eAllContents(); contents.hasNext() && !stopped(expired);)
            {
                if (contents.next() instanceof Invocation invocation
                    && invocation.getMethodAccess() instanceof DynamicFeatureAccess && site(invocation) != null)
                {
                    result.put(site(invocation), resolver.resolve(invocation, cancel::isCanceled).semanticTargets());
                }
            }
            return result;
        }
        catch (IOException failure)
        {
            Activator.logWarning("Failed to load BSL caller snapshot: " + failure); //$NON-NLS-1$
            return Map.of();
        }
        finally
        {
            for (Resource resource : List.copyOf(resources.getResources()))
            {
                if (resource instanceof BslResource bsl)
                {
                    bsl.resetGlobalResourceOperationCancelIndicator();
                    bsl.unload();
                }
            }
            resources.getResources().clear();
        }
    }

    static void configure(BslResource resource, CancelIndicator cancel)
    {
        resource.setGlobalResourceOperationCancelIndicator(cancel);
        resource.setDeepAnalysis(true);
    }

    private static Snapshot snapshot(Module module)
    {
        var node = NodeModelUtils.getNode(module);
        return node == null || module.eResource() == null ? null
            : new Snapshot(module.eResource().getURI(), ContentHash.of(node.getRootNode().getText()));
    }

    static Site site(Invocation invocation)
    {
        var node = NodeModelUtils.getNode(invocation);
        var access = invocation.getMethodAccess();
        return node == null || invocation.eResource() == null || access == null || access.getName() == null
            ? null : new Site(node.getOffset(), node.getLength(), access.getName());
    }

    private static boolean stopped(BooleanSupplier expired)
    {
        if (Thread.currentThread().isInterrupted())
        {
            throw new OperationCanceledException();
        }
        return expired.getAsBoolean();
    }

    private static boolean isUiThread()
    {
        return HostKind.current() != HostKind.HEADLESS && org.eclipse.swt.widgets.Display.getCurrent() != null;
    }
}
