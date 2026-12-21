// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.JobChangeAdapter;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IncrementalProjectBuilder;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.Rule;
import org.junit.Test;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com._1c.g5.v8.derived.IDerivedDataManager;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.SavedToolsAndHistory;
import com.ditrix.edt.mcp.server.dispatch.McpProtocolHandler;
import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.BuildUtils;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.ProjectRevalidationJobs;
import com.ditrix.edt.mcp.server.utils.SkippedChecks;
import com.e1c.g5.dt.core.api.dependencies.IDependenciesManager;
import com.e1c.g5.v8.dt.check.ICheckScheduler;

/** Exercises the real owner pipeline, including both platform branches, without an EDT workspace. */
public class RevalidateObjectsJobTest
{
    @Rule
    public final SavedToolsAndHistory savedTools = new SavedToolsAndHistory();

    @Test
    public void pendingAndTerminalKeepMarkdownWireContract() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.holdResolution = true;
            McpToolRegistry registry = McpToolRegistry.getInstance();
            registry.clear();
            registry.register(f.tool);
            registry.register(new GetJobStatusTool(f.jobs));
            McpProtocolHandler handler = new McpProtocolHandler();
            String request = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{" //$NON-NLS-1$
                + "\"name\":\"revalidate_objects\",\"arguments\":{\"projectName\":\"Test\",\"waitSeconds\":0}}}"; //$NON-NLS-1$
            com.google.gson.JsonObject result = com.google.gson.JsonParser.parseString(handler.processRequest(request))
                .getAsJsonObject().getAsJsonObject("result"); //$NON-NLS-1$
            assertFalse(result.toString(), result.has("structuredContent")); //$NON-NLS-1$
            com.google.gson.JsonObject item = result.getAsJsonArray("content").get(0).getAsJsonObject(); //$NON-NLS-1$
            assertEquals("resource", item.get("type").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("text/markdown", item.getAsJsonObject("resource").get("mimeType").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            String id = jobId(item.getAsJsonObject("resource").get("text").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            f.releaseResolution.countDown();
            f.done(id);
            String polled = handler.processRequest("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\"," //$NON-NLS-1$
                + "\"params\":{\"name\":\"get_job_status\",\"arguments\":{\"jobId\":\"" + id + "\"}}}"); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(polled, polled.contains("# Background job: done")); //$NON-NLS-1$
            assertTrue(polled, polled.contains("# Full project revalidation completed")); //$NON-NLS-1$
        }
    }

    @Test
    public void simultaneousCallsAdmitOneOwnerAtomically() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.holdResolution = true;
            java.util.concurrent.ExecutorService callers = java.util.concurrent.Executors.newFixedThreadPool(2);
            CountDownLatch start = new CountDownLatch(1);
            try
            {
                java.util.concurrent.Callable<String> call = () -> { start.await(); return f.call("0", null); }; //$NON-NLS-1$
                java.util.concurrent.Future<String> first = callers.submit(call);
                java.util.concurrent.Future<String> second = callers.submit(call);
                start.countDown();
                String a = first.get(5, TimeUnit.SECONDS);
                String b = second.get(5, TimeUnit.SECONDS);
                String pending = a.startsWith("---") ? a : b; //$NON-NLS-1$
                String refused = a.startsWith("---") ? b : a; //$NON-NLS-1$
                String id = jobId(pending);
                assertTrue(refused, refused.contains("\"success\":false")); //$NON-NLS-1$
                assertTrue(refused, refused.contains(id));
                f.releaseResolution.countDown();
                f.done(id);
                assertEquals(1, f.resolutionCalls.get());
            }
            finally
            {
                callers.shutdownNow();
                assertTrue(callers.awaitTermination(5, TimeUnit.SECONDS));
            }
        }
    }

