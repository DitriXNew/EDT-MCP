/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;
import static com.ditrix.edt.mcp.server.utils.BslCallTargetResolverTest.*;

import com.ditrix.edt.mcp.server.tools.hierarchy.CallerExpansion;
import com.ditrix.edt.mcp.server.tools.hierarchy.CallerReport;
import com.ditrix.edt.mcp.server.tools.hierarchy.CandidateModules;
import com.ditrix.edt.mcp.server.tools.hierarchy.HierarchyRequest;
import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.eclipse.emf.common.util.URI;
import org.junit.Test;

import com._1c.g5.v8.dt.bsl.model.BslFactory;
import com._1c.g5.v8.dt.bsl.model.DynamicFeatureAccess;
import com._1c.g5.v8.dt.bsl.model.Invocation;
import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.utils.BslCallTargetResolver;
import com.ditrix.edt.mcp.server.utils.BslCallPreparation;
import com.ditrix.edt.mcp.server.utils.CallGraphTraversal;
import com.ditrix.edt.mcp.server.utils.ProjectRestartEvidence;

/** Tests the production single-hop/batched scans and their actual Markdown renderers. */
public class GetMethodCallHierarchyResolutionTest
{
    private static final String MANAGER = "Documents/QueryOrder/ManagerModule.bsl";
    private static final String OBJECT = "Documents/QueryOrder/ObjectModule.bsl";
    private static final String CALLER = "CommonModules/OK/Module.bsl";
    private static final String NAME = "Probe1094";

    private static Class<?> nested(String name) throws Exception
    {
        return java.util.stream.Stream.of(CallerExpansion.class, HierarchyRequest.class,
            Class.forName("com.ditrix.edt.mcp.server.tools.hierarchy.DirectCallers"))
            .flatMap(owner -> java.util.Arrays.stream(owner.getDeclaredClasses()))
            .filter(type -> type.getSimpleName().equals(name)).findFirst().orElseThrow();
    }

    private static Object construct(String name, Object... args) throws Exception
    {
        Constructor<?> ctor = nested(name).getDeclaredConstructors()[0]; ctor.setAccessible(true);
        return ctor.newInstance(args);
    }

    private static Object field(Object object, String name) throws Exception
    {
        var field = object.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(object);
    }

    private static void setField(Object object, String name, Object value) throws Exception
    {
        var field = object.getClass().getDeclaredField(name); field.setAccessible(true); field.set(object, value);
    }

    /** A walk context whose initial resources are what the set holds now, as the root read lists them. */
    private static Object context(Object project, String projectName,
        org.eclipse.emf.ecore.resource.ResourceSet resources, Object host, Object resolver) throws Exception
    {
        return construct("TransitiveContext", project, projectName, resources, host, resolver, //$NON-NLS-1$
            List.copyOf(resources.getResources()));
    }

    private static Object invoke(GetMethodCallHierarchyTool tool, String name, Object... args) throws Exception
    {
        Object service = field(tool, "service");
        Object direct = field(service, "direct");
        var method = java.util.stream.Stream.of(service.getClass(), direct.getClass(), CallerReport.class,
            CandidateModules.class, CallerExpansion.class,
            Class.forName("com.ditrix.edt.mcp.server.tools.hierarchy.CallerMatching"))
            .flatMap(owner -> java.util.Arrays.stream(owner.getDeclaredMethods()))
            .filter(m -> m.getName().equals(name)).findFirst().orElseThrow();
        if ("scanForTargets".equals(name) && args.length == 7) //$NON-NLS-1$
        {
            args = java.util.Arrays.copyOf(args, args.length + 1);
            var resolver = (BslCallTargetResolver)field(service, "callResolver"); //$NON-NLS-1$
            args[args.length - 1] = new BslCallPreparation(resolver);
        }
        if ("scanForTargets".equals(name)) //$NON-NLS-1$
        {
            args = withSemanticGaps(args);
        }
        if ("matchChunk".equals(name) && args.length == 6) //$NON-NLS-1$
        {
            args = java.util.Arrays.copyOf(args, args.length + 1);
        }
        if ("formatCallersOutput".equals(name) && args.length == 5) //$NON-NLS-1$
        {
            args = java.util.Arrays.copyOf(args, args.length + 1);
            args[args.length - 1] = false;
        }
        method.setAccessible(true); return method.invoke(method.getDeclaringClass() == direct.getClass() ? direct : service, args);
    }

    /** scanForTargets takes the level's diagnostics and its counted invocation URIs as one SemanticGaps. */
    private static Object[] withSemanticGaps(Object[] args) throws Exception
    {
        Class<?> owner = Class.forName("com.ditrix.edt.mcp.server.tools.hierarchy.CallerMatching"); //$NON-NLS-1$
        Class<?> type = java.util.Arrays.stream(owner.getDeclaredClasses())
            .filter(nested -> nested.getSimpleName().equals("SemanticGaps")).findFirst().orElseThrow(); //$NON-NLS-1$
        Constructor<?> ctor = type.getDeclaredConstructors()[0];
        ctor.setAccessible(true);
        Object gaps = ctor.newInstance(args[4], args[5]);
        return new Object[] { args[0], args[1], args[2], args[3], gaps, args[6], args[7] };
    }

    private static GetMethodCallHierarchyTool tool(BslCallTargetResolver resolver)
    {
        return new GetMethodCallHierarchyTool((project, path) -> null, resolver);
    }

    @Test
    public void preparedObjectIdentitiesReachBothProductionScannersWithoutManagerFalseMatches() throws Exception
    {
        for (String receiver : List.of("DocObject", "Объект")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            var call = com.ditrix.edt.mcp.server.utils.BslCallPreparationTest.call(receiver);
            Module module = (Module)call.eResource().getContents().get(0);
            var preparation = com.ditrix.edt.mcp.server.utils.BslCallPreparationTest.prepared(
                call, identity(OBJECT).uri());
            var tool = tool(new BslCallTargetResolver((access, expired) -> List.of()));
            for (String path : List.of(OBJECT, MANAGER))
            {
                var search = construct("CallerSearch", identity(path), 100, (BooleanSupplier)() -> false); //$NON-NLS-1$
                var field = search.getClass().getDeclaredField("preparation"); //$NON-NLS-1$
                field.setAccessible(true); field.set(search, preparation);
                int count = path.equals(OBJECT) ? 1 : 0;
                assertEquals(count, invoke(tool, "scanCandidateInvocations", module, search, //$NON-NLS-1$
                    false, CALLER, new ArrayList<>()));
                assertEquals(0, field(search, "unresolved")); //$NON-NLS-1$
            }
            var diag = new CallGraphTraversal.Diagnostics();
            Map<String, Object> found = new HashMap<>();
            assertEquals(false, invoke(tool, "scanForTargets", module, CALLER, //$NON-NLS-1$
                Map.of(CandidateModules.foldCase(NAME), List.of(target(OBJECT), target(MANAGER))),
                found, diag, new HashSet<URI>(), (BooleanSupplier)() -> false, preparation));
            assertEquals(1, found.size()); assertEquals(0, diag.getUnresolvedCalls());
            var parent = (CallGraphTraversal.Node)field(found.values().iterator().next(), "parent"); //$NON-NLS-1$
            assertEquals(identity(OBJECT).uri().toString(), parent.getKey());
        }
    }

    private static BslCallTargetResolver.Target identity(String path)
    {
        return new BslCallTargetResolver.Target(uri(path).appendFragment("//@methods.0"), NAME, path, true);
    }

    private static Object target(String path) throws Exception
    {
        var payload = construct("CallerNode", path, NAME, identity(path).uri(), 0, true);
        var node = new CallGraphTraversal.Node(identity(path).uri().toString(), payload, true);
        return construct("Target", payload, node);
    }

