/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.swt.widgets.Display;
import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.util.CancelIndicator;

import com._1c.g5.v8.dt.bm.xtext.BmAwareResourceSetProvider;
import com._1c.g5.v8.dt.bsl.model.BslContextDefMethod;
import com._1c.g5.v8.dt.bsl.model.BslPackage;
import com._1c.g5.v8.dt.bsl.model.DynamicFeatureAccess;
import com._1c.g5.v8.dt.bsl.model.FeatureEntry;
import com._1c.g5.v8.dt.bsl.model.Invocation;
import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.SimpleStatement;
import com._1c.g5.v8.dt.bsl.model.StaticFeatureAccess;
import com._1c.g5.v8.dt.bsl.model.Variable;
import com._1c.g5.v8.dt.bsl.model.typesytem.TypeSystemMode;
import com._1c.g5.v8.dt.bsl.resource.BslResource;
import com._1c.g5.v8.dt.bsl.resource.TypesComputer;
import com._1c.g5.v8.dt.mcore.Environmental;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com.ditrix.edt.mcp.server.HostKind;

/**
 * DIAG #1094b (do not merge). Request-owned, log-only preparation experiment.
 * Read slices export coordinates, never live AST objects. The matrix runs after the answer
 * has been calculated, on the calling worker, with a fresh resource set for EACH cell.
 */
public final class BslCallPreparationDiagnostics
{
    private static final String PREFIX = "DIAG #1094b "; //$NON-NLS-1$

    enum Mode { LOAD_ONLY, RESOLVE, DEEP_RESOLVE }

    record Site(URI invocationUri, int offset, String name, String snapshot) { }

    private final Map<URI, Site> sites = new LinkedHashMap<>();
    private final String requestId = Long.toHexString(System.nanoTime());

    /** Called only inside the ordinary candidate read boundary, after the existing resolver. */
    public void capture(Invocation invocation, BslCallTargetResolver.ResolvedCall resolved)
    {
        try
        {
            if (!(invocation.getMethodAccess() instanceof DynamicFeatureAccess access)
                || access.getName() == null || !access.getName().contains("1094") //$NON-NLS-1$
                || resolved.hasSemanticTarget() || invocation.eResource() == null)
            {
                return;
            }
            INode node = NodeModelUtils.getNode(invocation);
            if (node == null)
            {
                return;
            }
            URI uri = EcoreUtil.getURI(invocation);
            if (sites.containsKey(uri))
            {
                return;
            }
            sites.putIfAbsent(uri, new Site(uri, node.getOffset(), access.getName(),
                ContentHash.of(node.getRootNode().getText())));
        }
        catch (RuntimeException | LinkageError failure)
        {
            info(PREFIX + "capture-failed " + failure); //$NON-NLS-1$
        }
    }

    /** Never dispatch or wait on a UI job; readModel does not dispatch to the workbench. */
    public void run(IProject project, int depth, BooleanSupplier expired)
    {
        runMatrix(expired, BslCallPreparationDiagnostics::isUiThread,
            (site, mode) -> ReadToolExecution.readModel(project, PREFIX, () -> {
                probe(project, site, mode, depth, expired);
                return null;
            }), BslCallPreparationDiagnostics::info);
    }

