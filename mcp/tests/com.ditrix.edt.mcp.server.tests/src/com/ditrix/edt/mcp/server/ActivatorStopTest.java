// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.junit.Test;
import org.osgi.framework.BundleContext;

import com.ditrix.edt.mcp.server.host.HeadlessLifetime;
import com.ditrix.edt.mcp.server.utils.RestartEvidenceSource;

/** Exercises the production shutdown plan through public stop(), without mocking OSGi or starting SWT. */
public class ActivatorStopTest
{
    private static final List<String> STEP_NAMES = List.of(
        "QueryValidationJobs.shutdownShared", "StdioPluginSupport.stop", //$NON-NLS-1$ //$NON-NLS-2$
        "HeadlessLifetime.close", "bridgeRegistration.unregister", //$NON-NLS-1$ //$NON-NLS-2$
        "DedicatedJobRegistry.shutdownAll", "BackgroundJobs.shutdownShared", "McpServer.stop", //$NON-NLS-1$ //$NON-NLS-2$
        "McpCallHistoryFileLog.shutdown", "ListenerDisposables.disposeAll", //$NON-NLS-1$ //$NON-NLS-2$
        "RestartEvidenceSource.close", "EdtServices.dispose", //$NON-NLS-1$ //$NON-NLS-2$
        "StartupOrchestrator.stop", "log stopped"); //$NON-NLS-1$ //$NON-NLS-2$

    @Test
    public void firstStepFailureStillRunsEveryLaterStepAndFrameworkStop() throws Exception
    {
        var visits = new ArrayList<String>();
        var first = new Exception("first"); //$NON-NLS-1$
        var probe = new Probe(visits, null, Map.of("QueryValidationJobs.shutdownShared", first)); //$NON-NLS-1$

        assertSame(first, stopFailure(probe));
        assertCompleteStop(visits);
        assertEquals(0, first.getSuppressed().length);
    }

    @Test
    public void failureInEachProductionActionStillRunsEveryOtherActionExactlyOnce() throws Exception
    {
        for (String name : STEP_NAMES)
        {
            var visits = new ArrayList<String>();
            var failure = new Exception(name);
            var probe = new Probe(visits, null, Map.of(name, failure));

            assertSame(name, failure, stopFailure(probe));
            assertCompleteStop(visits);
            assertEquals(name, 0, failure.getSuppressed().length);
        }
    }

    @Test
    public void severalFailuresAreSuppressedInOrderIncludingFrameworkStop() throws Exception
    {
        var visits = new ArrayList<String>();
        var first = new Exception("first"); //$NON-NLS-1$
        var second = new AssertionError("second"); //$NON-NLS-1$
        var third = new IllegalStateException("third"); //$NON-NLS-1$
        var framework = new Exception("framework"); //$NON-NLS-1$
        var probe = new Probe(visits, framework, Map.of(
            "QueryValidationJobs.shutdownShared", first, //$NON-NLS-1$
            "StdioPluginSupport.stop", second, "EdtServices.dispose", third)); //$NON-NLS-1$ //$NON-NLS-2$

        assertSame(first, stopFailure(probe));
        assertCompleteStop(visits);
        assertArrayEquals(new Throwable[] {second, third, framework}, first.getSuppressed());
    }

    @Test
    public void failuresFromAllProductionActionsAndFrameworkAreRetainedInOrder() throws Exception
    {
        var visits = new ArrayList<String>();
        var failures = new LinkedHashMap<String, Throwable>();
        for (String name : STEP_NAMES) { failures.put(name, new Exception(name)); }
        var framework = new Exception("framework"); //$NON-NLS-1$
        var probe = new Probe(visits, framework, failures);
        Throwable first = failures.get(STEP_NAMES.get(0));
        var later = new ArrayList<>(failures.values());
        later.remove(0);
        later.add(framework);

        assertSame(first, stopFailure(probe));
        assertCompleteStop(visits);
        assertArrayEquals(later.toArray(Throwable[]::new), first.getSuppressed());
    }

