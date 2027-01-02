/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.runtime.IStatus;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.ILaunch;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.launch.RunYaxunitTestsTool;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.ToolAnnotationClassifier;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.ToolAnnotations;
import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationCapability;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.Status;
import com.ditrix.edt.mcp.server.utils.LocationScrubber;
import com.ditrix.edt.mcp.server.utils.YaxunitJobCancellation;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Contract and commit-handshake tests for {@link CancelJobTool}. */
public class CancelJobToolTest
{
    private BackgroundJobs jobs;
    private CancelJobTool tool;

    @Before
    public void setUp()
    {
        jobs = new BackgroundJobs(20, 2);
        tool = new CancelJobTool(jobs);
    }

    @After
    public void tearDown()
    {
        jobs.close();
    }

    @Test
    public void testContractAndDestructiveAnnotation()
    {
        assertEquals(CancelJobTool.NAME, tool.getName());
        assertEquals(ResponseType.MARKDOWN, tool.getResponseType());
        assertTrue(tool.getDescription().contains("get_tool_guide('cancel_job')")); //$NON-NLS-1$

        JsonObject schema = JsonParser.parseString(tool.getInputSchema()).getAsJsonObject();
        JsonObject properties = schema.getAsJsonObject("properties"); //$NON-NLS-1$
        assertTrue(properties.has("jobId")); //$NON-NLS-1$
        assertTrue(properties.has("confirm")); //$NON-NLS-1$
        assertTrue(schema.getAsJsonArray("required").contains( //$NON-NLS-1$
            JsonParser.parseString("\"jobId\""))); //$NON-NLS-1$
        assertFalse(schema.getAsJsonArray("required").contains( //$NON-NLS-1$
            JsonParser.parseString("\"confirm\""))); //$NON-NLS-1$

        ToolAnnotations annotations = ToolAnnotationClassifier.classify(CancelJobTool.NAME);
        assertEquals(Boolean.FALSE, annotations.getReadOnlyHint());
        assertEquals(Boolean.TRUE, annotations.getDestructiveHint());
    }

    @Test
    public void testMissingUnknownAndBlankJobIdsAreActionable()
    {
        assertContains(tool.execute(Map.of()), "jobId is required", "tool that started"); //$NON-NLS-1$ //$NON-NLS-2$
        assertContains(tool.execute(Map.of("jobId", "   ")), //$NON-NLS-1$ //$NON-NLS-2$
            "jobId", "non-empty", "tool that started"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertContains(tool.execute(Map.of("jobId", "expired-17")), //$NON-NLS-1$ //$NON-NLS-2$
            "Unknown or expired jobId 'expired-17'", "tool that originally created", //$NON-NLS-1$ //$NON-NLS-2$
            "cancel_job"); //$NON-NLS-1$
    }

    @Test
    public void testPreviewNamesOwnerStateAndProgressWithoutChangingJob() throws Exception
    {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        JobSnapshot started = jobs.start("preview_owner", 5_000L, "Accepted preview target", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
            entered.countDown();
            release.await();
            return "done"; //$NON-NLS-1$
        });
        assertTrue(entered.await(2, TimeUnit.SECONDS));
        try
        {
            String preview = tool.execute(Map.of("jobId", started.getId())); //$NON-NLS-1$
            assertContains(preview, "cancellation: preview", "No change was made", //$NON-NLS-1$ //$NON-NLS-2$
                "owned by `preview_owner`", "state is `running`", //$NON-NLS-1$ //$NON-NLS-2$
                "Accepted preview target", "confirm=true"); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(Status.RUNNING, jobs.get(started.getId()).getStatus());
        }
        finally
        {
            release.countDown();
        }
    }

    @Test
    public void testConfirmCancelsBeforeCommit() throws Exception
    {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        JobSnapshot started = jobs.start("cancellable_owner", 5_000L, "Accepted", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
            entered.countDown();
            while (release.getCount() > 0)
            {
                try
                {
                    release.await();
                }
                catch (InterruptedException e)
                {
                    Thread.interrupted();
                }
            }
            return "must not publish"; //$NON-NLS-1$
        });
        assertTrue(entered.await(2, TimeUnit.SECONDS));

