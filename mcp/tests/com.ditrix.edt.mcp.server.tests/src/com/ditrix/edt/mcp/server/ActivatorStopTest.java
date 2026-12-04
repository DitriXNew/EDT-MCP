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
import java.util.List;

import org.junit.Test;
import org.osgi.framework.BundleContext;

/** Exercises the public stop path with named actions, without mocking OSGi or starting SWT. */
public class ActivatorStopTest
{
    @Test
    public void firstStepFailureStillRunsEveryLaterStepAndFrameworkStop() throws Exception
    {
        var visits = new ArrayList<String>();
        var first = new Exception("first"); //$NON-NLS-1$
        var probe = new Probe(visits, null, List.of(
            step(visits, "query", first), step(visits, "transport", null), //$NON-NLS-1$ //$NON-NLS-2$
            step(visits, "listeners", null), step(visits, "services", null))); //$NON-NLS-1$ //$NON-NLS-2$

        assertSame(first, stopFailure(probe));
        assertEquals(List.of("query", "transport", //$NON-NLS-1$ //$NON-NLS-2$
            "listeners", "services", "super.stop"), visits); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(0, first.getSuppressed().length);
    }

    @Test
    public void severalFailuresAreSuppressedInOrderIncludingFrameworkStop() throws Exception
    {
        var visits = new ArrayList<String>();
        var first = new Exception("first"); //$NON-NLS-1$
        var second = new AssertionError("second"); //$NON-NLS-1$
        var third = new IllegalStateException("third"); //$NON-NLS-1$
        var framework = new Exception("framework"); //$NON-NLS-1$
        var probe = new Probe(visits, framework, List.of(
            step(visits, "query", first), step(visits, "transport", second), //$NON-NLS-1$ //$NON-NLS-2$
            step(visits, "history", null), step(visits, "services", third), //$NON-NLS-1$ //$NON-NLS-2$
            step(visits, "orchestrator", null))); //$NON-NLS-1$

        assertSame(first, stopFailure(probe));
        assertEquals(List.of("query", "transport", "history", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "services", "orchestrator", //$NON-NLS-1$ //$NON-NLS-2$
            "super.stop"), visits); //$NON-NLS-1$
        assertArrayEquals(new Throwable[] {second, third, framework}, first.getSuppressed());
    }

    @Test
    public void frameworkFailureAloneIsRethrownAndSingletonIsAlreadyCleared() throws Exception
    {
        var visits = new ArrayList<String>();
        var framework = new Exception("framework"); //$NON-NLS-1$
        var probe = new Probe(visits, framework, List.of(step(visits, "services", null))); //$NON-NLS-1$

        assertSame(framework, stopFailure(probe));
        assertEquals(List.of("services", "super.stop"), visits); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(0, framework.getSuppressed().length);
    }

    @Test
    public void errorIsRethrownWithoutWrappingAfterAllSteps() throws Exception
    {
        var visits = new ArrayList<String>();
        var first = new LinkageError("first"); //$NON-NLS-1$
        var later = new Exception("later"); //$NON-NLS-1$
        var probe = new Probe(visits, null, List.of(
            step(visits, "transport", first), step(visits, "services", later))); //$NON-NLS-1$ //$NON-NLS-2$

        assertSame(first, stopFailure(probe));
        assertEquals(List.of("transport", "services", "super.stop"), visits); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertArrayEquals(new Throwable[] {later}, first.getSuppressed());
    }

    @Test
    public void repeatedFailureInstanceDoesNotInterruptCleanupWithSelfSuppression() throws Exception
    {
        var visits = new ArrayList<String>();
        var repeated = new IllegalStateException("same instance"); //$NON-NLS-1$
        var probe = new Probe(visits, repeated, List.of(
            step(visits, "transport", repeated), step(visits, "services", repeated), //$NON-NLS-1$ //$NON-NLS-2$
            step(visits, "orchestrator", null))); //$NON-NLS-1$

        assertSame(repeated, stopFailure(probe));
        assertEquals(List.of("transport", "services", //$NON-NLS-1$ //$NON-NLS-2$
            "orchestrator", "super.stop"), visits); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(0, repeated.getSuppressed().length);
    }

    @Test
    public void successfulStopKeepsOrderAndClearsSingleton() throws Exception
    {
        var visits = new ArrayList<String>();
        var probe = new Probe(visits, null, List.of(
            step(visits, "transport", null), step(visits, "services", null))); //$NON-NLS-1$ //$NON-NLS-2$
        withSingleton(probe, () -> probe.stop(null));
        assertEquals(List.of("transport", "services", "super.stop"), visits); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void failurePreparingTheStepsStillClearsSingletonAndStopsFramework() throws Exception
    {
        var visits = new ArrayList<String>();
        var preparation = new IllegalStateException("preparation"); //$NON-NLS-1$
        var framework = new Exception("framework"); //$NON-NLS-1$
        var probe = new Probe(visits, framework, List.of()) {
            @Override List<LifecycleCleanup.Step> shutdownSteps() { throw preparation; }
        };

        assertSame(preparation, stopFailure(probe));
        assertEquals(List.of("super.stop"), visits); //$NON-NLS-1$
        assertArrayEquals(new Throwable[] {framework}, preparation.getSuppressed());
    }

    @Test
    public void productionStepOrderMatchesTheExistingOwnershipBoundaries()
    {
        assertEquals(List.of(
            "QueryValidationJobs.shutdownShared", "StdioPluginSupport.stop", //$NON-NLS-1$ //$NON-NLS-2$
            "HeadlessLifetime.close", "bridgeRegistration.unregister", //$NON-NLS-1$ //$NON-NLS-2$
            "BackgroundJobs.shutdownShared", "McpServer.stop", //$NON-NLS-1$ //$NON-NLS-2$
            "McpCallHistoryFileLog.shutdown", "ListenerDisposables.disposeAll", //$NON-NLS-1$ //$NON-NLS-2$
            "RestartEvidenceSource.close", "EdtServices.dispose", //$NON-NLS-1$ //$NON-NLS-2$
            "StartupOrchestrator.stop", "log stopped"), //$NON-NLS-1$ //$NON-NLS-2$
            new Activator().shutdownSteps().stream().map(LifecycleCleanup.Step::name).toList());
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
        var probe = new Probe(visits, null, List.of(
            step(visits, "transport", first), step(visits, "services", null))); //$NON-NLS-1$ //$NON-NLS-2$

        assertSame(first, stopFailure(probe));
        assertEquals(List.of("transport", "services", "super.stop"), visits); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private static LifecycleCleanup.Step step(List<String> visits, String name, Throwable failure)
    {
        return new LifecycleCleanup.Step(name, () -> {
            visits.add(name);
            if (failure != null) { ActivatorStopTest.<Exception>throwUnchanged(failure); }
        });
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
        private final List<LifecycleCleanup.Step> steps;

        Probe(List<String> visits, Throwable frameworkFailure, List<LifecycleCleanup.Step> steps)
        {
            this.visits = visits;
            this.frameworkFailure = frameworkFailure;
            this.steps = steps;
        }

        @Override List<LifecycleCleanup.Step> shutdownSteps() { return steps; }

        @Override void stopFramework(BundleContext context) throws Exception
        {
            visits.add("super.stop"); //$NON-NLS-1$
            assertNull(Activator.getDefault());
            if (frameworkFailure != null) { ActivatorStopTest.<Exception>throwUnchanged(frameworkFailure); }
        }
    }
}