    @Test
    public void frameworkFailureAloneIsRethrownAndSingletonIsAlreadyCleared() throws Exception
    {
        var visits = new ArrayList<String>();
        var framework = new Exception("framework"); //$NON-NLS-1$
        var probe = new Probe(visits, framework, Map.of());

        assertSame(framework, stopFailure(probe));
        assertCompleteStop(visits);
        assertEquals(0, framework.getSuppressed().length);
    }

    @Test
    public void errorIsRethrownWithoutWrappingAfterAllSteps() throws Exception
    {
        var visits = new ArrayList<String>();
        var first = new LinkageError("first"); //$NON-NLS-1$
        var later = new Exception("later"); //$NON-NLS-1$
        var probe = new Probe(visits, null, Map.of(
            "StdioPluginSupport.stop", first, "EdtServices.dispose", later)); //$NON-NLS-1$ //$NON-NLS-2$

        assertSame(first, stopFailure(probe));
        assertCompleteStop(visits);
        assertArrayEquals(new Throwable[] {later}, first.getSuppressed());
    }

    @Test
    public void repeatedFailureInstanceDoesNotInterruptCleanupWithSelfSuppression() throws Exception
    {
        var visits = new ArrayList<String>();
        var repeated = new IllegalStateException("same instance"); //$NON-NLS-1$
        var probe = new Probe(visits, repeated, Map.of(
            "StdioPluginSupport.stop", repeated, "EdtServices.dispose", repeated)); //$NON-NLS-1$ //$NON-NLS-2$

        assertSame(repeated, stopFailure(probe));
        assertCompleteStop(visits);
        assertEquals(0, repeated.getSuppressed().length);
    }

    @Test
    public void successfulStopRunsTheLazyProductionPlanInOrderAndClearsSingleton() throws Exception
    {
        var visits = new ArrayList<String>();
        var probe = new Probe(visits, null, Map.of());
        assertEquals(STEP_NAMES, probe.shutdownSteps().stream().map(LifecycleCleanup.Step::name).toList());
        assertEquals(List.of(), visits);
        withSingleton(probe, () -> probe.stop(null));
        assertCompleteStop(visits);
    }

    @Test
    public void failurePreparingTheActionsStillClearsSingletonAndStopsFramework() throws Exception
    {
        var visits = new ArrayList<String>();
        var preparation = new IllegalStateException("preparation"); //$NON-NLS-1$
        var framework = new Exception("framework"); //$NON-NLS-1$
        var probe = new Probe(visits, framework, () -> { throw preparation; });

        assertSame(preparation, stopFailure(probe));
        assertEquals(List.of("super.stop"), visits); //$NON-NLS-1$
        assertArrayEquals(new Throwable[] {framework}, preparation.getSuppressed());
    }

    @Test
    public void everyFailedStepIsLoggedWithItsNameAndOriginalThrowable() throws Exception
    {
        var messages = new ArrayList<String>();
        var errors = new ArrayList<Throwable>();
        var cleanup = new LifecycleCleanup((name, error) -> { messages.add(name); errors.add(error); });
        var first = new Exception("first"); //$NON-NLS-1$
        var second = new AssertionError("second"); //$NON-NLS-1$
        cleanup.run(List.of(
            new LifecycleCleanup.Step("transport", () -> { throw first; }), //$NON-NLS-1$
            new LifecycleCleanup.Step("services", () -> { throw second; }))); //$NON-NLS-1$

        assertSame(first, assertThrows(Exception.class, cleanup::rethrow));
        assertEquals(List.of("Plugin teardown step failed: transport", //$NON-NLS-1$
            "Plugin teardown step failed: services"), messages); //$NON-NLS-1$
        assertEquals(List.of(first, second), errors);
        assertArrayEquals(new Throwable[] {second}, first.getSuppressed());
    }