        String result = tool.execute(Map.of("jobId", started.getId(), "confirm", "true")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertContains(result, "cancellation: cancelled", "worker has not exited", //$NON-NLS-1$ //$NON-NLS-2$
            "| status | running |", "Cancellation requested before the owning tool"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Status.RUNNING, jobs.get(started.getId()).getStatus());
        release.countDown();
        assertEquals(Status.CANCELLED, jobs.await(started.getId(), 2_000L).getStatus());
    }

    @Test
    public void testConfirmNeverClaimsCommittedExternalWorkWasCancelled() throws Exception
    {
        CountDownLatch committed = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        JobSnapshot started = jobs.start(AskWorkmateTool.NAME, 5_000L, "Accepted", progress -> { //$NON-NLS-1$
            assertTrue(progress.tryCommit());
            committed.countDown();
            release.await();
            return "external result"; //$NON-NLS-1$
        });
        assertTrue(committed.await(2, TimeUnit.SECONDS));
        try
        {
            String result = tool.execute(Map.of("jobId", started.getId(), "confirm", "true")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertContains(result, "cancellation: alreadyCommitted", "NOT cancelled", //$NON-NLS-1$ //$NON-NLS-2$
                "ask_workmate", "already handed the work over", "cannot be recalled", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                "do not start a duplicate job", "| status | running |"); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(Status.RUNNING, jobs.get(started.getId()).getStatus());
        }
        finally
        {
            release.countDown();
        }
        assertEquals(Status.DONE, jobs.await(started.getId(), 2_000L).getStatus());
    }

    @Test
    public void testCommittedYaxunitCapabilityTerminatesLaunchAndWarnsNoRollback()
        throws Exception
    {
        AtomicBoolean terminated = new AtomicBoolean();
        AtomicBoolean trackingCleared = new AtomicBoolean();
        ILaunch launch = mock(ILaunch.class);
        when(launch.canTerminate()).thenReturn(true);
        when(launch.isTerminated()).thenAnswer(invocation -> terminated.get());
        doAnswer(invocation -> {
            terminated.set(true);
            return null;
        }).when(launch).terminate();

        YaxunitJobCancellation cancellation =
            new YaxunitJobCancellation(ignored -> trackingCleared.set(true), 1);
        Path reportDir = Files.createTempDirectory("edt-mcp-yaxunit-cancel-test-"); //$NON-NLS-1$
        Files.writeString(reportDir.resolve("junit.xml"), //$NON-NLS-1$
            "<testsuite name=\"partial\" tests=\"1\"><testcase classname=\"Sample\" " //$NON-NLS-1$
                + "name=\"finished\"/></testsuite>"); //$NON-NLS-1$
        cancellation.track(launch, reportDir);
        CountDownLatch committed = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        JobSnapshot started = jobs.start(RunYaxunitTestsTool.NAME, 5_000L, "Accepted", //$NON-NLS-1$
            cancellation.capability(), progress -> {
                assertTrue(progress.tryCommit());
                committed.countDown();
                while (release.getCount() > 0)
                {
                    try
                    {
                        release.await();
                    }
                    catch (InterruptedException e)
                    {
                        Thread.interrupted();
                    }
                }
                return "must not publish as a clean result"; //$NON-NLS-1$
            });
        assertTrue(committed.await(2, TimeUnit.SECONDS));

        String result = tool.execute(Map.of("jobId", started.getId(), "confirm", "true")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertContains(result, "cancellation: terminated", "client process was killed", //$NON-NLS-1$ //$NON-NLS-2$
            "run was stopped", "infobase was NOT rolled back", //$NON-NLS-1$ //$NON-NLS-2$
            "JUnit XML report was readable", "it is partial", "YAXUnit Test Results", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "Never treat a terminated run as a clean outcome", //$NON-NLS-1$
            "| status | running |"); //$NON-NLS-1$
        verify(launch).terminate();
        assertTrue("the owning tool must clear its launch tracking after termination", //$NON-NLS-1$
            trackingCleared.get());
        assertEquals(Status.RUNNING, jobs.get(started.getId()).getStatus());
        release.countDown();
        assertEquals(Status.CANCELLED, jobs.await(started.getId(), 2_000L).getStatus());
        Files.deleteIfExists(reportDir.resolve("junit.xml")); //$NON-NLS-1$
        Files.deleteIfExists(reportDir);
    }

    @Test
    public void testUnverifiedYaxunitTerminationCancelsNormalWorkerOutcomeHonestly()
        throws Exception
    {
        AtomicBoolean trackingCleared = new AtomicBoolean();
        ILaunch launch = mock(ILaunch.class);
        when(launch.canTerminate()).thenReturn(true);
        when(launch.isTerminated()).thenReturn(false);

        YaxunitJobCancellation cancellation =
            new YaxunitJobCancellation(ignored -> trackingCleared.set(true), 1);
        Path reportDir = Files.createTempDirectory("edt-mcp-yaxunit-unverified-test-"); //$NON-NLS-1$
        cancellation.track(launch, reportDir);
        CountDownLatch committed = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        JobSnapshot started = jobs.start(RunYaxunitTestsTool.NAME, 5_000L, "Accepted", //$NON-NLS-1$
            cancellation.capability(), progress -> {
                assertTrue(progress.tryCommit());
                committed.countDown();
                release.await();
                return "clean-looking worker report"; //$NON-NLS-1$
            });
        assertTrue(committed.await(2, TimeUnit.SECONDS));

        try
        {
            String response = tool.execute(
                Map.of("jobId", started.getId(), "confirm", "true")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertContains(response, "cancellation: terminationRequested", //$NON-NLS-1$
                "termination was requested", "not yet confirmed", //$NON-NLS-1$ //$NON-NLS-2$
                "infobase was NOT rolled back", "cancellation-pending", //$NON-NLS-1$ //$NON-NLS-2$
                "status will settle when the run actually ends", //$NON-NLS-1$
                "Never treat this run as a clean test outcome", //$NON-NLS-1$
                "absent or incomplete", "| status | running |"); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse("unverified termination must retain live launch tracking", //$NON-NLS-1$
                trackingCleared.get());
            assertEquals(Status.RUNNING, jobs.get(started.getId()).getStatus());
        }
        finally
        {
            release.countDown();
        }

        JobSnapshot cancelled = jobs.await(started.getId(), 2_000L);
        assertEquals(Status.CANCELLED, cancelled.getStatus());
        assertTrue(cancelled.getResult().toString().contains(
            "termination was requested")); //$NON-NLS-1$
        assertFalse(cancelled.getResult().toString().contains(
            "clean-looking worker report")); //$NON-NLS-1$
        verify(launch).terminate();
        Files.deleteIfExists(reportDir);
    }

    @Test
    public void testFailedYaxunitTerminateLeavesCommittedJobRunning() throws Exception
    {
        ILaunch launch = mock(ILaunch.class);
        when(launch.canTerminate()).thenReturn(true);
        when(launch.isTerminated()).thenReturn(false);
        DebugException failure = new DebugException(new org.eclipse.core.runtime.Status(
            IStatus.ERROR, "test", "terminate refused")); //$NON-NLS-1$ //$NON-NLS-2$
        doThrow(failure).when(launch).terminate();

        YaxunitJobCancellation cancellation = new YaxunitJobCancellation(null, 1);
        Path reportDir = Files.createTempDirectory("edt-mcp-yaxunit-failed-stop-test-"); //$NON-NLS-1$
        cancellation.track(launch, reportDir);
        CountDownLatch committed = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        JobSnapshot started = jobs.start(RunYaxunitTestsTool.NAME, 5_000L, "Accepted", //$NON-NLS-1$
            cancellation.capability(), progress -> {
                assertTrue(progress.tryCommit());
                committed.countDown();
                release.await();
                return "normal worker result"; //$NON-NLS-1$
            });
        assertTrue(committed.await(2, TimeUnit.SECONDS));

        try
        {
            String response = tool.execute(
                Map.of("jobId", started.getId(), "confirm", "true")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertContains(response, "cancellation: alreadyCommitted", //$NON-NLS-1$
                "was NOT cancelled", "could not be terminated", //$NON-NLS-1$ //$NON-NLS-2$
                "terminate refused", "| status | running |"); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(Status.RUNNING, jobs.get(started.getId()).getStatus());
        }
        finally
        {
            release.countDown();
        }

        JobSnapshot done = jobs.await(started.getId(), 2_000L);
        assertEquals(Status.DONE, done.getStatus());
        assertEquals("normal worker result", done.getResult()); //$NON-NLS-1$
        verify(launch).terminate();
        Files.deleteIfExists(reportDir);
    }

    @Test
    public void testYaxunitLaunchAndReportDirectoryHaveOneAtomicPublicationPoint()
    {
        int atomicReferences = 0;
        Field publication = null;
        for (Field field : YaxunitJobCancellation.class.getDeclaredFields())
        {
            if (field.getType() == AtomicReference.class)
            {
                atomicReferences++;
                publication = field;
            }
        }

        // This is the deterministic torn-state ratchet: a launch-only intermediate state must be
        // unrepresentable, rather than relying on a probabilistic race between two Atomic#set calls.
        assertEquals("launch and report directory must be published through one atomic holder", //$NON-NLS-1$
            1, atomicReferences);
        assertTrue(publication.getGenericType().getTypeName().contains("TrackedRun")); //$NON-NLS-1$

        Class<?> holder = publication.getGenericType() instanceof java.lang.reflect.ParameterizedType
            ? (Class<?>)((java.lang.reflect.ParameterizedType)publication.getGenericType())
                .getActualTypeArguments()[0] : null;
        assertTrue("the atomic publication value must be an immutable holder", //$NON-NLS-1$
            holder != null && Modifier.isFinal(holder.getModifiers()));
        for (Field field : holder.getDeclaredFields())
        {
            assertTrue("every tracked-run component must be final", //$NON-NLS-1$
                Modifier.isFinal(field.getModifiers()));
        }
    }

    @Test
    public void testYaxunitPreviewExplainsDestructiveEffectsAndInvokesNothing() throws Exception
    {
        AtomicBoolean handlerInvoked = new AtomicBoolean();
        CancellationCapability capability = CancellationCapability.of(
            YaxunitJobCancellation.PREVIEW_WARNING, () -> {
                handlerInvoked.set(true);
                return BackgroundJobs.CommittedCancellation.stopped("stopped", "stopped"); //$NON-NLS-1$ //$NON-NLS-2$
            });
        CountDownLatch committed = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        JobSnapshot started = jobs.start(RunYaxunitTestsTool.NAME, 5_000L, "phase: run", //$NON-NLS-1$
            capability, progress -> {
                assertTrue(progress.tryCommit());
                committed.countDown();
                release.await();
                return "done"; //$NON-NLS-1$
            });
        assertTrue(committed.await(2, TimeUnit.SECONDS));
        try
        {
            String preview = tool.execute(Map.of("jobId", started.getId())); //$NON-NLS-1$
            assertContains(preview, "cancellation: preview", "No change was made", //$NON-NLS-1$ //$NON-NLS-2$
                "owned by `run_yaxunit_tests`", "client process", "infobase keeps", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                "not rolled back", "partial or absent", "phase: run"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertFalse("preview must not invoke the destructive cancellation handler", //$NON-NLS-1$
                handlerInvoked.get());
            assertEquals(Status.RUNNING, jobs.get(started.getId()).getStatus());
        }
        finally
        {
            release.countDown();
        }
    }

    @Test
    public void testConfirmReportsAlreadyTerminalWithoutClaimingNewCancellation()
    {
        JobSnapshot started = jobs.start("done_owner", 5_000L, "Accepted", progress -> "done"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(Status.DONE, jobs.await(started.getId(), 2_000L).getStatus());

        String result = tool.execute(Map.of("jobId", started.getId(), "confirm", "true")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertContains(result, "cancellation: alreadyTerminal", "No cancellation was performed", //$NON-NLS-1$ //$NON-NLS-2$
            "state `done`", "| status | done |"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static void assertContains(String value, String... expected)
    {
        for (String part : expected)
        {
            assertTrue("Expected '" + part + "' in: " + value, value.contains(part)); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }
    @Test
    public void semanticCancellationIsTwoPhase()
    {
        var source = org.mockito.Mockito.mock(com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource.class);
        var snapshot = new com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource.Snapshot(
            "semantic-1", "semantic_index", com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource.State.RUNNING,
            1, 0, 3, java.util.List.of(), null, null, null);
        org.mockito.Mockito.when(source.await("semantic-1", 0)).thenReturn(snapshot);
        org.mockito.Mockito.when(source.cancel("semantic-1")).thenReturn(
            new com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource.Cancellation(
                com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource.Outcome.TERMINATION_REQUESTED,
                snapshot, "Checkpoint requested"));
        try (var registration = com.ditrix.edt.mcp.server.utils.SemanticJobs.register(source);
             var pool = new BackgroundJobs(20, 2)) {
            var adapter = new CancelJobTool(pool);
            String preview = adapter.execute(Map.of("jobId", "semantic-1", "projectName", "P"));
            assertTrue(preview, preview.contains("No change was made"));
            org.mockito.Mockito.verify(source, org.mockito.Mockito.never()).cancel("semantic-1");
            String confirmed = adapter.execute(Map.of("jobId", "semantic-1", "projectName", "P", "confirm", "true"));
            assertTrue(confirmed, confirmed.contains("Checkpoint requested"));
            org.mockito.Mockito.verify(source).cancel("semantic-1");
        }
    }
    @Test public void terminatedSemanticJobReportsCheckpoint()
    {
        var source = org.mockito.Mockito.mock(com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource.class);
        var snapshot = new com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource.Snapshot(
            "semantic-stopped", "semantic_index", com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource.State.CANCELLED,
            1, 4, 3, java.util.List.of(), null, null, null);
        for (var outcome : java.util.List.of(
            com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource.Outcome.TERMINATED,
            com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource.Outcome.CANCELLED)) {
            org.mockito.Mockito.when(source.cancel("semantic-stopped")).thenReturn(
                new com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource.Cancellation(outcome, snapshot, null));
            try (var registration = com.ditrix.edt.mcp.server.utils.SemanticJobs.register(source);
                 var pool = new BackgroundJobs(20, 2)) {
                var adapter = new CancelJobTool(pool);
                String result = adapter.execute(Map.of("jobId", "semantic-stopped", "confirm", "true"));
                assertContains(result, "The semantic job stopped after cancellation was requested; the index keeps its last checkpoint.");
                org.junit.Assert.assertFalse(result, result.contains("handed its work over"));
                org.junit.Assert.assertFalse(result, result.contains("before its owning tool"));
                if (outcome == com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource.Outcome.CANCELLED) {
                    assertContains(result, "The semantic job stopped. Read the cancellation section below.");
                }
            }
        }
    }
    @Test public void semanticPreviewAndCancelDescribeTextlessProviderFailures()
    {
        var source = org.mockito.Mockito.mock(com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource.class);
        org.mockito.Mockito.when(source.await("semantic-error", 0)).thenThrow(new IllegalStateException());
        org.mockito.Mockito.when(source.cancel("semantic-error")).thenThrow(new IllegalStateException());
        try (var registration = com.ditrix.edt.mcp.server.utils.SemanticJobs.register(source);
             var pool = new BackgroundJobs(20, 2)) {
            var adapter = new CancelJobTool(pool);
            for (String confirm : java.util.List.of("true", "false")) {
                String result = adapter.execute(Map.of("jobId", "semantic-error", "confirm", confirm));
                assertTrue(com.ditrix.edt.mcp.server.protocol.ServerResponses.isErrorResponse(result));
                assertContains(result, "IllegalStateException");
            }
        }
    }

    /** A budget no scheduling delay can burn: the fixtures are not timing tests. */
    private static final long NO_DEADLINE_MS = 600_000L;

    /**
     * Both answers of cancel_job hide this host's locations, the way get_job_status does: a job that logged an
     * absolute path under the temporary folder must not print the host's folder back in the preview or in the
     * confirmed answer.
     */
    @Test
    public void testBothAnswersHideTheHostLocationsOfTheJobPage()
    {
        String file = "cancel-job-export.xml"; //$NON-NLS-1$
        String exported = Path.of(System.getProperty("java.io.tmpdir"), file).toString(); //$NON-NLS-1$
        JobSnapshot started = jobs.start("export_configuration_to_file", NO_DEADLINE_MS, "Accepted", progress -> { //$NON-NLS-1$ //$NON-NLS-2$
            progress.add("exported to " + exported); //$NON-NLS-1$
            return "saved to " + exported; //$NON-NLS-1$
        });
        assertEquals(Status.DONE, jobs.await(started.getId(), 10_000L).getStatus());

        assertHidesTheTemporaryFolder(tool.execute(Map.of("jobId", started.getId())), file); //$NON-NLS-1$
        assertHidesTheTemporaryFolder(
            tool.execute(Map.of("jobId", started.getId(), "confirm", "true")), file); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** A location the call that started the job passed in is the caller's own: both answers keep it as written. */
    @Test
    public void testBothAnswersKeepTheLocationTheStartingCallSupplied()
    {
        String supplied = Path.of(System.getProperty("java.io.tmpdir"), "cancel-job-caller-root").toString(); //$NON-NLS-1$ //$NON-NLS-2$
        JobSnapshot started;
        try (var caller = LocationScrubber.asCaller(java.util.List.of(supplied)))
        {
            started = jobs.start("export_configuration_to_file", NO_DEADLINE_MS, "Accepted", //$NON-NLS-1$ //$NON-NLS-2$
                progress -> "saved to " + supplied); //$NON-NLS-1$
        }
        assertEquals(Status.DONE, jobs.await(started.getId(), 10_000L).getStatus());

        for (Map<String, String> call : java.util.List.of(Map.of("jobId", started.getId()), //$NON-NLS-1$
            Map.of("jobId", started.getId(), "confirm", "true"))) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            // The result is appended as written, so the kept location must come back character for character.
            String answer = tool.execute(call);
            assertTrue(answer, answer.contains("saved to " + supplied)); //$NON-NLS-1$
        }
    }

    /**
     * The answer still names {@code file}, so the job page is there, but no longer behind this host's temporary
     * folder. Which token replaces that folder depends on how the host is configured - an Allowed root covering
     * it is replaced by its own name - so only its disappearance is asserted, in every spelling a Markdown
     * answer may carry: as written, and with the backslashes doubled by MarkdownUtils.escapeMarkdown.
     */
    private static void assertHidesTheTemporaryFolder(String answer, String file)
    {
        String temp = System.getProperty("java.io.tmpdir"); //$NON-NLS-1$
        while (temp.length() > 1 && (temp.endsWith("/") || temp.endsWith("\\"))) //$NON-NLS-1$ //$NON-NLS-2$
        {
            temp = temp.substring(0, temp.length() - 1);
        }
        assertTrue(answer, answer.contains(file));
        assertFalse(answer, answer.contains(temp));
        assertFalse(answer, answer.contains(temp.replace("\\", "\\\\"))); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