    @Test
    public void targetedServiceRefusalStillHoldsOwnerUntilBuildsDrain() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.serviceError = "{\"success\":false,\"error\":\"Scheduler unavailable; retry after EDT starts\"}"; //$NON-NLS-1$
            f.holdSettlement = true;
            String id = jobId(f.call("0", List.of("Catalog.Products"))); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(f.settling.await(5, TimeUnit.SECONDS));
            assertTrue(f.call("0", null).contains(id)); //$NON-NLS-1$
            f.releaseSettlement.countDown();
            assertEquals(f.serviceError, f.done(id).getResult());
            verify(f.scheduler, never()).scheduleValidation(any(), any(), any(), any());
        }
    }

    @Test
    public void zeroWaitFullReturnsIdentityThenPollingRetainsExactResult() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.holdResolution = true;
            String pending = f.call("0", null); //$NON-NLS-1$
            String id = jobId(pending);
            assertTrue(f.resolving.await(5, TimeUnit.SECONDS));
            assertTrue(pending.contains("status: running")); //$NON-NLS-1$
            assertTrue(pending.contains("# Background job: running")); //$NON-NLS-1$
            assertTrue(pending.contains("get_job_status")); //$NON-NLS-1$
            assertEquals("revalidate_objects", f.jobs.get(id).getOwningTool()); //$NON-NLS-1$
            f.releaseResolution.countDown();
            String expected = "---\ntool: revalidate_objects\nstatus: success\nproject: Test\nmode: full\n---\n" //$NON-NLS-1$
                + "# Full project revalidation completed\n\n- Project: Test\n"; //$NON-NLS-1$
            assertEquals(expected, f.done(id).getResult());
            String polled = new GetJobStatusTool(f.jobs).execute(Map.of("jobId", id, "waitSeconds", "0")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertTrue(polled, polled.startsWith("# Background job: done")); //$NON-NLS-1$
            assertTrue(polled, polled.contains("## Result\n\n" + expected)); //$NON-NLS-1$
            assertEquals(List.of("resolve", "refresh", "build", "join", "probe"), f.events); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        }
    }

    @Test
    public void zeroWaitTargetedRunsReadonlyLookupAndSchedulesOnlyPersistentIds() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.holdResolution = true;
            IBmObject transientObject = mock(IBmObject.class);
            when(f.tx.getTopObjectByFqn("Catalog.Transient")).thenReturn(transientObject); //$NON-NLS-1$
            String id = jobId(f.call("0", List.of("Catalog.Products", "Catalog.Absent", "Catalog.Transient"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            f.releaseResolution.countDown();
            String result = String.valueOf(f.done(id).getResult());
            assertTrue(result, result.contains("objectsRequested: 3")); //$NON-NLS-1$
            assertTrue(result, result.contains("objectsFound: 1")); //$NON-NLS-1$
            assertTrue(result, result.contains("## Not found (1)")); //$NON-NLS-1$
            assertTrue(result, result.contains("Catalog.Absent")); //$NON-NLS-1$
            assertTrue(result, result.contains("## Skipped (no persistent id) (1)")); //$NON-NLS-1$
            assertTrue(result, result.contains("Catalog.Transient")); //$NON-NLS-1$
            verify(f.scheduler).scheduleValidation(eq(f.project), eq(java.util.Collections.emptySet()),
                eq(List.of(Long.valueOf(17))), any());
            verify(f.project, never()).build(anyInt(), any());
            verify(f.model).executeReadonlyTask(any());
            verify(f.model, never()).execute(any());
            assertEquals(List.of("resolve", "refresh", "services", "lookup", "schedule", "join", "probe"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
                f.events);
        }
    }

    private static final SkippedChecks SETTING_ON = new SkippedChecks(false, List.of("Test")); //$NON-NLS-1$

    private static final SkippedChecks JVM_FLAG = new SkippedChecks(true, List.of());

    @Test
    public void aNamedObjectIsCheckedInSpiteOfTheProjectSetting() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.skippedChecks = SETTING_ON;
            when(f.derivedData.isComputed(anyLong(), anyCollection())).thenReturn(true);
            String result = f.call("45", List.of("Catalog.Products")); //$NON-NLS-1$ //$NON-NLS-2$

            verify(f.scheduler).permitDeactivatedCheckRequest(17L, f.project);
            assertTrue(result, result.contains("checks: namedObjectsOnly\n")); //$NON-NLS-1$
            assertTrue(result, result.contains("## Validated (1)")); //$NON-NLS-1$
            assertTrue(result, result.contains("Only the validated objects, their own forms and modules were checked: " //$NON-NLS-1$
                + SETTING_ON.cause() + '.'));
            assertEquals("the refreshed files are loaded before the permitted check is scheduled", //$NON-NLS-1$
                List.of("resolve", "refresh", "join", "probe", "services", "lookup", "schedule", "join", "probe"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$
                f.events);
        }
    }

    @Test
    public void anObjectEdtStillSkippedIsNotListedAsValidated() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.skippedChecks = SETTING_ON;
            String result = f.call("45", List.of("Catalog.Products", "Catalog.Absent")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

            assertTrue(result, result.contains("checks: skipped\n")); //$NON-NLS-1$
            assertTrue(result, result.contains("# Nothing was re-checked\n")); //$NON-NLS-1$
            assertTrue(result, result.contains("EDT skipped the checks: " + SETTING_ON.cause() + '.')); //$NON-NLS-1$
            assertTrue(result, result.contains("## Not checked (1)")); //$NON-NLS-1$
            assertTrue(result, result.contains("## Not found (1)")); //$NON-NLS-1$
            assertFalse(result, result.contains("## Validated")); //$NON-NLS-1$
        }
    }

    @Test
    public void theJvmFlagLetsNoNamedObjectThrough() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.skippedChecks = JVM_FLAG;
            when(f.derivedData.isComputed(anyLong(), anyCollection())).thenReturn(true);
            String result = f.call("45", List.of("Catalog.Products")); //$NON-NLS-1$ //$NON-NLS-2$

            verify(f.scheduler, never()).permitDeactivatedCheckRequest(any(), any());
            assertTrue(result, result.contains("EDT skipped the checks: " + JVM_FLAG.cause() + '.')); //$NON-NLS-1$
            assertTrue(result, result.contains("## Not checked (1)")); //$NON-NLS-1$
            assertFalse(result, result.contains("## Validated")); //$NON-NLS-1$
        }
    }

    @Test
    public void aFullRevalidationOfASkippedProjectSaysNothingWasReChecked() throws Exception
    {
        for (SkippedChecks skipped : List.of(SETTING_ON, JVM_FLAG))
        {
            try (Fixture f = new Fixture())
            {
                f.skippedChecks = skipped;
                String result = f.call("45", null); //$NON-NLS-1$

                verify(f.project).build(eq(IncrementalProjectBuilder.INCREMENTAL_BUILD), any());
                verify(f.scheduler, never()).permitDeactivatedCheckRequest(any(), any());
                assertTrue(result, result.contains("checks: skipped\n")); //$NON-NLS-1$
                assertTrue(result, result.contains("Nothing was re-checked: " + skipped.cause() + '.')); //$NON-NLS-1$
                assertFalse(result, result.contains("revalidation completed")); //$NON-NLS-1$
            }
        }
    }

    @Test
    public void fastFullWorkKeepsInlineMarkdownAtDefaultAndUpperBoundary() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            for (String wait : new String[] {null, "45"}) //$NON-NLS-1$
            {
                String result = f.call(wait, null);
                assertTrue(result, result.contains("# Full project revalidation completed")); //$NON-NLS-1$
                assertFalse(result, result.contains("jobId:")); //$NON-NLS-1$
                f.barrier();
            }
        }
    }

    @Test
    public void fastTargetedWorkPreservesBilingualTypeNamesAndRejectsSynonyms() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            IBmObject cyrillic = mock(IBmObject.class);
            when(cyrillic.bmGetId()).thenReturn(18L);
            when(f.tx.getTopObjectByFqn("Catalog.Товар")).thenReturn(cyrillic); //$NON-NLS-1$
            String result = f.call("45", List.of("Catalog.Товар", "Справочник.Товар", "Catalog.Product synonym")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            assertTrue(result, result.contains("objectsFound: 2")); //$NON-NLS-1$
            assertTrue(result, result.contains("## Validated (2)")); //$NON-NLS-1$
            assertTrue(result, result.contains("## Not found (1)")); //$NON-NLS-1$
            assertTrue(result, result.contains("Catalog.Product synonym")); //$NON-NLS-1$
            verify(f.tx, times(2)).getTopObjectByFqn("Catalog.Товар"); //$NON-NLS-1$
            assertFalse(result, result.contains("jobId:")); //$NON-NLS-1$
        }
    }

    @Test
    public void invalidWaitRefusesBeforeResolutionOrSubmission() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            for (String value : new String[] {"-1", "46", "0.5", "2147483648", "no", "null", "", "true"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
            {
                String result = f.call(value, null);
                assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
                assertTrue(result, result.contains("integer from 0 to 45")); //$NON-NLS-1$
                assertTrue(result, result.contains("Pass 0")); //$NON-NLS-1$
            }
            assertEquals(0, f.resolutionCalls.get());
            assertTrue(f.jobs.running().isEmpty());
            verify(f.project, never()).refreshLocal(anyInt(), any());
        }
    }

    @Test
    public void duplicateAcrossInstancesAndModesReturnsOriginalIdUntilSettlement() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.holdSettlement = true;
            String id = jobId(f.call("0", null)); //$NON-NLS-1$
            assertTrue(f.settling.await(5, TimeUnit.SECONDS));
            RevalidateObjectsTool second = new RevalidateObjectsTool(f.admission, f);
            String duplicate = second.execute(Map.of("projectName", "Test", "objects", "[\"Catalog.Products\"]", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                "waitSeconds", "0")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(duplicate, duplicate.contains("\"success\":false")); //$NON-NLS-1$
            assertTrue(duplicate, duplicate.contains(id));
            assertEquals(1, f.resolutionCalls.get());
            f.releaseSettlement.countDown();
            f.done(id);
            f.barrier();
            assertTrue(f.call("45", List.of("Catalog.Products")).contains("mode: objects")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
    }

    @Test
    public void distinctProjectIsAdmittedWhileFirstProjectWaits() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.holdResolution = true;
            String first = jobId(f.call("0", null)); //$NON-NLS-1$
            String second = jobId(f.tool.execute(Map.of("projectName", "Other", "waitSeconds", "0"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            assertNotEquals(first, second);
            f.releaseResolution.countDown();
            f.done(first);
            f.done(second);
        }
    }

    @Test
    public void queuedCancellationNeverResolvesOrHandsWorkToEdt() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            CountDownLatch occupied = new CountDownLatch(1);
            f.jobs.start("occupy", Long.MAX_VALUE, "", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
                occupied.countDown();
                f.releaseResolution.await();
                return "released"; //$NON-NLS-1$
            });
            assertTrue(occupied.await(5, TimeUnit.SECONDS));
            String id = jobId(f.call("0", null)); //$NON-NLS-1$
            assertEquals(BackgroundJobs.CancellationOutcome.CANCELLED, f.jobs.cancel(id).getOutcome());
            f.releaseResolution.countDown();
            f.barrier();
            assertEquals(0, f.resolutionCalls.get());
            verify(f.project, never()).refreshLocal(anyInt(), any());
        }
    }

    @Test
    public void cancellationWinningResolutionRacePreventsRefreshAndKeepsAdmissionUntilWorkerExits() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.holdResolution = true;
            String id = jobId(f.call("0", null)); //$NON-NLS-1$
            assertTrue(f.resolving.await(5, TimeUnit.SECONDS));
            assertEquals(BackgroundJobs.CancellationOutcome.CANCELLED, f.jobs.cancel(id).getOutcome());
            assertTrue(f.jobs.get(id).isClaimed());
            assertTrue(f.call("0", null).contains(id)); //$NON-NLS-1$
            f.releaseResolution.countDown();
            f.barrier();
            verify(f.project, never()).refreshLocal(anyInt(), any());
            assertEquals(BackgroundJobs.Status.CANCELLED, f.jobs.get(id).getStatus());
        }
    }

    @Test
    public void cancellationAfterHandoffDoesNotCancelSharedValidationOrReleaseProject() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.holdSettlement = true;
            String id = jobId(f.call("0", null)); //$NON-NLS-1$
            assertTrue(f.settling.await(5, TimeUnit.SECONDS));
            assertEquals(BackgroundJobs.CancellationOutcome.ALREADY_COMMITTED, f.jobs.cancel(id).getOutcome());
            assertEquals(BackgroundJobs.Status.RUNNING, f.jobs.get(id).getStatus());
            assertTrue(f.call("0", List.of("Catalog.Products")).contains(id)); //$NON-NLS-1$ //$NON-NLS-2$
            f.releaseSettlement.countDown();
            assertTrue(String.valueOf(f.done(id).getResult()).contains("status: success")); //$NON-NLS-1$
        }
    }

    @Test
    public void pendingBuildAndDerivedDataCannotBecomePrematureSuccess() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.builds.add(BuildUtils.BuildWait.TIMED_OUT);
            f.validations.add(BuildUtils.Validation.PENDING);
            String result = f.call("45", null); //$NON-NLS-1$
            assertTrue(result, result.contains("status: success")); //$NON-NLS-1$
            assertEquals(List.of("resolve", "refresh", "build", "join", "pause", "join", "probe", "pause", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
                "join", "probe"), f.events); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void unobservableDerivedDataIsRetainedAsDomainRefusal() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.validations.add(BuildUtils.Validation.UNKNOWN);
            f.holdResolution = true;
            String id = jobId(f.call("0", null)); //$NON-NLS-1$
            f.releaseResolution.countDown();
            String result = String.valueOf(f.done(id).getResult());
            assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
            assertTrue(result, result.contains("unobservable")); //$NON-NLS-1$
            assertFalse(result, result.contains("revalidation completed")); //$NON-NLS-1$
            String poll = new GetJobStatusTool(f.jobs).execute(Map.of("jobId", id, "waitSeconds", "0")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertTrue(poll, poll.contains(result));
        }
    }

    @Test
    public void failedBuildDrainsBeforeReturningRefusal() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.builds.add(BuildUtils.BuildWait.FAILED);
            String result = f.call("45", null); //$NON-NLS-1$
            assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
            assertTrue(result, result.contains("project build failed")); //$NON-NLS-1$
            assertEquals(List.of("resolve", "refresh", "build", "join", "pause", "join", "probe"), f.events); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
        }
    }

    @Test
    public void suspendedBuildCannotHoldCommittedOwnerBeyondItsBudget() throws Exception
    {
        assertSettlementDeadline(BuildUtils.BuildWait.SUSPENDED, BuildUtils.Validation.VALIDATED);
    }

    @Test
    public void pendingDerivedDataCannotHoldCommittedOwnerBeyondItsBudget() throws Exception
    {
        assertSettlementDeadline(BuildUtils.BuildWait.DRAINED, BuildUtils.Validation.PENDING);
    }

    @Test
    public void settlementDeadlinePreservesAnEarlierTargetedRefusal() throws Exception
    {
        try (Fixture f = new Fixture(2000))
        {
            f.serviceError = "{\"success\":false,\"error\":\"Scheduler unavailable; retry after EDT starts\"}"; //$NON-NLS-1$
            f.repeatedValidation = BuildUtils.Validation.PENDING;
            String result = f.call("45", List.of("Catalog.Products")); //$NON-NLS-1$ //$NON-NLS-2$
            com.google.gson.JsonObject error = com.google.gson.JsonParser.parseString(result).getAsJsonObject();
            assertTrue(result, error.get("mutationOutcomeUnknown").getAsBoolean()); //$NON-NLS-1$
            assertEquals("PENDING", error.get("validation").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("DRAINED", error.get("buildWait").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(error.has("derivedData")); //$NON-NLS-1$
            assertEquals(com.google.gson.JsonParser.parseString(f.serviceError), error.get("operationError")); //$NON-NLS-1$
        }
    }

    private static void assertSettlementDeadline(BuildUtils.BuildWait build, BuildUtils.Validation validation)
        throws Exception
    {
        try (Fixture f = new Fixture(2000))
        {
            f.holdSettlement = true;
            f.repeatedBuild = build;
            f.repeatedValidation = validation;
            String id = jobId(f.call("0", null)); //$NON-NLS-1$
            assertTrue(f.settling.await(5, TimeUnit.SECONDS));
            assertEquals(BackgroundJobs.CancellationOutcome.ALREADY_COMMITTED, f.jobs.cancel(id).getOutcome());
            assertTrue(f.call("0", null).contains(id)); //$NON-NLS-1$
            f.releaseSettlement.countDown();
            String result = String.valueOf(f.done(id).getResult());
            assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"mutationOutcomeUnknown\":true")); //$NON-NLS-1$
            com.google.gson.JsonObject error = com.google.gson.JsonParser.parseString(result).getAsJsonObject();
            assertEquals(build.name(), error.get("buildWait").getAsString()); //$NON-NLS-1$
            if (build == BuildUtils.BuildWait.DRAINED)
            {
                assertEquals(validation.name(), error.get("validation").getAsString()); //$NON-NLS-1$
            }
            else
            {
                assertFalse(error.has("validation")); //$NON-NLS-1$
                assertFalse(f.events.contains("probe")); //$NON-NLS-1$
            }
            assertFalse(error.has("derivedData")); //$NON-NLS-1$
            assertTrue(result, result.contains("deadline expired")); //$NON-NLS-1$
            assertTrue(result, result.contains("no shared jobs were cancelled")); //$NON-NLS-1$
            f.barrier();
            assertFalse(f.jobs.get(id).isClaimed());
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (f.jobs.get(id).isSlotHeld() && System.nanoTime() < deadline)
            {
                java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
            }
            assertFalse(f.jobs.get(id).isSlotHeld());
            f.repeatedBuild = BuildUtils.BuildWait.DRAINED;
            f.repeatedValidation = BuildUtils.Validation.VALIDATED;
            assertTrue(f.call("45", null).contains("status: success")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void settlementDeadlineReportsOnlyObservedBuildWhenValidationWasNeverProbed() throws Exception
    {
        for (BuildUtils.BuildWait build : List.of(BuildUtils.BuildWait.SUSPENDED, BuildUtils.BuildWait.TIMED_OUT))
        {
            try (Fixture f = new Fixture())
            {
                f.repeatedBuild = build;
                com.google.gson.JsonObject error = settlementWithPasses(f, 1);
                assertEquals(build.name(), error.get("buildWait").getAsString()); //$NON-NLS-1$
                assertFalse(error.has("validation")); //$NON-NLS-1$
                assertFalse(error.has("derivedData")); //$NON-NLS-1$
                assertFalse(error.has("projectBuildFailed")); //$NON-NLS-1$
                assertFalse(f.events.contains("probe")); //$NON-NLS-1$
            }
        }
    }

    @Test
    public void settlementDeadlineBeforeFirstJoinDoesNotInventAnyObservation() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            com.google.gson.JsonObject error = settlementWithPasses(f, 0);
            assertFalse(error.has("buildWait")); //$NON-NLS-1$
            assertFalse(error.has("validation")); //$NON-NLS-1$
            assertFalse(error.has("derivedData")); //$NON-NLS-1$
            assertFalse(f.events.contains("join")); //$NON-NLS-1$
            assertFalse(f.events.contains("probe")); //$NON-NLS-1$
        }
    }

    @Test
    public void settlementDeadlineKeepsLatestBuildAndEarlierValidationObservations() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.builds.add(BuildUtils.BuildWait.DRAINED);
            f.repeatedBuild = BuildUtils.BuildWait.SUSPENDED;
            f.repeatedValidation = BuildUtils.Validation.PENDING;
            com.google.gson.JsonObject error = settlementWithPasses(f, 2);
            assertEquals("SUSPENDED", error.get("buildWait").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("PENDING", error.get("validation").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(error.has("derivedData")); //$NON-NLS-1$
            assertEquals(1L, f.events.stream().filter("probe"::equals).count()); //$NON-NLS-1$
        }
    }

    @Test
    public void settlementDeadlineRetainsAnObservedFailureAfterTheBuildQueueDrains() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.builds.add(BuildUtils.BuildWait.FAILED);
            f.repeatedValidation = BuildUtils.Validation.PENDING;
            com.google.gson.JsonObject error = settlementWithPasses(f, 2);
            assertEquals("DRAINED", error.get("buildWait").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("PENDING", error.get("validation").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(error.get("projectBuildFailed").getAsBoolean()); //$NON-NLS-1$
        }
    }

    @Test
    public void terminalRefusalsReportTheActualValidationAndBuildFailure() throws Exception
    {
        for (BuildUtils.Validation validation : List.of(BuildUtils.Validation.UNKNOWN, BuildUtils.Validation.VALIDATED))
        {
            try (Fixture f = new Fixture())
            {
                f.builds.add(BuildUtils.BuildWait.FAILED);
                f.repeatedValidation = validation;
                com.google.gson.JsonObject error = settlementWithPasses(f, 2);
                assertEquals("DRAINED", error.get("buildWait").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
                assertEquals(validation.name(), error.get("validation").getAsString()); //$NON-NLS-1$
                assertTrue(error.get("projectBuildFailed").getAsBoolean()); //$NON-NLS-1$
                assertEquals(validation == BuildUtils.Validation.UNKNOWN,
                    error.has("mutationOutcomeUnknown")); //$NON-NLS-1$
                assertFalse(error.has("derivedData")); //$NON-NLS-1$
            }
        }
    }

    /** Script the reporter's budget at pause boundaries; no wall-clock deadline or production hook. */
    private static com.google.gson.JsonObject settlementWithPasses(Fixture f, int passes) throws Exception
    {
        AtomicInteger remaining = new AtomicInteger(passes);
        f.afterPause = remaining::decrementAndGet;
        ProgressReporter reporter = new ProgressReporter()
        {
            @Override public void add(String message) { }
            @Override public boolean tryCommit() { return true; }
            @Override public boolean isCancellationRequested() { return false; }
            @Override public long remainingMillis() { return remaining.get() > 0 ? 1000L : 0L; }
        };
        var run = RevalidateObjectsTool.class.getDeclaredMethod("runRevalidation", //$NON-NLS-1$
            String.class, List.class, ProgressReporter.class);
        run.setAccessible(true);
        String result = (String)run.invoke(f.tool, "Test", List.of(), reporter); //$NON-NLS-1$
        com.google.gson.JsonObject error = com.google.gson.JsonParser.parseString(result).getAsJsonObject();
        assertFalse(result, error.get("success").getAsBoolean()); //$NON-NLS-1$
        return error;
    }

    @Test
    public void resolutionFailureIsPreservedAndReservationAllowsRetry() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.refusal = "Project not found: Test. Use list_projects to see available projects."; //$NON-NLS-1$
            String result = f.call("45", null); //$NON-NLS-1$
            assertTrue(result, result.contains(f.refusal));
            f.barrier();
            f.refusal = null;
            assertTrue(f.call("45", null).contains("status: success")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void registryRejectionIsActionableWithoutStartingWork() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.jobs.close();
            String result = f.call("0", null); //$NON-NLS-1$
            assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
            assertTrue(result, result.contains("get_job_status")); //$NON-NLS-1$
            assertEquals(0, f.resolutionCalls.get());
        }
    }

    @Test
    public void settlementRuntimeFailureKeepsPriorOperationErrorAndObservedFacts() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.serviceError = "{\"success\":false,\"error\":\"Scheduler unavailable\"}"; //$NON-NLS-1$
            f.repeatedValidation = BuildUtils.Validation.PENDING;
            f.afterPause = () -> { throw new IllegalStateException("job manager unavailable"); }; //$NON-NLS-1$
            String result = f.call("45", List.of("Catalog.Products")); //$NON-NLS-1$ //$NON-NLS-2$
            var error = com.google.gson.JsonParser.parseString(result).getAsJsonObject();
            assertTrue(result, error.get("mutationOutcomeUnknown").getAsBoolean()); //$NON-NLS-1$
            assertEquals(com.google.gson.JsonParser.parseString(f.serviceError), error.get("operationError")); //$NON-NLS-1$
            assertEquals("DRAINED", error.get("buildWait").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("PENDING", error.get("validation").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(result, result.contains("job manager unavailable")); //$NON-NLS-1$
            assertTrue(f.watchClosed);
            f.barrier();
        }
    }

    @Test
    public void settlementFailureBeforeFirstJoinInventsNoBuildOrValidation() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.buildFailure = new IllegalStateException("manager unavailable"); //$NON-NLS-1$
            var error = com.google.gson.JsonParser.parseString(f.call("45", null)).getAsJsonObject(); //$NON-NLS-1$
            assertTrue(error.get("mutationOutcomeUnknown").getAsBoolean()); //$NON-NLS-1$
            assertFalse(error.has("operationError")); //$NON-NLS-1$
            assertFalse(error.has("buildWait")); //$NON-NLS-1$
            assertFalse(error.has("validation")); //$NON-NLS-1$
        }
    }

    @Test
    public void interruptedSettlementKeepsPriorErrorAndFlagWithoutFurtherProbes() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.serviceError = "{\"success\":false,\"error\":\"No model\"}"; //$NON-NLS-1$
            f.repeatedValidation = BuildUtils.Validation.PENDING;
            f.interruptPause = true;
            try
            {
                String result = run(f, List.of("Catalog.Products"), message -> { }); //$NON-NLS-1$
                var error = com.google.gson.JsonParser.parseString(result).getAsJsonObject();
                assertTrue(Thread.currentThread().isInterrupted());
                assertTrue(error.get("mutationOutcomeUnknown").getAsBoolean()); //$NON-NLS-1$
                assertEquals(com.google.gson.JsonParser.parseString(f.serviceError), error.get("operationError")); //$NON-NLS-1$
                assertEquals(1L, f.events.stream().filter("probe"::equals).count()); //$NON-NLS-1$
                assertTrue(f.watchClosed);
            }
            finally
            {
                Thread.interrupted();
            }
        }
    }

    @Test
    public void committedPlatformCallsSeeOneOwnerDeadlineAndReleaseTheWorker() throws Exception
    {
        for (String stage : List.of("refresh", "build", "schedule")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            try (Fixture f = new Fixture())
            {
                AtomicLong budget = new AtomicLong(1000);
                org.mockito.stubbing.Answer<Object> call = invocation -> {
                    IProgressMonitor monitor = invocation.getArgument(invocation.getArguments().length - 1);
                    assertFalse(monitor.isCanceled());
                    budget.set(0);
                    assertTrue("blocked platform call must observe the owner's deadline", monitor.isCanceled()); //$NON-NLS-1$
                    throw new OperationCanceledException();
                };
                if (stage.equals("refresh")) //$NON-NLS-1$
                {
                    doAnswer(call).when(f.project).refreshLocal(anyInt(), any());
                }
                else if (stage.equals("build")) //$NON-NLS-1$
                {
                    doAnswer(call).when(f.project).build(anyInt(), any());
                }
                else
                {
                    doAnswer(call).when(f.scheduler).scheduleValidation(any(), any(), any(), any());
                }
                var submission = f.admission.start("Test", progress -> run(f, //$NON-NLS-1$
                    stage.equals("schedule") ? List.of("Catalog.Products") : List.of(), new ProgressReporter() //$NON-NLS-1$ //$NON-NLS-2$
                    {
                        @Override public void add(String message) { progress.add(message); }
                        @Override public boolean tryCommit() { return progress.tryCommit(); }
                        @Override public long remainingMillis() { return budget.get(); }
                    }));
                String result = String.valueOf(f.done(submission.job().getId()).getResult());
                assertTrue(stage + result, result.contains("\"mutationOutcomeUnknown\":true")); //$NON-NLS-1$
                assertFalse(f.events.contains("join")); //$NON-NLS-1$
                assertTrue(f.watchClosed);
                f.barrier();
                assertFalse(f.jobs.get(submission.job().getId()).isClaimed());
                assertFalse(f.jobs.get(submission.job().getId()).isSlotHeld());
                var retry = f.admission.start("Test", progress -> "retried"); //$NON-NLS-1$ //$NON-NLS-2$
                assertTrue(retry.admitted());
                f.done(retry.job().getId());
            }
        }
    }

    @Test
    public void ownerDeadlineAfterLookupPreventsTargetedScheduling() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            AtomicLong budget = new AtomicLong(1000);
            IBmObject found = f.tx.getTopObjectByFqn("Catalog.Products"); //$NON-NLS-1$
            when(f.tx.getTopObjectByFqn("Catalog.Products")).thenAnswer(invocation -> { //$NON-NLS-1$
                budget.set(0);
                return found;
            });
            String result = run(f, List.of("Catalog.Products"), new ProgressReporter() //$NON-NLS-1$
            {
                @Override public void add(String message) { }
                @Override public long remainingMillis() { return budget.get(); }
            });
            assertTrue(result, result.contains("\"mutationOutcomeUnknown\":true")); //$NON-NLS-1$
            verify(f.scheduler, never()).scheduleValidation(any(), any(), any(), any());
            assertFalse(f.events.contains("join")); //$NON-NLS-1$
        }
    }

    @Test
    public void buildEnteringFinalProbeForcesAnotherSettlementPass() throws Exception
    {
        for (boolean alreadyEnded : new boolean[] {false, true})
        {
            try (Fixture f = new Fixture())
            {
                AtomicInteger probes = new AtomicInteger();
                f.onProbe = () -> {
                    if (probes.incrementAndGet() == 1)
                    {
                        f.watchEvents += alreadyEnded ? 2 : 1;
                        f.watchUnfinished = !alreadyEnded;
                    }
                };
                f.afterPause = () -> f.watchUnfinished = false;
                String result = f.call("45", null); //$NON-NLS-1$
                assertTrue(result, result.contains("status: success")); //$NON-NLS-1$
                assertEquals(2, probes.get());
                assertEquals(2L, f.events.stream().filter("join"::equals).count()); //$NON-NLS-1$
                assertTrue(f.watchClosed);
            }
        }
    }

    @Test
    public void buildWithDelayedEndNotificationCannotPublishSuccess() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.watchUnfinished = true;
            f.afterPause = () -> f.watchUnfinished = false;
            assertTrue(f.call("45", null).contains("status: success")); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(2L, f.events.stream().filter("probe"::equals).count()); //$NON-NLS-1$
        }
    }

    @Test
    public void targetBuildFailureDuringOperationIsNotLostBeforeJoining() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.watchFailed = true;
            String result = f.call("45", null); //$NON-NLS-1$
            var error = com.google.gson.JsonParser.parseString(result).getAsJsonObject();
            assertTrue(error.get("projectBuildFailed").getAsBoolean()); //$NON-NLS-1$
            assertEquals("DRAINED", error.get("buildWait").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(error.has("mutationOutcomeUnknown")); //$NON-NLS-1$
        }
    }

    @Test
    public void deadlineDuringFinalProbeCannotPublishSuccess() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            AtomicLong budget = new AtomicLong(1000);
            f.onProbe = () -> budget.set(0);
            String result = run(f, List.of(), new ProgressReporter()
            {
                @Override public void add(String message) { }
                @Override public long remainingMillis() { return budget.get(); }
            });
            assertTrue(result, result.contains("\"mutationOutcomeUnknown\":true")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"validation\":\"VALIDATED\"")); //$NON-NLS-1$
        }
    }

    @Test
    public void failedWatchCloseDoesNotEraseTargetedRefusal() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.serviceError = "{\"success\":false,\"error\":\"Missing scheduler\"}"; //$NON-NLS-1$
            f.failWatchClose = true;
            String result = f.call("45", List.of("Catalog.Products")); //$NON-NLS-1$ //$NON-NLS-2$
            var error = com.google.gson.JsonParser.parseString(result).getAsJsonObject();
            assertFalse(error.has("mutationOutcomeUnknown")); //$NON-NLS-1$
            assertEquals(com.google.gson.JsonParser.parseString(f.serviceError), error);
        }
    }

    @Test
    public void failedFinalSnapshotsRetainOnlyActualPriorObservations() throws Exception
    {
        for (int snapshot : new int[] {1, 2})
        {
            try (Fixture f = new Fixture())
            {
                f.failSnapshot = snapshot;
                f.serviceError = "{\"success\":false,\"error\":\"No model\"}"; //$NON-NLS-1$
                String result = f.call("45", List.of("Catalog.Products")); //$NON-NLS-1$ //$NON-NLS-2$
                var error = com.google.gson.JsonParser.parseString(result).getAsJsonObject();
                assertTrue(result, error.get("mutationOutcomeUnknown").getAsBoolean()); //$NON-NLS-1$
                assertEquals("DRAINED", error.get("buildWait").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
                assertEquals(snapshot == 2, error.has("validation")); //$NON-NLS-1$
                assertEquals(com.google.gson.JsonParser.parseString(f.serviceError), error.get("operationError")); //$NON-NLS-1$
                assertTrue(f.watchClosed);
            }
        }
    }

    static String run(Fixture f, List<String> objects, ProgressReporter reporter) throws Exception
    {
        var run = RevalidateObjectsTool.class.getDeclaredMethod("runRevalidation", //$NON-NLS-1$
            String.class, List.class, ProgressReporter.class);
        run.setAccessible(true);
        return (String)run.invoke(f.tool, "Test", objects, reporter); //$NON-NLS-1$
    }

    @Test
    public void delayedScheduledNotificationIsCaughtByQueueProbeAfterSnapshot() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.afterSnapshot = () -> {
                if (f.snapshots == 2)
                {
                    // The job is visible to find(family), but scheduled has not reached the watch.
                    f.queuePending = true;
                    assertEquals(0L, f.watchEvents);
                    assertFalse(f.watchUnfinished);
                }
            };
            f.afterPause = () -> { f.queuePending = false; f.watchEvents += 2; };
            String result = f.call("45", null); //$NON-NLS-1$
            assertTrue(result, result.contains("status: success")); //$NON-NLS-1$
            assertEquals(2, f.queueProbes);
            assertEquals(2L, f.events.stream().filter("probe"::equals).count()); //$NON-NLS-1$
            assertEquals(2L, f.events.stream().filter("join"::equals).count()); //$NON-NLS-1$
        }
    }

    @Test
    public void buildNotifiedDuringFinalQueueProbeForcesAnotherPass() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.onQueueProbe = () -> {
                if (f.queueProbes == 1)
                {
                    // It ran and ended after the family's find returned empty.
                    f.watchEvents += 2;
                }
            };
            assertTrue(f.call("45", null).contains("status: success")); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(2, f.queueProbes);
            assertEquals(2L, f.events.stream().filter("probe"::equals).count()); //$NON-NLS-1$
        }
    }

    @Test
    public void failedFinalQueueProbePreservesRefusalAndActualObservations() throws Exception
    {
        try (Fixture f = new Fixture())
        {
            f.serviceError = "{\"success\":false,\"error\":\"Missing scheduler\"}"; //$NON-NLS-1$
            f.onQueueProbe = () -> { throw new IllegalStateException("queue lock failed"); }; //$NON-NLS-1$
            var error = com.google.gson.JsonParser.parseString(
                f.call("45", List.of("Catalog.Products"))).getAsJsonObject(); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(error.get("mutationOutcomeUnknown").getAsBoolean()); //$NON-NLS-1$
            assertEquals("DRAINED", error.get("buildWait").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("VALIDATED", error.get("validation").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(com.google.gson.JsonParser.parseString(f.serviceError), error.get("operationError")); //$NON-NLS-1$
        }
    }

    @Test(timeout = 60000)
    public void blockedBmEntryAndExecutionFreeWorkerButRetainProjectUntilPlatformEnds() throws Exception
    {
        assertBlockedCommittedCall("bm-entry"); //$NON-NLS-1$
        assertBlockedCommittedCall("bm-lookup"); //$NON-NLS-1$
    }

    @Test
    public void boundedDeadlineBeforeStartReportsRetrySafeAndReleasesAdmission() throws Exception
    {
        for (List<String> objects : java.util.Arrays.asList(null, List.of("Catalog.Products"))) //$NON-NLS-1$
        {
            try (Fixture f = new Fixture())
            {
                f.holdResolution = true;
                AtomicReference<Job> queued = new AtomicReference<>();
                f.boundedScheduler = job -> {
                    queued.set(job);
                    job.schedule(60_000);
                };
                try
                {
                    // Keep the zero-wait branch pending until the job identity has been returned.
                    String id = jobId(f.call("0", objects)); //$NON-NLS-1$
                    f.releaseResolution.countDown();
                    String result = String.valueOf(f.done(id).getResult());
                    var error = com.google.gson.JsonParser.parseString(result).getAsJsonObject();
                    assertFalse(result, error.get("success").getAsBoolean()); //$NON-NLS-1$
                    assertTrue(result, result.contains(String.format(java.util.Locale.ROOT,
                        McpConstants.EDT_DID_NOT_START, RevalidateObjectsTool.NAME,
                        "the owner deadline or admission ended before platform handoff"))); //$NON-NLS-1$
                    assertTrue(result, result.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
                    assertTrue(result, result.contains("retry revalidate_objects")); //$NON-NLS-1$
                    for (String key : List.of("mutationOutcomeUnknown", "mutationCommitted", "buildWait", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        "validation", "projectBuildFailed", "operationError")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    {
                        assertFalse(result, error.has(key));
                    }
                    assertEquals(Job.NONE, queued.get().getState());
                    assertTrue(queued.get().join(5000, new NullProgressMonitor()));
                    assertEquals(List.of("resolve"), f.events); //$NON-NLS-1$
                    f.events.clear();
                    assertFalse(f.watchClosed);
                    f.barrier();
                    assertFalse(f.jobs.get(id).isClaimed());
                    assertFalse(f.jobs.get(id).isSlotHeld());
                    String polled = new GetJobStatusTool(f.jobs).execute(Map.of("jobId", id, "waitSeconds", "0")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    assertTrue(polled, polled.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
                    assertEquals(result, f.call("45", objects)); //$NON-NLS-1$
                    f.barrier();
                    verify(f.project, never()).refreshLocal(anyInt(), any());
                    verify(f.project, never()).build(anyInt(), any());
                    verify(f.scheduler, never()).scheduleValidation(any(), any(), any(), any());
                    f.boundedScheduler = null;
                    assertTrue(f.call("45", null).contains("# Full project revalidation completed")); //$NON-NLS-1$ //$NON-NLS-2$
                }
                finally
                {
                    if (queued.get() != null) { queued.get().cancel(); }
                }
            }
        }
    }

    @Test
    public void suspendedBoundedJobCannotRefreshAfterTheOwnerHasReturned() throws Exception
    {
        AtomicReference<Job> queued = new AtomicReference<>();
        JobChangeAdapter listener = new JobChangeAdapter()
        {
            @Override public void scheduled(IJobChangeEvent event)
            {
                if (event.getJob().getName().equals("Revalidate Test")) { queued.set(event.getJob()); } //$NON-NLS-1$
            }
        };
        Job.getJobManager().addJobChangeListener(listener);
        try (Fixture f = new Fixture())
        {
            Job.getJobManager().suspend();
            try
            {
                String result = f.call("45", null); //$NON-NLS-1$
                assertTrue(result, result.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
                assertNotNull(queued.get());
                f.barrier();
            }
            finally
            {
                Job.getJobManager().resume();
                if (queued.get() != null) { assertTrue(queued.get().join(5000, new NullProgressMonitor())); }
            }
            verify(f.project, never()).refreshLocal(anyInt(), any());
            assertFalse(f.watchClosed);
        }
        finally
        {
            Job.getJobManager().removeJobChangeListener(listener);
        }
    }

    @Test(timeout = 60000)
    public void blockedCommittedCallsReleaseOwnerAndCannotPublishOrScheduleLate() throws Exception
    {
        // Both BM entry (before its callback) and execution (inside the transaction) ignore monitors.
        // Other cases cover every platform boundary and the final watch monitor acquisition/close.
        for (String stage : List.of("watch-open", "refresh", "build", "services", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "schedule", "join", "snapshot", "probe", "queue", "watch-close")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        {
            assertBlockedCommittedCall(stage);
        }
    }

    private static void assertBlockedCommittedCall(String stage) throws Exception
    {
        CountDownLatch platformDone = new CountDownLatch(1);
        AtomicReference<Job> platformJob = new AtomicReference<>();
        JobChangeAdapter listener = new JobChangeAdapter()
        {
            @Override public void scheduled(IJobChangeEvent event)
            {
                if (event.getJob().getName().equals("Revalidate Test")) { platformJob.set(event.getJob()); } //$NON-NLS-1$
            }
            @Override public void done(IJobChangeEvent event)
            {
                if (event.getJob() == platformJob.get()) { platformDone.countDown(); }
            }
        };
        Job.getJobManager().addJobChangeListener(listener);
        try (Fixture f = new Fixture(2000))
        {
            f.blockedStage = stage;
            List<String> objects = stage.equals("build") ? null : List.of("Catalog.Products"); //$NON-NLS-1$ //$NON-NLS-2$
            if (stage.equals("queue")) //$NON-NLS-1$
            {
                f.serviceError = "{\"success\":false,\"error\":\"Missing scheduler\"}"; //$NON-NLS-1$
            }
            String id = jobId(f.call("0", objects)); //$NON-NLS-1$
            assertTrue(stage, f.blocked.await(5, TimeUnit.SECONDS));
            try
            {
                assertEquals(BackgroundJobs.CancellationOutcome.ALREADY_COMMITTED, f.jobs.cancel(id).getOutcome());
                String result = String.valueOf(f.done(id).getResult());
                if (stage.equals("watch-close")) //$NON-NLS-1$
                {
                    assertTrue(result, result.contains("# Revalidation completed")); //$NON-NLS-1$
                }
                else if (stage.equals("watch-open")) //$NON-NLS-1$
                {
                    // The watch only observes; refresh was never entered, so the no-run is retry-safe.
                    assertTrue(result, result.contains(McpConstants.NOTHING_RAN_RETRY_IS_SAFE));
                    assertFalse(result, result.contains("mutationOutcomeUnknown")); //$NON-NLS-1$
                    assertEquals(1L, platformDone.getCount());
                }
                else
                {
                    var error = com.google.gson.JsonParser.parseString(result).getAsJsonObject();
                    assertTrue(stage + result, error.get("mutationOutcomeUnknown").getAsBoolean()); //$NON-NLS-1$
                    assertTrue(stage + result, result.contains("deadline expired")); //$NON-NLS-1$
                    assertEquals(1L, platformDone.getCount());
                    if (f.serviceError != null)
                    {
                        assertEquals(com.google.gson.JsonParser.parseString(f.serviceError),
                            error.get("operationError")); //$NON-NLS-1$
                        assertEquals("VALIDATED", error.get("validation").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
                    }
                    if (stage.equals("bm-entry") || stage.equals("bm-lookup")) //$NON-NLS-1$ //$NON-NLS-2$
                    {
                        assertFalse(error.has("buildWait")); //$NON-NLS-1$
                        assertFalse(error.has("validation")); //$NON-NLS-1$
                    }
                }
                f.barrier();
                assertFalse(stage, f.jobs.get(id).isClaimed());
                assertTrue(stage, f.jobs.get(id).isSlotHeld());
                var duplicate = f.admission.start("Test", progress -> "must not run"); //$NON-NLS-1$ //$NON-NLS-2$
                assertFalse(stage, duplicate.admitted());
                assertEquals(id, duplicate.job().getId());
                var export = new com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission(f.jobs,
                    "export_configuration_to_xml", "accepted"); //$NON-NLS-1$ //$NON-NLS-2$
                assertFalse(export.startProject("Test", java.nio.file.Path.of("export"), p -> null).admitted()); //$NON-NLS-1$ //$NON-NLS-2$
                long schedules = f.events.stream().filter("schedule"::equals).count(); //$NON-NLS-1$
                f.releaseBlocked.countDown();
                assertTrue(stage, platformDone.await(5, TimeUnit.SECONDS));
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (f.jobs.get(id).isSlotHeld() && System.nanoTime() < deadline)
                {
                    java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
                }
                assertFalse(stage, f.jobs.get(id).isSlotHeld());
                var retry = f.admission.start("Test", progress -> "readmitted"); //$NON-NLS-1$ //$NON-NLS-2$
                assertTrue(stage, retry.admitted());
                f.done(retry.job().getId());
                assertEquals(stage, result, f.jobs.get(id).getResult());
                if (stage.equals("watch-open")) //$NON-NLS-1$
                {
                    // Released after the owner's no-run result: the shared gate keeps refresh closed.
                    verify(f.project, never()).refreshLocal(anyInt(), any());
                }
                assertEquals(stage, schedules, f.events.stream().filter("schedule"::equals).count()); //$NON-NLS-1$
            }
            finally
            {
                f.releaseBlocked.countDown();
                if (platformJob.get() != null) { assertTrue(stage, platformDone.await(5, TimeUnit.SECONDS)); }
            }
        }
        finally
        {
            Job.getJobManager().removeJobChangeListener(listener);
        }
    }

    private static String jobId(String pending)
    {
        for (String line : pending.split("\n")) //$NON-NLS-1$
        {
            if (line.startsWith("jobId: ")) //$NON-NLS-1$
            {
                return line.substring("jobId: ".length()); //$NON-NLS-1$
            }
        }
        throw new AssertionError("Expected pending Markdown with jobId: " + pending); //$NON-NLS-1$
    }

    static class Fixture extends RevalidateObjectsTool.Support implements AutoCloseable
    {
        final BackgroundJobs jobs = new BackgroundJobs(100, 1);
        final ProjectRevalidationJobs admission;
        final RevalidateObjectsTool tool;
        final IProject project = mock(IProject.class);
        final IBmModel model = mock(IBmModel.class);
        final IBmTransaction tx = mock(IBmTransaction.class);
        final ICheckScheduler scheduler = mock(ICheckScheduler.class);
        final IDependenciesManager dependencies = mock(IDependenciesManager.class);
        final IDerivedDataManager derivedData = mock(IDerivedDataManager.class);
        SkippedChecks skippedChecks = SkippedChecks.NONE;
        final List<String> events = new ArrayList<>();
        final AtomicInteger resolutionCalls = new AtomicInteger();
        final CountDownLatch resolving = new CountDownLatch(1);
        final CountDownLatch releaseResolution = new CountDownLatch(1);
        final CountDownLatch settling = new CountDownLatch(1);
        final CountDownLatch releaseSettlement = new CountDownLatch(1);
        final ArrayDeque<BuildUtils.BuildWait> builds = new ArrayDeque<>();
        final ArrayDeque<BuildUtils.Validation> validations = new ArrayDeque<>();
        volatile BuildUtils.BuildWait repeatedBuild = BuildUtils.BuildWait.DRAINED;
        volatile BuildUtils.Validation repeatedValidation = BuildUtils.Validation.VALIDATED;
        boolean boundedPauses;
        Runnable afterPause;
        boolean holdResolution;
        boolean holdSettlement;
        String refusal;
        String serviceError;
        RuntimeException buildFailure;
        boolean interruptPause;
        Runnable onProbe;
        int failSnapshot;
        int snapshots;
        long watchEvents;
        boolean watchUnfinished;
        boolean watchFailed;
        boolean watchClosed;
        boolean failWatchClose;
        Runnable afterSnapshot;
        Runnable onQueueProbe;
        boolean queuePending;
        int queueProbes;
        String blockedStage;
        BoundedJob.IJobScheduler boundedScheduler;
        final CountDownLatch blocked = new CountDownLatch(1);
        final CountDownLatch releaseBlocked = new CountDownLatch(1);

        Fixture() throws Exception
        {
            this(TimeUnit.MINUTES.toMillis(30));
        }

        Fixture(long timeoutMs) throws Exception
        {
            admission = new ProjectRevalidationJobs(jobs, timeoutMs);
            tool = new RevalidateObjectsTool(admission, this);
            boundedPauses = timeoutMs < TimeUnit.MINUTES.toMillis(30);
            when(project.getName()).thenReturn("Test"); //$NON-NLS-1$
            doAnswer(inv -> { events.add("refresh"); block("refresh"); return null; }) //$NON-NLS-1$ //$NON-NLS-2$
                .when(project).refreshLocal(eq(IResource.DEPTH_INFINITE), any());
            doAnswer(inv -> { events.add("build"); block("build"); return null; }) //$NON-NLS-1$ //$NON-NLS-2$
                .when(project).build(eq(IncrementalProjectBuilder.INCREMENTAL_BUILD), any());
            when(model.executeReadonlyTask(any())).thenAnswer(inv -> {
                events.add("lookup"); //$NON-NLS-1$
                block("bm-entry"); //$NON-NLS-1$
                IBmTask<?> task = inv.getArgument(0);
                return task.execute(tx, new NullProgressMonitor());
            });
            IBmObject object = mock(IBmObject.class);
            when(object.bmGetId()).thenReturn(17L);
            when(tx.getTopObjectByFqn("Catalog.Products")).thenAnswer(inv -> { //$NON-NLS-1$
                block("bm-lookup"); return object; //$NON-NLS-1$
            });
            doAnswer(inv -> { events.add("schedule"); block("schedule"); return null; }) //$NON-NLS-1$ //$NON-NLS-2$
                .when(scheduler).scheduleValidation(any(), any(), any(), any());
        }

        String call(String wait, List<String> objects)
        {
            Map<String, String> params = new java.util.HashMap<>();
            params.put("projectName", "Test"); //$NON-NLS-1$ //$NON-NLS-2$
            if (wait != null)
            {
                params.put("waitSeconds", wait); //$NON-NLS-1$
            }
            if (objects != null)
            {
                params.put("objects", GsonProvider.toJson(objects)); //$NON-NLS-1$
            }
            return tool.execute(params);
        }

        JobSnapshot done(String id)
        {
            JobSnapshot result = jobs.await(id, 5000);
            assertNotNull(result);
            assertEquals(BackgroundJobs.Status.DONE, result.getStatus());
            return result;
        }

        void barrier()
        {
            done(jobs.start("barrier", Long.MAX_VALUE, "", progress -> "settled").getId()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }

        @Override
        BoundedJob.Result runBounded(String name, long timeoutMs, BoundedJob.IBoundedWork work,
            Runnable beforeCancellation, Runnable completion)
        {
            return boundedScheduler == null ? super.runBounded(name, timeoutMs, work, beforeCancellation, completion)
                : BoundedJob.run(name, 1L, work, completion, boundedScheduler);
        }

        @Override
        IProject resolveProject(String name)
        {
            resolutionCalls.incrementAndGet();
            events.add("resolve"); //$NON-NLS-1$
            resolving.countDown();
            if (holdResolution)
            {
                // Deliberately ignore cancellation until released to test the commit race and claimed slot.
                boolean released = false;
                while (!released)
                {
                    try
                    {
                        assertTrue(releaseResolution.await(5, TimeUnit.SECONDS));
                        released = true;
                    }
                    catch (InterruptedException expected)
                    {
                        // The production tryCommit checkpoint must still prevent refresh after this returns.
                    }
                }
            }
            if (refusal != null)
            {
                throw new IllegalArgumentException(refusal);
            }
            return project;
        }

        @Override
        SkippedChecks skippedChecks(IProject ignored)
        {
            return skippedChecks;
        }

        @Override
        RevalidateObjectsTool.RevalidateServices resolveServices(IProject ignored, String name)
        {
            events.add("services"); //$NON-NLS-1$
            block("services"); //$NON-NLS-1$
            RevalidateObjectsTool.RevalidateServices services = new RevalidateObjectsTool.RevalidateServices();
            services.bmModel = model;
            services.checkScheduler = scheduler;
            services.dependencies = dependencies;
            services.derivedData = derivedData;
            services.error = serviceError;
            return services;
        }

        @Override
        BuildUtils.BuildWatch watchBuild(IProject ignored)
        {
            block("watch-open"); //$NON-NLS-1$
            return new BuildUtils.BuildWatch()
            {
                @Override public Snapshot snapshot()
                {
                    if (++snapshots == failSnapshot)
                    {
                        throw new IllegalStateException("watch unavailable"); //$NON-NLS-1$
                    }
                    block("snapshot"); //$NON-NLS-1$
                    if (afterSnapshot != null) { afterSnapshot.run(); }
                    return new Snapshot(watchEvents, watchUnfinished, watchFailed);
                }
                @Override public void close()
                {
                    block("watch-close"); //$NON-NLS-1$
                    watchClosed = true;
                    if (failWatchClose) { throw new IllegalStateException("watch close failed"); } //$NON-NLS-1$
                }
            };
        }

        @Override
        BuildUtils.BuildWait awaitBuild(IProject target, long timeoutMs)
        {
            assertEquals(project, target);
            assertTrue(timeoutMs >= 0 && timeoutMs <= 1000);
            if (buildFailure != null) { throw buildFailure; }
            events.add("join"); //$NON-NLS-1$
            block("join"); //$NON-NLS-1$
            settling.countDown();
            if (holdSettlement)
            {
                try
                {
                    assertTrue(releaseSettlement.await(5, TimeUnit.SECONDS));
                }
                catch (InterruptedException e)
                {
                    throw new AssertionError("Committed validation was interrupted", e); //$NON-NLS-1$
                }
            }
            BuildUtils.BuildWait result = builds.isEmpty() ? repeatedBuild : builds.remove();
            if (result == BuildUtils.BuildWait.FAILED) { watchFailed = true; }
            return result;
        }

        @Override
        BuildUtils.Validation validation(IProject ignored)
        {
            events.add("probe"); //$NON-NLS-1$
            block("probe"); //$NON-NLS-1$
            if (onProbe != null) { onProbe.run(); }
            return validations.isEmpty() ? repeatedValidation : validations.remove();
        }

        @Override
        boolean buildPending()
        {
            block("queue"); //$NON-NLS-1$
            queueProbes++;
            if (onQueueProbe != null) { onQueueProbe.run(); }
            return queuePending;
        }

        void block(String stage)
        {
            if (!stage.equals(blockedStage)) { return; }
            blocked.countDown();
            boolean interrupted = false;
            while (true)
            {
                try
                {
                    assertTrue(stage, releaseBlocked.await(8, TimeUnit.SECONDS));
                    break;
                }
                catch (InterruptedException e)
                {
                    // Deliberately emulate platform code that ignores cancellation/interruption.
                    interrupted = true;
                }
            }
            if (interrupted) { Thread.currentThread().interrupt(); }
        }

        @Override
        void pause() throws InterruptedException
        {
            if (interruptPause) { throw new InterruptedException(); }
            if (afterPause != null)
            {
                afterPause.run();
            }
            if (boundedPauses)
            {
                Thread.sleep(10);
            }
            else
            {
                events.add("pause"); //$NON-NLS-1$
            }
        }

        @Override
        public void close()
        {
            // A failing deadline regression must still release its committed worker on test teardown.
            repeatedBuild = BuildUtils.BuildWait.DRAINED;
            repeatedValidation = BuildUtils.Validation.VALIDATED;
            releaseResolution.countDown();
            releaseSettlement.countDown();
            releaseBlocked.countDown();
            jobs.close();
        }
    }
}