    @Test
    public void failingLoggerCannotReplaceTheOriginalFailureOrSkipLaterSteps() throws Exception
    {
        var logger = new AssertionError("logger"); //$NON-NLS-1$
        var first = new Exception("first"); //$NON-NLS-1$
        var visits = new ArrayList<String>();
        var cleanup = new LifecycleCleanup((name, error) -> { throw logger; });
        cleanup.run(List.of(step(visits, "transport", first), //$NON-NLS-1$
            step(visits, "services", null))); //$NON-NLS-1$

        assertSame(first, assertThrows(Exception.class, cleanup::rethrow));
        assertEquals(List.of("transport", "services"), visits); //$NON-NLS-1$ //$NON-NLS-2$
        assertArrayEquals(new Throwable[] {logger}, first.getSuppressed());
    }

    @Test
    public void directThrowableFromAStepAlsoKeepsItsIdentity() throws Exception
    {
        var visits = new ArrayList<String>();
        var first = new Throwable("direct throwable"); //$NON-NLS-1$
        var probe = new Probe(visits, null, Map.of("StdioPluginSupport.stop", first)); //$NON-NLS-1$

        assertSame(first, stopFailure(probe));
        assertCompleteStop(visits);
    }

    private static LifecycleCleanup.Step step(List<String> visits, String name, Throwable failure)
    {
        return new LifecycleCleanup.Step(name, action(visits, name, failure));
    }

    private static com.ditrix.edt.mcp.server.utils.RestartEvidenceSource.Step<Exception> action(
        List<String> visits, String name, Throwable failure)
    {
        return () -> {
            visits.add(name);
            if (failure != null) { ActivatorStopTest.<Exception>throwUnchanged(failure); }
        };
    }