    void runMatrix(BooleanSupplier expired, BooleanSupplier uiThread,
        BiConsumer<Site, Mode> probe, Consumer<String> log)
    {
        if (sites.isEmpty())
        {
            return;
        }
        try
        {
            if (uiThread.getAsBoolean())
            {
                log.accept(PREFIX + "request=" + requestId + " skipped=UI-thread"); //$NON-NLS-1$ //$NON-NLS-2$
                return;
            }
            for (Site site : sites.values())
            {
                for (Mode mode : Mode.values())
                {
                    if (expired.getAsBoolean() || Thread.currentThread().isInterrupted())
                    {
                        log.accept(PREFIX + "request=" + requestId //$NON-NLS-1$
                            + " skipped=budget-or-cancel"); //$NON-NLS-1$
                        return;
                    }
                    try
                    {
                        probe.accept(site, mode);
                    }
                    catch (RuntimeException | LinkageError failure)
                    {
                        log.accept(PREFIX + "request=" + requestId + " mode=" + mode //$NON-NLS-1$ //$NON-NLS-2$
                            + " call=" + site.invocationUri() + " failed=" + failure); //$NON-NLS-1$ //$NON-NLS-2$
                    }
                }
            }
        }
        catch (RuntimeException | LinkageError failure)
        {
            log.accept(PREFIX + "request=" + requestId + " failed=" + failure); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    private void probe(IProject project, Site site, Mode mode, int depth, BooleanSupplier expired)
    {
        if (expired.getAsBoolean() || Thread.currentThread().isInterrupted())
        {
            info(PREFIX + "request=" + requestId //$NON-NLS-1$
                + " skipped=budget-after-BM-admission"); //$NON-NLS-1$
            return;
        }
        // Check again inside the BM task: even a different task execution thread must not be UI.
        if (isUiThread())
        {
            info(PREFIX + "request=" + requestId + " skipped=UI-BM-thread"); //$NON-NLS-1$ //$NON-NLS-2$
            return;
        }
        URI uri = site.invocationUri().trimFragment();
        var services = IResourceServiceProvider.Registry.INSTANCE.getResourceServiceProvider(uri);
        var provider = services.get(BmAwareResourceSetProvider.class);
        var resources = provider.get(project);
        String key = PREFIX + "request=" + requestId + " depth=" + depth //$NON-NLS-1$ //$NON-NLS-2$
            + " mode=" + mode //$NON-NLS-1$
            + " call=" + site.invocationUri() + " offset=" + site.offset() //$NON-NLS-1$ //$NON-NLS-2$
            + " thread=" + Thread.currentThread().getName(); //$NON-NLS-1$
        CancelIndicator cancel = () -> expired.getAsBoolean() || Thread.currentThread().isInterrupted();
        try
        {
            // Choose deep before load/first linking. Never reuse a shallow linked resource.
            BslResource resource = (BslResource)resources.createResource(uri);
            configure(resource, mode, cancel);
            info(key + " phase=created " + flags(resource)); //$NON-NLS-1$
            long started = System.nanoTime();
            try
            {
                resource.load(resources.getLoadOptions());
            }
            finally
            {
                info(key + " phase=loaded loadMs=" + elapsed(started) //$NON-NLS-1$
                    + " " + flags(resource)); //$NON-NLS-1$
            }
            started = System.nanoTime();
            try
            {
                prepare(resource, mode, cancel);
            }
            finally
            {
                info(key + " phase=prepared prepareMs=" + elapsed(started) //$NON-NLS-1$
                    + " " + flags(resource)); //$NON-NLS-1$
            }
            if (cancel.isCanceled())
            {
                info(key + " skipped=cancel-after-prepare"); //$NON-NLS-1$
                return;
            }
            EObject object = resource.getEObject(site.invocationUri().fragment());
            if (!(object instanceof Invocation invocation)
                || !(invocation.getMethodAccess() instanceof DynamicFeatureAccess access))
            {
                info(key + " skipped=invocation-missing"); //$NON-NLS-1$
                return;
            }
            INode node = NodeModelUtils.getNode(invocation);
            if (node == null || node.getOffset() != site.offset() || !site.name().equals(access.getName())
                || !site.snapshot().equals(ContentHash.of(node.getRootNode().getText())))
            {
                info(key + " skipped=snapshot-changed"); //$NON-NLS-1$
                return;
            }
            info(key + " snapshot=" + site.snapshot() + " parseErrors=" //$NON-NLS-1$ //$NON-NLS-2$
                + resource.getParseResult().hasSyntaxErrors() + " expression=" + text(invocation)); //$NON-NLS-1$
            started = System.nanoTime();
            List<FeatureEntry> nativeEntries = new ArrayList<>();
            var resolver = new BslCallTargetResolver((dynamic, deadline) -> {
                try
                {
                    var entries = BslCallTargetResolver.resolveWithEdt(dynamic, deadline);
                    if (entries != null)
                    {
                        nativeEntries.addAll(entries);
                    }
                    return entries;
                }
                catch (RuntimeException | LinkageError failure)
                {
                    info(key + " native-failed=" + failure); //$NON-NLS-1$
                    throw failure;
                }
            });
            var resolved = resolver.resolve(invocation, cancel::isCanceled);
            info(key + " phase=lookup lookupMs=" + elapsed(started) //$NON-NLS-1$
                + " semanticTarget=" + resolved.hasSemanticTarget() //$NON-NLS-1$
                + " entriesSet=" + access.isSetFeatureEntries() + " " + flags(resource)); //$NON-NLS-1$ //$NON-NLS-2$
            dumpEntries(key + " entries=native", nativeEntries); //$NON-NLS-1$
            dumpEntries(key + " entries=cached", access.isSetFeatureEntries() //$NON-NLS-1$
                ? access.getFeatureEntries() : List.of());
            if (!cancel.isCanceled())
            {
                dumpTypes(key, invocation, access, services.get(TypesComputer.class), cancel);
            }
        }
        catch (java.io.IOException failure)
        {
            info(key + " failed=" + failure); //$NON-NLS-1$
        }
        finally
        {
            // All derived state belongs to this cell; no work survives the BM read boundary.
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

    static void configure(BslResource resource, Mode mode, CancelIndicator cancel)
    {
        resource.setGlobalResourceOperationCancelIndicator(cancel);
        if (mode == Mode.DEEP_RESOLVE)
        {
            resource.setDeepAnalysis(true);
        }
    }

    private static boolean isUiThread()
    {
        return HostKind.current() != HostKind.HEADLESS && Display.getCurrent() != null;
    }

    static void prepare(BslResource resource, Mode mode, CancelIndicator cancel)
    {
        if (mode != Mode.LOAD_ONLY && !cancel.isCanceled())
        {
            resource.resolveLazyCrossReferences(cancel);
        }
    }

    private static String flags(BslResource resource)
    {
        return "resource=" + resource.getClass().getName() //$NON-NLS-1$
            + "@" + Integer.toHexString(System.identityHashCode(resource)) //$NON-NLS-1$
            + " uri=" + resource.getURI() //$NON-NLS-1$
            + " resourceSet=" + resource.getResourceSet().getClass().getName() //$NON-NLS-1$
            + "@" + Integer.toHexString(System.identityHashCode(resource.getResourceSet())) //$NON-NLS-1$
            + " deep=" + resource.isDeepAnalysing() //$NON-NLS-1$
            + " linkedBatch=" + resource.isLinkedBatch() //$NON-NLS-1$
            + " resolveCrossReference=" + resource.isResolveCrossReference() //$NON-NLS-1$
            + " localResolveCrossReference=" + resource.isLocalResolveCrossReference() //$NON-NLS-1$
            + " multiThreadProcessing=" + resource.isMultiThreadProcessing() //$NON-NLS-1$
            + " saveContextDefMethodType=" + resource.isSaveContextDefMethodType(); //$NON-NLS-1$
    }

    private static void dumpEntries(String key, List<FeatureEntry> entries)
    {
        info(key + " count=" + entries.size()); //$NON-NLS-1$
        for (FeatureEntry entry : entries)
        {
            info(key + " view=raw " //$NON-NLS-1$
                + identity((EObject)entry.eGet(BslPackage.Literals.FEATURE_ENTRY__FEATURE, false)));
            EObject feature = entry.getFeature();
            info(key + " view=resolved environments=" + entry.getEnvironments() //$NON-NLS-1$
                + " " + identity(feature)); //$NON-NLS-1$
        }
    }

    private static String identity(EObject feature)
    {
        if (feature == null)
        {
            return "feature=null"; //$NON-NLS-1$
        }
        return "feature=" + feature.getClass().getName() + " proxy=" + feature.eIsProxy() //$NON-NLS-1$ //$NON-NLS-2$
            + " ownUri=" + EcoreUtil.getURI(feature) + " sourceUri=" //$NON-NLS-1$ //$NON-NLS-2$
            + (feature instanceof BslContextDefMethod method ? method.getSourceUri()
                : feature instanceof Method ? EcoreUtil.getURI(feature) : null);
    }

    private static void dumpTypes(String key, Invocation invocation, DynamicFeatureAccess access,
        TypesComputer computer, CancelIndicator cancel)
    {
        EObject receiver = access.getSource();
        dumpExpression(key + " role=receiver", receiver, computer); //$NON-NLS-1$
        if (!(receiver instanceof StaticFeatureAccess variableAccess))
        {
            return;
        }
        var entries = variableAccess.getFeatureEntries();
        dumpEntries(key + " entries=receiver", entries); //$NON-NLS-1$
        INode node = NodeModelUtils.getNode(variableAccess);
        for (FeatureEntry entry : entries)
        {
            if (entry.getFeature() instanceof Variable variable && node != null)
            {
                var collector = variable.getTypeStateProvider();
                for (TypeSystemMode mode : TypeSystemMode.values())
                {
                    var provider = collector == null ? null : collector.get(mode);
                    info(key + " stateMode=" + mode //$NON-NLS-1$
                        + " provider=" + (provider != null)); //$NON-NLS-1$
                    if (provider != null)
                    {
                        for (var state : provider.getNearestByOffset(node.getOffset()))
                        {
                            info(key + " stateMode=" + mode //$NON-NLS-1$
                                + " stateOffset=" + state.getOffset() //$NON-NLS-1$
                                + " environments=" + state.getEnvironments() //$NON-NLS-1$
                                + " types=" + types(state.getTypes())); //$NON-NLS-1$
                        }
                    }
                }
            }
        }
        // Dump every same-name assignment in the containing method/module. This is evidence,
        // not a reaching-definition heuristic, and is never used to select a call target.
        EObject scope = invocation.eContainer();
        while (scope != null && !(scope instanceof Method)
            && !(scope instanceof com._1c.g5.v8.dt.bsl.model.Module))
        {
            scope = scope.eContainer();
        }
        if (scope == null)
        {
            return;
        }
        var contents = scope.eAllContents();
        while (contents.hasNext() && !cancel.isCanceled())
        {
            EObject next = contents.next();
            if (next instanceof Method)
            {
                contents.prune();
            }
            else if (next instanceof SimpleStatement statement
                && statement.getLeft() instanceof StaticFeatureAccess left
                && variableAccess.getName().equalsIgnoreCase(left.getName()) && statement.getRight() != null)
            {
                dumpExpression(key + " role=RHS", statement.getRight(), computer); //$NON-NLS-1$
            }
        }
    }

    private static void dumpExpression(String key, EObject expression, TypesComputer computer)
    {
        EObject scope = expression;
        while (scope != null && !(scope instanceof Environmental))
        {
            scope = scope.eContainer();
        }
        INode node = expression == null ? null : NodeModelUtils.getNode(expression);
        String found = "unavailable"; //$NON-NLS-1$
        if (computer != null && scope instanceof Environmental environment)
        {
            found = types(computer.computeTypes(expression, environment.environments())).toString();
        }
        var environments = scope instanceof Environmental environment ? environment.environments() : null;
        info(key + " offset=" + (node == null ? -1 : node.getOffset()) //$NON-NLS-1$
            + " environments=" + environments //$NON-NLS-1$
            + " expression=" + text(expression) + " types=" + found); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static List<String> types(Iterable<TypeItem> types)
    {
        List<String> result = new ArrayList<>();
        for (TypeItem type : types)
        {
            result.add(type.getName() + "/" + type.getNameRu() + " " + identity(type)); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return result;
    }

    private static String text(EObject object)
    {
        INode node = object == null ? null : NodeModelUtils.getNode(object);
        String text = node == null ? "<no-node>" : node.getText().replace('\n', ' ').replace('\r', ' '); //$NON-NLS-1$
        return text.substring(0, Math.min(text.length(), 512));
    }

    private static void info(String message)
    {
        Log.quietly(message, null);
    }

    private static long elapsed(long started)
    {
        return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }
}