    @Test
    public void unicodeCaseEquivalentNamesQueuePreparationInBothMatchingPasses() throws Exception
    {
        for (String name : List.of("\u0130", "\u0131", //$NON-NLS-1$ //$NON-NLS-2$
            "I", "i")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            assertEquals(CandidateModules.foldCase("i"), BslCallTargetResolver.foldCase(name)); //$NON-NLS-1$
            for (boolean transitive : List.of(false, true))
            {
                var call = com.ditrix.edt.mcp.server.utils.BslCallPreparationTest.call("Object", name); //$NON-NLS-1$
                Module module = (Module)call.eResource().getContents().get(0);
                var resolver = new BslCallTargetResolver((access, expired) -> List.of());
                var preparation = new BslCallPreparation(resolver);
                var tool = tool(resolver);
                var identity = new BslCallTargetResolver.Target(
                    identity(OBJECT).uri(), "i", OBJECT, true); //$NON-NLS-1$
                if (transitive)
                {
                    var payload = construct("CallerNode", OBJECT, "i", //$NON-NLS-1$ //$NON-NLS-2$
                        identity.uri(), 0, true);
                    var node = new CallGraphTraversal.Node(identity.uri().toString(), payload, true);
                    var target = construct("Target", payload, node); //$NON-NLS-1$
                    invoke(tool, "scanForTargets", module, CALLER, //$NON-NLS-1$
                        Map.of(BslCallTargetResolver.foldCase("i"), List.of(target)), new HashMap<>(), //$NON-NLS-1$
                        new CallGraphTraversal.Diagnostics(), new HashSet<>(),
                        (BooleanSupplier)() -> false, preparation);
                }
                else
                {
                    var search = construct("CallerSearch", identity, 100, (BooleanSupplier)() -> false); //$NON-NLS-1$
                    var field = search.getClass().getDeclaredField("preparation"); //$NON-NLS-1$
                    field.setAccessible(true); field.set(search, preparation);
                    invoke(tool, "scanCandidateInvocations", module, search, //$NON-NLS-1$
                        false, CALLER, new ArrayList<>());
                }
                assertTrue(preparation.hasPending(module));
            }
        }
    }

    @Test
    public void resolvedCandidatesUseOneHostSliceAndOneNativeLookupPerCallInBothPaths() throws Exception
    {
        for (boolean transitive : List.of(false, true))
        {
            var call = com.ditrix.edt.mcp.server.utils.BslCallPreparationTest.call("DocObject"); //$NON-NLS-1$
            Module module = (Module)call.eResource().getContents().get(0);
            var resources = new org.eclipse.emf.ecore.resource.impl.ResourceSetImpl();
            resources.getResources().add(module.eResource());
            var entry = BslFactory.eINSTANCE.createFeatureEntry();
            var wrapper = com._1c.g5.v8.dt.bsl.model.BslContextDefFactory.eINSTANCE.createBslContextDefMockMethod();
            wrapper.setSourceUri(identity(OBJECT).uri()); entry.setFeature(wrapper);
            AtomicInteger lookups = new AtomicInteger();
            var resolver = new BslCallTargetResolver((access, expired) -> {
                lookups.incrementAndGet(); return List.of(entry);
            });
            var tool = tool(resolver);
            var file = org.mockito.Mockito.mock(org.eclipse.core.resources.IFile.class);
            String path = module.eResource().getURI().segmentsList().stream().skip(3)
                .collect(java.util.stream.Collectors.joining("/")); //$NON-NLS-1$
            org.mockito.Mockito.when(file.getProjectRelativePath())
                .thenReturn(new org.eclipse.core.runtime.Path("src/" + path)); //$NON-NLS-1$
            AtomicInteger slices = new AtomicInteger();
            Consumer<Runnable> host = work -> { slices.incrementAndGet(); work.run(); };
            var ctx = context(null, "TestConfiguration", //$NON-NLS-1$
                resources, host, resolver);
            var diag = new CallGraphTraversal.Diagnostics();
            if (transitive)
            {
                Map<String, Object> found = new HashMap<>();
                assertEquals(false, invoke(tool, "scanAndPrepareChunk", ctx, List.of(file), //$NON-NLS-1$
                    Map.of(CandidateModules.foldCase(NAME), List.of(target(OBJECT))), found, diag,
                    (BooleanSupplier)() -> false));
                assertEquals(1, found.size()); assertEquals(0, diag.getUnresolvedCalls());
            }
            else
            {
                var search = construct("CallerSearch", identity(OBJECT), //$NON-NLS-1$
                    100, (BooleanSupplier)() -> false);
                List<Object> found = new ArrayList<>();
                invoke(tool, "scanSingleHopCandidates", ctx, List.of(file), search, found, diag); //$NON-NLS-1$
                assertEquals(1, found.size()); assertEquals(1, field(search, "totalReferences")); //$NON-NLS-1$
                assertEquals(0, field(search, "unresolved")); //$NON-NLS-1$
            }
            assertEquals(1, lookups.get()); assertEquals(1, slices.get());
            assertFalse(((BslCallPreparation)field(ctx, "preparation")).hasPending(module)); //$NON-NLS-1$
        }
    }

    @Test
    public void mixedChunkRevisitsOnlyUnresolvedModulesAndPublishesEachResultOnce() throws Exception
    {
        for (boolean transitive : List.of(false, true))
        {
            var resolved = com.ditrix.edt.mcp.server.utils.BslCallPreparationTest.call("Known"); //$NON-NLS-1$
            var unresolved = com.ditrix.edt.mcp.server.utils.BslCallPreparationTest.call("Unknown"); //$NON-NLS-1$
            Module mixed = (Module)unresolved.eResource().getContents().get(0);
            var statement = BslFactory.eINSTANCE.createSimpleStatement();
            var second = variableCall("Known", NAME); statement.setLeft(second); //$NON-NLS-1$
            mixed.getMethods().get(0).getStatements().add(statement);
            unresolved.eResource().setURI(uri("CommonModules/Mixed/Module.bsl")); //$NON-NLS-1$
            var resources = new org.eclipse.emf.ecore.resource.impl.ResourceSetImpl();
            resources.getResources().add(resolved.eResource()); resources.getResources().add(unresolved.eResource());
            var entry = BslFactory.eINSTANCE.createFeatureEntry();
            var wrapper = com._1c.g5.v8.dt.bsl.model.BslContextDefFactory.eINSTANCE.createBslContextDefMockMethod();
            wrapper.setSourceUri(identity(OBJECT).uri()); entry.setFeature(wrapper);
            Map<DynamicFeatureAccess, Integer> lookups = new java.util.IdentityHashMap<>();
            var resolver = new BslCallTargetResolver((access, expired) -> {
                lookups.merge(access, 1, Integer::sum);
                return access == unresolved.getMethodAccess() ? List.of() : List.of(entry);
            });
            List<org.eclipse.core.resources.IFile> files = new ArrayList<>();
            for (String path : List.of("CommonModules/Mixed/Module.bsl", CALLER)) //$NON-NLS-1$
            {
                var file = org.mockito.Mockito.mock(org.eclipse.core.resources.IFile.class);
                org.mockito.Mockito.when(file.getProjectRelativePath())
                    .thenReturn(new org.eclipse.core.runtime.Path("src/" + path)); //$NON-NLS-1$
                files.add(file);
            }
            var tool = tool(resolver);
            AtomicInteger slices = new AtomicInteger();
            var preparation = new java.util.concurrent.atomic.AtomicReference<BslCallPreparation>();
            Consumer<Runnable> host = work -> {
                work.run();
                if (slices.incrementAndGet() == 1)
                {
                    // Supply detached evidence after the matching boundary; native inference is tested on the stand.
                    com.ditrix.edt.mcp.server.utils.BslCallPreparationTest.supplySemantics(
                        preparation.get(), unresolved, identity(OBJECT).uri());
                }
            };
            var ctx = context(null, "TestConfiguration", //$NON-NLS-1$
                resources, host, resolver);
            preparation.set((BslCallPreparation)field(ctx, "preparation")); //$NON-NLS-1$
            var diag = new CallGraphTraversal.Diagnostics();
            if (transitive)
            {
                Map<String, Object> found = new HashMap<>();
                assertEquals(false, invoke(tool, "scanAndPrepareChunk", ctx, files, //$NON-NLS-1$
                    Map.of(CandidateModules.foldCase(NAME), List.of(target(OBJECT))), found, diag,
                    (BooleanSupplier)() -> false));
                assertEquals(2, found.size()); assertEquals(0, diag.getUnresolvedCalls());
            }
            else
            {
                var search = construct("CallerSearch", identity(OBJECT), 1, (BooleanSupplier)() -> false); //$NON-NLS-1$
                setField(search, "exactTotal", true); //$NON-NLS-1$
                List<Object> found = new ArrayList<>();
                invoke(tool, "scanSingleHopCandidates", ctx, files, search, found, diag); //$NON-NLS-1$
                assertEquals(1, found.size()); assertEquals(3, field(search, "totalReferences")); //$NON-NLS-1$
                assertEquals("CommonModules/Mixed/Module.bsl", //$NON-NLS-1$
                    field(found.get(0), "modulePath")); //$NON-NLS-1$
                assertEquals(0, field(search, "unresolved")); //$NON-NLS-1$
            }
            assertEquals(Integer.valueOf(1), lookups.get(resolved.getMethodAccess()));
            assertEquals(Integer.valueOf(2), lookups.get(unresolved.getMethodAccess()));
            assertEquals(Integer.valueOf(2), lookups.get(second.getMethodAccess()));
            assertEquals(2, slices.get());
        }
    }