    private static Activator.ShutdownActions actions(List<String> visits, Map<String, Throwable> failures)
    {
        return new Activator.ShutdownActions(
            action(visits, "QueryValidationJobs.shutdownShared", //$NON-NLS-1$
                failures.get("QueryValidationJobs.shutdownShared")), //$NON-NLS-1$
            action(visits, "StdioPluginSupport.stop", //$NON-NLS-1$
                failures.get("StdioPluginSupport.stop")), //$NON-NLS-1$
            action(visits, "HeadlessLifetime.close", //$NON-NLS-1$
                failures.get("HeadlessLifetime.close")), //$NON-NLS-1$
            action(visits, "bridgeRegistration.unregister", //$NON-NLS-1$
                failures.get("bridgeRegistration.unregister")), //$NON-NLS-1$
            action(visits, "DedicatedJobRegistry.shutdownAll", //$NON-NLS-1$
                failures.get("DedicatedJobRegistry.shutdownAll")), //$NON-NLS-1$
            action(visits, "BackgroundJobs.shutdownShared", //$NON-NLS-1$
                failures.get("BackgroundJobs.shutdownShared")), //$NON-NLS-1$
            action(visits, "McpServer.stop", failures.get("McpServer.stop")), //$NON-NLS-1$ //$NON-NLS-2$
            action(visits, "McpCallHistoryFileLog.shutdown", //$NON-NLS-1$
                failures.get("McpCallHistoryFileLog.shutdown")), //$NON-NLS-1$
            action(visits, "ListenerDisposables.disposeAll", //$NON-NLS-1$
                failures.get("ListenerDisposables.disposeAll")), //$NON-NLS-1$
            action(visits, "RestartEvidenceSource.close", //$NON-NLS-1$
                failures.get("RestartEvidenceSource.close")), //$NON-NLS-1$
            action(visits, "EdtServices.dispose", failures.get("EdtServices.dispose")), //$NON-NLS-1$ //$NON-NLS-2$
            action(visits, "StartupOrchestrator.stop", //$NON-NLS-1$
                failures.get("StartupOrchestrator.stop")), //$NON-NLS-1$
            action(visits, "log stopped", failures.get("log stopped"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static void assertCompleteStop(List<String> visits)
    {
        var expected = new ArrayList<>(STEP_NAMES);
        expected.add("super.stop"); //$NON-NLS-1$
        assertEquals(expected, visits);
        assertEquals(1, Collections.frequency(visits, "RestartEvidenceSource.close")); //$NON-NLS-1$
    }

    private static Throwable stopFailure(Probe probe) throws Exception
    {
        var failures = new ArrayList<Throwable>();
        withSingleton(probe, () -> failures.add(assertThrows(Throwable.class, () -> probe.stop(null))));
        return failures.get(0);
    }

    private static void withSingleton(Probe probe,
        com.ditrix.edt.mcp.server.utils.RestartEvidenceSource.Step<Exception> action) throws Exception
    {
        Field singleton = Activator.class.getDeclaredField("plugin"); //$NON-NLS-1$
        singleton.setAccessible(true);
        Object previous = singleton.get(null);
        try
        {
            singleton.set(null, probe);
            action.run();
            assertNull(Activator.getDefault());
        }
        finally
        {
            singleton.set(null, previous);
        }
    }

    @SuppressWarnings("unchecked") //$NON-NLS-1$
    private static <E extends Throwable> void throwUnchanged(Throwable failure) throws E
    {
        throw (E) failure;
    }

    private static class Probe extends Activator
    {
        private final List<String> visits;
        private final Throwable frameworkFailure;

        Probe(List<String> visits, Throwable frameworkFailure, Map<String, Throwable> failures)
        {
            this(visits, frameworkFailure, () -> actions(visits, failures));
        }

        Probe(List<String> visits, Throwable frameworkFailure, Supplier<ShutdownActions> actions)
        {
            super(actions);
            this.visits = visits;
            this.frameworkFailure = frameworkFailure;
        }

        @Override void stopFramework(BundleContext context) throws Exception
        {
            visits.add("super.stop"); //$NON-NLS-1$
            assertNull(Activator.getDefault());
            if (frameworkFailure != null) { ActivatorStopTest.<Exception>throwUnchanged(frameworkFailure); }
        }
    }
    @Test public void stopQuiescesSemanticHostBeforeEdtServicesDisposeInBothHostKinds() throws Exception
    {
        var context = org.osgi.framework.FrameworkUtil.getBundle(Activator.class).getBundleContext();
        for (boolean headless : new boolean[] { false, true }) {
            var visited = new ArrayList<String>();
            var activator = new Activator() {
                @Override ShutdownActions defaultShutdownActions() {
                    var production = super.defaultShutdownActions();
                    RestartEvidenceSource.Step<Exception> noop = () -> { };
                    return new ShutdownActions(noop, noop, production.closeHeadless(), production.unregisterBridge(),
                        noop, noop, noop, noop, noop, noop, () -> {
                            assertEquals(List.of("checkpoint"), visited);
                            visited.add("dispose");
                        }, noop, noop);
                }
                @Override void stopFramework(BundleContext ignored) { }
            };
            try (var lifetime = new HeadlessLifetime(java.time.Duration.ZERO, () -> { })) {
                activator.startSemanticBridge(context, headless ? lifetime : null, () -> { }, true);
                var ref = context.getServiceReference(com.ditrix.edt.mcp.server.semantic.api.SemanticHost.class);
                var host = context.getService(ref);
                var lease = host.acquireLease(() -> { });
                host.registerPreDrain(() -> { visited.add("checkpoint"); lease.close(); });
                try {
                    Field singleton = Activator.class.getDeclaredField("plugin");
                    singleton.setAccessible(true);
                    Object previous = singleton.get(null);
                    try { activator.stop(context); }
                    finally { singleton.set(null, previous); }
                    assertEquals(List.of("checkpoint", "dispose"), visited);
                } finally { context.ungetService(ref); }
            }
        }
    }}