    @Test
    public void headlessCallerSlicesUseTheCallerThreadWithoutAWorkbench() throws Exception
    {
        String saved = System.getProperty("eclipse.application");
        try
        {
            System.setProperty("eclipse.application", com.ditrix.edt.mcp.server.host.HostKind.APPLICATION_ID);
            // An absent project skips BM lookup; this isolates the real host dispatcher from OSGi/SWT.
            @SuppressWarnings("unchecked")
            var executor = (java.util.function.Consumer<Runnable>)invoke(
                tool(new BslCallTargetResolver((access, expired) -> List.of())), "transitiveExecutor", "");
            Thread caller = Thread.currentThread();
            AtomicInteger slices = new AtomicInteger();
            for (int i = 0; i < 2; i++)
            {
                executor.accept(() -> {
                    assertSame(caller, Thread.currentThread());
                    slices.incrementAndGet();
                });
            }
            assertEquals(2, slices.get());
        }
        finally
        {
            if (saved == null) { System.clearProperty("eclipse.application"); }
            else { System.setProperty("eclipse.application", saved); }
        }
    }

    @Test
    public void callerSlicesPropagateStacklessRestartsForRequestedAndBaseEvents() throws Exception
    {
        assertSlicedFailure("Ext", true, true); //$NON-NLS-1$
        assertSlicedFailure("Base", true, true); //$NON-NLS-1$
    }

    @Test
    public void callerSlicesWithoutEventsKeepSemanticGaps() throws Exception
    {
        assertSlicedFailure(null, true, false);
    }

    @Test
    public void unrelatedProjectEventsCannotAdmitStacklessCallerFailures() throws Exception
    {
        assertSlicedFailure("Other", true, false); //$NON-NLS-1$
    }

    @Test
    public void scopedEventsCannotAdmitOrdinaryCallerNpes() throws Exception
    {
        assertSlicedFailure("Base", false, false); //$NON-NLS-1$
    }

    /** Exercises both real scan paths with the production slice executor on a different thread. */
    private static void assertSlicedFailure(String eventProject, boolean stackless, boolean propagates)
        throws Exception
    {
        var plugin = com.ditrix.edt.mcp.server.Activator.class.getDeclaredField("plugin"); //$NON-NLS-1$
        plugin.setAccessible(true);
        Object savedPlugin = plugin.get(null);
        String savedApplication = System.getProperty("eclipse.application"); //$NON-NLS-1$
        var host = java.util.concurrent.Executors.newSingleThreadExecutor();
        try (var journal = new ProjectRestartEvidence())
        {
            var activator = org.mockito.Mockito.mock(com.ditrix.edt.mcp.server.Activator.class);
            org.mockito.Mockito.when(activator.getProjectRestartEvidence()).thenReturn(journal);
            plugin.set(null, activator);
            System.setProperty("eclipse.application", com.ditrix.edt.mcp.server.host.HostKind.APPLICATION_ID); //$NON-NLS-1$
            if (eventProject != null)
            {
                journal.record(com.ditrix.edt.mcp.server.utils.RestartEvidenceTestSupport.context(eventProject),
                    com._1c.g5.v8.dt.lifecycle.ServiceState.STARTED);
            }
            var failure = new NullPointerException();
            if (stackless) { failure.setStackTrace(new StackTraceElement[0]); }
            AtomicInteger resolutions = new AtomicInteger();
            var tool = tool(new BslCallTargetResolver((access, expired) -> {
                resolutions.incrementAndGet();
                throw failure;
            }));
            @SuppressWarnings("unchecked") //$NON-NLS-1$
            Consumer<Runnable> executor = ProjectRestartEvidence.withReadScope(
                "Ext", "Base", () -> (Consumer<Runnable>)invokeUnchecked( //$NON-NLS-1$ //$NON-NLS-2$
                    tool, "transitiveExecutor", "")); //$NON-NLS-1$ //$NON-NLS-2$
            Thread caller = Thread.currentThread();
            for (String receiver : List.of("DocObject", "Объект")) //$NON-NLS-1$ //$NON-NLS-2$
            {
                // Twenty-six candidates force two distinct slices (the chunk size is 25).
                var resources = new org.eclipse.emf.ecore.resource.impl.ResourceSetImpl();
                List<org.eclipse.core.resources.IFile> files = new ArrayList<>();
                for (int i = 0; i < 26; i++)
                {
                    String path = "CommonModules/Restart" + i + "/Module.bsl"; //$NON-NLS-1$ //$NON-NLS-2$
                    Module module = moduleWithCall(variableCall(receiver, NAME));
                    module.eResource().setURI(URI.createPlatformResourceURI("Ext/src/" + path, true)); //$NON-NLS-1$
                    resources.getResources().add(module.eResource());
                    var file = org.mockito.Mockito.mock(org.eclipse.core.resources.IFile.class);
                    org.mockito.Mockito.when(file.getProjectRelativePath())
                        .thenReturn(new org.eclipse.core.runtime.Path("src/" + path)); //$NON-NLS-1$
                    files.add(file);
                }
                var ctx = context(null, "Ext", resources, executor, //$NON-NLS-1$
                    field(field(tool, "service"), "callResolver")); //$NON-NLS-1$
                for (boolean transitive : List.of(false, true))
                {
                    var diag = new CallGraphTraversal.Diagnostics();
                    var search = construct("CallerSearch", identity(OBJECT), //$NON-NLS-1$
                        100, (BooleanSupplier)() -> false);
                    List<Object> direct = new ArrayList<>();
                    Map<String, Object> found = new HashMap<>();
                    Runnable scan = () -> {
                        assertNotSame(caller, Thread.currentThread());
                        if (transitive)
                        {
                            // expandCallers uses this same executor around each matchChunk call.
                            executor.accept(() -> invokeUnchecked(tool,
                                "matchChunk", ctx, files.subList(0, 25), //$NON-NLS-1$
                                Map.of(CandidateModules.foldCase(NAME), List.of(uncheckedTarget(OBJECT))),
                                found, diag, (BooleanSupplier)() -> false));
                            executor.accept(() -> invokeUnchecked(tool,
                                "matchChunk", ctx, files.subList(25, 26), //$NON-NLS-1$
                                Map.of(CandidateModules.foldCase(NAME), List.of(uncheckedTarget(OBJECT))),
                                found, diag, (BooleanSupplier)() -> false));
                        }
                        else
                        {
                            invokeUnchecked(tool,
                                "scanSingleHopCandidates", ctx, files, search, direct, diag); //$NON-NLS-1$
                        }
                    };
                    int before = resolutions.get();
                    if (eventProject != null)
                    {
                        journal.record(com.ditrix.edt.mcp.server.utils.RestartEvidenceTestSupport.context(eventProject),
                            com._1c.g5.v8.dt.lifecycle.ServiceState.STARTED);
                    }
                    var future = host.submit(scan);
                    if (propagates)
                    {
                        var thrown = assertThrows(java.util.concurrent.ExecutionException.class,
                            () -> future.get(5, java.util.concurrent.TimeUnit.SECONDS));
                        assertSame(failure, thrown.getCause());
                        assertEquals(1, resolutions.get() - before);
                        assertEquals(0,
                            transitive ? diag.getUnresolvedCalls() : field(search, "unresolved")); //$NON-NLS-1$
                        String error = ProjectRestartEvidence.withReadScope(
                            "Ext", "Base", () -> (String)invokeUnchecked( //$NON-NLS-1$ //$NON-NLS-2$
                                tool, "callerSearchFailure", "Ext", failure)); //$NON-NLS-1$ //$NON-NLS-2$
                        assertTrue(error,
                            error.contains("EDT was restarting the context of project 'Ext'")); //$NON-NLS-1$
                    }
                    else
                    {
                        future.get(5, java.util.concurrent.TimeUnit.SECONDS);
                        assertEquals(26, resolutions.get() - before);
                        assertEquals(26,
                            transitive ? diag.getUnresolvedCalls() : field(search, "unresolved")); //$NON-NLS-1$
                    }
                    assertTrue(direct.isEmpty());
                    assertTrue(found.isEmpty());
                    assertNull(host.submit(() -> com.ditrix.edt.mcp.server.utils.PlatformFailures
                        .restartReason(failure, null)).get(5, java.util.concurrent.TimeUnit.SECONDS));
                    assertNull(com.ditrix.edt.mcp.server.utils.PlatformFailures.restartReason(failure, null));
                }
            }
        }
        finally
        {
            host.shutdownNow();
            assertTrue("Slice host must finish", host.awaitTermination(5, TimeUnit.SECONDS)); //$NON-NLS-1$
            plugin.set(null, savedPlugin);
            if (savedApplication == null) { System.clearProperty("eclipse.application"); } //$NON-NLS-1$
            else { System.setProperty("eclipse.application", savedApplication); } //$NON-NLS-1$
        }
    }

    private static Object uncheckedTarget(String path)
    {
        try { return target(path); }
        catch (Exception failure) { throw new AssertionError(failure); }
    }

    private static Object invokeUnchecked(GetMethodCallHierarchyTool tool, String name, Object... args)
    {
        try { return invoke(tool, name, args); }
        catch (java.lang.reflect.InvocationTargetException failure)
        {
            if (failure.getCause() instanceof RuntimeException runtime) { throw runtime; }
            if (failure.getCause() instanceof Error error) { throw error; }
            throw new AssertionError(failure.getCause());
        }
        catch (Exception failure) { throw new AssertionError(failure); }
    }

    @Test
    public void singleHopManagerFormsDoNotLeakIntoObjectModule() throws Exception
    {
        for (String collection : List.of("Documents", "Документы"))
        {
            Module module = moduleWithCall(managerCall(collection, "QueryOrder", NAME));
            var tool = tool(new BslCallTargetResolver((access, expired) -> List.of()));
            var search = construct("CallerSearch", identity(MANAGER), 100, (BooleanSupplier)() -> false);
            List<Object> found = new ArrayList<>();
            assertEquals(1, invoke(tool, "scanCandidateInvocations", module, search, false, CALLER, found));
            assertEquals(1, found.size()); assertEquals(0, field(search, "unresolved"));
            assertEquals(CALLER, field(found.get(0), "modulePath"));
            assertEquals("Caller", field(found.get(0), "callerMethodName"));
            var other = construct("CallerSearch", identity(OBJECT), 100, (BooleanSupplier)() -> false);
            assertEquals(0, invoke(tool, "scanCandidateInvocations", module, other, false, CALLER, new ArrayList<>()));
            assertEquals(0, field(other, "unresolved"));
        }
    }

    @Test
    public void singleHopVariableGapsIncludeManagerTargets() throws Exception
    {
        for (String receiver : List.of("DocObject", "Объект"))
        {
            Module module = moduleWithCall(variableCall(receiver, NAME));
            var tool = tool(new BslCallTargetResolver((access, expired) -> List.of()));
            for (String path : List.of(MANAGER, OBJECT))
            {
                var search = construct("CallerSearch", identity(path), 100, (BooleanSupplier)() -> false);
                List<Object> found = new ArrayList<>();
                assertEquals(0, invoke(tool, "scanCandidateInvocations", module, search, false, CALLER, found));
                assertTrue(found.isEmpty());
                int gaps = 1;
                assertEquals(gaps, field(search, "unresolved"));
                String output = (String)invoke(tool, "formatCallersOutput", path, NAME, found, 0,
                    CallerReport.semanticGapReason(gaps));
                assertTrue(output, output.contains("**Complete:** no"));
                assertFalse(output, output.contains("No static callers found."));
            }
        }
    }

    @Test
    public void batchedVariableGapsMakeManagerAndObjectWalksIncomplete() throws Exception
    {
        for (String receiver : List.of("DocObject", "Объект"))
        {
            var tool = tool(new BslCallTargetResolver((access, expired) -> List.of()));
            Module module = moduleWithCall(variableCall(receiver, NAME));
            for (String path : List.of(MANAGER, OBJECT))
            {
                Map<String, List<Object>> targets = Map.of(CandidateModules.foldCase(NAME),
                    List.of(target(path)));
                var diag = new CallGraphTraversal.Diagnostics();
                Map<String, Object> found = new HashMap<>();
                assertEquals(false, invoke(tool, "scanForTargets", module, CALLER, targets, found,
                    diag, new HashSet<URI>(), (BooleanSupplier)() -> false));
                assertTrue(found.isEmpty());
                assertEquals(1, diag.getUnresolvedCalls());
                var root = new CallGraphTraversal.Node("root", null, true);
                var result = CallGraphTraversal.traverse(root, 2, 100, () -> false,
                    (frontier, budget, expired) -> new CallGraphTraversal.Expansion(List.of(), diag, false));
                assertFalse(result.isComplete());
                var request = construct("RequestArgs", "callers", NAME, "API", 100, 2);
                String output = (String)invoke(tool, "formatTransitiveCallersOutput", path, NAME, request, result);
                assertTrue(output, output.contains("**Complete through depth 2:** no - 1 same-name call(s)"));
            }
        }
    }

    @Test
    public void singleHopUnknownReceiverWarnsAndDoesNotClaimNoCallers() throws Exception
    {
        var module = moduleWithCall(variableCall("UnknownObject", NAME));
        var tool = tool(new BslCallTargetResolver((access, expired) -> List.of()));
        var search = construct("CallerSearch", identity(OBJECT), 100, (BooleanSupplier)() -> false);
        List<Object> found = new ArrayList<>();
        assertEquals(0, invoke(tool, "scanCandidateInvocations", module, search, false, CALLER, found));
        assertEquals(1, field(search, "unresolved"));
        String output = (String)invoke(tool, "formatCallersOutput", OBJECT, NAME, found, 0,
            CallerReport.semanticGapReason(1));
        assertTrue(output, output.contains("**Complete:** no - 1 same-name call(s) could not be resolved"));
        assertFalse(output, output.contains("No static callers found."));
        assertTrue(output, output.contains("the search is incomplete; retry the call"));
        String clean = (String)invoke(tool, "formatCallersOutput", OBJECT, NAME, found, 0, "");
        assertTrue(output, output.contains(CallerReport.OTHER_PROJECTS_LINE));
        assertTrue(clean, clean.endsWith("\n\n" + CallerReport.noStaticCallersLine(OBJECT, NAME) + "\n"));
        assertFalse(clean, clean.contains("**Complete:**"));
    }

    @Test
    public void theScopeLineNamesBothRoutesToCallersOutsideTheSearch()
    {
        assertEquals("**Not searched:** other projects. find_references on the module's object lists references " //$NON-NLS-1$
            + "to it from other projects; a call inside an extension's own copy of the module (an interceptor's " //$NON-NLS-1$
            + "body) is found only by search_in_code on the extension project.", CallerReport.OTHER_PROJECTS_LINE); //$NON-NLS-1$
        assertEquals("This project's copy of the module holds only its own methods. If 'Add' is defined in the " //$NON-NLS-1$
            + "base configuration's module, ask again with projectName='TestConfiguration'; a call to it inside " //$NON-NLS-1$
            + "this copy is found only by search_in_code on this project.", //$NON-NLS-1$
            CallerReport.baseModuleHint("TestConfiguration", "Add")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void cleanEmptyAnswerNamesTheStaticScopeInBothModes() throws Exception
    {
        var tool = tool(new BslCallTargetResolver((access, expired) -> List.of()));
        for (String module : List.of("Callee", "ОбщегоНазначения")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            String path = "CommonModules/" + module + "/Module.bsl"; //$NON-NLS-1$ //$NON-NLS-2$
            String line = CallerReport.noStaticCallersLine(path, "Target"); //$NON-NLS-1$
            assertTrue(line, line.startsWith("No static callers found. A call by name from a string")); //$NON-NLS-1$
            assertTrue(line, line.contains("search the code (search_in_code) for \"" + module + ".Target\"")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(line, line.contains("(&Around/&Before/&After/&ChangeAndValidate)")); //$NON-NLS-1$
            assertTrue(line, line.endsWith("list the base method's callers instead.")); //$NON-NLS-1$

            String flat = (String)invoke(tool, "formatCallersOutput", path, "Target", new ArrayList<>(), 0, ""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertTrue(flat, flat.endsWith("**Total references found:** 0\n" + CallerReport.OTHER_PROJECTS_LINE //$NON-NLS-1$
                + "\n\n" + line + "\n")); //$NON-NLS-1$ //$NON-NLS-2$

            var root = new CallGraphTraversal.Node("root", null, true); //$NON-NLS-1$
            var result = CallGraphTraversal.traverse(root, 2, 100, () -> false,
                (frontier, budget, expired) -> new CallGraphTraversal.Expansion(List.of(),
                    new CallGraphTraversal.Diagnostics(), false));
            assertTrue(result.isComplete());
            var request = construct("RequestArgs", "callers", "Target", "API", 100, 2); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            String transitive = (String)invoke(tool, "formatTransitiveCallersOutput", path, "Target", request, result); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(transitive, transitive.endsWith("\n\n" + line + "\n")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(transitive, transitive.contains("\n" + CallerReport.OTHER_PROJECTS_LINE + "\n\n")); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(transitive, transitive.contains("No callers found.")); //$NON-NLS-1$
        }
        assertTrue(CallerReport.noStaticCallersLine(MANAGER, NAME).contains("for \"Module." + NAME + "\"")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void batchedSameNameTargetsShareResolutionAndKeepExactModuleIdentity() throws Exception
    {
        AtomicInteger calls = new AtomicInteger();
        var wrapper = com._1c.g5.v8.dt.bsl.model.BslContextDefFactory.eINSTANCE.createBslContextDefMockMethod();
        wrapper.setSourceUri(identity(OBJECT).uri());
        var entry = BslFactory.eINSTANCE.createFeatureEntry(); entry.setFeature(wrapper);
        var resolver = new BslCallTargetResolver((access, expired) -> {
            calls.incrementAndGet(); return List.of(entry);
        });
        var tool = tool(resolver);
        var module = moduleWithCall(variableCall("DocObject", NAME));
        Map<String, List<Object>> targets = Map.of(CandidateModules.foldCase(NAME),
            List.of(target(MANAGER), target(OBJECT)));
        Map<String, Object> found = new HashMap<>();
        var diag = new CallGraphTraversal.Diagnostics();
        assertEquals(false, invoke(tool, "scanForTargets", module, CALLER, targets, found,
            diag, new HashSet<URI>(), (BooleanSupplier)() -> false));
        assertEquals(1, calls.get()); assertEquals(1, found.size()); assertFalse(diag.hasFailures());
        Object discovered = found.values().iterator().next();
        var parent = (CallGraphTraversal.Node)field(discovered, "parent");
        assertEquals(identity(OBJECT).uri().toString(), parent.getKey());
    }

    @Test
    public void batchedSemanticGapsAreDeduplicatedAcrossTargetsAndLevelsAndReachHeader() throws Exception
    {
        var tool = tool(new BslCallTargetResolver((access, expired) -> List.of()));
        var module = moduleWithCall(variableCall("Unknown", NAME));
        Map<String, List<Object>> targets = Map.of(CandidateModules.foldCase(NAME),
            List.of(target(MANAGER), target(OBJECT)));
        var diag = new CallGraphTraversal.Diagnostics();
        Set<URI> gaps = new HashSet<>();
        for (int level = 0; level < 2; level++)
        {
            assertEquals(false, invoke(tool, "scanForTargets", module, CALLER, targets, new HashMap<>(),
                diag, gaps, (BooleanSupplier)() -> false));
        }
        assertEquals(1, diag.getUnresolvedCalls());
        var root = new CallGraphTraversal.Node("root", null, true);
        var result = CallGraphTraversal.traverse(root, 2, 100, () -> false,
            (frontier, budget, expired) -> new CallGraphTraversal.Expansion(List.of(), diag, false));
        assertFalse(result.isComplete());
        var request = construct("RequestArgs", "callers", NAME, "API", 100, 2);
        String output = (String)invoke(tool, "formatTransitiveCallersOutput", OBJECT, NAME, request, result);
        assertTrue(output, output.contains("**Complete through depth 2:** no - 1 same-name call(s)"));
        assertFalse(output, output.contains("No static callers found."));
    }

    @Test
    public void batchedResolverSharesWalkDeadlineAndStopsBeforePublishingAnExpiredResolution() throws Exception
    {
        var expired = new java.util.concurrent.atomic.AtomicBoolean();
        Invocation call = managerCall("Documents", "QueryOrder", NAME);
        Module module = moduleWithCall(call);
        var resolver = new BslCallTargetResolver((access, signal) -> {
            expired.set(true); return List.of();
        });
        Map<String, Object> found = new HashMap<>();
        var diag = new CallGraphTraversal.Diagnostics();
        assertEquals(true, invoke(tool(resolver), "scanForTargets", module, CALLER,
            Map.of(CandidateModules.foldCase(NAME), List.of(target(MANAGER))), found, diag,
            new HashSet<URI>(), (BooleanSupplier)expired::get));
        assertTrue(found.isEmpty()); assertEquals(0, diag.getUnresolvedCalls());
        assertFalse(((DynamicFeatureAccess)call.getMethodAccess()).isSetFeatureEntries());
    }
    @Test
    public void singleHopResolverSharesDeadlineAndDiscardsExpiredMatches() throws Exception
    {
        var expired = new java.util.concurrent.atomic.AtomicBoolean();
        BooleanSupplier signal = expired::get;
        var resolver = new BslCallTargetResolver((access, supplied) -> {
            assertSame(signal, supplied);
            expired.set(true);
            throw new org.eclipse.core.runtime.OperationCanceledException();
        });
        var tool = tool(resolver);
        var search = construct("CallerSearch", identity(MANAGER), 100, signal);
        List<Object> found = new ArrayList<>();
        assertEquals(0, invoke(tool, "scanCandidateInvocations",
            moduleWithCall(managerCall("Documents", "QueryOrder", NAME)), search, false, CALLER, found));
        assertTrue(found.isEmpty());
        assertEquals(true, field(search, "cutShort"));
        assertEquals(0, field(search, "unresolved"));
        String output = (String)invoke(tool, "formatCallersOutput", MANAGER, NAME, found, 0,
            "the 45s time budget cut the search, so the true number of callers is unknown");
        assertTrue(output, output.contains("**Complete:** no - the 45s time budget"));
        assertFalse(output, output.contains("No static callers found."));
    }

    @Test
    public void xtextDeadlineCancellationCutsBothProductionScannersWithoutPublishingMatches() throws Exception
    {
        for (boolean transitive : List.of(false, true))
        {
            var expired = new java.util.concurrent.atomic.AtomicBoolean();
            var resolver = new BslCallTargetResolver((access, signal) -> {
                expired.set(true);
                throw new org.eclipse.xtext.service.OperationCanceledError(
                    new org.eclipse.core.runtime.OperationCanceledException());
            });
            var tool = tool(resolver);
            Module module = moduleWithCall(managerCall("Documents", "QueryOrder", NAME)); //$NON-NLS-1$ //$NON-NLS-2$
            if (transitive)
            {
                Map<String, Object> found = new HashMap<>();
                var diag = new CallGraphTraversal.Diagnostics();
                assertEquals(true, invoke(tool, "scanForTargets", module, CALLER, //$NON-NLS-1$
                    Map.of(CandidateModules.foldCase(NAME), List.of(target(MANAGER))), found, diag,
                    new HashSet<URI>(), (BooleanSupplier)expired::get));
                assertTrue(found.isEmpty());
                assertEquals(0, diag.getUnresolvedCalls());
            }
            else
            {
                var search = construct("CallerSearch", identity(MANAGER), 100, //$NON-NLS-1$
                    (BooleanSupplier)expired::get);
                List<Object> found = new ArrayList<>();
                assertEquals(0, invoke(tool, "scanCandidateInvocations", module, //$NON-NLS-1$
                    search, false, CALLER, found));
                assertTrue(found.isEmpty());
                assertEquals(true, field(search, "cutShort")); //$NON-NLS-1$
                assertEquals(0, field(search, "unresolved")); //$NON-NLS-1$
                String output = (String)invoke(tool, "formatCallersOutput", MANAGER, NAME, found, 0, //$NON-NLS-1$
                    "the 45s time budget cut the search, so the true number of callers is unknown"); //$NON-NLS-1$
                assertTrue(output, output.contains("**Complete:** no - the 45s time budget")); //$NON-NLS-1$
                assertFalse(output, output.contains("No static callers found.")); //$NON-NLS-1$
            }
        }
    }

    @Test
    public void singleHopReadsMultipleSlicesAndCountsEverySiteBeyondRowLimit() throws Exception
    {
        var resources = new org.eclipse.emf.ecore.resource.impl.ResourceSetImpl();
        List<org.eclipse.core.resources.IFile> files = new ArrayList<>();
        for (int i = 0; i < 26; i++)
        {
            String path = "CommonModules/M" + i + "/Module.bsl";
            Module module = moduleWithCall(managerCall("Documents", "QueryOrder", NAME));
            var statement = BslFactory.eINSTANCE.createSimpleStatement();
            statement.setLeft(managerCall("Документы", "QueryOrder", NAME));
            module.getMethods().get(0).getStatements().add(statement);
            module.eResource().setURI(uri(path));
            resources.getResources().add(module.eResource());
            var file = org.mockito.Mockito.mock(org.eclipse.core.resources.IFile.class);
            org.mockito.Mockito.when(file.getProjectRelativePath()).thenReturn(new org.eclipse.core.runtime.Path(
                "src/" + path));
            files.add(file);
        }
        AtomicInteger slices = new AtomicInteger();
        java.util.function.Consumer<Runnable> readHost = work -> { slices.incrementAndGet(); work.run(); };
        var resolver = new BslCallTargetResolver((access, expired) -> List.of());
        var ctx = context(null, "TestConfiguration", //$NON-NLS-1$
            resources, readHost, resolver);
        var search = construct("CallerSearch", identity(MANAGER), 1,
            (BooleanSupplier)() -> false);
        setField(search, "exactTotal", true); //$NON-NLS-1$
        var tool = tool(resolver);
        List<Object> found = new ArrayList<>();
        invoke(tool, "scanSingleHopCandidates", ctx, files, search, found, new CallGraphTraversal.Diagnostics());
        assertEquals(2, slices.get());
        assertEquals(52, field(search, "totalReferences"));
        assertEquals(1, found.size());
        assertEquals(false, field(search, "cutShort"));
        var expired = construct("CallerSearch", identity(MANAGER), 1,
            (BooleanSupplier)() -> true);
        invoke(tool, "scanSingleHopCandidates", ctx, files, expired, new ArrayList<>(),
            new CallGraphTraversal.Diagnostics());
        assertEquals(2, slices.get());
        assertEquals(true, field(expired, "cutShort"));
    }

    @Test
    public void singleHopCancellationDoesNotBecomeAnEmptyCompleteResult() throws Exception
    {
        var tool = tool(new BslCallTargetResolver((access, expired) -> {
            throw new org.eclipse.core.runtime.OperationCanceledException();
        }));
        var search = construct("CallerSearch", identity(MANAGER), 100,
            (BooleanSupplier)() -> false);
        var failure = assertThrows(java.lang.reflect.InvocationTargetException.class,
            () -> invoke(tool, "scanCandidateInvocations",
                moduleWithCall(managerCall("Documents", "QueryOrder", NAME)), search, false,
                CALLER, new ArrayList<>()));
        assertTrue(failure.getCause() instanceof org.eclipse.core.runtime.OperationCanceledException);
        assertEquals(0, field(search, "unresolved"));
        assertEquals(false, field(search, "cutShort"));
    }

    @Test
    public void singleHopLoadCancellationEscapesItsPartialResultCatch() throws Exception
    {
        var tool = tool(new BslCallTargetResolver((access, expired) -> List.of()));
        var resources = new org.eclipse.emf.ecore.resource.impl.ResourceSetImpl()
        {
            @Override
            public org.eclipse.emf.ecore.resource.Resource getResource(URI uri, boolean load)
            {
                throw new org.eclipse.core.runtime.OperationCanceledException();
            }
        };
        var ctx = context(null, "TestConfiguration", resources,
            (java.util.function.Consumer<Runnable>)Runnable::run, field(field(tool, "service"), "callResolver")); //$NON-NLS-1$
        var diag = new CallGraphTraversal.Diagnostics();
        var failure = assertThrows(java.lang.reflect.InvocationTargetException.class,
            () -> invoke(tool, "loadCandidate", ctx, CALLER, diag));
        assertTrue(failure.getCause() instanceof org.eclipse.core.runtime.OperationCanceledException);
        assertEquals(0, diag.getUnloadableModules());
    }

    /** Modules each with two manager calls of the target, preloaded like the other single-hop tests. */
    private static List<org.eclipse.core.resources.IFile> twoCallModules(
        org.eclipse.emf.ecore.resource.ResourceSet resources, int count)
    {
        List<org.eclipse.core.resources.IFile> files = new ArrayList<>();
        for (int i = 0; i < count; i++)
        {
            String path = "CommonModules/M" + i + "/Module.bsl"; //$NON-NLS-1$ //$NON-NLS-2$
            Module module = moduleWithCall(managerCall("Documents", "QueryOrder", NAME)); //$NON-NLS-1$ //$NON-NLS-2$
            var statement = BslFactory.eINSTANCE.createSimpleStatement();
            statement.setLeft(managerCall("Документы", "QueryOrder", NAME)); //$NON-NLS-1$ //$NON-NLS-2$
            module.getMethods().get(0).getStatements().add(statement);
            module.eResource().setURI(uri(path));
            if (resources != null)
            {
                resources.getResources().add(module.eResource());
            }
            var file = org.mockito.Mockito.mock(org.eclipse.core.resources.IFile.class);
            org.mockito.Mockito.when(file.getProjectRelativePath()).thenReturn(new org.eclipse.core.runtime.Path(
                "src/" + path)); //$NON-NLS-1$
            files.add(file);
        }
        return files;
    }

    @Test
    public void singleHopStopsAtTheModuleWhereTheRowLimitIsReachedAndSaysTheTotalIsALowerBound() throws Exception
    {
        var resources = new org.eclipse.emf.ecore.resource.impl.ResourceSetImpl();
        var files = twoCallModules(resources, 26);
        AtomicInteger slices = new AtomicInteger();
        var resolver = new BslCallTargetResolver((access, expired) -> List.of());
        var ctx = context(null, "TestConfiguration", resources, //$NON-NLS-1$
            (Consumer<Runnable>)work -> { slices.incrementAndGet(); work.run(); }, resolver);
        var tool = tool(resolver);
        var search = construct("CallerSearch", identity(MANAGER), 3, (BooleanSupplier)() -> false); //$NON-NLS-1$
        List<Object> found = new ArrayList<>();
        invoke(tool, "scanSingleHopCandidates", ctx, files, search, found, new CallGraphTraversal.Diagnostics()); //$NON-NLS-1$
        // Two sites per module: the limit of 3 is reached in the second module, the other 24 are not read.
        assertEquals(1, slices.get());
        assertEquals(4, field(search, "totalReferences")); //$NON-NLS-1$
        assertEquals(3, found.size());
        assertEquals(true, field(search, "stoppedAtLimit")); //$NON-NLS-1$
        assertEquals(false, field(search, "cutShort")); //$NON-NLS-1$
        String output = (String)invoke(tool, "formatCallersOutput", MANAGER, NAME, found, 4, "", true); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(output, output.contains("**Total references found:** at least 4")); //$NON-NLS-1$
        assertTrue(output, output.contains("exactTotal=true")); //$NON-NLS-1$
        assertFalse(output, output.contains("showing")); //$NON-NLS-1$
        assertFalse(output, output.contains("**Complete:** no")); //$NON-NLS-1$
    }

    @Test
    public void singleHopReachingTheLimitOnTheLastCandidateReportsAnExactTotal() throws Exception
    {
        var resources = new org.eclipse.emf.ecore.resource.impl.ResourceSetImpl();
        var files = twoCallModules(resources, 2);
        var resolver = new BslCallTargetResolver((access, expired) -> List.of());
        var ctx = context(null, "TestConfiguration", resources, //$NON-NLS-1$
            (Consumer<Runnable>)Runnable::run, resolver);
        var search = construct("CallerSearch", identity(MANAGER), 3, (BooleanSupplier)() -> false); //$NON-NLS-1$
        List<Object> found = new ArrayList<>();
        invoke(tool(resolver), "scanSingleHopCandidates", ctx, files, search, found, //$NON-NLS-1$
            new CallGraphTraversal.Diagnostics());
        assertEquals(4, field(search, "totalReferences")); //$NON-NLS-1$
        assertEquals(3, found.size());
        assertEquals(false, field(search, "stoppedAtLimit")); //$NON-NLS-1$
    }

    @Test
    public void singleHopLimitFilledByTheRevisitStopsBeforeTheNextSlice() throws Exception
    {
        var provisional = com.ditrix.edt.mcp.server.utils.BslCallPreparationTest.call("Unknown"); //$NON-NLS-1$
        provisional.eResource().setURI(uri("CommonModules/F0/Module.bsl")); //$NON-NLS-1$
        var resources = new org.eclipse.emf.ecore.resource.impl.ResourceSetImpl();
        resources.getResources().add(provisional.eResource());
        List<org.eclipse.core.resources.IFile> files = new ArrayList<>();
        // One slice is 25 candidates: the provisional module opens the first, the 26th starts the second.
        for (int i = 0; i <= 25; i++)
        {
            String path = "CommonModules/F" + i + "/Module.bsl"; //$NON-NLS-1$ //$NON-NLS-2$
            if (i > 0)
            {
                Module other = moduleWithCall(variableCall("Other", "Elsewhere")); //$NON-NLS-1$ //$NON-NLS-2$
                other.eResource().setURI(uri(path));
                resources.getResources().add(other.eResource());
            }
            var file = org.mockito.Mockito.mock(org.eclipse.core.resources.IFile.class);
            org.mockito.Mockito.when(file.getProjectRelativePath())
                .thenReturn(new org.eclipse.core.runtime.Path("src/" + path)); //$NON-NLS-1$
            files.add(file);
        }
        var resolver = new BslCallTargetResolver((access, expired) -> List.of());
        var preparation = new java.util.concurrent.atomic.AtomicReference<BslCallPreparation>();
        AtomicInteger slices = new AtomicInteger();
        Consumer<Runnable> host = work -> {
            work.run();
            if (slices.incrementAndGet() == 1)
            {
                // The revisit learns that the provisional call is the target: its row fills the limit.
                com.ditrix.edt.mcp.server.utils.BslCallPreparationTest.supplySemantics(
                    preparation.get(), provisional, identity(OBJECT).uri());
            }
        };
        var ctx = context(null, "TestConfiguration", resources, host, resolver); //$NON-NLS-1$
        preparation.set((BslCallPreparation)field(ctx, "preparation")); //$NON-NLS-1$
        var search = construct("CallerSearch", identity(OBJECT), 1, (BooleanSupplier)() -> false); //$NON-NLS-1$
        List<Object> found = new ArrayList<>();
        invoke(tool(resolver), "scanSingleHopCandidates", ctx, files, search, found, //$NON-NLS-1$
            new CallGraphTraversal.Diagnostics());
        assertEquals("the first slice and its revisit; the second slice is not read", 2, slices.get()); //$NON-NLS-1$
        assertEquals(1, found.size());
        assertEquals(true, field(search, "stoppedAtLimit")); //$NON-NLS-1$
        assertEquals(false, field(search, "cutShort")); //$NON-NLS-1$
    }

    @Test
    public void aShapeMatchThePreparationTurnsDownDoesNotEndTheSearchAtTheLimit() throws Exception
    {
        String calc = "CommonModules/Calc/Module.bsl"; //$NON-NLS-1$
        // First candidate: Calc.Probe1094() matches by its qualifier, but its module waits for preparation.
        var provisional = com.ditrix.edt.mcp.server.utils.BslCallPreparationTest.call("Calc"); //$NON-NLS-1$
        provisional.eResource().setURI(uri("CommonModules/First/Module.bsl")); //$NON-NLS-1$
        // Second candidate: the same call without a node model, so its shape match is final.
        Module later = moduleWithCall(variableCall("Calc", NAME)); //$NON-NLS-1$
        later.eResource().setURI(uri(CALLER));
        var resources = new org.eclipse.emf.ecore.resource.impl.ResourceSetImpl();
        resources.getResources().add(provisional.eResource()); resources.getResources().add(later.eResource());
        List<org.eclipse.core.resources.IFile> files = new ArrayList<>();
        for (String path : List.of("CommonModules/First/Module.bsl", CALLER)) //$NON-NLS-1$
        {
            var file = org.mockito.Mockito.mock(org.eclipse.core.resources.IFile.class);
            org.mockito.Mockito.when(file.getProjectRelativePath())
                .thenReturn(new org.eclipse.core.runtime.Path("src/" + path)); //$NON-NLS-1$
            files.add(file);
        }
        var resolver = new BslCallTargetResolver((access, expired) -> List.of());
        var preparation = new java.util.concurrent.atomic.AtomicReference<BslCallPreparation>();
        AtomicInteger slices = new AtomicInteger();
        Consumer<Runnable> host = work -> {
            work.run();
            if (slices.incrementAndGet() == 1)
            {
                // The revisit learns that the first call targets another module's method.
                com.ditrix.edt.mcp.server.utils.BslCallPreparationTest.supplySemantics(
                    preparation.get(), provisional, identity(OBJECT).uri());
            }
        };
        var ctx = context(null, "TestConfiguration", resources, host, resolver); //$NON-NLS-1$
        preparation.set((BslCallPreparation)field(ctx, "preparation")); //$NON-NLS-1$
        var search = construct("CallerSearch", identity(calc), 1, (BooleanSupplier)() -> false); //$NON-NLS-1$
        List<Object> found = new ArrayList<>();
        invoke(tool(resolver), "scanSingleHopCandidates", ctx, files, search, found, //$NON-NLS-1$
            new CallGraphTraversal.Diagnostics());
        assertEquals(1, found.size());
        assertEquals(CALLER, field(found.get(0), "modulePath")); //$NON-NLS-1$
        assertEquals(1, field(search, "totalReferences")); //$NON-NLS-1$
        assertEquals(false, field(search, "stoppedAtLimit")); //$NON-NLS-1$
    }

    @Test
    public void theWalkContextNeverListsTheLiveResourceSet() throws Exception
    {
        var resources = org.mockito.Mockito.mock(org.eclipse.emf.ecore.resource.ResourceSet.class);
        org.mockito.Mockito.when(resources.getResources())
            .thenThrow(new IllegalStateException("outside a model read")); //$NON-NLS-1$
        var resolver = new BslCallTargetResolver((access, expired) -> List.of());
        var ctx = construct("TransitiveContext", null, "TestConfiguration", resources, //$NON-NLS-1$ //$NON-NLS-2$
            (Consumer<Runnable>)Runnable::run, resolver, List.of());
        assertTrue(((java.util.Set<?>)field(ctx, "initialResources")).isEmpty()); //$NON-NLS-1$
    }

    /** A resource set that parses a module with two manager calls of the target for every URI it does not hold. */
    private static org.eclipse.emf.ecore.resource.ResourceSet loadingResourceSet(
        List<org.eclipse.emf.ecore.resource.Resource> created)
    {
        return new org.eclipse.emf.ecore.resource.impl.ResourceSetImpl()
        {
            @Override
            public org.eclipse.emf.ecore.resource.Resource getResource(URI uri, boolean load)
            {
                var existing = super.getResource(uri, false);
                if (existing != null || !load)
                {
                    return existing;
                }
                // Stands for EDT parsing the module into this set on demand.
                Module module = moduleWithCall(managerCall("Documents", "QueryOrder", NAME)); //$NON-NLS-1$ //$NON-NLS-2$
                var resource = module.eResource();
                resource.setURI(uri);
                getResources().add(resource);
                created.add(resource);
                return resource;
            }
        };
    }

    @Test
    public void candidatesTheWalkLoadedAreUnloadedAndThePreexistingResourcesKept() throws Exception
    {
        Module root = moduleWithCall(managerCall("Documents", "QueryOrder", "Other")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        root.eResource().setURI(uri(MANAGER));
        List<org.eclipse.emf.ecore.resource.Resource> created = new ArrayList<>();
        var resources = loadingResourceSet(created);
        resources.getResources().add(root.eResource());
        var files = twoCallModules(null, 3);
        var resolver = new BslCallTargetResolver((access, expired) -> List.of());
        var ctx = context(null, "TestConfiguration", resources, //$NON-NLS-1$
            (Consumer<Runnable>)Runnable::run, resolver);
        var search = construct("CallerSearch", identity(MANAGER), 100, (BooleanSupplier)() -> false); //$NON-NLS-1$
        List<Object> found = new ArrayList<>();
        invoke(tool(resolver), "scanSingleHopCandidates", ctx, files, search, found, //$NON-NLS-1$
            new CallGraphTraversal.Diagnostics());
        assertEquals(3, created.size());
        assertEquals(3, found.size());
        assertEquals(List.of(root.eResource()), resources.getResources());
        assertFalse(root.eResource().getContents().isEmpty());
        for (var resource : created)
        {
            assertTrue(resource.getContents().isEmpty());
        }
    }

    @Test
    public void transitiveCandidatesTheSliceLoadedAreUnloadedAndThePreexistingResourcesKept() throws Exception
    {
        Module root = moduleWithCall(managerCall("Documents", "QueryOrder", "Other")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        root.eResource().setURI(uri(MANAGER));
        List<org.eclipse.emf.ecore.resource.Resource> created = new ArrayList<>();
        var resources = loadingResourceSet(created);
        resources.getResources().add(root.eResource());
        var resolver = new BslCallTargetResolver((access, expired) -> List.of());
        var ctx = context(null, "TestConfiguration", resources, //$NON-NLS-1$
            (Consumer<Runnable>)Runnable::run, resolver);
        Map<String, Object> found = new HashMap<>();
        assertEquals(false, invoke(tool(resolver), "scanAndPrepareChunk", ctx, twoCallModules(null, 3), //$NON-NLS-1$
            Map.of(CandidateModules.foldCase(NAME), List.of(target(MANAGER))), found,
            new CallGraphTraversal.Diagnostics(), (BooleanSupplier)() -> false));
        assertEquals(3, created.size());
        assertEquals(3, found.size());
        assertEquals(List.of(root.eResource()), resources.getResources());
        assertFalse(root.eResource().getContents().isEmpty());
        for (var resource : created)
        {
            assertTrue(resource.getContents().isEmpty());
        }
    }

    @Test
    public void unloadClearsTheScopesOfEveryWalkLoadedModuleBeforeItsUnloadAndNeverOfAnInitialOne() throws Exception
    {
        var scopes = org.mockito.Mockito.mock(com._1c.g5.v8.dt.bsl.scoping.BslCachedScopeProvider.class);
        var services = org.mockito.Mockito.mock(org.eclipse.xtext.resource.IResourceServiceProvider.class);
        org.mockito.Mockito.when(services.get(com._1c.g5.v8.dt.bsl.scoping.BslCachedScopeProvider.class))
            .thenReturn(scopes);
        List<Module> cleared = new ArrayList<>();
        org.mockito.Mockito.doAnswer(call -> {
            Module module = call.getArgument(0);
            assertNotNull("cleared before the unload detaches it", module.eResource()); //$NON-NLS-1$
            cleared.add(module);
            return null;
        }).when(scopes).clearScopes(org.mockito.ArgumentMatchers.any(Module.class));
        var providers = org.eclipse.xtext.resource.IResourceServiceProvider.Registry.INSTANCE
            .getExtensionToFactoryMap();
        providers.put("scopeclear", services); //$NON-NLS-1$
        try
        {
            var resources = new org.eclipse.emf.ecore.resource.impl.ResourceSetImpl();
            Module initial = moduleIn(resources, "probe:/Initial.scopeclear"); //$NON-NLS-1$
            var resolver = new BslCallTargetResolver((access, expired) -> List.of());
            var ctx = context(null, "TestConfiguration", resources, //$NON-NLS-1$
                (Consumer<Runnable>)Runnable::run, resolver);
            Module first = moduleIn(resources, "probe:/First.scopeclear"); //$NON-NLS-1$
            Module second = moduleIn(resources, "probe:/Second.scopeclear"); //$NON-NLS-1$
            var unload = CandidateModules.class.getDeclaredMethod("unloadWalkResources", ctx.getClass()); //$NON-NLS-1$
            unload.setAccessible(true);
            unload.invoke(null, ctx);
            assertEquals(List.of(first, second), cleared);
            assertEquals(List.of(initial.eResource()), resources.getResources());
            assertFalse(cleared.contains(initial));
        }
        finally
        {
            providers.remove("scopeclear"); //$NON-NLS-1$
        }
    }

    private static Module moduleIn(org.eclipse.emf.ecore.resource.ResourceSet resources, String uri)
    {
        var resource = new org.eclipse.emf.ecore.resource.impl.ResourceImpl(URI.createURI(uri));
        Module module = BslFactory.eINSTANCE.createModule();
        resource.getContents().add(module);
        resources.getResources().add(resource);
        return module;
    }

    @Test
    public void aScopeCacheFailureReachesTheWarningOnEveryCall()
    {
        IllegalStateException failure = new IllegalStateException("no scope provider"); //$NON-NLS-1$
        var services = org.mockito.Mockito.mock(org.eclipse.xtext.resource.IResourceServiceProvider.class);
        org.mockito.Mockito.when(services.get(com._1c.g5.v8.dt.bsl.scoping.BslCachedScopeProvider.class))
            .thenThrow(failure);
        var providers = org.eclipse.xtext.resource.IResourceServiceProvider.Registry.INSTANCE
            .getExtensionToFactoryMap();
        List<Throwable> warnings = new java.util.concurrent.CopyOnWriteArrayList<>();
        providers.put("scopeseam", services); //$NON-NLS-1$
        try
        {
            for (int i = 0; i < 3; i++)
            {
                CandidateModules.clearCachedScopes(URI.createURI("probe:/Module" + i + ".scopeseam"), //$NON-NLS-1$ //$NON-NLS-2$
                    BslFactory.eINSTANCE.createModule(), warnings::add);
                assertEquals("one warning per call", i + 1, warnings.size()); //$NON-NLS-1$
                assertSame(failure, warnings.get(i));
            }
        }
        finally
        {
            providers.remove("scopeseam"); //$NON-NLS-1$
        }
    }

    @Test
    public void aScopeCacheThatCannotBeClearedIsReportedOncePerJvm() throws Exception
    {
        var services = org.mockito.Mockito.mock(org.eclipse.xtext.resource.IResourceServiceProvider.class);
        org.mockito.Mockito.when(services.get(com._1c.g5.v8.dt.bsl.scoping.BslCachedScopeProvider.class))
            .thenThrow(new IllegalStateException("no scope provider")); //$NON-NLS-1$
        var providers = org.eclipse.xtext.resource.IResourceServiceProvider.Registry.INSTANCE
            .getExtensionToFactoryMap();
        var log = org.eclipse.core.runtime.Platform.getLog(
            org.osgi.framework.FrameworkUtil.getBundle(GetMethodCallHierarchyTool.class));
        var messages = new java.util.concurrent.CopyOnWriteArrayList<String>();
        org.eclipse.core.runtime.ILogListener listener = (status, plugin) -> {
            if (status.getMessage().startsWith("BSL scope cache cannot be cleared")) //$NON-NLS-1$
            {
                messages.add(status.getMessage());
            }
        };
        providers.put("scopeprobe", services); //$NON-NLS-1$
        log.addLogListener(listener);
        try
        {
            var clear = CandidateModules.class.getDeclaredMethod("clearCachedScopes", URI.class, //$NON-NLS-1$
                Module.class);
            clear.setAccessible(true);
            for (int i = 0; i < 3; i++)
            {
                clear.invoke(null, URI.createURI("probe:/Module" + i + ".scopeprobe"), //$NON-NLS-1$ //$NON-NLS-2$
                    BslFactory.eINSTANCE.createModule());
            }
            // At most once per JVM: an earlier walk in this JVM may already have taken the one report.
            assertTrue(messages.toString(), messages.size() <= 1);
        }
        finally
        {
            log.removeLogListener(listener);
            providers.remove("scopeprobe"); //$NON-NLS-1$
        }
    }

    @Test
    public void theScopeCacheWarningWritesOneLogEntryForRepeatedFailures()
    {
        IllegalStateException failure = new IllegalStateException("no scope provider"); //$NON-NLS-1$
        var services = org.mockito.Mockito.mock(org.eclipse.xtext.resource.IResourceServiceProvider.class);
        org.mockito.Mockito.when(services.get(com._1c.g5.v8.dt.bsl.scoping.BslCachedScopeProvider.class))
            .thenThrow(failure);
        var providers = org.eclipse.xtext.resource.IResourceServiceProvider.Registry.INSTANCE
            .getExtensionToFactoryMap();
        var log = org.eclipse.core.runtime.Platform.getLog(
            org.osgi.framework.FrameworkUtil.getBundle(GetMethodCallHierarchyTool.class));
        var messages = new java.util.concurrent.CopyOnWriteArrayList<String>();
        org.eclipse.core.runtime.ILogListener listener = (status, plugin) -> {
            if (status.getMessage().startsWith("BSL scope cache cannot be cleared")) //$NON-NLS-1$
            {
                messages.add(status.getMessage());
            }
        };
        providers.put("scopeonce", services); //$NON-NLS-1$
        log.addLogListener(listener);
        try
        {
            // A receiver of its own, so no earlier walk in this JVM has taken its one entry.
            var warning = CandidateModules.scopeCacheFailureWarning();
            for (int i = 0; i < 3; i++)
            {
                CandidateModules.clearCachedScopes(URI.createURI("probe:/Module" + i + ".scopeonce"), //$NON-NLS-1$ //$NON-NLS-2$
                    BslFactory.eINSTANCE.createModule(), warning);
            }
            assertEquals(List.of("BSL scope cache cannot be cleared on this EDT: " + failure), messages); //$NON-NLS-1$
        }
        finally
        {
            log.removeLogListener(listener);
            providers.remove("scopeonce"); //$NON-NLS-1$
        }
    }
}
