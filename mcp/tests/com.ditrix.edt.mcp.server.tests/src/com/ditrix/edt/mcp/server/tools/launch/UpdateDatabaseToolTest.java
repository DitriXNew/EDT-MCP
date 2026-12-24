/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import com.ditrix.edt.mcp.server.utils.LaunchPortConflictMessages;
import com.ditrix.edt.mcp.server.utils.LaunchConflictWatches;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.MultiStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationType;
import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.tools.impl.InfobaseSessionsTool;
import com.ditrix.edt.mcp.server.tools.launch.UpdateDatabaseTool.ApplicationFallback; // same package: explicit for the nested seam type
import com.ditrix.edt.mcp.server.utils.ApplicationSupport;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils.DeclaredBaseProject;
import com.ditrix.edt.mcp.server.utils.ExternalInfobaseChangesPolicy;
import com.ditrix.edt.mcp.server.utils.FakeDependentProjects;
import com.ditrix.edt.mcp.server.utils.ApplicationUpdateJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission.ProjectUse;
import com.ditrix.edt.mcp.server.utils.BackgroundJobRenderer;
import com.ditrix.edt.mcp.server.utils.InfobaseSessionSupport;
import com.ditrix.edt.mcp.server.utils.InfobaseSessionSupport.SessionInfo;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils;
import com.ditrix.edt.mcp.server.utils.LaunchUpdateDialogAutoConfirmer;
import com.ditrix.edt.mcp.server.utils.StandaloneServerSupport;
import com.e1c.g5.dt.applications.ApplicationException;
import com.e1c.g5.dt.applications.ApplicationUpdateState;
import com.e1c.g5.dt.applications.ApplicationUpdateType;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.e1c.g5.dt.applications.IApplicationType;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Tests for {@link UpdateDatabaseTool}.
 * <p>
 * Covers tool metadata, the input schema, and the projectName/applicationId
 * required-argument validation in the "no launchConfigurationName" branch, which
 * returns before any live launch-manager access. This is a destructive tool вЂ”
 * the tests only exercise the argument-validation sentinels (which return before
 * any database update); the actual update is covered by the E2E suite.
 * <p>
 * Also covers the #258 {@code InternalInfo} error-hint logic (via the package-private
 * {@link UpdateDatabaseTool#describeInternalInfoHint} and
 * {@link UpdateDatabaseTool#buildApplicationErrorResult} seams) and the guide's
 * documentation of the long-running-update / {@code get_mcp_history} workflow.
 * <p>
 * Issue #453 added {@link UpdateDatabaseTool#buildUnexpectedErrorResult}, the message for a
 * failure that is not an {@code ApplicationException}: it must describe the platform failure
 * instead of concatenating a {@code null} message, name the next step for a tool that changed an
 * infobase irreversibly, and keep the port-reassignment note and the {@code terminatedClient}
 * flag it already carried. Its pins are deliberately one literal per {@code @Test} вЂ” JUnit stops
 * a method at its first failed assertion, so a method holding several would only ever exercise
 * the first вЂ” and they pin the ABSENCE of each optional field on the false side of its condition,
 * because a presence-only pin passes just as happily against an unconditional write.
 * <p>
 * Issue #379 added four package-private seams, all reachable without a live EDT:
 * {@link UpdateDatabaseTool#resolveLaunchConfigTarget} (the whole named-configuration
 * decision, against a mocked {@code ILaunchConfiguration}),
 * {@link UpdateDatabaseTool#effectiveApplicationId} (the config-vs-caller merge rule),
 * {@link UpdateDatabaseTool#resolveSoleApplicationId} (the narrowed default-application
 * fallback for a configuration with no application binding вЂ” substitute only when the
 * project has EXACTLY ONE application, refuse otherwise) and
 * {@link UpdateDatabaseTool#describeLaunchIdentifierHint} (the diagnosis for the synthetic
 * {@code launch:}/{@code attach:} identifiers {@code list_configurations} publishes under
 * its own {@code applicationId} key).
 * <p>
 * <b>What these seams do NOT pin</b>, deliberately: the two lines of {@code execute} that look
 * the configuration up by name ({@code DebugPlugin.getDefault().getLaunchManager()}) and then
 * call the fallback when the merged id came back empty. Both need a live launch manager and an
 * EDT-contributed launch type, which this bundle's unit runtime does not have вЂ” the same reason
 * the pre-existing tests here stop at argument validation. Everything either side of those two
 * lines is covered above.
 */
public class UpdateDatabaseToolTest
{
    @Test
    public void executeKeepsPreviewSynchronousAndQueuesOnlyConfirmedUpdate() throws Exception
    {
        CountDownLatch occupied = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (BackgroundJobs jobs = new BackgroundJobs(8, 1))
        {
            jobs.start("occupied", 30_000, "Occupying the worker", progress -> {
                occupied.countDown();
                awaitJobRelease(release);
                return "done";
            });
            assertTrue(occupied.await(5, TimeUnit.SECONDS));
            UpdateDatabaseTool tool = new UpdateDatabaseTool(jobs, new ApplicationUpdateJobs(jobs));
            Map<String, String> args = new HashMap<>(Map.of("projectName", "NoSuchProject712",
                "applicationId", "app", "waitSeconds", "0"));
            String preview = tool.execute(args);
            assertFalse(JsonParser.parseString(preview).getAsJsonObject().get("success").getAsBoolean());
            assertTrue(preview, preview.contains("Project not found: NoSuchProject712"));
            args.put("confirm", "true");
            String pending = tool.execute(args);
            String id = JsonParser.parseString(pending).getAsJsonObject().get("jobId").getAsString();
            assertEquals(UpdateDatabaseTool.NAME, jobs.get(id).getOwningTool());
            release.countDown();
            assertEquals(preview, jobs.await(id, 5_000).getResult());
        }
        finally
        {
            release.countDown();
        }
    }

    @Test
    public void strayBslFilesAreWarnedInThePreviewAndInTheJobResultGetJobStatusRenders() throws Exception
    {
        IProject project = org.eclipse.core.resources.ResourcesPlugin.getWorkspace().getRoot()
            .getProject("stray-bsl-1344-" + java.util.UUID.randomUUID());
        CountDownLatch occupied = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (BackgroundJobs jobs = new BackgroundJobs(8, 1))
        {
            // The only worker is busy, so the confirmed call answers with a jobId to poll.
            jobs.start("occupied", 30_000, "Occupying the worker", progress -> {
                occupied.countDown();
                awaitJobRelease(release);
                return "done";
            });
            assertTrue(occupied.await(5, TimeUnit.SECONDS));
            project.create(null);
            project.open(null);
            org.eclipse.core.resources.IFolder tmp = project.getFolder(".qwen");
            tmp.create(true, true, null);
            tmp.getFile("draft.bsl").create(new java.io.ByteArrayInputStream(new byte[0]), true, null);
            UpdateDatabaseTool tool = new UpdateDatabaseTool(jobs, new ApplicationUpdateJobs(jobs));
            Map<String, String> args = new HashMap<>(Map.of("projectName", project.getName(),
                "applicationId", "app", "waitSeconds", "0"));
            String preview = tool.execute(args);
            assertTrue(preview, preview.contains("\"strayModuleFiles\""));
            assertTrue(preview, preview.contains(".qwen/draft.bsl"));
            args.put("confirm", "true");
            String pending = tool.execute(args);
            String id = JsonParser.parseString(pending).getAsJsonObject().get("jobId").getAsString();
            release.countDown();
            var snapshot = jobs.await(id, 5_000);
            assertTrue(String.valueOf(snapshot.getResult()), String.valueOf(snapshot.getResult())
                .contains(".qwen/draft.bsl"));
            assertTrue(BackgroundJobRenderer.render(snapshot).contains("\"strayModuleFiles\""));
        }
        finally
        {
            release.countDown();
            if (project.exists())
            {
                project.delete(true, true, null);
            }
        }
    }

    @Test
    public void backgroundUpdateReturnsUnchangedInlineResult() throws Exception
    {
        try (BackgroundJobs jobs = new BackgroundJobs(8, 2))
        {
            UpdateDatabaseTool tool = new UpdateDatabaseTool(jobs, new ApplicationUpdateJobs(jobs));
            String expected = "{\"success\":true,\"action\":\"updated\",\"stateAfter\":\"UPDATED\"}";
            assertEquals(expected, tool.startUpdateJob("project", "app", 5, () -> expected));
        }
    }

    @Test
    public void anUpdateIsRefusedWhileAGitJobRewritesTheProjectOrItsBase() throws Exception
    {
        for (String owner : List.of("git", "switch_git_branch", "create_git_branch")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            CountDownLatch release = new CountDownLatch(1);
            try (BackgroundJobs jobs = new BackgroundJobs(8, 2))
            {
                UpdateDatabaseTool tool = new UpdateDatabaseTool(jobs, new ApplicationUpdateJobs(jobs));
                String id = holdProject(jobs, owner, ProjectUse.REWRITE, "base", release); //$NON-NLS-1$
                String refusal = tool.startUpdateJob("extension", "app", 0, () -> { //$NON-NLS-1$ //$NON-NLS-2$
                    throw new AssertionError("Published while the files are being replaced"); //$NON-NLS-1$
                }, List.of("base")); //$NON-NLS-1$
                JsonObject json = JsonParser.parseString(refusal).getAsJsonObject();
                assertFalse(refusal, json.get("success").getAsBoolean()); //$NON-NLS-1$
                assertEquals(id, json.get("blockingJobId").getAsString()); //$NON-NLS-1$
                assertEquals("another project is free", "{}", tool.startUpdateJob("other", "app", 5, () -> "{}")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            }
            finally
            {
                release.countDown();
            }
        }
    }

    @Test
    public void anUpdateIsNotRefusedByAProjectJobThatRewritesNoFiles() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        try (BackgroundJobs jobs = new BackgroundJobs(8, 2))
        {
            holdProject(jobs, "export_configuration_to_xml", ProjectUse.EXCLUSIVE, "project", release); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals("{}", new UpdateDatabaseTool(jobs, new ApplicationUpdateJobs(jobs)) //$NON-NLS-1$
                .startUpdateJob("project", "app", 5, () -> "{}")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        finally
        {
            release.countDown();
        }
    }

    private static String holdProject(BackgroundJobs jobs, String owner, ProjectUse use, String project,
        CountDownLatch release)
    {
        return new BackgroundJobAdmission(jobs, owner, "accepted").start(null, use, List.of(project), null, progress -> { //$NON-NLS-1$
            awaitJobRelease(release);
            return "{}"; //$NON-NLS-1$
        }).job().getId();
    }

    @Test
    public void aRefusalNamesTheToolThatOwnsTheRunningUpdate() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        try (BackgroundJobs jobs = new BackgroundJobs(8, 2))
        {
            ApplicationUpdateJobs updates = new ApplicationUpdateJobs(jobs);
            ApplicationUpdateJobs.Submission launch = updates.start(LaunchTool.NAME, "accepted", "project", "app", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                () -> {
                    awaitJobRelease(release);
                    return "{}"; //$NON-NLS-1$
                }, List.of("project")); //$NON-NLS-1$
            String refusal = new UpdateDatabaseTool(jobs, updates).startUpdateJob("project", "app", 0, () -> { //$NON-NLS-1$ //$NON-NLS-2$
                throw new AssertionError("Duplicate update ran"); //$NON-NLS-1$
            });
            JsonObject json = JsonParser.parseString(refusal).getAsJsonObject();
            assertFalse(refusal, json.get("success").getAsBoolean()); //$NON-NLS-1$
            assertEquals(launch.job().getId(), json.get("jobId").getAsString()); //$NON-NLS-1$
            assertTrue(refusal, refusal.contains("already has a running launch job '" + launch.job().getId() + "'")); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(refusal, refusal.contains("update_database job")); //$NON-NLS-1$
        }
        finally
        {
            release.countDown();
        }
    }

    @Test
    public void pendingUpdateCompletesWithOriginalFailureNotesAndRejectsDuplicate() throws Exception
    {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (BackgroundJobs jobs = new BackgroundJobs(8, 2))
        {
            ApplicationUpdateJobs updates = new ApplicationUpdateJobs(jobs);
            UpdateDatabaseTool tool = new UpdateDatabaseTool(jobs, updates);
            String expected = appendAccessSettingsDialogFailureForJobTest();
            String pending = tool.startUpdateJob("project", "app", 1, () -> {
                entered.countDown();
                awaitJobRelease(release);
                return expected;
            });
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            String jobId = JsonParser.parseString(pending).getAsJsonObject().get("jobId").getAsString();
            assertTrue(pending.contains("get_job_status"));
            String duplicate = new UpdateDatabaseTool(jobs, updates).startUpdateJob("project", "app", 0, () -> {
                throw new AssertionError("Duplicate update ran");
            });
            assertFalse(JsonParser.parseString(duplicate).getAsJsonObject().get("success").getAsBoolean());
            assertTrue(duplicate.contains(jobId));
            assertTrue(duplicate, duplicate.contains("already has a running update_database job '" + jobId + "'")); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(BackgroundJobs.CancellationOutcome.ALREADY_COMMITTED,
                jobs.cancel(jobId).getOutcome());
            assertEquals(BackgroundJobs.Status.RUNNING, jobs.get(jobId).getStatus());
            release.countDown();
            var snapshot = jobs.await(jobId, 5_000);
            assertEquals(BackgroundJobs.Status.DONE, snapshot.getStatus());
            assertEquals(expected, snapshot.getResult());
            assertTrue(BackgroundJobRenderer.render(snapshot).contains(expected));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (jobs.get(jobId).isClaimed() && System.nanoTime() < deadline)
            {
                Thread.sleep(5);
            }
            assertNull(updates.runningJobId("project", "app"));
            assertEquals(expected, tool.startUpdateJob("project", "app", 5, () -> expected));
        }
        finally
        {
            release.countDown();
        }
    }

    @Test
    public void updateIsRefusedWhileABaseChangeReservesTheProject() throws Exception
    {
        try (BackgroundJobs jobs = new BackgroundJobs(8, 2))
        {
            ApplicationUpdateJobs updates = new ApplicationUpdateJobs(jobs);
            UpdateDatabaseTool tool = new UpdateDatabaseTool(jobs, updates);
            try (ApplicationUpdateJobs.Reservation reservation =
                updates.reserve(java.util.List.of("Ext", "Base"), "set_extension_base_project for 'Ext'"))
            {
                assertTrue(reservation.acquired());
                // keyed by the requested extension, effective project is the (reserved) base
                String refused = tool.startUpdateJob("Other", "app", 0, () -> {
                    throw new AssertionError("The update ran during a base change");
                }, java.util.List.of("Other", "Base"));
                JsonObject json = JsonParser.parseString(refused).getAsJsonObject();
                assertFalse(json.get("success").getAsBoolean());
                assertTrue(refused, refused.contains("base project change is in progress"));
                assertTrue(refused, refused.contains("set_extension_base_project"));
            }
            String expected = "{\"success\":true,\"action\":\"updated\"}";
            assertEquals(expected, tool.startUpdateJob("Other", "app", 5, () -> expected,
                java.util.List.of("Other", "Base")));
        }
    }

    /**
     * The scope an update job is recorded with comes from routing, not from the test: an extension with
     * applications of its own is still updated through its base, so a base change of ANOTHER extension of that
     * base (which reserves the base) and this update must exclude each other.
     */
    @Test
    public void anUpdateOfAnExtensionWithItsOwnApplicationsIsKeyedByItsBaseToo() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        List<IApplication> ownApplications = List.of(mock(IApplication.class));
        when(manager.getApplications(extension)).thenReturn(ownApplications);
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade);
        UpdateDatabaseTool.Redirect redirect = new UpdateDatabaseTool.Redirect();
        UpdateDatabaseTool.Route route = UpdateDatabaseTool.route("Trade.Helper", extension, dependents, //$NON-NLS-1$
            name -> READY, p -> ownerOf(manager, p, dependents), redirect);
        assertNull(route.errorJson);
        assertEquals("the extension owns the application, so the call is not redirected", //$NON-NLS-1$
            "Trade.Helper", route.projectName); //$NON-NLS-1$
        assertNull(redirect.requestedProject());

        java.util.Set<String> scope = redirect.involvedProjects(route.projectName);
        assertEquals(java.util.Set.of("Trade.Helper", "Trade"), scope); //$NON-NLS-1$ //$NON-NLS-2$

        try (BackgroundJobs jobs = new BackgroundJobs(8, 2))
        {
            ApplicationUpdateJobs updates = new ApplicationUpdateJobs(jobs);
            UpdateDatabaseTool tool = new UpdateDatabaseTool(jobs, updates);
            // another extension of the same base is being moved: its change holds the base
            try (ApplicationUpdateJobs.Reservation reservation = updates.reserve(
                java.util.List.of("Trade.Other", "Trade", "Retail"), "set_extension_base_project for 'Trade.Other'")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            {
                assertTrue(reservation.acquired());
                String refused = tool.startUpdateJob(route.projectName, "app", 0, () -> { //$NON-NLS-1$
                    throw new AssertionError("The update ran while its base was reserved for a base change"); //$NON-NLS-1$
                }, scope);
                assertFalse(refused, JsonParser.parseString(refused).getAsJsonObject().get("success").getAsBoolean()); //$NON-NLS-1$
                assertTrue(refused, refused.contains("base project change is in progress")); //$NON-NLS-1$
            }
            // the other direction: while the update runs, the base cannot be reserved
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            try
            {
                tool.startUpdateJob(route.projectName, "app", 0, () -> { //$NON-NLS-1$
                    entered.countDown();
                    awaitJobRelease(release);
                    return "{\"success\":true}"; //$NON-NLS-1$
                }, scope);
                assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
                try (ApplicationUpdateJobs.Reservation reservation = updates.reserve(
                    java.util.List.of("Trade.Other", "Trade", "Retail"), "set_extension_base_project for 'Trade.Other'")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                {
                    assertFalse("a base change must not start under an update that goes through the base", //$NON-NLS-1$
                        reservation.acquired());
                    assertNotNull(reservation.runningJobId());
                }
            }
            finally
            {
                release.countDown();
            }
        }
    }

    /** A redirected update keeps the project the caller named in its scope, next to the base it continues with. */
    @Test
    public void aRedirectedUpdateIsKeyedByTheExtensionItWasAskedFor() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        IApplication application = mock(IApplication.class);
        when(manager.getApplications(extension)).thenReturn(List.of());
        when(manager.getApplications(trade)).thenReturn(List.of(application));
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade);
        UpdateDatabaseTool.Redirect redirect = new UpdateDatabaseTool.Redirect();
        UpdateDatabaseTool.Route route = UpdateDatabaseTool.route("Trade.Helper", extension, dependents, //$NON-NLS-1$
            name -> READY, p -> ownerOf(manager, p, dependents), redirect);
        assertEquals("Trade", route.projectName); //$NON-NLS-1$

        assertEquals(java.util.Set.of("Trade.Helper", "Trade"), redirect.involvedProjects(route.projectName)); //$NON-NLS-1$ //$NON-NLS-2$

        // a configuration project has no base: itself only
        UpdateDatabaseTool.Redirect plain = new UpdateDatabaseTool.Redirect();
        UpdateDatabaseTool.Route byBase = UpdateDatabaseTool.route("Trade", trade, dependents, name -> READY, //$NON-NLS-1$
            p -> ownerOf(manager, p, dependents), plain);
        assertEquals(java.util.Set.of("Trade"), plain.involvedProjects(byBase.projectName)); //$NON-NLS-1$
    }

    private static String appendAccessSettingsDialogFailureForJobTest()
    {
        return UpdateDatabaseTool.appendAccessSettingsDialogFailure(
            "{\"success\":false,\"error\":\"Load failed\",\"applicationId\":\"app\"}", 0, 1);
    }

    private static void awaitJobRelease(CountDownLatch release)
    {
        try
        {
            assertTrue("Worker was not released", release.await(10, TimeUnit.SECONDS));
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new AssertionError("Update worker was interrupted", e);
        }
    }

    @Test
    public void interruptingClientWaitDoesNotInterruptUpdate() throws Exception
    {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<String> response = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<Thread> worker = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean callerInterrupted = new java.util.concurrent.atomic.AtomicBoolean();
        try (BackgroundJobs jobs = new BackgroundJobs(8, 1))
        {
            ApplicationUpdateJobs updates = new ApplicationUpdateJobs(jobs);
            UpdateDatabaseTool tool = new UpdateDatabaseTool(jobs, updates);
            Thread client = new Thread(() -> {
                response.set(tool.startUpdateJob("project", "app", 45, () -> {
                    worker.set(Thread.currentThread());
                    entered.countDown();
                    awaitJobRelease(release);
                    return "{\"success\":true,\"stateAfter\":\"UPDATED\"}";
                }));
                callerInterrupted.set(Thread.currentThread().isInterrupted());
            });
            client.start();
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertTrue(worker.get() != client);
            client.interrupt();
            client.join(5_000);
            assertFalse(client.isAlive());
            assertTrue(callerInterrupted.get());
            String jobId = JsonParser.parseString(response.get()).getAsJsonObject().get("jobId").getAsString();
            assertEquals(BackgroundJobs.Status.RUNNING, jobs.get(jobId).getStatus());
            assertFalse(worker.get().isInterrupted());
            release.countDown();
            assertEquals(BackgroundJobs.Status.DONE, jobs.await(jobId, 5_000).getStatus());
        }
        finally
        {
            release.countDown();
        }
    }

    @Test
    public void invalidWaitIsRejectedBeforeTargetResolution()
    {
        for (String invalid : List.of("-1", "46", "no", "1.5"))
        {
            String result = new UpdateDatabaseTool().execute(Map.of("waitSeconds", invalid));
            assertTrue(result, result.contains("waitSeconds must be an integer from 0 to 45"));
        }
    }

    @Test
    public void queuedUpdateCanBeCancelledWithoutEnteringThePlatform() throws Exception
    {
        CountDownLatch occupied = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (BackgroundJobs jobs = new BackgroundJobs(8, 1))
        {
            var blocker = jobs.start("occupied", 30_000, "Occupying the worker", progress -> {
                occupied.countDown();
                awaitJobRelease(release);
                return "done";
            });
            assertTrue(occupied.await(5, TimeUnit.SECONDS));
            UpdateDatabaseTool tool = new UpdateDatabaseTool(jobs, new ApplicationUpdateJobs(jobs));
            String pending = tool.startUpdateJob("project", "app", 0, () -> {
                throw new AssertionError("Cancelled queued update reached the platform");
            });
            String id = JsonParser.parseString(pending).getAsJsonObject().get("jobId").getAsString();
            assertEquals(BackgroundJobs.CancellationOutcome.CANCELLED, jobs.cancel(id).getOutcome());
            release.countDown();
            assertEquals(BackgroundJobs.Status.DONE, jobs.await(blocker.getId(), 5_000).getStatus());
            assertEquals(BackgroundJobs.Status.CANCELLED, jobs.get(id).getStatus());
        }
        finally
        {
            release.countDown();
        }
    }

    @Test
    public void launchRefusesRunningUpdateAndPreflightStillChecksPlatformState() throws Exception
    {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getName()).thenReturn("launch-job-project");
        IApplicationManager manager = mock(IApplicationManager.class);
        IApplication application = mock(IApplication.class);
        when(manager.getApplication(project, "app")).thenReturn(Optional.of(application));
        when(manager.getUpdateState(application)).thenReturn(ApplicationUpdateState.BEING_UPDATED);
        String jobId = null;
        try
        {
            String pending = new UpdateDatabaseTool().startUpdateJob("launch-job-project", "app", 0, () -> {
                var lock = com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.lockFor("launch-job-project", "app");
                assertTrue(lock.tryAcquire(0, null).acquired());
                try
                {
                    entered.countDown();
                    awaitJobRelease(release);
                    return "{}";
                }
                finally { lock.unlock(); }
            });
            jobId = JsonParser.parseString(pending).getAsJsonObject().get("jobId").getAsString();
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            String refusal = com.ditrix.edt.mcp.server.utils.LaunchApplicationUpdate
                .deferredUpdatePreflight(project, "app", manager).orElseThrow();
            assertTrue(refusal, refusal.contains("being updated right now"));
            verify(manager).getApplication(project, "app");
            ILaunchConfiguration config = mock(ILaunchConfiguration.class);
            when(config.getAttribute(LaunchConfigUtils.ATTR_PROJECT_NAME, "")).thenReturn("launch-job-project");
            when(config.getAttribute(LaunchConfigUtils.ATTR_APPLICATION_ID, "")).thenReturn("app");
            String launchError = ClientLaunchDispatch.performLaunch(config, false, ExternalInfobaseChangesPolicy.DEFAULT);
            assertTrue(launchError, launchError.contains("update_database job " + jobId));
            assertTrue(launchError, launchError.contains("poll get_job_status and launch after it finishes"));
            verify(config, never()).launch(any(), any());
        }
        finally
        {
            release.countDown();
            if (jobId != null) { BackgroundJobs.shared().await(jobId, 5_000); }
        }
    }

    private static final SessionInfo DESIGNER_SESSION = new SessionInfo(
        "11111111-1111-1111-1111-111111111111", 1L, "Designer", //$NON-NLS-1$ //$NON-NLS-2$
        "agent@example.com", "private-host", //$NON-NLS-1$ //$NON-NLS-2$
        "2026-01-01T10:00:00", "2026-01-01T10:01:00", true, "1"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    @Test
    public void testName()
    {
        assertEquals("update_database", new UpdateDatabaseTool().getName()); //$NON-NLS-1$
    }

    @Test
    public void testNameConstant()
    {
        assertEquals(UpdateDatabaseTool.NAME, new UpdateDatabaseTool().getName());
    }

    @Test
    public void testResponseTypeJson()
    {
        assertEquals(ResponseType.JSON, new UpdateDatabaseTool().getResponseType());
    }

    @Test
    public void testConnectsToInfobaseIsTrue()
    {
        // #270: update_database opens a live connection to run the update вЂ” it must arm
        // the auth-dialog suppressor's activity window.
        assertTrue(new UpdateDatabaseTool().connectsToInfobase());
    }

    @Test
    public void failureGainsAccessDialogDiagnosticOnlyWhenCounterMoved()
    {
        String failure = "{\"success\":false,\"error\":\"update failed\"}"; //$NON-NLS-1$

        String unchanged = UpdateDatabaseTool.appendAccessSettingsDialogFailure(failure, 4, 4);
        String observed = UpdateDatabaseTool.appendAccessSettingsDialogFailure(failure, 4, 5);

        assertEquals(failure, unchanged);
        assertTrue(observed.contains("while this call ran")); //$NON-NLS-1$
        assertFalse(observed.contains("by this call")); //$NON-NLS-1$
    }

    @Test
    public void successNeverGainsAccessDialogDiagnostic()
    {
        String success = "{\"success\":true,\"message\":\"updated\"}"; //$NON-NLS-1$

        assertEquals(success, UpdateDatabaseTool.appendAccessSettingsDialogFailure(success, 4, 5));
    }

    @Test
    public void testReturnsInfobaseDataIsFalseWithoutSuccessfulPersonalData()
    {
        assertFalse(new UpdateDatabaseTool().returnsInfobaseData());
    }

    @Test
    public void testDescriptionNotEmpty()
    {
        String desc = new UpdateDatabaseTool().getDescription();
        assertNotNull(desc);
        assertTrue(desc.length() > 0);
    }

    @Test
    public void testSchemaDeclaresParameters()
    {
        String schema = new UpdateDatabaseTool().getInputSchema();
        assertNotNull(schema);
        assertTrue(schema.contains("\"launchConfigurationName\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"projectName\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"applicationId\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"fullUpdate\"")); //$NON-NLS-1$
        assertTrue("schema must declare the confirm gate", schema.contains("\"confirm\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("schema must declare the terminateRunningClients opt-out", //$NON-NLS-1$
            schema.contains("\"terminateRunningClients\"")); //$NON-NLS-1$
        assertTrue("schema must declare the default-on session safety pre-flight", //$NON-NLS-1$
            schema.contains("\"checkInfobaseSessions\"")); //$NON-NLS-1$
        // autoRestructure was removed: the EDT update API (IApplicationManager.update /
        // ExecutionContext) has no per-call restructure-confirmation switch, so the parameter
        // could never influence the update вЂ” advertising it misled unattended clients.
        assertFalse("autoRestructure must not reappear without being wired into the EDT call", //$NON-NLS-1$
            schema.contains("\"autoRestructure\"")); //$NON-NLS-1$
    }

    @Test
    public void testSchemaAndGuideDeclareTheBranchBindingOptOut()
    {
        // The refusal names ignoreBranchBinding=true, so the knob must be reachable (#459).
        String schema = new UpdateDatabaseTool().getInputSchema();
        assertTrue("schema must declare the branch-binding opt-out", //$NON-NLS-1$
            schema.contains("\"" + UpdateDatabaseTool.KEY_IGNORE_BRANCH_BINDING + "\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("ignoreBranchBinding", UpdateDatabaseTool.KEY_IGNORE_BRANCH_BINDING); //$NON-NLS-1$
        String guide = new UpdateDatabaseTool().getGuide();
        assertTrue(guide.contains("## Branch binding")); //$NON-NLS-1$
        assertTrue(guide.contains("ignoreBranchBinding")); //$NON-NLS-1$
    }

    @Test
    public void testBindingRefusalWithoutTerminationOmitsTerminatedClient()
    {
        String json = UpdateDatabaseTool.bindingRefusalResult("Refusing to update: x", false); //$NON-NLS-1$
        assertTrue(json, json.contains("\"success\":false")); //$NON-NLS-1$
        assertTrue(json, json.contains("Refusing to update: x")); //$NON-NLS-1$
        assertFalse("absent unless a client was terminated, like every other path", //$NON-NLS-1$
            json.contains("terminatedClient")); //$NON-NLS-1$
        assertFalse("a pre-update refusal is not an unknown mutation outcome", //$NON-NLS-1$
            json.contains("mutationOutcome")); //$NON-NLS-1$
    }

    @Test
    public void testBindingRefusalAfterTerminationReportsIt()
    {
        String json = UpdateDatabaseTool.bindingRefusalResult("Refusing to update: x", true); //$NON-NLS-1$
        assertTrue(json, json.contains("\"terminatedClient\":true")); //$NON-NLS-1$
        assertTrue("a terminated client is a committed side effect", //$NON-NLS-1$
            json.contains("\"mutationCommitted\":true")); //$NON-NLS-1$
    }

    @Test
    public void testSchemaDeclaresTheStandaloneServerPortConflictPolicy()
    {
        // Without it the port-conflict refusal names a knob the caller cannot reach (#434).
        String schema = new UpdateDatabaseTool().getInputSchema();
        assertTrue("schema must declare the port-conflict policy", //$NON-NLS-1$
            schema.contains("\"standaloneServerPortConflict\"")); //$NON-NLS-1$
        assertTrue("and both of its answers must be documented in the schema", //$NON-NLS-1$
            schema.contains("reassign") && schema.contains("cancel")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testUnknownPortConflictValueIsRejectedNamingTheValue()
    {
        // Parsed BEFORE any workbench access, so this is reachable headlessly - and the refusal
        // must echo the rejected token, not just say "invalid".
        java.util.Map<String, String> params = new java.util.HashMap<>();
        params.put("projectName", "Any"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("applicationId", "Any"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("standaloneServerPortConflict", "free-ports"); //$NON-NLS-1$ //$NON-NLS-2$
        String json = new UpdateDatabaseTool().execute(params);
        assertTrue("the refusal must name the rejected value", json.contains("free-ports")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("and list what IS accepted", json.contains("reassign")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testOutputSchemaDeclaresConfirmPreviewFields()
    {
        // The confirm-preview adds action ('preview'/'updated') + confirmationRequired to the
        // success envelope so a client can distinguish a preview from an applied update.
        String schema = new UpdateDatabaseTool().getOutputSchema();
        assertNotNull(schema);
        assertTrue("outputSchema must declare action", schema.contains("\"action\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("outputSchema must declare confirmationRequired", //$NON-NLS-1$
            schema.contains("\"confirmationRequired\"")); //$NON-NLS-1$
    }

    @Test
    public void testOutputSchemaDeclaresTerminateFields()
    {
        // The free-the-infobase behaviour reports terminatedClient on an applied update and
        // willTerminateRunningClients on a preview, so a client can see the lock-freeing side effect.
        String schema = new UpdateDatabaseTool().getOutputSchema();
        assertNotNull(schema);
        assertTrue("outputSchema must declare terminatedClient", //$NON-NLS-1$
            schema.contains("\"terminatedClient\"")); //$NON-NLS-1$
        assertTrue("outputSchema must declare willTerminateRunningClients", //$NON-NLS-1$
            schema.contains("\"willTerminateRunningClients\"")); //$NON-NLS-1$
        assertTrue("outputSchema must declare willCheckInfobaseSessions", //$NON-NLS-1$
            schema.contains("\"willCheckInfobaseSessions\"")); //$NON-NLS-1$
    }

    @Test
    public void outputSchemaDeclaresSessionRefusalAndFailureFieldsWithMatchingShapes()
    {
        JsonObject updateProperties = JsonParser.parseString(
            new UpdateDatabaseTool().getOutputSchema()).getAsJsonObject()
            .getAsJsonObject("properties"); //$NON-NLS-1$
        JsonObject sessionProperties = JsonParser.parseString(
            new InfobaseSessionsTool().getOutputSchema()).getAsJsonObject()
            .getAsJsonObject("properties"); //$NON-NLS-1$
        SessionInfo blocker = new SessionInfo(
            "22222222-2222-2222-2222-222222222222", 42L, "1CV8C", "User", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "desk", "2026-01-01T10:00:00", "2026-01-01T10:01:00", false, "42"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        JsonObject blocking = JsonParser.parseString(UpdateDatabaseTool.blockingSessionsError(
            "Demo", "ServerApplication.Demo", List.of(blocker), true)).getAsJsonObject(); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject caused = JsonParser.parseString(UpdateDatabaseTool.buildApplicationErrorResult(
            new ApplicationException("Infobase is locked", new IllegalStateException("busy")), //$NON-NLS-1$ //$NON-NLS-2$
            "Demo", "ServerApplication.Demo", false, false)).getAsJsonObject(); //$NON-NLS-1$ //$NON-NLS-2$

        for (String emitted : blocking.keySet())
        {
            assertTrue("outputSchema omits blocking-session field: " + emitted, //$NON-NLS-1$
                updateProperties.has(emitted));
        }
        for (String emitted : caused.keySet())
        {
            assertTrue("outputSchema omits ApplicationException field: " + emitted, //$NON-NLS-1$
                updateProperties.has(emitted));
        }
        assertTrue("the opaque update failure marker must be visible to schema-driven clients", //$NON-NLS-1$
            updateProperties.has("mutationOutcomeUnknown")); //$NON-NLS-1$
        assertEquals(sessionProperties.getAsJsonObject("reachable").get("type"), //$NON-NLS-1$ //$NON-NLS-2$
            updateProperties.getAsJsonObject("reachable").get("type")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(sessionProperties.getAsJsonObject("sessions").get("type"), //$NON-NLS-1$ //$NON-NLS-2$
            updateProperties.getAsJsonObject("sessions").get("type")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(sessionProperties.getAsJsonObject("sessions").getAsJsonObject("items"), //$NON-NLS-1$ //$NON-NLS-2$
            updateProperties.getAsJsonObject("sessions").getAsJsonObject("items")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testDescriptionMentionsConfirmPreview()
    {
        // The always-loaded description must advertise the two-phase guard so an agent does not
        // expect a bare call to mutate the infobase.
        String desc = new UpdateDatabaseTool().getDescription();
        assertTrue("description must mention the confirm-preview gate", //$NON-NLS-1$
            desc.toLowerCase().contains("confirm")); //$NON-NLS-1$
    }

    @Test
    public void testDescriptionAndGuideRequireSessionInspectionFirst()
    {
        String description = new UpdateDatabaseTool().getDescription();
        String guide = new UpdateDatabaseTool().getGuide();
        assertTrue(description.contains("infobase_sessions(action='list')")); //$NON-NLS-1$
        assertTrue(description.contains("action='terminate'")); //$NON-NLS-1$
        assertTrue(guide.contains("checkInfobaseSessions")); //$NON-NLS-1$
        assertTrue(guide.contains("reachable=false")); //$NON-NLS-1$
        assertTrue(guide.contains("all=true, confirm=true")); //$NON-NLS-1$
    }

    @Test
    public void testBlockingSessionsErrorOmitsPersonalDataAndNamesExactFollowUpCalls()
    {
        assertTrue(InfobaseSessionSupport.appliesTo(
            applicationWithType(StandaloneServerSupport.WST_SERVER_APP_TYPE)));
        SessionInfo blocker = new SessionInfo(
            "22222222-2222-2222-2222-222222222222", 42L, "1CV8C", "User", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "desk", "2026-01-01T10:00:00", "2026-01-01T10:01:00", false, "42"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        JsonObject result = JsonParser.parseString(UpdateDatabaseTool.blockingSessionsError(
            "Demo", "ServerApplication.Demo", List.of(blocker), false)).getAsJsonObject(); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject expected = JsonParser.parseString("{" //$NON-NLS-1$
            + "\"success\":false," //$NON-NLS-1$
            + "\"error\":\"Database update refused because 1 non-agent infobase session(s) " //$NON-NLS-1$
            + "remain: sessionId=22222222-2222-2222-2222-222222222222, sessionNumber=42, " //$NON-NLS-1$
            + "applicationKind=1CV8C, startedAt=2026-01-01T10:00:00, " //$NON-NLS-1$
            + "lastActiveAt=2026-01-01T10:01:00. Run infobase_sessions(action='list', " //$NON-NLS-1$
            + "projectName='Demo', applicationId='ServerApplication.Demo') to see who holds them. " //$NON-NLS-1$
            + "Clear them first with infobase_sessions(action='terminate', projectName='Demo', " //$NON-NLS-1$
            + "applicationId='ServerApplication.Demo', all=true, confirm=true), then retry " //$NON-NLS-1$
            + "update_database. Designer sessions are not blockers and are always excluded from " //$NON-NLS-1$
            + "all=true.\",\"project\":\"Demo\"," //$NON-NLS-1$
            + "\"applicationId\":\"ServerApplication.Demo\",\"reachable\":true," //$NON-NLS-1$
            + "\"sessions\":[{\"sessionId\":\"22222222-2222-2222-2222-222222222222\"," //$NON-NLS-1$
            + "\"sessionNumber\":42,\"applicationKind\":\"1CV8C\"," //$NON-NLS-1$
            + "\"startedAt\":\"2026-01-01T10:00:00\"," //$NON-NLS-1$
            + "\"lastActiveAt\":\"2026-01-01T10:01:00\"}]}") //$NON-NLS-1$
            .getAsJsonObject();

        assertEquals(expected, result);
        JsonObject session = result.getAsJsonArray("sessions").get(0).getAsJsonObject(); //$NON-NLS-1$
        assertTrue(session.has("sessionId")); //$NON-NLS-1$
        assertTrue(session.has("sessionNumber")); //$NON-NLS-1$
        assertTrue(session.has("applicationKind")); //$NON-NLS-1$
        assertTrue(session.has("startedAt")); //$NON-NLS-1$
        assertTrue(session.has("lastActiveAt")); //$NON-NLS-1$
        assertFalse(session.has("userName")); //$NON-NLS-1$
        assertFalse(session.has("host")); //$NON-NLS-1$
    }

    @Test
    public void blockingSessionsErrorKeepsDocumentedApplicationKindsWithOriginalCase()
    {
        for (String applicationKind : List.of(
            "1CV8C", "Designer", "designer")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            SessionInfo blocker = new SessionInfo(
                "22222222-2222-2222-2222-222222222222", 42L, applicationKind, //$NON-NLS-1$
                "User", "desk", "2026-01-01T10:00:00", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                "2026-01-01T10:01:00", false, "42"); //$NON-NLS-1$ //$NON-NLS-2$
            JsonObject result = JsonParser.parseString(UpdateDatabaseTool.blockingSessionsError(
                "Demo", "ServerApplication.Demo", List.of(blocker), false)) //$NON-NLS-1$ //$NON-NLS-2$
                .getAsJsonObject();
            JsonObject session = result.getAsJsonArray("sessions").get(0).getAsJsonObject(); //$NON-NLS-1$

            assertEquals(applicationKind,
                session.get("applicationKind").getAsString()); //$NON-NLS-1$
            assertTrue(applicationKind, result.get("error").getAsString() //$NON-NLS-1$
                .contains("applicationKind=" + applicationKind)); //$NON-NLS-1$
        }
    }

    @Test
    public void blockingSessionsErrorOmitsUnknownApplicationKindsButKeepsCountAndRemedy()
    {
        for (String applicationKind : List.of("Ivanov", "WKS-01")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            SessionInfo blocker = new SessionInfo(
                "22222222-2222-2222-2222-222222222222", 42L, applicationKind, //$NON-NLS-1$
                "User", "desk", "2026-01-01T10:00:00", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                "2026-01-01T10:01:00", false, "42"); //$NON-NLS-1$ //$NON-NLS-2$
            JsonObject result = JsonParser.parseString(UpdateDatabaseTool.blockingSessionsError(
                "Demo", "ServerApplication.Demo", List.of(blocker), false)) //$NON-NLS-1$ //$NON-NLS-2$
                .getAsJsonObject();
            JsonObject session = result.getAsJsonArray("sessions").get(0).getAsJsonObject(); //$NON-NLS-1$
            String error = result.get("error").getAsString(); //$NON-NLS-1$

            assertFalse(applicationKind, session.has("applicationKind")); //$NON-NLS-1$
            assertFalse(applicationKind, result.toString().contains(applicationKind));
            assertTrue(error.contains(
                "Database update refused because 1 non-agent infobase session(s) remain")); //$NON-NLS-1$
            assertTrue(error.contains("Clear them first with " //$NON-NLS-1$
                + "infobase_sessions(action='terminate', projectName='Demo', " //$NON-NLS-1$
                + "applicationId='ServerApplication.Demo', all=true, confirm=true), then retry " //$NON-NLS-1$
                + "update_database.")); //$NON-NLS-1$
        }
    }

    @Test
    public void blockingSessionsErrorOmitsFieldsThatFailTheirClosedGrammars()
    {
        SessionInfo blocker = new SessionInfo(
            "Ivanov", 42L, "Ivanov Ivanovich <ivanov@corp>", "User", "desk", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "started yesterday", "active whenever", false, "42"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        JsonObject result = JsonParser.parseString(UpdateDatabaseTool.blockingSessionsError(
            "Demo", "ServerApplication.Demo", List.of(blocker), false)).getAsJsonObject(); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject session = result.getAsJsonArray("sessions").get(0).getAsJsonObject(); //$NON-NLS-1$
        String error = result.get("error").getAsString(); //$NON-NLS-1$

        assertEquals(1, session.size());
        assertEquals(42, session.get("sessionNumber").getAsInt()); //$NON-NLS-1$
        assertFalse(session.has("sessionId")); //$NON-NLS-1$
        assertFalse(session.has("applicationKind")); //$NON-NLS-1$
        assertFalse(session.has("startedAt")); //$NON-NLS-1$
        assertFalse(session.has("lastActiveAt")); //$NON-NLS-1$
        assertFalse(error.contains("Ivanov")); //$NON-NLS-1$
        assertFalse(error.contains("started yesterday")); //$NON-NLS-1$
        assertFalse(error.contains("active whenever")); //$NON-NLS-1$
        assertTrue(error.contains("sessionNumber=42")); //$NON-NLS-1$
    }

    @Test
    public void blockingSessionsErrorKeepsCountAndRemedyWhenEveryFieldIsInvalid()
    {
        SessionInfo blocker = new SessionInfo(
            "Ivanov", -42L, "Ivanov Ivanovich <ivanov@corp>", "User", "desk", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "started yesterday", "active whenever", false, "-42"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        JsonObject result = JsonParser.parseString(UpdateDatabaseTool.blockingSessionsError(
            "Demo", "ServerApplication.Demo", List.of(blocker), false)).getAsJsonObject(); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject session = result.getAsJsonArray("sessions").get(0).getAsJsonObject(); //$NON-NLS-1$
        String error = result.get("error").getAsString(); //$NON-NLS-1$

        assertEquals(0, session.size());
        assertFalse(error.contains("sessionId=")); //$NON-NLS-1$
        assertFalse(error.contains("sessionNumber=")); //$NON-NLS-1$
        assertFalse(error.contains("applicationKind=")); //$NON-NLS-1$
        assertFalse(error.contains("startedAt=")); //$NON-NLS-1$
        assertFalse(error.contains("lastActiveAt=")); //$NON-NLS-1$
        assertTrue(error.contains("1 non-agent infobase session(s) remain.")); //$NON-NLS-1$
        assertTrue(error.contains("Run infobase_sessions(action='list', projectName='Demo', " //$NON-NLS-1$
            + "applicationId='ServerApplication.Demo')")); //$NON-NLS-1$
    }

    @Test
    public void blockingSessionsErrorValidatesTheOriginalSessionNumberToken()
    {
        SessionInfo blocker = new SessionInfo(
            "22222222-2222-2222-2222-222222222222", 42L, "1CV8C", "User", "desk", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "2026-09-12T01:19:07", "2026-09-12T01:20:07", false, "+42"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        JsonObject result = JsonParser.parseString(UpdateDatabaseTool.blockingSessionsError(
            "Demo", "ServerApplication.Demo", List.of(blocker), false)).getAsJsonObject(); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject session = result.getAsJsonArray("sessions").get(0).getAsJsonObject(); //$NON-NLS-1$

        assertFalse(session.has("sessionNumber")); //$NON-NLS-1$
        assertFalse(result.get("error").getAsString().contains("sessionNumber=")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(session.has("sessionId")); //$NON-NLS-1$
        assertTrue(session.has("applicationKind")); //$NON-NLS-1$
        assertTrue(session.has("startedAt")); //$NON-NLS-1$
        assertTrue(session.has("lastActiveAt")); //$NON-NLS-1$
    }

    @Test
    public void testUnreachableSessionReasonQualifiesLaterUpdateFailure()
    {
        assertTrue(InfobaseSessionSupport.appliesTo(
            applicationWithType(StandaloneServerSupport.WST_SERVER_APP_TYPE)));
        String result = UpdateDatabaseTool.buildUnexpectedErrorResult(
            new IllegalStateException("update failed"), false, false, //$NON-NLS-1$
            "The standalone server is not running."); //$NON-NLS-1$

        // The advice tail is the one #545 corrected: updateState is a CACHED comparison, not a
        // completion signal, so it may not be offered as the way to check a failed update.
        assertEquals("Unexpected error: update failed Pre-update infobase session inspection " //$NON-NLS-1$
            + "was unreachable: The standalone server is not running. This was not treated as " //$NON-NLS-1$
            + "proof that no foreign sessions existed. The update may have applied partially, " //$NON-NLS-1$
            + "so do not retry blindly. EDT returned no authoritative stateAfter for this " //$NON-NLS-1$
            + "failed call; get_applications updateState is cached and may lag, so inspect " //$NON-NLS-1$
            + "the EDT Error Log first.", //$NON-NLS-1$
            JsonParser.parseString(result).getAsJsonObject().get("error").getAsString()); //$NON-NLS-1$
        assertTrue(result.contains("session inspection was unreachable")); //$NON-NLS-1$
        assertTrue(result.contains("not treated as proof")); //$NON-NLS-1$
        assertFalse("the session-reason path must not reintroduce the wording #545 removed", //$NON-NLS-1$
            result.contains("check the actual state with get_applications (updateState)")); //$NON-NLS-1$
    }

    @Test
    public void nonStandaloneApplicationLeavesLaterUpdateFailureUnqualified()
    {
        IApplication application = applicationWithType(
            "com.e1c.g5.dt.applications.type.infobase"); //$NON-NLS-1$
        boolean checkInfobaseSessions = true;

        assertFalse(checkInfobaseSessions && InfobaseSessionSupport.appliesTo(application));
        String result = UpdateDatabaseTool.buildUnexpectedErrorResult(
            new IllegalStateException("update failed"), false, false, null); //$NON-NLS-1$

        assertFalse(result.contains("session inspection")); //$NON-NLS-1$
        assertFalse(result.contains("infobase_sessions")); //$NON-NLS-1$
    }

    @Test
    public void exclusiveLockFailureNamesObservedDesignerWithoutPersonalData()
    {
        JsonObject result = JsonParser.parseString(UpdateDatabaseTool.buildApplicationErrorResult(
            new ApplicationException("Infobase requires exclusive access"), "Demo", //$NON-NLS-1$ //$NON-NLS-2$
            "ServerApplication.Demo", //$NON-NLS-1$
            false, false, null,
            List.of(DESIGNER_SESSION))).getAsJsonObject();
        String error = result.get("error").getAsString(); //$NON-NLS-1$

        assertTrue(error.contains("Database update failed: Infobase requires exclusive access")); //$NON-NLS-1$
        assertTrue(error.contains("Pre-update session inspection saw app-id: Designer")); //$NON-NLS-1$
        assertTrue(error.contains("most likely holders of the exclusive lock")); //$NON-NLS-1$
        assertFalse(result.toString().contains("agent@example.com")); //$NON-NLS-1$
        assertFalse(result.toString().contains("private-host")); //$NON-NLS-1$
    }

    @Test
    public void russianInfobaseLockFailureNamesObservedDesignerSession()
    {
        String message = "\u041d\u0435 \u0443\u0434\u0430\u043b\u043e\u0441\u044c " //$NON-NLS-1$
            + "\u043c\u043e\u043d\u043e\u043f\u043e\u043b\u044c\u043d\u043e " //$NON-NLS-1$
            + "\u0437\u0430\u0431\u043b\u043e\u043a\u0438\u0440\u043e\u0432\u0430\u0442\u044c " //$NON-NLS-1$
            + "\u0438\u043d\u0444\u043e\u0440\u043c\u0430\u0446\u0438\u043e\u043d\u043d\u0443\u044e " //$NON-NLS-1$
            + "\u0431\u0430\u0437\u0443"; //$NON-NLS-1$
        String error = JsonParser.parseString(UpdateDatabaseTool.buildApplicationErrorResult(
            new ApplicationException(message), "Demo", "ServerApplication.Demo", //$NON-NLS-1$ //$NON-NLS-2$
            false, false, null, List.of(DESIGNER_SESSION))).getAsJsonObject()
            .get("error").getAsString(); //$NON-NLS-1$

        assertTrue(error.contains(message));
        assertTrue(error.contains("Pre-update session inspection saw app-id: Designer")); //$NON-NLS-1$
        assertTrue(error.contains("most likely holders of the exclusive lock")); //$NON-NLS-1$
    }

    @Test
    public void exclusiveAccessToUnrelatedFilesDoesNotBlameObservedDesignerSession()
    {
        for (String message : List.of(
            "Could not obtain exclusive access to workspace file", //$NON-NLS-1$
            "Configuration file has an exclusive lock")) //$NON-NLS-1$
        {
            String error = JsonParser.parseString(UpdateDatabaseTool.buildApplicationErrorResult(
                new ApplicationException(message), "Demo", "ServerApplication.Demo", //$NON-NLS-1$ //$NON-NLS-2$
                false, false, null, List.of(DESIGNER_SESSION))).getAsJsonObject()
                .get("error").getAsString(); //$NON-NLS-1$

            assertTrue("the original unrelated failure must still be reported: " + error, //$NON-NLS-1$
                error.contains(message));
            assertFalse("a lock phrase without infobase context must not blame Designer: " + error, //$NON-NLS-1$
                error.contains("Pre-update session inspection saw app-id: Designer")); //$NON-NLS-1$
            assertFalse("an unrelated file lock must not get the infobase-holder remedy: " + error, //$NON-NLS-1$
                error.contains("most likely holders of the exclusive lock")); //$NON-NLS-1$
        }
    }

    @Test
    public void russianNonInfobaseLockDoesNotBlameObservedDesignerSession()
    {
        String message = "\u041e\u0448\u0438\u0431\u043a\u0430 " //$NON-NLS-1$
            + "\u043c\u043e\u043d\u043e\u043f\u043e\u043b\u044c\u043d\u043e\u0439 " //$NON-NLS-1$
            + "\u0431\u043b\u043e\u043a\u0438\u0440\u043e\u0432\u043a\u0438 " //$NON-NLS-1$
            + "\u043e\u0431\u043b\u0430\u0441\u0442\u0438 " //$NON-NLS-1$
            + "\u0434\u0430\u043d\u043d\u044b\u0445"; //$NON-NLS-1$
        String error = JsonParser.parseString(UpdateDatabaseTool.buildApplicationErrorResult(
            new ApplicationException(message), "Demo", "ServerApplication.Demo", //$NON-NLS-1$ //$NON-NLS-2$
            false, false, null, List.of(DESIGNER_SESSION))).getAsJsonObject()
            .get("error").getAsString(); //$NON-NLS-1$

        assertTrue(error.contains(message));
        assertFalse(error.contains("Pre-update session inspection saw app-id: Designer")); //$NON-NLS-1$
        assertFalse(error.contains("most likely holders of the exclusive lock")); //$NON-NLS-1$
    }

    @Test
    public void russianRegisterWriteLockDoesNotBlameObservedDesignerSession()
    {
        String message = "\u0422\u0440\u0430\u043d\u0437\u0430\u043a\u0446\u0438\u044f " //$NON-NLS-1$
            + "\u0437\u0430\u0431\u043b\u043e\u043a\u0438\u0440\u043e\u0432\u0430\u043d\u0430 " //$NON-NLS-1$
            + "\u043f\u0440\u0438 \u0437\u0430\u043f\u0438\u0441\u0438 \u0432 " //$NON-NLS-1$
            + "\u0438\u043d\u0444\u043e\u0440\u043c\u0430\u0446\u0438\u043e\u043d\u043d\u044b\u0439 " //$NON-NLS-1$
            + "\u0440\u0435\u0433\u0438\u0441\u0442\u0440"; //$NON-NLS-1$
        String error = JsonParser.parseString(UpdateDatabaseTool.buildApplicationErrorResult(
            new ApplicationException(message), "Demo", "ServerApplication.Demo", //$NON-NLS-1$ //$NON-NLS-2$
            false, false, null, List.of(DESIGNER_SESSION))).getAsJsonObject()
            .get("error").getAsString(); //$NON-NLS-1$

        assertTrue(error.contains(message));
        assertFalse(error.contains("Pre-update session inspection saw app-id: Designer")); //$NON-NLS-1$
        assertFalse(error.contains("most likely holders of the exclusive lock")); //$NON-NLS-1$
    }

    @Test
    public void russianLockedDataAreaDoesNotBlameObservedDesignerSession()
    {
        String message = "\u041e\u0431\u043b\u0430\u0441\u0442\u044c " //$NON-NLS-1$
            + "\u0434\u0430\u043d\u043d\u044b\u0445 " //$NON-NLS-1$
            + "\u0438\u043d\u0444\u043e\u0440\u043c\u0430\u0446\u0438\u043e\u043d\u043d\u043e\u0439 " //$NON-NLS-1$
            + "\u0431\u0430\u0437\u044b " //$NON-NLS-1$
            + "\u0437\u0430\u0431\u043b\u043e\u043a\u0438\u0440\u043e\u0432\u0430\u043d\u0430"; //$NON-NLS-1$
        String error = JsonParser.parseString(UpdateDatabaseTool.buildApplicationErrorResult(
            new ApplicationException(message), "Demo", "ServerApplication.Demo", //$NON-NLS-1$ //$NON-NLS-2$
            false, false, null, List.of(DESIGNER_SESSION))).getAsJsonObject()
            .get("error").getAsString(); //$NON-NLS-1$

        assertTrue(error.contains(message));
        assertFalse(error.contains("Pre-update session inspection saw app-id: Designer")); //$NON-NLS-1$
        assertFalse(error.contains("most likely holders of the exclusive lock")); //$NON-NLS-1$
    }

    @Test
    public void diagnosedAuthenticationFailureDoesNotBlameObservedDesignerSession()
    {
        ApplicationException failure = new ApplicationException(
            "Infobase authentication error", //$NON-NLS-1$
            new InfobaseSynchronizationException("connection refused")); //$NON-NLS-1$
        String error = JsonParser.parseString(UpdateDatabaseTool.buildApplicationErrorResult(
            failure, "Demo", "ServerApplication.Demo", false, false, null, //$NON-NLS-1$ //$NON-NLS-2$
            List.of(DESIGNER_SESSION))).getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$

        assertTrue(error.contains("set_infobase_credentials")); //$NON-NLS-1$
        assertFalse(error.contains("Pre-update session inspection saw app-id: Designer")); //$NON-NLS-1$
        assertFalse(error.contains("most likely holders of the exclusive lock")); //$NON-NLS-1$
    }

    @Test
    public void diagnosedInternalInfoFailureDoesNotBlameObservedDesignerSession()
    {
        ApplicationException failure = new ApplicationException("Failed to load configuration", //$NON-NLS-1$
            new RuntimeException("InternalInfo node is missing")); //$NON-NLS-1$
        String error = JsonParser.parseString(UpdateDatabaseTool.buildApplicationErrorResult(
            failure, "Demo", "ServerApplication.Demo", false, false, null, //$NON-NLS-1$ //$NON-NLS-2$
            List.of(DESIGNER_SESSION))).getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$

        assertTrue(error.contains("LoadConfigFromFiles")); //$NON-NLS-1$
        assertFalse(error.contains("Pre-update session inspection saw app-id: Designer")); //$NON-NLS-1$
        assertFalse(error.contains("most likely holders of the exclusive lock")); //$NON-NLS-1$
    }

    @Test
    public void unclassifiedUnexpectedFailureDoesNotGuessAtADesignerLockHolder()
    {
        String error = JsonParser.parseString(UpdateDatabaseTool.buildUnexpectedErrorResult(
            new IllegalStateException("update failed"), false, false, null, //$NON-NLS-1$
            List.of(DESIGNER_SESSION))).getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$

        assertTrue(error.contains("Unexpected error: update failed")); //$NON-NLS-1$
        assertFalse(error.contains("Pre-update session inspection saw app-id: Designer")); //$NON-NLS-1$
        assertFalse(error.contains("most likely holders of the exclusive lock")); //$NON-NLS-1$
    }

    @Test
    public void explicitUnexpectedLockFailureNamesTheObservedDesignerSession()
    {
        MultiStatus status = new MultiStatus(STATUS_PLUGIN_ID, 0, "Update failed", null); //$NON-NLS-1$
        status.add(new Status(IStatus.ERROR, STATUS_PLUGIN_ID,
            "Infobase is locked by another session")); //$NON-NLS-1$
        String error = JsonParser.parseString(UpdateDatabaseTool.buildUnexpectedErrorResult(
            new CoreException(status), false, false, null, List.of(DESIGNER_SESSION)))
            .getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$

        assertTrue(error.contains("Infobase is locked by another session")); //$NON-NLS-1$
        assertTrue(error.contains("Pre-update session inspection saw app-id: Designer")); //$NON-NLS-1$
        assertTrue(error.contains("most likely holders of the exclusive lock")); //$NON-NLS-1$
        assertFalse(error.contains("agent@example.com")); //$NON-NLS-1$
        assertFalse(error.contains("private-host")); //$NON-NLS-1$
    }

    @Test
    public void failedUpdateWithoutDesignerPreflightHasNoDesignerNote()
    {
        String result = UpdateDatabaseTool.buildApplicationErrorResult(
            new ApplicationException("exclusive lock"), "Demo", "ServerApplication.Demo", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            false, false, null, List.of());

        assertFalse(result.contains("Pre-update session inspection saw app-id: Designer")); //$NON-NLS-1$
    }

    @Test
    public void portConflictDoesNotBlameObservedDesignerSession() throws Exception
    {
        LaunchUpdateDialogAutoConfirmer.ConflictWatch watch =
            LaunchConflictWatches.beginConflictWatch(null);
        try
        {
            Method recordPortConflict = watch.getClass().getDeclaredMethod(
                "recordPortOutcome", String.class, String.class, boolean.class); //$NON-NLS-1$
            recordPortConflict.setAccessible(true);
            recordPortConflict.invoke(watch, "port 8429 is already in use", //$NON-NLS-1$
                LaunchUpdateDialogAutoConfirmer.PORT_REASON_POLICY, false);
            Method formatPortConflict = UpdateDatabaseTool.class.getDeclaredMethod(
                "portConflictError", watch.getClass(), String.class, String.class, //$NON-NLS-1$
                boolean.class, String.class, List.class);
            formatPortConflict.setAccessible(true);
            String error = JsonParser.parseString((String)formatPortConflict.invoke(null,
                watch, "ProjectB", "app-b", false, null, List.of(DESIGNER_SESSION))) //$NON-NLS-1$ //$NON-NLS-2$
                .getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$

            assertFalse("a diagnosed port conflict must not blame a Designer lock holder: " + error, //$NON-NLS-1$
                error.contains("most likely holders of the exclusive lock")); //$NON-NLS-1$
            assertFalse("a diagnosed port conflict must omit the unrelated Designer hint: " + error, //$NON-NLS-1$
                error.contains("Pre-update session inspection saw app-id: Designer")); //$NON-NLS-1$
        }
        finally
        {
            watch.close();
        }
    }

    @Test
    public void declinedUpdateDoesNotBlameObservedDesignerSession() throws Exception
    {
        LaunchUpdateDialogAutoConfirmer.ConflictWatch watch =
            LaunchConflictWatches.beginConflictWatch(null);
        try
        {
            Method recordCancel = watch.getClass().getDeclaredMethod("record", String.class); //$NON-NLS-1$
            recordCancel.setAccessible(true);
            recordCancel.invoke(watch, LaunchUpdateDialogAutoConfirmer.CANCEL_REASON_POLICY);
            Method formatCancellation = UpdateDatabaseTool.class.getDeclaredMethod(
                "declinedUpdateResult", watch.getClass(), //$NON-NLS-1$
                ExternalInfobaseChangesPolicy.class, String.class, List.class);
            formatCancellation.setAccessible(true);
            String error = JsonParser.parseString((String)formatCancellation.invoke(null, watch,
                ExternalInfobaseChangesPolicy.OVERRIDE, null, List.of(DESIGNER_SESSION)))
                .getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$

            assertFalse("a declined external-changes update must not blame a Designer lock holder: " //$NON-NLS-1$
                + error, error.contains("most likely holders of the exclusive lock")); //$NON-NLS-1$
            assertFalse("a declined external-changes update must omit the Designer hint: " + error, //$NON-NLS-1$
                error.contains("Pre-update session inspection saw app-id: Designer")); //$NON-NLS-1$
        }
        finally
        {
            watch.close();
        }
    }

    @Test
    public void testGuideDocumentsTwoPhaseConfirm()
    {
        // The guide documents the preview/confirm workflow (and the confirm parameter).
        String guide = new UpdateDatabaseTool().getGuide();
        assertTrue("guide must document the preview phase", //$NON-NLS-1$
            guide.toLowerCase().contains("preview")); //$NON-NLS-1$
        assertTrue("guide must document the confirm parameter", guide.contains("confirm")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testDescriptionPointsToGuide()
    {
        // The slimmed description must still steer the agent to the on-demand guide.
        String desc = new UpdateDatabaseTool().getDescription();
        assertTrue(desc.contains("get_tool_guide('update_database')")); //$NON-NLS-1$
    }

    @Test
    public void testGuideNotEmptyAndHoldsMigratedDetail()
    {
        // The exhaustive detail moved out of the description/schema and into the guide:
        // assert it is non-empty and still carries the migrated concepts.
        String guide = new UpdateDatabaseTool().getGuide();
        assertNotNull(guide);
        assertTrue(guide.length() > 0);
        // Exclusive-lock guidance migrated from the old description.
        assertTrue(guide.contains("terminate_launch")); //$NON-NLS-1$
        assertTrue(guide.contains("exclusive")); //$NON-NLS-1$
        // The guide must state that a DB restructure is EDT-confirmed and not controllable
        // per call (the former autoRestructure parameter was a no-op and was removed).
        assertTrue(guide.contains("restructure")); //$NON-NLS-1$
    }

    @Test
    public void testGuideDocumentsTerminateRunningClients()
    {
        // The default-on free-the-infobase behaviour (and its opt-out) must be documented so an
        // agent knows the tool now terminates a running client itself instead of failing on the lock.
        String guide = new UpdateDatabaseTool().getGuide();
        assertNotNull(guide);
        assertTrue("guide must document the terminateRunningClients parameter", //$NON-NLS-1$
            guide.contains("terminateRunningClients")); //$NON-NLS-1$
    }

    @Test
    public void testGuideDocumentsServerApplicationRunModeSideEffect()
    {
        // Ratchet: updating a standalone-server application through
        // this tool STARTS the standalone server in RUN mode (EDT-native behaviour of
        // the server-application update); a subsequent debug launch will then restart
        // it. The guide must warn about this side effect and point at the launch tools'
        // deferred (coordinated) update as the preferred path.
        String guide = new UpdateDatabaseTool().getGuide();
        assertNotNull(guide);
        assertTrue("guide must name the ServerApplication. id prefix",
            guide.contains("ServerApplication.")); //$NON-NLS-1$
        assertTrue("guide must warn the update starts the standalone server in RUN mode",
            guide.contains("STARTS the standalone server in RUN mode")); //$NON-NLS-1$
        assertTrue("guide must say a subsequent debug launch restarts the server",
            guide.contains("restart that server in DEBUG mode")); //$NON-NLS-1$
    }

    @Test
    public void testGuideDocumentsLongRunningUpdatesAndHistoryRetrieval()
    {
        // #258: large-configuration updates run minutes and often outlast an MCP client's own
        // call timeout; the guide must point the caller at get_mcp_history to retrieve the real
        // outcome afterwards, and at the CLI workaround for the InternalInfo pipeline limitation.
        String guide = new UpdateDatabaseTool().getGuide();
        assertNotNull(guide);
        assertTrue("guide must document retrieving the outcome via get_mcp_history", //$NON-NLS-1$
            guide.contains("get_mcp_history")); //$NON-NLS-1$
        assertTrue("guide must document the CLI workaround for the InternalInfo limitation", //$NON-NLS-1$
            guide.contains("LoadConfigFromFiles")); //$NON-NLS-1$
    }

    // ==================== #258 InternalInfo error hint (package-private surface) ====================

    /**
     * Mirrors the real EDT cause type reported in #258: its simple name matches the legacy
     * {@code describeAuthHint} "Synchronization" keyword, so a naive detector would (wrongly)
     * append the credentials hint to this InternalInfo failure.
     */
    private static class InfobaseSynchronizationException extends RuntimeException
    {
        private static final long serialVersionUID = 1L;

        InfobaseSynchronizationException(String message)
        {
            super(message);
        }
    }

    /** Mirrors the type-name detection branch of {@code describeInternalInfoHint}. */
    private static class ConfigurationLoadException extends RuntimeException
    {
        private static final long serialVersionUID = 1L;

        ConfigurationLoadException(String message)
        {
            super(message);
        }

        ConfigurationLoadException(String message, Throwable cause)
        {
            super(message, cause);
        }
    }

    @Test
    public void cancelledConfigurationLoadDoesNotDiagnoseInvalidXml()
    {
        InfobaseSynchronizationException sync = new InfobaseSynchronizationException("Synchronization failed");
        sync.initCause(new ConfigurationLoadException("Command execution cancelled"));
        ApplicationException failure = new ApplicationException("Platform interaction failed", sync);
        JsonObject result = JsonParser.parseString(UpdateDatabaseTool.buildApplicationErrorResult(
            failure, "Project", "app", false)).getAsJsonObject();
        String error = result.get("error").getAsString();

        assertFalse(result.get("success").getAsBoolean());
        assertTrue(error, error.contains("server reported that the configuration load was cancelled"));
        assertTrue(error, error.contains("initiator is unknown"));
        assertTrue(error, error.contains("Check the infobase state"));
        assertTrue(error, error.contains("Do not retry blindly"));
        assertFalse(error, error.contains("rejected the configuration XML"));
        assertFalse(error, error.contains("get_project_errors"));
        assertFalse(error, error.contains("set_infobase_credentials"));
    }

    @Test
    public void nestedCancellationMessageIsRecognizedOnlyInsideALoadFailure()
    {
        ApplicationException load = new ApplicationException("Update failed",
            new ConfigurationLoadException(null, new RuntimeException("Command execution cancelled")));
        assertTrue(UpdateDatabaseTool.describeInternalInfoHint(load)
            .contains("initiator is unknown"));
        assertEquals("", UpdateDatabaseTool.describeInternalInfoHint(new ApplicationException(
            "Command execution cancelled")));
    }

    @Test
    public void genericConfigurationLoadDoesNotAssertXmlRejection()
    {
        String hint = UpdateDatabaseTool.describeInternalInfoHint(new ApplicationException("Update failed",
            new ConfigurationLoadException(null)));
        assertTrue(hint, hint.contains("configuration load failed"));
        assertFalse(hint, hint.contains("rejected the configuration XML"));
        assertFalse(hint, hint.contains("cancelled"));
    }

    @Test
    public void timeoutGuideTreatsMissingCompletionAsUnknown()
    {
        String guide = new UpdateDatabaseTool().getGuide();
        assertTrue(guide, guide.contains("unknown outcome"));
        assertTrue(guide, guide.contains("includeBodies=true"));
        assertTrue(guide, guide.contains("Command execution cancelled"));
        assertTrue(guide, guide.contains("does not prove that nothing happened"));
        assertFalse(guide, guide.contains("keeps running in EDT to completion"));
    }

    @Test
    public void testInternalInfoHintMatchesMarkerInNestedCause()
    {
        // The real Russian EDT message reported in #258.
        Throwable cause = new RuntimeException(
            "РћС‚СЃСѓС‚СЃС‚РІСѓРµС‚ РІРЅСѓС‚СЂРµРЅРЅСЏСЏ РёРЅС„РѕСЂРјР°С†РёСЏ (СѓР·РµР» InternalInfo) РґР»СЏ РѕР±СЉРµРєС‚Р° Configuration"); //$NON-NLS-1$
        ApplicationException e = new ApplicationException("Failed to load configuration", cause); //$NON-NLS-1$

        String hint = UpdateDatabaseTool.describeInternalInfoHint(e);

        assertFalse("hint must be non-empty for the InternalInfo marker", hint.isEmpty()); //$NON-NLS-1$
        assertTrue("hint must point at the CLI workaround", //$NON-NLS-1$
            hint.contains("LoadConfigFromFiles")); //$NON-NLS-1$
    }

    @Test
    public void testInternalInfoHintEmptyForUnrelatedException()
    {
        ApplicationException e = new ApplicationException("Unrelated failure", //$NON-NLS-1$
            new RuntimeException("some other cause")); //$NON-NLS-1$

        String hint = UpdateDatabaseTool.describeInternalInfoHint(e);

        assertEquals("", hint); //$NON-NLS-1$
    }

    @Test
    public void testInternalInfoHintMatchesMarkerThreeLevelsDeep()
    {
        Throwable level3 = new RuntimeException("InternalInfo node is missing"); //$NON-NLS-1$
        Throwable level2 = new RuntimeException("wrapping level 2", level3); //$NON-NLS-1$
        Throwable level1 = new RuntimeException("wrapping level 1", level2); //$NON-NLS-1$
        ApplicationException e = new ApplicationException("top-level failure", level1); //$NON-NLS-1$

        String hint = UpdateDatabaseTool.describeInternalInfoHint(e);

        assertFalse("hint must match a marker 3 cause-hops deep", hint.isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void testConfigurationLoadFailureWithoutMarkerDoesNotClaimInternalInfo()
    {
        // Issue #382: a load can fail for a reason that has nothing to do with InternalInfo (there,
        // a form attribute written without its view/edit blocks, reported as an XDTO property
        // mismatch). Answering the type name alone with "the InternalInfo node is missing" asserts a
        // cause that is not there and points at a workaround that cannot help.
        ApplicationException e = new ApplicationException("Load failed", //$NON-NLS-1$
            new ConfigurationLoadException(
                "XDTO exception. Property and data element mismatch: Property: 'Type'")); //$NON-NLS-1$

        String hint = UpdateDatabaseTool.describeInternalInfoHint(e);

        assertFalse("a configuration load failure must still be explained", hint.isEmpty()); //$NON-NLS-1$
        assertFalse("must NOT claim the InternalInfo node is missing", //$NON-NLS-1$
            hint.contains("InternalInfo")); //$NON-NLS-1$
        assertFalse("must NOT push the CLI workaround for an unrelated failure", //$NON-NLS-1$
            hint.contains("LoadConfigFromFiles")); //$NON-NLS-1$
        assertTrue("must surface the platform's own message instead of inventing a cause", //$NON-NLS-1$
            hint.contains("Property: 'Type'")); //$NON-NLS-1$
    }

    @Test
    public void testInternalInfoMarkerBeneathGenericLoadExceptionStillWins()
    {
        // The marker pass runs BEFORE the type-name fallback, so a generic outer load exception
        // cannot mask a real InternalInfo failure deeper in the chain.
        ApplicationException e = new ApplicationException("Load failed", //$NON-NLS-1$
            new ConfigurationLoadException("generic load failure", //$NON-NLS-1$
                new RuntimeException("InternalInfo node is missing for object Configuration"))); //$NON-NLS-1$

        String hint = UpdateDatabaseTool.describeInternalInfoHint(e);

        assertTrue("the deeper InternalInfo marker must win over the generic wrapper", //$NON-NLS-1$
            hint.contains("LoadConfigFromFiles")); //$NON-NLS-1$
    }

    @Test
    public void testInternalInfoHintTakesPriorityOverAuthHintInErrorResult()
    {
        // Reproduces #258 problem (1): the cause is an InfobaseSynchronizationException (which
        // would trip the legacy "Synchronization" auth-hint keyword) AND its message carries the
        // InternalInfo marker. The final error JSON must carry the InternalInfo hint and must NOT
        // carry the misleading credentials hint.
        ApplicationException e = new ApplicationException("Failed to load configuration", //$NON-NLS-1$
            new InfobaseSynchronizationException("missing InternalInfo node")); //$NON-NLS-1$

        String result =
            UpdateDatabaseTool.buildApplicationErrorResult(e, "MyProject", "app1", false); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue("result must carry the InternalInfo hint", //$NON-NLS-1$
            result.contains("LoadConfigFromFiles")); //$NON-NLS-1$
        assertFalse("result must NOT carry the misleading credentials hint", //$NON-NLS-1$
            result.contains("set_infobase_credentials")); //$NON-NLS-1$
    }

    @Test
    public void testAuthHintStillAppliesWhenNoInternalInfoMarker()
    {
        // Unchanged today's behaviour: an actual auth/connection/sync failure with no InternalInfo
        // marker anywhere in the cause chain must still get the credentials hint.
        ApplicationException e = new ApplicationException("Failed to load configuration", //$NON-NLS-1$
            new InfobaseSynchronizationException("connection refused")); //$NON-NLS-1$

        String result =
            UpdateDatabaseTool.buildApplicationErrorResult(e, "MyProject", "app1", false); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue("result must still carry the credentials hint when InternalInfo does not match", //$NON-NLS-1$
            result.contains("set_infobase_credentials")); //$NON-NLS-1$
    }

    @Test
    public void blockingSessionRefusalMentionsItsOwnSweepOnlyWhenOneHappened()
    {
        com.ditrix.edt.mcp.server.utils.InfobaseSessionSupport.SessionInfo blocker =
            new com.ditrix.edt.mcp.server.utils.InfobaseSessionSupport.SessionInfo(
                "11111111-1111-1111-1111-111111111111", 6L, //$NON-NLS-1$
            "1CV8C", "", "", "2026-09-11T22:07:13", "2026-09-11T22:07:19", false, "6"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        String swept = JsonParser.parseString(UpdateDatabaseTool.blockingSessionsError(
            "ProjectB", "app-b", List.of(blocker), true)).getAsJsonObject() //$NON-NLS-1$ //$NON-NLS-2$
            .get("error").getAsString(); //$NON-NLS-1$
        String untouched = JsonParser.parseString(UpdateDatabaseTool.blockingSessionsError(
            "ProjectB", "app-b", List.of(blocker), false)).getAsJsonObject() //$NON-NLS-1$ //$NON-NLS-2$
            .get("error").getAsString(); //$NON-NLS-1$

        assertTrue("a refusal after our own sweep must say the listed session may be that client: " //$NON-NLS-1$
            + swept, swept.contains("already terminated a client it had launched")); //$NON-NLS-1$
        assertFalse("with no sweep there is no client of ours to blame, so the note must be absent: " //$NON-NLS-1$
            + untouched, untouched.contains("already terminated a client it had launched")); //$NON-NLS-1$
        assertTrue("both forms must still name the clearing call", //$NON-NLS-1$
            swept.contains("infobase_sessions(action='terminate'") //$NON-NLS-1$
                && untouched.contains("infobase_sessions(action='terminate'")); //$NON-NLS-1$
    }

    @Test
    public void testGenericFailureAddsTerminalCauseWithoutChangingSpecificRefusals() throws Exception
    {
        ApplicationException generic = new ApplicationException(
            "Infobase connection runtime session open error", //$NON-NLS-1$
            new RuntimeException("Infobase authentication error", //$NON-NLS-1$
                new IllegalStateException("Auth fail"))); //$NON-NLS-1$
        String genericError = JsonParser.parseString(UpdateDatabaseTool.buildApplicationErrorResult(
            generic, "ProjectB", "app-b", false)).getAsJsonObject() //$NON-NLS-1$ //$NON-NLS-2$
            .get("error").getAsString(); //$NON-NLS-1$
        // Punctuated, because this is the message the caller reads at its most confused moment. The
        // platform headline ends without a period and the credentials hint that follows is its own
        // sentence, so an unterminated clause yields "... open error Caused by: ... Auth fail If the
        // infobase requires ..." - three sentences run into one.
        assertTrue("the generic path must compose the selected headline with the terminal cause", //$NON-NLS-1$
            genericError.contains("Database update failed: Infobase connection runtime session " //$NON-NLS-1$
                + "open error. Caused by: java.lang.IllegalStateException: Auth fail.")); //$NON-NLS-1$
        assertFalse("the clause must not run into the headline: " + genericError, //$NON-NLS-1$
            genericError.contains("open error Caused by")); //$NON-NLS-1$

        // A failure with nothing deeper to say must read EXACTLY as it did before the cause chain
        // was surfaced - the composition may add a clause, never punctuation of its own.
        String soleMessage = "Infobase connection runtime session open error"; //$NON-NLS-1$
        String withoutCause = JsonParser.parseString(UpdateDatabaseTool.buildApplicationErrorResult(
            new ApplicationException(soleMessage), "ProjectB", "app-b", false)) //$NON-NLS-1$ //$NON-NLS-2$
            .getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$
        assertTrue("a single-message failure must gain no Caused by clause: " + withoutCause, //$NON-NLS-1$
            withoutCause.startsWith("Database update failed: " + soleMessage) //$NON-NLS-1$
                && !withoutCause.contains("Caused by")); //$NON-NLS-1$

        LaunchUpdateDialogAutoConfirmer.ConflictWatch portWatch =
            LaunchConflictWatches.beginConflictWatch(null);
        try
        {
            Method recordPortConflict = portWatch.getClass().getDeclaredMethod(
                "recordPortOutcome", String.class, String.class, boolean.class); //$NON-NLS-1$
            recordPortConflict.setAccessible(true);
            recordPortConflict.invoke(portWatch, "port 8429 is already in use", //$NON-NLS-1$
                LaunchUpdateDialogAutoConfirmer.PORT_REASON_POLICY, false);
            Method formatPortConflict = UpdateDatabaseTool.class.getDeclaredMethod(
                "portConflictError", portWatch.getClass(), String.class, String.class, //$NON-NLS-1$
                boolean.class, String.class, List.class);
            formatPortConflict.setAccessible(true);
            JsonObject portResult = JsonParser.parseString((String)formatPortConflict.invoke(null,
                portWatch, "ProjectB", "app-b", false, null, List.of())).getAsJsonObject(); //$NON-NLS-1$ //$NON-NLS-2$
            String expectedPortError = "Database update failed: " //$NON-NLS-1$
                + LaunchPortConflictMessages.portConflictError(
                    "port 8429 is already in use", //$NON-NLS-1$
                    LaunchUpdateDialogAutoConfirmer.PORT_REASON_POLICY)
                + " The infobase was NOT changed."; //$NON-NLS-1$
            assertEquals("a readable session check leaves the port-conflict path byte-for-byte unchanged", //$NON-NLS-1$
                expectedPortError, portResult.get("error").getAsString()); //$NON-NLS-1$

            // An unreadable session lookup QUALIFIES this failure: it appends, never rewrites, and
            // never reads as proof that no foreign session existed.
            String qualifiedPortError = JsonParser.parseString((String)formatPortConflict.invoke(
                null, portWatch, "ProjectB", "app-b", false, //$NON-NLS-1$ //$NON-NLS-2$
                "the standalone server is not running", List.of())).getAsJsonObject() //$NON-NLS-1$
                .get("error").getAsString(); //$NON-NLS-1$
            assertTrue("the session note must APPEND to the unchanged sentence: " + qualifiedPortError, //$NON-NLS-1$
                qualifiedPortError.startsWith(expectedPortError));
            assertTrue("an unreadable check must not read as proof of no sessions: " + qualifiedPortError, //$NON-NLS-1$
                qualifiedPortError.contains("not treated as proof that no foreign sessions existed")); //$NON-NLS-1$
        }
        finally
        {
            portWatch.close();
        }

        LaunchUpdateDialogAutoConfirmer.ConflictWatch cancelWatch =
            LaunchConflictWatches.beginConflictWatch(null);
        try
        {
            Method recordCancel = cancelWatch.getClass().getDeclaredMethod("record", String.class); //$NON-NLS-1$
            recordCancel.setAccessible(true);
            recordCancel.invoke(cancelWatch, LaunchUpdateDialogAutoConfirmer.CANCEL_REASON_POLICY);
            Method formatCancellation = UpdateDatabaseTool.class.getDeclaredMethod(
                "declinedUpdateResult", cancelWatch.getClass(), //$NON-NLS-1$
                ExternalInfobaseChangesPolicy.class, String.class, List.class);
            formatCancellation.setAccessible(true);
            JsonObject cancelResult = JsonParser.parseString((String)formatCancellation.invoke(null,
                cancelWatch, ExternalInfobaseChangesPolicy.OVERRIDE, null, List.of())).getAsJsonObject();
            String expectedCancelError = ExternalInfobaseChangesPolicy.declinedUpdateError(
                ExternalInfobaseChangesPolicy.OVERRIDE,
                LaunchUpdateDialogAutoConfirmer.CANCEL_REASON_POLICY);
            assertEquals("a readable session check leaves the cancellation path byte-for-byte unchanged", //$NON-NLS-1$
                expectedCancelError, cancelResult.get("error").getAsString()); //$NON-NLS-1$

            String qualifiedCancelError = JsonParser.parseString((String)formatCancellation.invoke(
                null, cancelWatch, ExternalInfobaseChangesPolicy.OVERRIDE,
                "ibcmd was not found in the runtime", List.of())).getAsJsonObject() //$NON-NLS-1$
                .get("error").getAsString(); //$NON-NLS-1$
            assertTrue("the session note must APPEND to the unchanged sentence: " + qualifiedCancelError, //$NON-NLS-1$
                qualifiedCancelError.startsWith(expectedCancelError));
            assertTrue("an unreadable check must not read as proof of no sessions: " + qualifiedCancelError, //$NON-NLS-1$
                qualifiedCancelError.contains("not treated as proof that no foreign sessions existed")); //$NON-NLS-1$
        }
        finally
        {
            cancelWatch.close();
        }
    }

    @Test
    public void testApplicationFailureIncludesExceptionFreeStatusDetailBelowCauseHop()
    {
        MultiStatus status = new MultiStatus(STATUS_PLUGIN_ID, 0,
            "Infobase authentication error", null); //$NON-NLS-1$
        status.add(new Status(IStatus.ERROR, STATUS_PLUGIN_ID, "Auth fail")); //$NON-NLS-1$
        ApplicationException failure = new ApplicationException(
            "Infobase connection runtime session open error", new CoreException(status)); //$NON-NLS-1$

        String error = JsonParser.parseString(UpdateDatabaseTool.buildApplicationErrorResult(
            failure, "ProjectB", "app-b", false)).getAsJsonObject() //$NON-NLS-1$ //$NON-NLS-2$
            .get("error").getAsString(); //$NON-NLS-1$

        assertTrue("the exception-free child below the established cause hop must reach the caller: "
            + error, error.contains("Infobase connection runtime session open error. " //$NON-NLS-1$
                + "Caused by: Auth fail.")); //$NON-NLS-1$
        assertFalse("the copied MultiStatus headline is not the actionable cause: " + error,
            error.contains("Caused by: Infobase authentication error")); //$NON-NLS-1$
    }

    @Test
    public void testApplicationFailureDoesNotUseInformationalStatusChildAsCause()
    {
        MultiStatus status = new MultiStatus(STATUS_PLUGIN_ID, 0, "", null); //$NON-NLS-1$
        status.add(new Status(IStatus.ERROR, STATUS_PLUGIN_ID, "")); //$NON-NLS-1$
        status.add(new Status(IStatus.CANCEL, STATUS_PLUGIN_ID, "")); //$NON-NLS-1$
        status.add(new Status(IStatus.INFO, STATUS_PLUGIN_ID, "Cleanup completed")); //$NON-NLS-1$
        ApplicationException failure = new ApplicationException(
            "Infobase connection runtime session open error", new CoreException(status)); //$NON-NLS-1$

        String error = JsonParser.parseString(UpdateDatabaseTool.buildApplicationErrorResult(
            failure, "ProjectB", "app-b", false)).getAsJsonObject() //$NON-NLS-1$ //$NON-NLS-2$
            .get("error").getAsString(); //$NON-NLS-1$

        assertFalse("an informational sibling is not a cause: " + error, //$NON-NLS-1$
            error.contains("Cleanup completed")); //$NON-NLS-1$
        assertFalse("blank failing children establish no cause clause: " + error, //$NON-NLS-1$
            error.contains("Caused by")); //$NON-NLS-1$
    }

    @Test
    public void testApplicationFailureStillUsesCausalHopsOwnStatusMessage()
    {
        MultiStatus status = new MultiStatus(STATUS_PLUGIN_ID, 0, "Connection refused", null); //$NON-NLS-1$
        status.add(new Status(IStatus.ERROR, STATUS_PLUGIN_ID, "")); //$NON-NLS-1$
        status.add(new Status(IStatus.INFO, STATUS_PLUGIN_ID, "Cleanup completed")); //$NON-NLS-1$
        ApplicationException failure = new ApplicationException(
            "Infobase connection runtime session open error", new CoreException(status)); //$NON-NLS-1$

        String error = JsonParser.parseString(UpdateDatabaseTool.buildApplicationErrorResult(
            failure, "ProjectB", "app-b", false)).getAsJsonObject() //$NON-NLS-1$ //$NON-NLS-2$
            .get("error").getAsString(); //$NON-NLS-1$

        assertTrue("the causal hop's own statement remains eligible: " + error, //$NON-NLS-1$
            error.contains("Caused by: Connection refused.")); //$NON-NLS-1$
        assertFalse("an informational sibling must not displace the hop's own statement: " + error, //$NON-NLS-1$
            error.contains("Cleanup completed")); //$NON-NLS-1$
    }

    @Test
    public void testApplicationFailureDoesNotRepeatFormattedHeadlineAsCause()
    {
        ApplicationException failure =
            new ApplicationException(new IllegalStateException("Auth fail")); //$NON-NLS-1$
        String error = JsonParser.parseString(UpdateDatabaseTool.buildApplicationErrorResult(
            failure, "ProjectB", "app-b", false)).getAsJsonObject() //$NON-NLS-1$ //$NON-NLS-2$
            .get("error").getAsString(); //$NON-NLS-1$

        assertTrue("the selected headline must still be present: " + error, //$NON-NLS-1$
            error.startsWith("Database update failed: java.lang.IllegalStateException: Auth fail")); //$NON-NLS-1$
        assertFalse("the formatted headline must not be repeated in a Caused by clause: " + error, //$NON-NLS-1$
            error.contains("Caused by")); //$NON-NLS-1$
    }

    @Test
    public void testApplicationFailureDoesNotReverseMultiStatusParentAndChild()
    {
        MultiStatus status = new MultiStatus(STATUS_PLUGIN_ID, 0,
            "Database update failed", null); //$NON-NLS-1$
        status.add(new Status(IStatus.ERROR, STATUS_PLUGIN_ID, "Auth fail")); //$NON-NLS-1$
        String error = JsonParser.parseString(UpdateDatabaseTool.buildApplicationErrorResult(
            new ApplicationException(status), "ProjectB", "app-b", false)).getAsJsonObject() //$NON-NLS-1$ //$NON-NLS-2$
            .get("error").getAsString(); //$NON-NLS-1$

        assertTrue("the child remains the selected headline: " + error, //$NON-NLS-1$
            error.startsWith("Database update failed: Auth fail")); //$NON-NLS-1$
        assertFalse("the parent must never be presented as the child's cause: " + error, //$NON-NLS-1$
            error.contains("Caused by: Database update failed")); //$NON-NLS-1$
        assertFalse("there is no proven deeper diagnosis, so there must be no cause clause: " //$NON-NLS-1$
            + error, error.contains("Caused by")); //$NON-NLS-1$
    }

    // ============ Unexpected (non-ApplicationException) failures, #453 ============

    /** Plugin id used for the synthetic statuses below; no live EDT is involved. */
    private static final String STATUS_PLUGIN_ID = "com.ditrix.edt.mcp.server"; //$NON-NLS-1$

    /**
     * The port-reassignment note, spelled out in full. Pinning fragments let most of the sentence
     * be rewritten while two probes still matched; this note states that EDT permanently changed
     * the address clients must use, so the claim is pinned as the whole sentence it makes. The
     * em dash goes through {@code \\u2014} so the pin cannot be broken by the source encoding.
     */
    private static final String PORT_REASSIGN_NOTE =
        " NOTE: before this failure EDT had already moved the standalone server to free ports " //$NON-NLS-1$
            + "and rewritten its configuration (standaloneServerPortConflict=reassign) \u2014 that " //$NON-NLS-1$
            + "change stands."; //$NON-NLS-1$

    /** The next-step sentence, spelled out in full for the same reason as the note above. */
    private static final String NEXT_STEP =
        " The update may have applied partially, so do not retry blindly. EDT returned no " //$NON-NLS-1$
            + "authoritative stateAfter for this failed call; get_applications updateState is " //$NON-NLS-1$
            + "cached and may lag, so inspect the EDT Error Log first."; //$NON-NLS-1$

    @Test
    public void testUnexpectedFailureWithNoMessageIsNotRenderedAsNull()
    {
        // #453: the branch concatenated e.getMessage(), so a platform exception that carries no
        // message of its own reached the agent as the literal "Unexpected error: null" - from a
        // tool that had just changed an infobase irreversibly.
        String result = UpdateDatabaseTool.buildUnexpectedErrorResult(
            new IllegalStateException(), false, false);

        assertFalse("a message-less failure must not render as the literal null", //$NON-NLS-1$
            result.contains("Unexpected error: null")); //$NON-NLS-1$
    }

    @Test
    public void testUnexpectedFailureWithNoMessageNamesTheFailureType()
    {
        // The other half: not rendering "null" is worthless if what replaces it says nothing. When
        // the failure carries no text anywhere, the type plus "no message" IS the diagnosis.
        String result = UpdateDatabaseTool.buildUnexpectedErrorResult(
            new IllegalStateException(), false, false);

        assertTrue("the failure type must be named when there is no text anywhere", //$NON-NLS-1$
            result.contains("Unexpected error: IllegalStateException " //$NON-NLS-1$
                + "(the platform reported no message)")); //$NON-NLS-1$
    }

    @Test
    public void testUnexpectedFailureCarriesTheMessageWhenTheExceptionHasOne()
    {
        // The ordinary case, which must not be collateral damage of the two above: an exception
        // that DOES carry text hands that text to the caller unchanged, immediately after the
        // prefix. (PlatformFailures trims the edges, so a padded message loses only its padding.)
        String result = UpdateDatabaseTool.buildUnexpectedErrorResult(
            new IllegalStateException("Infobase file is read-only"), false, false); //$NON-NLS-1$

        assertTrue("an exception's own message must reach the caller undistorted", //$NON-NLS-1$
            result.contains("Unexpected error: Infobase file is read-only")); //$NON-NLS-1$
    }

    @Test
    public void testUnexpectedFailureReadsTheReasonFromTheStatusTree()
    {
        // The realistic platform shape: EDT reports the failure as a MultiStatus whose own message
        // is empty while the reason sits in a child, and CoreException copies that empty headline
        // into getMessage(). Concatenating getMessage() emitted "Unexpected error: " and stopped.
        MultiStatus root = new MultiStatus(STATUS_PLUGIN_ID, 0, "", null); //$NON-NLS-1$
        root.add(new Status(IStatus.ERROR, STATUS_PLUGIN_ID,
            "Infobase is locked by another session")); //$NON-NLS-1$

        String result =
            UpdateDatabaseTool.buildUnexpectedErrorResult(new CoreException(root), false, false);

        assertTrue("the child status reason must reach the caller", //$NON-NLS-1$
            result.contains("Infobase is locked by another session")); //$NON-NLS-1$
    }

    @Test
    public void testUnexpectedFailureWithANonEmptyHeadlineReportsTheFailingChild()
    {
        // A MultiStatus whose headline is NOT empty. PlatformFailures.describe consults the child
        // statuses BEFORE the throwable's own message whenever the status has children, so here the
        // caller gets the child's reason instead of the headline the old getMessage() emitted.
        // This is describe's general behaviour, shared with the catch (ApplicationException) branch
        // one level up - making both branches behave alike is the point of #453 - so it is pinned
        // here as a deliberate property, not left to be rediscovered as a surprise.
        MultiStatus root = new MultiStatus(STATUS_PLUGIN_ID, 0,
            "Update of application app1 failed", null); //$NON-NLS-1$
        root.add(new Status(IStatus.ERROR, STATUS_PLUGIN_ID, "Connection refused")); //$NON-NLS-1$

        String result =
            UpdateDatabaseTool.buildUnexpectedErrorResult(new CoreException(root), false, false);

        assertTrue("the failing child names the reason, so it is what reaches the caller", //$NON-NLS-1$
            result.contains("Unexpected error: Connection refused")); //$NON-NLS-1$
    }

    @Test
    public void testUnexpectedFailureWithANonEmptyHeadlineDropsTheHeadline()
    {
        // The cost of the property pinned above, stated explicitly: the headline the pre-#453 code
        // would have shown does NOT survive. Accepted knowingly - the headline is the generic
        // wrapper text, the child is the reason - and identical to what the ApplicationException
        // branch has already been doing, which is exactly the consistency #453 is after.
        MultiStatus root = new MultiStatus(STATUS_PLUGIN_ID, 0,
            "Update of application app1 failed", null); //$NON-NLS-1$
        root.add(new Status(IStatus.ERROR, STATUS_PLUGIN_ID, "Connection refused")); //$NON-NLS-1$

        String result =
            UpdateDatabaseTool.buildUnexpectedErrorResult(new CoreException(root), false, false);

        assertFalse("the MultiStatus headline is deliberately superseded by the child", //$NON-NLS-1$
            result.contains("Update of application app1 failed")); //$NON-NLS-1$
    }

    @Test
    public void testUnexpectedFailureNamesTheNextStep()
    {
        // update_database is irreversible and can fail after a partial restructuring, so the one
        // reaction the message must not invite is an immediate blind re-call. Pinned in full: an
        // error that only diagnoses does not meet this repo's bar of telling the caller what to do.
        String result = UpdateDatabaseTool.buildUnexpectedErrorResult(
            new IllegalStateException(), false, false);

        assertTrue("the failure must tell the caller what to do next", //$NON-NLS-1$
            result.contains(NEXT_STEP));
        assertFalse(result.contains("check the actual state with get_applications (updateState)")); //$NON-NLS-1$
    }

    @Test
    public void missingReturnedStateNamesStateAfterInsteadOfLaggyVerification()
    {
        IApplication application = mock(IApplication.class);
        when(application.getName()).thenReturn("Main infobase"); //$NON-NLS-1$

        String result = UpdateDatabaseTool.buildUpdatedResult("Project", "app", application, //$NON-NLS-1$ //$NON-NLS-2$
            ApplicationUpdateType.INCREMENTAL, ApplicationUpdateState.INCREMENTAL_UPDATE_REQUIRED,
            null, false, false);

        assertTrue(result.contains("\"stateAfter\":\"UNKNOWN\"")); //$NON-NLS-1$
        assertTrue(result.contains("stateAfter is UNKNOWN")); //$NON-NLS-1$
        assertTrue(result.contains("authoritative post-update answer")); //$NON-NLS-1$
        assertFalse(result.contains("verify with get_applications (updateState)")); //$NON-NLS-1$
        assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
        assertTrue(result, result.contains("\"mutationOutcomeUnknown\":true")); //$NON-NLS-1$
    }

    /** Only UPDATED is "updated"; a state that still needs an update or is in progress is not confirmed. */
    @Test
    public void onlyAnUpdatedStateIsReportedAsUpdated()
    {
        IApplication application = mock(IApplication.class);
        when(application.getName()).thenReturn("Main infobase"); //$NON-NLS-1$

        String updated = UpdateDatabaseTool.buildUpdatedResult("Project", "app", application, //$NON-NLS-1$ //$NON-NLS-2$
            ApplicationUpdateType.INCREMENTAL, ApplicationUpdateState.INCREMENTAL_UPDATE_REQUIRED,
            ApplicationUpdateState.UPDATED, false, false);
        assertTrue(updated, updated.contains("\"success\":true")); //$NON-NLS-1$
        assertTrue(updated, updated.contains("\"action\":\"updated\"")); //$NON-NLS-1$
        assertFalse(updated, updated.contains("mutationOutcomeUnknown")); //$NON-NLS-1$

        for (ApplicationUpdateState state : new ApplicationUpdateState[] {
            ApplicationUpdateState.INCREMENTAL_UPDATE_REQUIRED, ApplicationUpdateState.FULL_UPDATE_REQUIRED,
            ApplicationUpdateState.BEING_UPDATED})
        {
            String result = UpdateDatabaseTool.buildUpdatedResult("Project", "app", application, //$NON-NLS-1$ //$NON-NLS-2$
                ApplicationUpdateType.INCREMENTAL, ApplicationUpdateState.INCREMENTAL_UPDATE_REQUIRED,
                state, false, false);
            assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
            assertFalse(result, result.contains("\"action\":\"updated\"")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"mutationOutcomeUnknown\":true")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"stateAfter\":\"" + state.name() + "\"")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(result, result.contains("not confirmed")); //$NON-NLS-1$
            assertEquals(result, state != ApplicationUpdateState.BEING_UPDATED,
                result.contains("still needs an update")); //$NON-NLS-1$
        }

        // UNKNOWN says nothing about whether an update is needed: no needs-update diagnosis, no fullUpdate advice.
        String unknown = UpdateDatabaseTool.buildUpdatedResult("Project", "app", application, //$NON-NLS-1$ //$NON-NLS-2$
            ApplicationUpdateType.INCREMENTAL, ApplicationUpdateState.INCREMENTAL_UPDATE_REQUIRED,
            ApplicationUpdateState.UNKNOWN, false, false);
        assertTrue(unknown, unknown.contains("\"success\":false")); //$NON-NLS-1$
        assertTrue(unknown, unknown.contains("\"mutationOutcomeUnknown\":true")); //$NON-NLS-1$
        assertTrue(unknown, unknown.contains("could not tell the resulting state")); //$NON-NLS-1$
        assertFalse(unknown, unknown.contains("still needs an update")); //$NON-NLS-1$
        assertFalse(unknown, unknown.contains("fullUpdate")); //$NON-NLS-1$
    }

    @Test
    public void anUnconfirmedUpdateAfterAConfirmedSideEffectIsMarkedCommitted()
    {
        // A terminated client or a rewritten standalone-server configuration did change state, and a known
        // commit outranks the unknown infobase outcome: the answer stays an error, marked committed.
        IApplication application = mock(IApplication.class);
        when(application.getName()).thenReturn("Main infobase"); //$NON-NLS-1$
        boolean[][] sideEffects = {{true, false}, {false, true}};
        for (boolean[] effect : sideEffects)
        {
            String result = UpdateDatabaseTool.buildUpdatedResult("Project", "app", application, //$NON-NLS-1$ //$NON-NLS-2$
                ApplicationUpdateType.INCREMENTAL, ApplicationUpdateState.INCREMENTAL_UPDATE_REQUIRED,
                ApplicationUpdateState.FULL_UPDATE_REQUIRED, effect[0], effect[1]);
            assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
            assertTrue(result, result.contains("\"mutationCommitted\":true")); //$NON-NLS-1$
            assertFalse(result, result.contains("mutationOutcomeUnknown")); //$NON-NLS-1$
            assertTrue(result, result.contains("still needs an update")); //$NON-NLS-1$
            assertEquals(result, effect[0], result.contains("\"terminatedClient\":true")); //$NON-NLS-1$
            assertEquals(result, effect[1], result.contains("\"standaloneServerPortsReassigned\":true")); //$NON-NLS-1$
        }
    }

    @Test
    public void testUnexpectedFailureStatesThePortReassignmentVerbatim()
    {
        // The re-address outlives this call, so it must survive the change of message source: EDT
        // has already rewritten the standalone server configuration and that change stands.
        String result =
            UpdateDatabaseTool.buildUnexpectedErrorResult(new IllegalStateException(), false, true);

        assertTrue("the port-reassignment note must be kept word for word", //$NON-NLS-1$
            result.contains(PORT_REASSIGN_NOTE));
    }

    @Test
    public void testTheNextStepFollowsThePortNoteInsteadOfSplittingIt()
    {
        // Position, not just presence: the note qualifies the failure it is attached to, so the
        // next-step sentence is appended AFTER it and may neither be inserted into the middle of
        // it nor push it away from the description. The junction is the cheapest witness of both.
        String result =
            UpdateDatabaseTool.buildUnexpectedErrorResult(new IllegalStateException(), false, true);

        assertTrue("the next step must come after the intact port note", //$NON-NLS-1$
            result.contains("change stands. The update may have applied partially")); //$NON-NLS-1$
    }

    @Test
    public void testUnexpectedFailureReportsThePortsReassignedFlag()
    {
        // The machine-readable half of the same fact, for a client that routes on fields.
        String result =
            UpdateDatabaseTool.buildUnexpectedErrorResult(new IllegalStateException(), false, true);

        assertTrue("the machine-readable flag must be kept", //$NON-NLS-1$
            result.contains("standaloneServerPortsReassigned")); //$NON-NLS-1$
    }

    @Test
    public void testUnexpectedFailureWithoutReassignmentOmitsThePortNote()
    {
        // The other half of the same condition: the note is a claim about what EDT did, so it must
        // not appear when nothing was re-addressed. Pinning only the true branch would let the note
        // be emitted unconditionally and still pass.
        String result = UpdateDatabaseTool.buildUnexpectedErrorResult(
            new IllegalStateException(), false, false);

        assertFalse("no re-address happened, so the note must be absent", //$NON-NLS-1$
            result.contains("moved the standalone server to free ports")); //$NON-NLS-1$
    }

    @Test
    public void testUnexpectedFailureWithoutReassignmentOmitsThePortsReassignedKey()
    {
        // Same for the field: a flag written as false is not the same wire shape as an absent one,
        // and clients that test for the key's presence would read it as a re-address that never
        // happened.
        String result = UpdateDatabaseTool.buildUnexpectedErrorResult(
            new IllegalStateException(), false, false);

        assertFalse("no re-address happened, so the flag must be absent", //$NON-NLS-1$
            result.contains("standaloneServerPortsReassigned")); //$NON-NLS-1$
    }

    @Test
    public void testUnexpectedFailureReportsTheTerminatedClient()
    {
        // A client was killed to let the update through; that side effect is reported whatever the
        // update then did, including when it failed for an unrelated reason.
        String result =
            UpdateDatabaseTool.buildUnexpectedErrorResult(new IllegalStateException(), true, false);

        assertTrue("the terminatedClient flag must be kept", //$NON-NLS-1$
            result.contains("terminatedClient")); //$NON-NLS-1$
    }

    @Test
    public void testUnexpectedFailureWithoutTerminationOmitsTheTerminatedClientKey()
    {
        // The missing half of the pair: nothing was terminated, so the field must be absent rather
        // than present-and-false. Without this pin an unconditional write passes every other test.
        String result = UpdateDatabaseTool.buildUnexpectedErrorResult(
            new IllegalStateException(), false, false);

        assertFalse("no client was terminated, so the flag must be absent", //$NON-NLS-1$
            result.contains("terminatedClient")); //$NON-NLS-1$
    }

    // ==================== Argument validation (no live launch manager needed) ====================

    @Test
    public void testMissingProjectName()
    {
        // No launchConfigurationName -> project+application mode -> projectName required.
        Map<String, String> params = new HashMap<>();
        String result = new UpdateDatabaseTool().execute(params);
        assertTrue(result.contains("projectName is required")); //$NON-NLS-1$
    }

    @Test
    public void testMissingApplicationId()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "MyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new UpdateDatabaseTool().execute(params);
        assertTrue(result.contains("applicationId is required")); //$NON-NLS-1$
    }

    // ============ #379: fallback for a launch config with no application binding ============
    //
    // The direct projectName+applicationId mode is NOT affected: applicationId stays
    // mandatory there (testMissingApplicationId above pins that), so this fallback is
    // reachable only through launchConfigurationName.

    private static final String PROJECT = "MyProject"; //$NON-NLS-1$
    private static final String CONFIG = "MyProject / ThinClient"; //$NON-NLS-1$

    private static IApplication app(String id, String name)
    {
        IApplication application = mock(IApplication.class);
        when(application.getId()).thenReturn(id);
        when(application.getName()).thenReturn(name);
        return application;
    }

    private static IApplication applicationWithType(String typeId)
    {
        IApplicationType type = mock(IApplicationType.class);
        when(type.getId()).thenReturn(typeId);
        IApplication application = mock(IApplication.class);
        when(application.getType()).thenReturn(type);
        return application;
    }

    /**
     * A mocked runtime-client launch configuration carrying the two attributes; {@code appId}
     * {@code null} means the read THROWS (the "unreadable", not "unbound", case).
     */
    private static ILaunchConfiguration runtimeClientConfig(String project, String appId)
        throws CoreException
    {
        ILaunchConfigurationType type = mock(ILaunchConfigurationType.class);
        when(type.getIdentifier()).thenReturn(LaunchConfigUtils.LAUNCH_CONFIG_TYPE_ID);
        ILaunchConfiguration cfg = mock(ILaunchConfiguration.class);
        when(cfg.getName()).thenReturn(CONFIG);
        when(cfg.getType()).thenReturn(type);
        when(cfg.getAttribute(LaunchConfigUtils.ATTR_PROJECT_NAME, "")).thenReturn(project); //$NON-NLS-1$
        if (appId == null)
        {
            when(cfg.getAttribute(LaunchConfigUtils.ATTR_APPLICATION_ID, "")) //$NON-NLS-1$
                .thenThrow(new CoreException(new Status(IStatus.ERROR, "test", "attribute is not a String"))); //$NON-NLS-1$ //$NON-NLS-2$
        }
        else
        {
            when(cfg.getAttribute(LaunchConfigUtils.ATTR_APPLICATION_ID, "")).thenReturn(appId); //$NON-NLS-1$
        }
        return cfg;
    }

    @Test
    public void testLaunchConfigTargetTakesBothFromABoundConfiguration() throws CoreException
    {
        UpdateDatabaseTool.LaunchTarget target = UpdateDatabaseTool.resolveLaunchConfigTarget(
            runtimeClientConfig(PROJECT, "cfg-app"), "caller-app"); //$NON-NLS-1$ //$NON-NLS-2$

        assertNull(target.errorJson);
        assertEquals(PROJECT, target.projectName);
        assertEquals("a bound configuration fixes the pair", "cfg-app", target.applicationId); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testLaunchConfigTargetKeepsTheCallersIdWhenTheConfigIsUnbound() throws CoreException
    {
        // The wiring #379 is about: an unbound configuration used to be refused outright, and
        // overwriting the caller's explicit target with the configuration's EMPTY attribute
        // would drop a target the caller actually named.
        UpdateDatabaseTool.LaunchTarget target = UpdateDatabaseTool.resolveLaunchConfigTarget(
            runtimeClientConfig(PROJECT, ""), "caller-app"); //$NON-NLS-1$ //$NON-NLS-2$

        assertNull("an unbound configuration is no longer refused outright", target.errorJson); //$NON-NLS-1$
        assertEquals(PROJECT, target.projectName);
        assertEquals("the caller's explicit id must survive", "caller-app", target.applicationId); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testLaunchConfigTargetDefersToTheProjectWhenNothingIsBoundOrRequested()
        throws CoreException
    {
        // The empty applicationId is the signal execute() uses to run resolveSoleApplicationId.
        UpdateDatabaseTool.LaunchTarget target = UpdateDatabaseTool.resolveLaunchConfigTarget(
            runtimeClientConfig(PROJECT, ""), null); //$NON-NLS-1$

        assertNull(target.errorJson);
        assertEquals(PROJECT, target.projectName);
        assertEquals("", target.applicationId); //$NON-NLS-1$
    }

    @Test
    public void testLaunchConfigTargetRefusesAnUnreadableAttributeSeparately() throws CoreException
    {
        // An attribute that cannot be READ must not be mistaken for one the configuration does
        // not have: that would turn an unreadable binding into a project-derived write.
        UpdateDatabaseTool.LaunchTarget target = UpdateDatabaseTool.resolveLaunchConfigTarget(
            runtimeClientConfig(PROJECT, null), null);

        assertNotNull("an unreadable attribute must be refused", target.errorJson); //$NON-NLS-1$
        assertNull(target.applicationId);
        assertTrue("the refusal must say the configuration could not be READ", //$NON-NLS-1$
            target.errorJson.contains("could not be read")); //$NON-NLS-1$
        assertTrue("the refusal must carry the platform reason", //$NON-NLS-1$
            target.errorJson.contains("attribute is not a String")); //$NON-NLS-1$
        assertFalse("it must NOT be reported as an absent binding", //$NON-NLS-1$
            target.errorJson.contains("has no applicationId attribute")); //$NON-NLS-1$
    }

    @Test
    public void testLaunchConfigTargetRefusesAConfigurationWithNoProject() throws CoreException
    {
        UpdateDatabaseTool.LaunchTarget target = UpdateDatabaseTool.resolveLaunchConfigTarget(
            runtimeClientConfig("", "cfg-app"), null); //$NON-NLS-1$ //$NON-NLS-2$

        assertNotNull(target.errorJson);
        assertTrue("the refusal must name the missing project attribute", //$NON-NLS-1$
            target.errorJson.contains("has no project attribute")); //$NON-NLS-1$
    }

    @Test
    public void testLaunchConfigTargetRefusesANonRuntimeClientConfiguration() throws CoreException
    {
        ILaunchConfigurationType type = mock(ILaunchConfigurationType.class);
        when(type.getIdentifier()).thenReturn(LaunchConfigUtils.TYPE_REMOTE_RUNTIME);
        ILaunchConfiguration cfg = mock(ILaunchConfiguration.class);
        when(cfg.getName()).thenReturn(CONFIG);
        when(cfg.getType()).thenReturn(type);

        UpdateDatabaseTool.LaunchTarget target =
            UpdateDatabaseTool.resolveLaunchConfigTarget(cfg, null);

        assertNotNull("an Attach configuration must be refused by type", target.errorJson); //$NON-NLS-1$
        assertTrue(target.errorJson.contains("is not a runtime-client config")); //$NON-NLS-1$
        // The type gate must come FIRST: the application attribute of a configuration we reject
        // by type is never read (and so never mistaken for an absent binding).
        verify(cfg, never()).getAttribute(LaunchConfigUtils.ATTR_APPLICATION_ID, ""); //$NON-NLS-1$
    }

    @Test
    public void testConfigurationBindingWinsOverTheCallersApplicationId()
    {
        // Unchanged rule: a configuration that HAS a binding fixes the pair.
        assertEquals("cfg-app", //$NON-NLS-1$
            UpdateDatabaseTool.effectiveApplicationId("cfg-app", "caller-app")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("cfg-app", //$NON-NLS-1$
            UpdateDatabaseTool.effectiveApplicationId("cfg-app", null)); //$NON-NLS-1$
    }

    @Test
    public void testCallersApplicationIdSurvivesAnUnboundConfiguration()
    {
        // The caller named the target themselves вЂ” refusing them (old behaviour) or overwriting
        // their value with the configuration's EMPTY attribute would both be wrong, and the
        // project-derived fallback must not be consulted at all in this case.
        assertEquals("an explicit id must survive an unbound configuration", //$NON-NLS-1$
            "caller-app", UpdateDatabaseTool.effectiveApplicationId("", "caller-app")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testUnboundConfigurationWithNoCallerIdDefersToTheProject()
    {
        // The empty return is the signal execute() uses to run resolveSoleApplicationId.
        assertEquals("", UpdateDatabaseTool.effectiveApplicationId("", null)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("", UpdateDatabaseTool.effectiveApplicationId("", "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("", UpdateDatabaseTool.effectiveApplicationId(null, null)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testSoleApplicationIsSubstituted() throws ApplicationException
    {
        IProject project = mock(IProject.class);
        IApplication only = app("app-only", "The only infobase"); //$NON-NLS-1$ //$NON-NLS-2$
        IApplicationManager mgr = mock(IApplicationManager.class);
        when(mgr.getApplications(project)).thenReturn(Collections.singletonList(only));
        when(mgr.getDefaultApplication(project)).thenReturn(Optional.of(only));

        ApplicationFallback result =
            UpdateDatabaseTool.resolveSoleApplicationId(project, mgr, PROJECT, CONFIG);

        assertNull("an unambiguous project must not be refused", result.errorJson); //$NON-NLS-1$
        assertEquals("the project's single application is the target", //$NON-NLS-1$
            "app-only", result.applicationId); //$NON-NLS-1$
    }

    @Test
    public void testSoleApplicationSubstitutedWhenNoDefaultIsRecorded() throws ApplicationException
    {
        // A project can have exactly one application and no recorded default; that is not a
        // disagreement вЂ” with one candidate the answer is still unambiguous.
        IProject project = mock(IProject.class);
        IApplication only = app("app-only", "The only infobase"); //$NON-NLS-1$ //$NON-NLS-2$
        IApplicationManager mgr = mock(IApplicationManager.class);
        when(mgr.getApplications(project)).thenReturn(Collections.singletonList(only));
        when(mgr.getDefaultApplication(project)).thenReturn(Optional.empty());

        ApplicationFallback result =
            UpdateDatabaseTool.resolveSoleApplicationId(project, mgr, PROJECT, CONFIG);

        assertNull("no recorded default must not be refused", result.errorJson); //$NON-NLS-1$
        assertEquals("app-only", result.applicationId); //$NON-NLS-1$
    }

    @Test
    public void testSeveralApplicationsAreRefusedAndCandidatesNamed() throws ApplicationException
    {
        // THE point of the narrowed fallback: this tool WRITES to a database, so an ambiguous
        // project must produce a refusal that lets the caller choose вЂ” never a silent guess.
        IProject project = mock(IProject.class);
        IApplicationManager mgr = mock(IApplicationManager.class);
        // Build the applications BEFORE opening the outer stubbing: app() stubs its own mock,
        // and a nested when(...) inside thenReturn(...) is an UnfinishedStubbingException.
        List<IApplication> candidates = Arrays.asList(
            app("app-dev", "Dev base"), app("app-prod", "Prod base")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        when(mgr.getApplications(project)).thenReturn(candidates);

        ApplicationFallback result =
            UpdateDatabaseTool.resolveSoleApplicationId(project, mgr, PROJECT, CONFIG);

        assertNull("an ambiguous project must not resolve to any target", //$NON-NLS-1$
            result.applicationId);
        assertNotNull("an ambiguous project must be refused", result.errorJson); //$NON-NLS-1$
        assertTrue("the refusal must name the configuration", result.errorJson.contains(CONFIG)); //$NON-NLS-1$
        assertTrue("the refusal must name the project", result.errorJson.contains(PROJECT)); //$NON-NLS-1$
        assertTrue("the refusal must list candidate id app-dev", //$NON-NLS-1$
            result.errorJson.contains("app-dev")); //$NON-NLS-1$
        assertTrue("the refusal must list candidate id app-prod", //$NON-NLS-1$
            result.errorJson.contains("app-prod")); //$NON-NLS-1$
        assertTrue("the refusal must carry the display names so the caller can tell them apart", //$NON-NLS-1$
            result.errorJson.contains("Prod base")); //$NON-NLS-1$
        assertTrue("the refusal must name the next step", //$NON-NLS-1$
            result.errorJson.contains("get_applications")); //$NON-NLS-1$
        // No default lookup at all on the ambiguous branch: the decision is already made.
        verify(mgr, never()).getDefaultApplication(any(IProject.class));
    }

    @Test
    public void testManyApplicationsAreCappedButStillPointAtGetApplications()
        throws ApplicationException
    {
        IProject project = mock(IProject.class);
        IApplicationManager mgr = mock(IApplicationManager.class);
        List<IApplication> many = new ArrayList<>();
        for (int i = 0; i < 13; i++)
        {
            many.add(app("app-" + i, "Base " + i)); //$NON-NLS-1$ //$NON-NLS-2$
        }
        when(mgr.getApplications(project)).thenReturn(many);

        ApplicationFallback result =
            UpdateDatabaseTool.resolveSoleApplicationId(project, mgr, PROJECT, CONFIG);

        assertNotNull(result.errorJson);
        assertTrue("the listing must be capped rather than dumping every application", //$NON-NLS-1$
            result.errorJson.contains("and 3 more")); //$NON-NLS-1$
        assertFalse("the 11th application must not be spelled out", //$NON-NLS-1$
            result.errorJson.contains("app-12")); //$NON-NLS-1$
        assertTrue("the full count must still be stated", result.errorJson.contains("13")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testNoApplicationsIsRefusedNamingTheProject() throws ApplicationException
    {
        // An extension project is redirected to its base project's application BEFORE this fallback
        // runs (route), so the refusal no longer sends the caller to the base project; it names the project.
        IProject project = mock(IProject.class);
        IApplicationManager mgr = mock(IApplicationManager.class);
        when(mgr.getApplications(project)).thenReturn(Collections.emptyList());

        ApplicationFallback result =
            UpdateDatabaseTool.resolveSoleApplicationId(project, mgr, PROJECT, CONFIG);

        assertNull(result.applicationId);
        assertNotNull("a project with no applications must be refused", result.errorJson); //$NON-NLS-1$
        assertTrue("the refusal must name the project", result.errorJson.contains(PROJECT)); //$NON-NLS-1$
        assertTrue("the refusal must say there is nothing to update", //$NON-NLS-1$
            result.errorJson.contains("nothing to update")); //$NON-NLS-1$
    }

    @Test
    public void testSingleApplicationWithNoUsableIdIsRefusedNotForwarded() throws ApplicationException
    {
        // A blank id would reach the application lookup as if nothing had been asked for; the
        // fallback must never hand the writer a target it cannot name. All three unusable
        // shapes are checked from one loop so the guard cannot be narrowed to just one of them.
        for (String unusable : Arrays.asList(null, "", "  \t")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            IProject project = mock(IProject.class);
            IApplication broken = mock(IApplication.class);
            when(broken.getId()).thenReturn(unusable);
            IApplicationManager mgr = mock(IApplicationManager.class);
            when(mgr.getApplications(project)).thenReturn(Collections.singletonList(broken));

            ApplicationFallback result =
                UpdateDatabaseTool.resolveSoleApplicationId(project, mgr, PROJECT, CONFIG);

            assertNull("an unusable application id (" + unusable //$NON-NLS-1$
                + ") must not become the update target", result.applicationId); //$NON-NLS-1$
            assertNotNull("an unnameable application must be refused", result.errorJson); //$NON-NLS-1$
        }
    }

    @Test
    public void testNullApplicationListIsRefusedNotDereferenced() throws ApplicationException
    {
        IProject project = mock(IProject.class);
        IApplicationManager mgr = mock(IApplicationManager.class);
        when(mgr.getApplications(project)).thenReturn(null);

        ApplicationFallback result =
            UpdateDatabaseTool.resolveSoleApplicationId(project, mgr, PROJECT, CONFIG);

        assertNull(result.applicationId);
        assertNotNull("a null application list must be refused, not dereferenced", //$NON-NLS-1$
            result.errorJson);
    }

    @Test
    public void testApplicationListFailureIsRefusedWithTheReason() throws ApplicationException
    {
        // A failure to LIST is not "no applications": saying so would send the caller off to
        // create an infobase they already have. Name the reason and the retry.
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn(PROJECT);
        IApplicationManager mgr = mock(IApplicationManager.class);
        when(mgr.getApplications(project)).thenThrow(new ApplicationException("index is cold")); //$NON-NLS-1$

        ApplicationFallback result =
            UpdateDatabaseTool.resolveSoleApplicationId(project, mgr, PROJECT, CONFIG);

        assertNull(result.applicationId);
        assertNotNull(result.errorJson);
        assertTrue("the refusal must carry the platform reason", //$NON-NLS-1$
            result.errorJson.contains("index is cold")); //$NON-NLS-1$
        assertTrue("a listing failure must not be reported as 'no applications'", //$NON-NLS-1$
            !result.errorJson.contains("has no applications of its own")); //$NON-NLS-1$
    }

    @Test
    public void testSingleApplicationDisagreeingWithTheDefaultIsRefused() throws ApplicationException
    {
        // Unreachable in a consistent EDT state (getDefaultApplication returns the sole
        // application when the project has exactly one), so it can only mean the enumeration
        // this decision was made on and the resolver disagree about the project. Fail closed:
        // picking either could update a database nobody named.
        IProject project = mock(IProject.class);
        IApplication only = app("app-only", "The only infobase"); //$NON-NLS-1$ //$NON-NLS-2$
        IApplication other = app("app-elsewhere", "Another infobase"); //$NON-NLS-1$ //$NON-NLS-2$
        IApplicationManager mgr = mock(IApplicationManager.class);
        when(mgr.getApplications(project)).thenReturn(Collections.singletonList(only));
        when(mgr.getDefaultApplication(project)).thenReturn(Optional.of(other));

        ApplicationFallback result =
            UpdateDatabaseTool.resolveSoleApplicationId(project, mgr, PROJECT, CONFIG);

        assertNull("a disagreement must not resolve to either candidate", result.applicationId); //$NON-NLS-1$
        assertNotNull(result.errorJson);
        assertTrue("the refusal must name both disagreeing ids", //$NON-NLS-1$
            result.errorJson.contains("app-only") && result.errorJson.contains("app-elsewhere")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // ============ #379: diagnosing a synthetic launch identifier passed as applicationId ============

    @Test
    public void testLaunchPrefixedIdIsDiagnosedAsALaunchIdentifier()
    {
        String hint = UpdateDatabaseTool.describeLaunchIdentifierHint("launch:ERP ThinClient"); //$NON-NLS-1$

        assertTrue("a launch: id must be called out as not an application id", //$NON-NLS-1$
            hint.contains("not an application id")); //$NON-NLS-1$
        assertTrue("the diagnosis must echo the configuration name", //$NON-NLS-1$
            hint.contains("ERP ThinClient")); //$NON-NLS-1$
        assertTrue("the diagnosis must point at the launchConfigurationName route", //$NON-NLS-1$
            hint.contains("launchConfigurationName")); //$NON-NLS-1$
    }

    @Test
    public void testAttachPrefixedIdIsNotSentToLaunchConfigurationName()
    {
        // update_database rejects an Attach config by type, so advising launchConfigurationName
        // here would only buy the caller a second refusal.
        String hint = UpdateDatabaseTool.describeLaunchIdentifierHint("attach:Server debug"); //$NON-NLS-1$

        assertTrue("an attach: id must be called out as not an application id", //$NON-NLS-1$
            hint.contains("not an application id")); //$NON-NLS-1$
        assertTrue("the diagnosis must echo the configuration name", //$NON-NLS-1$
            hint.contains("Server debug")); //$NON-NLS-1$
        assertTrue("the diagnosis must say why that config cannot be the target", //$NON-NLS-1$
            hint.contains("runtime-client configuration")); //$NON-NLS-1$
        assertFalse("an Attach id must NOT be sent to launchConfigurationName", //$NON-NLS-1$
            hint.contains("pass it as launchConfigurationName")); //$NON-NLS-1$
    }

    @Test
    public void testServerApplicationIdGetsNoLaunchIdentifierDiagnosis()
    {
        // ServerApplication. is the prefix REAL 1C standalone-server applications carry in
        // their own IApplication.getId() вЂ” LaunchConfigUtils.isSyntheticApplicationId matches it
        // too, which is exactly why this diagnosis must not be built on that predicate. A
        // missing/stale server application must NOT be told it is "not an application id".
        assertEquals("", UpdateDatabaseTool.describeLaunchIdentifierHint( //$NON-NLS-1$
            "ServerApplication.ERP")); //$NON-NLS-1$
    }

    @Test
    public void testOrdinaryAndDegenerateIdsGetNoDiagnosis()
    {
        assertEquals("", UpdateDatabaseTool.describeLaunchIdentifierHint(null)); //$NON-NLS-1$
        assertEquals("", UpdateDatabaseTool.describeLaunchIdentifierHint("")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("a real UUID-shaped id is not a launch identifier", //$NON-NLS-1$
            "", UpdateDatabaseTool.describeLaunchIdentifierHint( //$NON-NLS-1$
                "3f6c0b1e-9d28-49db-9273-2903d2ab859a")); //$NON-NLS-1$
        assertEquals("a bare prefix carries no configuration name to advise about", //$NON-NLS-1$
            "", UpdateDatabaseTool.describeLaunchIdentifierHint("launch:")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("", UpdateDatabaseTool.describeLaunchIdentifierHint("attach:")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("the prefix must be a real prefix, not a substring", //$NON-NLS-1$
            "", UpdateDatabaseTool.describeLaunchIdentifierHint("my-launch:thing")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testGuideDocumentsTheNarrowedFallbackAndTheSyntheticId()
    {
        String guide = new UpdateDatabaseTool().getGuide();
        assertTrue("guide must document that an app-less config resolves from the project", //$NON-NLS-1$
            guide.contains("exactly one")); //$NON-NLS-1$
        assertTrue("guide must document the ambiguity refusal", //$NON-NLS-1$
            guide.contains("REFUSED")); //$NON-NLS-1$
        assertTrue("guide must warn that list_configurations can report a launch: identifier", //$NON-NLS-1$
            guide.contains("launch:<name>")); //$NON-NLS-1$
    }
    /**
     * The confirmed path skips the session preflight where it does not apply, so the preview
     * must not promise a check that will not happen and must not name a tool that cannot help.
     */
    @Test
    public void previewDoesNotPromiseASessionCheckThatDoesNotApply()
    {
        IApplication application = applicationWithType(
            "com.e1c.g5.dt.applications.type.infobase"); //$NON-NLS-1$
        when(application.getName()).thenReturn("FileBase"); //$NON-NLS-1$

        String preview = UpdateDatabaseTool.buildPreviewResult("Proj", "App", application, //$NON-NLS-1$
            ApplicationUpdateType.FULL, ApplicationUpdateState.UNKNOWN, false, true, null, null);

        JsonObject json = JsonParser.parseString(preview).getAsJsonObject();
        assertFalse("a non-applicable type must not be promised a session check", //$NON-NLS-1$
            json.get("willCheckInfobaseSessions").getAsBoolean()); //$NON-NLS-1$
        String message = json.get("message").getAsString(); //$NON-NLS-1$
        assertTrue("the preview must say the check does not apply: " + message, //$NON-NLS-1$
            message.contains("does not apply to this application type")); //$NON-NLS-1$
        assertFalse("the preview must not direct the caller to infobase_sessions: " + message, //$NON-NLS-1$
            message.contains("clear those with infobase_sessions")); //$NON-NLS-1$
    }

    @Test
    public void previewStillPromisesTheSessionCheckForAStandaloneServer()
    {
        IApplication application = applicationWithType(
            StandaloneServerSupport.WST_SERVER_APP_TYPE);
        when(application.getName()).thenReturn("Server"); //$NON-NLS-1$

        String preview = UpdateDatabaseTool.buildPreviewResult("Proj", "App", application, //$NON-NLS-1$
            ApplicationUpdateType.FULL, ApplicationUpdateState.UNKNOWN, false, true, null, null);

        JsonObject json = JsonParser.parseString(preview).getAsJsonObject();
        assertTrue("an applicable type must still be promised the check", //$NON-NLS-1$
            json.get("willCheckInfobaseSessions").getAsBoolean()); //$NON-NLS-1$
        assertTrue(json.get("message").getAsString() //$NON-NLS-1$
            .contains("clear those with infobase_sessions")); //$NON-NLS-1$
    }

    // ==================== #1056: an extension project is updated through its base project ====================

    private static IProject namedProject(String name)
    {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn(name);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        return project;
    }

    @Test
    public void testOutputSchemaDeclaresTheInheritedFromProjectEcho()
    {
        assertTrue(new UpdateDatabaseTool().getOutputSchema().contains("\"inheritedFromProject\"")); //$NON-NLS-1$
    }

    private static final String READY = null;

    private static ApplicationSupport.ApplicationOwner ownerOf(IApplicationManager manager, IProject project,
        FakeDependentProjects dependents)
    {
        return ApplicationSupport.resolveApplicationOwner(manager, project, 60_000L,
            "The database was NOT updated", dependents); //$NON-NLS-1$
    }

    @Test
    public void testExtensionAndBaseNamesTargetOneProjectAndOneLock() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        IApplication application = mock(IApplication.class);
        when(manager.getApplications(extension)).thenReturn(List.of());
        when(manager.getApplications(trade)).thenReturn(List.of(application));
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade);
        UpdateDatabaseTool.Redirect redirect = new UpdateDatabaseTool.Redirect();

        UpdateDatabaseTool.Route byExtension = UpdateDatabaseTool.route("Trade.Helper", extension, dependents, //$NON-NLS-1$
            name -> READY, p -> ownerOf(manager, p, dependents), redirect);
        UpdateDatabaseTool.Route byBase = UpdateDatabaseTool.route("Trade", trade, dependents, //$NON-NLS-1$
            name -> READY, p -> ownerOf(manager, p, dependents), new UpdateDatabaseTool.Redirect());

        // execute() continues with the routed name: the state check, the update job key, the
        // per-infobase lock and the branch binding all see the base project for both names.
        assertNull(byExtension.errorJson);
        assertEquals("Trade", byExtension.projectName); //$NON-NLS-1$
        assertEquals("Trade", byBase.projectName); //$NON-NLS-1$
        assertEquals("Trade.Helper", redirect.requestedProject()); //$NON-NLS-1$
        assertTrue("a call by the extension name and one by the base name must exclude each other", //$NON-NLS-1$
            LaunchLifecycleUtils.lockFor(byExtension.projectName, "Infobase.Trade") //$NON-NLS-1$
                == LaunchLifecycleUtils.lockFor(byBase.projectName, "Infobase.Trade")); //$NON-NLS-1$
        assertTrue("the requested name alone would be a different lock", //$NON-NLS-1$
            LaunchLifecycleUtils.lockFor(byExtension.projectName, "Infobase.Trade") //$NON-NLS-1$
                != LaunchLifecycleUtils.lockFor("Trade.Helper", "Infobase.Trade")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testAnExtensionThatIsBuildingIsRefusedBeforeAnyApplicationIsRead() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade);

        UpdateDatabaseTool.Route route = UpdateDatabaseTool.route("Trade.Helper", extension, dependents, //$NON-NLS-1$
            name -> "Trade.Helper".equals(name) ? "Project is building: model. Please wait and retry." : READY, //$NON-NLS-1$ //$NON-NLS-2$
            p -> ownerOf(manager, p, dependents), new UpdateDatabaseTool.Redirect());

        String error = JsonParser.parseString(route.errorJson).getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$
        assertTrue(error, error.contains("'Trade.Helper'") && error.contains("is building")); //$NON-NLS-1$ //$NON-NLS-2$
        verify(manager, never()).getApplications(any(IProject.class));
    }

    @Test
    public void testABaseThatIsBuildingIsRefusedNamingItBeforeAnyApplicationIsRead() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade);

        UpdateDatabaseTool.Route route = UpdateDatabaseTool.route("Trade.Helper", extension, dependents, //$NON-NLS-1$
            name -> "Trade".equals(name) ? "Project is building: model. Please wait and retry." : READY, //$NON-NLS-1$ //$NON-NLS-2$
            p -> ownerOf(manager, p, dependents), new UpdateDatabaseTool.Redirect());

        String error = JsonParser.parseString(route.errorJson).getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$
        assertTrue(error, error.contains("Base project 'Trade'") && error.contains("is building")); //$NON-NLS-1$ //$NON-NLS-2$
        verify(manager, never()).getApplications(any(IProject.class));
    }

    /** Codex round 4 on #1074: a manifest name is not a resolved base; its state is never consulted. */
    @Test
    public void testAManifestNameOnlyBaseIsNotStateCheckedAndIsRefused() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, null)
            .manifest(extension, DeclaredBaseProject.DECLARED, "Trade"); //$NON-NLS-1$
        List<String> asked = new java.util.ArrayList<>();

        UpdateDatabaseTool.Route route = UpdateDatabaseTool.route("Trade.Helper", extension, dependents, //$NON-NLS-1$
            name -> { asked.add(name); return READY; }, p -> ownerOf(manager, p, dependents),
            new UpdateDatabaseTool.Redirect());

        assertEquals(List.of("Trade.Helper"), asked); //$NON-NLS-1$
        String error = JsonParser.parseString(route.errorJson).getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$
        assertTrue(error, error.contains("has not resolved it")); //$NON-NLS-1$
    }

    @Test
    public void testAConfigurationProjectKeepsTheUnchangedBuildingRefusal()
    {
        IProject trade = namedProject("Trade"); //$NON-NLS-1$

        UpdateDatabaseTool.Route route = UpdateDatabaseTool.route("Trade", trade, //$NON-NLS-1$
            new FakeDependentProjects(), name -> "Project is building: x. Please wait and retry.", //$NON-NLS-1$
            p -> { throw new AssertionError("a configuration project reads nothing"); }, //$NON-NLS-1$
            new UpdateDatabaseTool.Redirect());

        assertEquals("Project is building: x. Please wait and retry.", //$NON-NLS-1$
            JsonParser.parseString(route.errorJson).getAsJsonObject().get("error").getAsString()); //$NON-NLS-1$
    }

    @Test
    public void testTheStateCheckUnderTheLockNamesTheRequestedProjectOrTheBase()
    {
        String building = "Project is building: x. Please wait and retry."; //$NON-NLS-1$

        String extensionBuilding = ApplicationSupport.notReadyRefusal("Trade.Helper", "Trade", //$NON-NLS-1$ //$NON-NLS-2$
            name -> "Trade.Helper".equals(name) ? building : READY); //$NON-NLS-1$
        String baseBuilding = ApplicationSupport.notReadyRefusal("Trade.Helper", "Trade", //$NON-NLS-1$ //$NON-NLS-2$
            name -> "Trade".equals(name) ? building : READY); //$NON-NLS-1$

        assertTrue(extensionBuilding, extensionBuilding.startsWith("Project 'Trade.Helper': ")); //$NON-NLS-1$
        assertTrue(baseBuilding, baseBuilding.startsWith("Base project 'Trade' of 'Trade.Helper': ")); //$NON-NLS-1$
        assertNull(ApplicationSupport.notReadyRefusal("Trade.Helper", "Trade", name -> READY)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Codex P1 on #1074: an extension with applications of its own still has its base re-checked under the lock. */
    @Test
    public void testAnExtensionWithItsOwnApplicationsReChecksItsBaseUnderTheLock() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        IApplication ownApplication = mock(IApplication.class);
        List<IApplication> ownApplications = List.of(ownApplication);
        when(manager.getApplications(extension)).thenReturn(ownApplications);
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade);
        UpdateDatabaseTool.Redirect redirect = new UpdateDatabaseTool.Redirect();

        UpdateDatabaseTool.Route route = UpdateDatabaseTool.route("Trade.Helper", extension, dependents, //$NON-NLS-1$
            name -> READY, p -> ownerOf(manager, p, dependents), redirect);

        assertNull(route.errorJson);
        assertEquals("the extension keeps its own application", "Trade.Helper", route.projectName); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull("nothing was inherited", redirect.requestedProject()); //$NON-NLS-1$
        assertTrue(redirect.guardsDependentProject());
        // The base enters BUILDING while the job waits for consent / admission / the lock.
        String underLock = redirect.recheck(
            name -> "Trade".equals(name) ? "Project is building: model. Please wait and retry." : READY); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(underLock, underLock.startsWith("Base project 'Trade' of 'Trade.Helper': ")); //$NON-NLS-1$
        assertNull(redirect.recheck(name -> READY));
    }

    /**
     * Codex round 2 and round 8 (4747447630) on #1074: a base revealed only by the owner listing was not pinned
     * before it (and its readiness was not checked before its applications were read) - refused, not adopted.
     */
    @Test
    public void testABaseRevealedOnlyByTheOwnerListingIsRefusedAtRouting()
    {
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        // The runtime parent is not wired and the manifest name is unavailable: route() sees no base.
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, null);
        UpdateDatabaseTool.Redirect redirect = new UpdateDatabaseTool.Redirect();

        UpdateDatabaseTool.Route route = UpdateDatabaseTool.route("Trade.Helper", extension, dependents, //$NON-NLS-1$
            name -> READY, p -> {
                dependents.dependent(extension, trade); // EDT wires the base while the applications are listed
                return new ApplicationSupport.ApplicationOwner(trade, "Trade", null); //$NON-NLS-1$
            }, redirect);

        assertNull(route.projectName);
        String error = JsonParser.parseString(route.errorJson).getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$
        assertTrue(error, error.contains("was not resolved when the call was routed")); //$NON-NLS-1$
        assertTrue(error, error.contains("read from 'Trade'")); //$NON-NLS-1$
        assertTrue(error, error.endsWith("The database was NOT updated.")); //$NON-NLS-1$
        assertNull("nothing was redirected to a base that was not pinned", redirect.requestedProject()); //$NON-NLS-1$
        assertTrue(redirect.guardsDependentProject());
    }

    /** #1074 review (5): own applications and a base that did not resolve - refused at routing, not after the consent. */
    @Test
    public void testAnExtensionWithOwnApplicationsAndAnUnresolvedBaseIsRefusedAtRouting() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        IApplication ownApplication = mock(IApplication.class);
        List<IApplication> ownApplications = List.of(ownApplication);
        when(manager.getApplications(extension)).thenReturn(ownApplications);
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, null);

        UpdateDatabaseTool.Route route = UpdateDatabaseTool.route("Trade.Helper", extension, dependents, //$NON-NLS-1$
            name -> READY, p -> ownerOf(manager, p, dependents), new UpdateDatabaseTool.Redirect());

        assertNull(route.projectName);
        String error = JsonParser.parseString(route.errorJson).getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$
        assertTrue(error, error.startsWith("The base project of 'Trade.Helper' could not be resolved")); //$NON-NLS-1$
        assertTrue(error, error.contains("The database was NOT updated")); //$NON-NLS-1$
    }

    /** #1074 review (5): the same extension with a resolved base still routes to its own application. */
    @Test
    public void testAnExtensionWithOwnApplicationsAndAResolvedBaseRoutesToItself() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        List<IApplication> ownApplications = List.of(mock(IApplication.class));
        when(manager.getApplications(extension)).thenReturn(ownApplications);
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade);

        UpdateDatabaseTool.Route route = UpdateDatabaseTool.route("Trade.Helper", extension, dependents, //$NON-NLS-1$
            name -> READY, p -> ownerOf(manager, p, dependents), new UpdateDatabaseTool.Redirect());

        assertNull(route.errorJson);
        assertEquals("Trade.Helper", route.projectName); //$NON-NLS-1$
    }

    /** Codex round 3 on #1074: a dependent project whose base never resolves fails closed under the lock. */
    @Test
    public void testADependentProjectWithAnUnresolvableBaseFailsClosedUnderTheLock() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        IApplication ownApplication = mock(IApplication.class);
        List<IApplication> ownApplications = List.of(ownApplication);
        when(manager.getApplications(extension)).thenReturn(ownApplications);
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, null);
        UpdateDatabaseTool.Redirect redirect = new UpdateDatabaseTool.Redirect();

        UpdateDatabaseTool.route("Trade.Helper", extension, dependents, //$NON-NLS-1$
            name -> READY, p -> ownerOf(manager, p, dependents), redirect);

        assertTrue(redirect.guardsDependentProject());
        String underLock = redirect.recheck(name -> READY);
        assertEquals("The base project of 'Trade.Helper' could not be resolved (EDT may still be loading it, " //$NON-NLS-1$
            + "or the base project is closed), so the target cannot be confirmed.", underLock); //$NON-NLS-1$
    }

    /** Codex round 4 on #1074 (1): the base stops resolving under the lock - refused, the old base is not reused. */
    @Test
    public void testABaseThatStopsResolvingUnderTheLockIsRefusedNotReusedFromRouting() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        IApplication application = mock(IApplication.class);
        when(manager.getApplications(extension)).thenReturn(List.of());
        when(manager.getApplications(trade)).thenReturn(List.of(application));
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade);
        UpdateDatabaseTool.Redirect redirect = new UpdateDatabaseTool.Redirect();
        UpdateDatabaseTool.route("Trade.Helper", extension, dependents, //$NON-NLS-1$
            name -> READY, p -> ownerOf(manager, p, dependents), redirect);

        dependents.dependent(extension, null); // the runtime parent disappears while the job waits
        List<String> asked = new java.util.ArrayList<>();
        String underLock = redirect.recheck(name -> { asked.add(name); return READY; });

        assertNotNull(underLock);
        assertTrue(underLock, underLock.contains("could not be resolved")); //$NON-NLS-1$
        assertTrue("no state check runs against a stale base", asked.isEmpty()); //$NON-NLS-1$
    }

    /** Codex round 4 on #1074 (2): routed to base A, the extension is relinked to B - refused. */
    @Test
    public void testARelinkedBaseUnderTheLockIsRefused() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject other = namedProject("Other"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        IApplication application = mock(IApplication.class);
        when(manager.getApplications(extension)).thenReturn(List.of());
        when(manager.getApplications(trade)).thenReturn(List.of(application));
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade);
        UpdateDatabaseTool.Redirect redirect = new UpdateDatabaseTool.Redirect();
        UpdateDatabaseTool.Route route = UpdateDatabaseTool.route("Trade.Helper", extension, dependents, //$NON-NLS-1$
            name -> READY, p -> ownerOf(manager, p, dependents), redirect);
        assertEquals("Trade", route.projectName); //$NON-NLS-1$

        dependents.dependent(extension, other);
        String underLock = redirect.recheck(name -> READY);

        assertEquals("The base project of 'Trade.Helper' changed from 'Trade' to 'Other' while the call was " //$NON-NLS-1$
            + "waiting; call again.", underLock); //$NON-NLS-1$
    }

    /** Codex round 5 on #1074 (1): own applications, routed to base A, relinked to B under the lock - refused. */
    @Test
    public void testAnExtensionWithOwnApplicationsIsRefusedWhenItsBaseChangesUnderTheLock() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject other = namedProject("Other"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        when(manager.getApplications(extension)).thenReturn(List.of(mock(IApplication.class)));
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade);
        UpdateDatabaseTool.Redirect redirect = new UpdateDatabaseTool.Redirect();
        UpdateDatabaseTool.Route route = UpdateDatabaseTool.route("Trade.Helper", extension, dependents, //$NON-NLS-1$
            name -> READY, p -> ownerOf(manager, p, dependents), redirect);
        assertNull("own applications: not redirected", redirect.requestedProject()); //$NON-NLS-1$
        assertEquals("Trade.Helper", route.projectName); //$NON-NLS-1$

        dependents.dependent(extension, other);
        List<String> asked = new java.util.ArrayList<>();
        String underLock = redirect.recheck(name -> { asked.add(name); return READY; });

        assertEquals("The base project of 'Trade.Helper' changed from 'Trade' to 'Other' while the call was " //$NON-NLS-1$
            + "waiting; call again.", underLock); //$NON-NLS-1$
        assertTrue("no state check runs against the new base", asked.isEmpty()); //$NON-NLS-1$
    }

    /** Codex round 5 on #1074 (1): the same base under the lock is still checked for readiness. */
    @Test
    public void testAnExtensionWithOwnApplicationsChecksTheUnchangedBaseUnderTheLock() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        when(manager.getApplications(extension)).thenReturn(List.of(mock(IApplication.class)));
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade);
        UpdateDatabaseTool.Redirect redirect = new UpdateDatabaseTool.Redirect();
        UpdateDatabaseTool.route("Trade.Helper", extension, dependents, //$NON-NLS-1$
            name -> READY, p -> ownerOf(manager, p, dependents), redirect);

        String underLock = redirect.recheck(
            name -> "Trade".equals(name) ? "Project is building: model. Please wait and retry." : READY); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(underLock, underLock.startsWith("Base project 'Trade' of 'Trade.Helper': ")); //$NON-NLS-1$
        assertNull(redirect.recheck(name -> READY));
    }

    /** Codex round 5 on #1074 (2): a project that cannot be classified is refused, nothing is read or updated. */
    @Test
    public void testAnUnclassifiableProjectIsRefusedBeforeAnythingIsReadOrUpdated()
    {
        IProject broken = namedProject("Trade.Helper"); //$NON-NLS-1$
        FakeDependentProjects dependents = new FakeDependentProjects().unclassifiable(broken);
        UpdateDatabaseTool.Redirect redirect = new UpdateDatabaseTool.Redirect();

        UpdateDatabaseTool.Route route = UpdateDatabaseTool.route("Trade.Helper", broken, dependents, //$NON-NLS-1$
            name -> { throw new AssertionError("no state check"); }, //$NON-NLS-1$
            p -> { throw new AssertionError("nothing is read"); }, redirect); //$NON-NLS-1$

        assertNull(route.projectName);
        String error = JsonParser.parseString(route.errorJson).getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$
        assertTrue(error, error.startsWith("Cannot classify project 'Trade.Helper'")); //$NON-NLS-1$
        assertTrue(error, error.contains("the database was NOT updated")); //$NON-NLS-1$
        assertFalse(redirect.guardsDependentProject());
    }

    /** Codex round 4 on #1074 (3): a closed or manifest-only base is a refusal, not a null pass. */
    @Test
    public void testAClosedBaseUnderTheLockIsRefused() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        when(manager.getApplications(extension)).thenReturn(List.of(mock(IApplication.class)));
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade)
            .manifest(extension, DeclaredBaseProject.DECLARED, "Trade"); //$NON-NLS-1$
        UpdateDatabaseTool.Redirect redirect = new UpdateDatabaseTool.Redirect();
        UpdateDatabaseTool.route("Trade.Helper", extension, dependents, //$NON-NLS-1$
            name -> READY, p -> ownerOf(manager, p, dependents), redirect);

        when(trade.isOpen()).thenReturn(false);
        String closed = redirect.recheck(name -> READY);
        dependents.dependent(extension, null); // only the manifest still names "Trade"
        String manifestOnly = redirect.recheck(name -> READY);

        assertNotNull(closed);
        assertNotNull(manifestOnly);
    }

    /** Codex round 3 on #1074: a configuration project is not dependent, nothing to resolve under the lock. */
    @Test
    public void testAConfigurationProjectNeverFailsClosedOnAMissingBase()
    {
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        UpdateDatabaseTool.Redirect redirect = new UpdateDatabaseTool.Redirect();

        UpdateDatabaseTool.route("Trade", trade, new FakeDependentProjects(), name -> READY, //$NON-NLS-1$
            p -> { throw new AssertionError("a configuration project reads nothing"); }, redirect); //$NON-NLS-1$

        assertFalse(redirect.guardsDependentProject());
        assertNull(redirect.recheck(name -> READY));
    }

    /** Codex round 2 on #1074: a project that cannot be classified is refused like external objects, not redirected. */
    @Test
    public void testAProjectOfUnknownKindIsRefusedWithoutReadingApplications()
    {
        IProject unknown = namedProject("Trade.Unknown"); //$NON-NLS-1$
        FakeDependentProjects dependents = new FakeDependentProjects().externalObjects(unknown, null);
        UpdateDatabaseTool.Redirect redirect = new UpdateDatabaseTool.Redirect();

        UpdateDatabaseTool.Route route = UpdateDatabaseTool.route("Trade.Unknown", unknown, dependents, //$NON-NLS-1$
            name -> READY, p -> { throw new AssertionError("nothing is read"); }, redirect); //$NON-NLS-1$

        String error = JsonParser.parseString(route.errorJson).getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$
        assertTrue(error, error.contains("kind could not be determined")); //$NON-NLS-1$
        assertTrue(error, error.endsWith("The database was NOT updated.")); //$NON-NLS-1$
        assertNull(redirect.requestedProject());
    }

    @Test
    public void testAConfigurationProjectGuardsNothingUnderTheLock()
    {
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        UpdateDatabaseTool.Redirect redirect = new UpdateDatabaseTool.Redirect();

        UpdateDatabaseTool.route("Trade", trade, new FakeDependentProjects(), name -> READY, //$NON-NLS-1$
            p -> { throw new AssertionError("a configuration project reads nothing"); }, redirect); //$NON-NLS-1$

        assertFalse(redirect.guardsDependentProject());
    }

    @Test
    public void testAnExternalObjectsProjectIsRefusedNotRedirected() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject external = namedProject("Trade.Reports"); //$NON-NLS-1$
        FakeDependentProjects dependents = new FakeDependentProjects().externalObjects(external, trade);
        UpdateDatabaseTool.Redirect redirect = new UpdateDatabaseTool.Redirect();

        UpdateDatabaseTool.Route route = UpdateDatabaseTool.route("Trade.Reports", external, dependents, //$NON-NLS-1$
            name -> READY, p -> ownerOf(manager, p, dependents), redirect);

        String error = JsonParser.parseString(route.errorJson).getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$
        assertTrue(error, error.contains("external-objects project")); //$NON-NLS-1$
        assertTrue(error, error.contains("not deployed to the infobase")); //$NON-NLS-1$
        assertTrue(error, error.contains("Update the base project 'Trade' explicitly")); //$NON-NLS-1$
        assertTrue(error, error.endsWith("The database was NOT updated.")); //$NON-NLS-1$
        assertNull(redirect.requestedProject());
        verify(manager, never()).getApplications(any(IProject.class));
    }

    @Test
    public void testAnExtensionWhoseDeclaredBaseIsNotLoadedIsRefusedNamingTheBase() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        when(manager.getApplications(extension)).thenReturn(List.of());
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, null)
            .manifest(extension, DeclaredBaseProject.DECLARED, "Trade"); //$NON-NLS-1$

        String error = JsonParser.parseString(ownerOf(manager, extension, dependents).errorJson())
            .getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$

        assertTrue(error, error.contains("linked to base project 'Trade' but EDT has not resolved it")); //$NON-NLS-1$
        assertTrue(error, error.endsWith("The database was NOT updated.")); //$NON-NLS-1$
    }

    @Test
    public void testAnUnlinkedExtensionIsRefusedAsNotLinked() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject extension = namedProject("Orphan.Ext"); //$NON-NLS-1$
        when(manager.getApplications(extension)).thenReturn(List.of());
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, null)
            .manifest(extension, DeclaredBaseProject.NONE, null);

        String error = JsonParser.parseString(ownerOf(manager, extension, dependents).errorJson())
            .getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$

        assertTrue(error, error.contains("'Orphan.Ext' is an extension/external-objects project that is not " //$NON-NLS-1$
            + "linked to any base configuration project")); //$NON-NLS-1$
        assertTrue(error, error.endsWith("The database was NOT updated.")); //$NON-NLS-1$
        assertFalse(error, error.contains("has no default application")); //$NON-NLS-1$
    }

    @Test
    public void testAnExtensionWithAnUnreadableManifestIsRefusedAsUndetermined() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject extension = namedProject("Broken.Ext"); //$NON-NLS-1$
        when(manager.getApplications(extension)).thenReturn(List.of());
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, null);

        String error = JsonParser.parseString(ownerOf(manager, extension, dependents).errorJson())
            .getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$

        assertTrue(error, error.contains("The base project of 'Broken.Ext' could not be determined")); //$NON-NLS-1$
        assertTrue(error, error.endsWith("The database was NOT updated.")); //$NON-NLS-1$
        assertFalse(error, error.contains("not linked to any base")); //$NON-NLS-1$
    }

    @Test
    public void testRedirectNoteNamesBothProjectsAndTheWholeInfobase()
    {
        String note = UpdateDatabaseTool.redirectNote("Trade.Helper", "Trade"); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(note, note.contains("'Trade.Helper'")); //$NON-NLS-1$
        assertTrue(note, note.contains("base project 'Trade'")); //$NON-NLS-1$
        assertTrue("the note must not promise an extension-only update: " + note, //$NON-NLS-1$
            note.contains("as a whole") && note.contains("not 'Trade.Helper' alone")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testARedirectedPreviewEchoesTheRequestedProjectAndStatesTheTarget()
    {
        IApplication application = applicationWithType(
            StandaloneServerSupport.WST_SERVER_APP_TYPE);
        when(application.getName()).thenReturn("Server"); //$NON-NLS-1$
        // execute() builds the preview for the OWNING project; the wrapper then restates it.
        String preview = UpdateDatabaseTool.buildPreviewResult("Trade", "App", application, //$NON-NLS-1$ //$NON-NLS-2$
            ApplicationUpdateType.INCREMENTAL, ApplicationUpdateState.UNKNOWN, false, true, null, null);
        UpdateDatabaseTool.Redirect redirect = new UpdateDatabaseTool.Redirect();
        redirect.set("Trade.Helper", "Trade"); //$NON-NLS-1$ //$NON-NLS-2$

        JsonObject json = JsonParser.parseString(redirect.annotate(preview)).getAsJsonObject();

        assertEquals("preview", json.get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Trade.Helper", json.get("project").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Trade", json.get("inheritedFromProject").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        String message = json.get("message").getAsString(); //$NON-NLS-1$
        assertTrue(message, message.contains("(project Trade)")); //$NON-NLS-1$
        assertTrue(message, message.contains("base project 'Trade'")); //$NON-NLS-1$
        assertEquals("annotating twice (job result, then the call's return) must not repeat the note", //$NON-NLS-1$
            redirect.annotate(preview), redirect.annotate(redirect.annotate(preview)));
    }

    @Test
    public void testAnUnredirectedResultIsLeftByteForByte()
    {
        String result = ToolResult.success().put("project", "Trade").put("message", "Done").toJson(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$

        assertEquals(result, new UpdateDatabaseTool.Redirect().annotate(result));
    }

    @Test
    public void testTheNoApplicationRefusalNoLongerSendsTheCallerAwayFromTheExtension() throws Exception
    {
        IProject project = mock(IProject.class);
        IApplicationManager manager = mock(IApplicationManager.class);
        when(manager.getApplications(project)).thenReturn(Collections.emptyList());

        ApplicationFallback fallback = UpdateDatabaseTool.resolveSoleApplicationId(project, manager,
            "Trade", "Config"); //$NON-NLS-1$ //$NON-NLS-2$

        assertNotNull(fallback.errorJson);
        assertFalse("the extension no longer has to be retargeted by hand", //$NON-NLS-1$
            fallback.errorJson.contains("THAT project")); //$NON-NLS-1$
        assertTrue(fallback.errorJson.contains("has no applications of its own")); //$NON-NLS-1$
    }

    // ==================== #622: a wedged listing refuses, it does not guess ====================

    @Test
    public void testAWedgedApplicationListingRefusesInsteadOfHanging() throws Exception
    {
        // The narrowed fallback decides WHICH DATABASE gets written from this list. A read that
        // never concluded must therefore refuse - never fall into the "no applications" branch,
        // which reads as a measured fact about the project.
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn(PROJECT);
        IApplicationManager mgr = mock(IApplicationManager.class);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        when(mgr.getApplications(project)).thenAnswer(invocation -> {
            try
            {
                release.await(30, TimeUnit.SECONDS);
                return Collections.emptyList();
            }
            finally
            {
                finished.countDown();
            }
        });

        try
        {
            long startMs = System.currentTimeMillis();
            ApplicationFallback result = UpdateDatabaseTool.resolveSoleApplicationId(project, mgr,
                PROJECT, CONFIG, 250L);

            assertTrue("the caller must answer on its own deadline, not on the wedge", //$NON-NLS-1$
                System.currentTimeMillis() - startMs < 20_000L);
            assertNull("a wedged listing must not resolve a target", result.applicationId); //$NON-NLS-1$
            assertNotNull("a wedged listing must be refused", result.errorJson); //$NON-NLS-1$
            assertTrue("the refusal must carry the deadline diagnosis", //$NON-NLS-1$
                result.errorJson.contains("the EDT application list for project '" + PROJECT + "'")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue("the refusal must say nothing was updated", //$NON-NLS-1$
                result.errorJson.contains("Nothing was updated")); //$NON-NLS-1$
            assertFalse("an unread list must never be reported as a project with no applications", //$NON-NLS-1$
                result.errorJson.contains("has no applications of its own")); //$NON-NLS-1$
        }
        finally
        {
            release.countDown();
            assertTrue(finished.await(5, TimeUnit.SECONDS));
        }
    }

    @Test
    public void testAWedgedDefaultApplicationReadRefusesInsteadOfSkippingTheCrossCheck()
        throws Exception
    {
        // The fail-closed cross-check ("one application, but the default resolver names another")
        // is the last guard before this irreversible tool writes a database. Its read used to go
        // through LaunchApplications.resolveDefaultApplicationId, which returns the id it was
        // GIVEN ("") when the bounded read does not conclude - and the guard's own
        // `!resolved.isEmpty()` test then waved that through, so a cross-check that never ran
        // passed silently and the write proceeded. It must refuse, exactly like its sibling list
        // read in the same method.
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn(PROJECT);
        IApplication only = app("app-only", "The only infobase"); //$NON-NLS-1$ //$NON-NLS-2$
        IApplicationManager mgr = mock(IApplicationManager.class);
        when(mgr.getApplications(project)).thenReturn(Collections.singletonList(only));
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        when(mgr.getDefaultApplication(project)).thenAnswer(invocation -> {
            try
            {
                release.await(30, TimeUnit.SECONDS);
                return Optional.of(only);
            }
            finally
            {
                finished.countDown();
            }
        });

        try
        {
            long startMs = System.currentTimeMillis();
            ApplicationFallback result = UpdateDatabaseTool.resolveSoleApplicationId(project, mgr,
                PROJECT, CONFIG, 250L);

            assertTrue("the caller must answer on its own deadline, not on the wedge", //$NON-NLS-1$
                System.currentTimeMillis() - startMs < 20_000L);
            // The defect, stated as the assertion that fails without the fix: the tool came back
            // with a target and went on to write a database.
            assertNull("a cross-check that never ran must not resolve a target", //$NON-NLS-1$
                result.applicationId);
            assertNotNull("a cross-check that never ran must be refused", result.errorJson); //$NON-NLS-1$
            assertTrue("the refusal must say the cross-check could not be done", //$NON-NLS-1$
                result.errorJson.contains("could not be cross-checked against the project's " //$NON-NLS-1$
                    + "default application")); //$NON-NLS-1$
            assertTrue("the refusal must carry the deadline diagnosis", //$NON-NLS-1$
                result.errorJson.contains("the EDT default-application lookup for project '" //$NON-NLS-1$
                    + PROJECT + "'")); //$NON-NLS-1$
            assertTrue("the refusal must say nothing was updated", //$NON-NLS-1$
                result.errorJson.contains("Nothing was updated")); //$NON-NLS-1$
            // It must not be worded as the DISAGREEMENT refusal either: nothing disagreed.
            assertFalse("an unread default must not be reported as a disagreement", //$NON-NLS-1$
                result.errorJson.contains("but a different default application")); //$NON-NLS-1$
        }
        finally
        {
            release.countDown();
            assertTrue(finished.await(5, TimeUnit.SECONDS));
        }
    }

    @Test
    public void testADefaultApplicationReadThatRaisesRefusesToo() throws ApplicationException
    {
        // Consistency with the sibling list read, which refuses on an ApplicationException as well:
        // a cross-check that blew up established nothing, and "not measured" must not be read as
        // "no disagreement" by the tool that writes the database.
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn(PROJECT);
        IApplication only = app("app-only", "The only infobase"); //$NON-NLS-1$ //$NON-NLS-2$
        IApplicationManager mgr = mock(IApplicationManager.class);
        when(mgr.getApplications(project)).thenReturn(Collections.singletonList(only));
        when(mgr.getDefaultApplication(project))
            .thenThrow(new ApplicationException("delegates are not up")); //$NON-NLS-1$

        ApplicationFallback result =
            UpdateDatabaseTool.resolveSoleApplicationId(project, mgr, PROJECT, CONFIG);

        assertNull("a cross-check that raised must not resolve a target", result.applicationId); //$NON-NLS-1$
        assertNotNull("a cross-check that raised must be refused", result.errorJson); //$NON-NLS-1$
        assertTrue("the refusal must carry the platform reason", //$NON-NLS-1$
            result.errorJson.contains("delegates are not up")); //$NON-NLS-1$
        assertTrue("the refusal must say nothing was updated", //$NON-NLS-1$
            result.errorJson.contains("Nothing was updated")); //$NON-NLS-1$
    }
    /** Codex P1 on #965: a queued update re-asks project readiness on the worker, after the lock. */
    @Test
    public void theWorkerReChecksProjectReadinessAfterTheLock() throws Exception
    {
        java.io.File dir = new java.io.File(System.getProperty("user.dir")); //$NON-NLS-1$
        java.io.File source = null;
        for (int i = 0; i < 12 && dir != null && source == null; i++)
        {
            java.io.File candidate = new java.io.File(dir, "mcp/bundles/com.ditrix.edt.mcp.server/src/com/ditrix/edt/" //$NON-NLS-1$
                + "mcp/server/tools/launch/UpdateDatabaseTool.java"); //$NON-NLS-1$
            source = candidate.isFile() ? candidate : null;
            dir = dir.getParentFile();
        }
        assertTrue("UpdateDatabaseTool.java not found", source != null); //$NON-NLS-1$
        String text = java.nio.file.Files.readString(source.toPath(), java.nio.charset.StandardCharsets.UTF_8);
        int lock = text.indexOf("updateLock.tryAcquire("); //$NON-NLS-1$
        int recheck = text.indexOf("redirect.recheck(readiness)", lock); //$NON-NLS-1$
        int sideEffect = text.indexOf("LaunchSessionLookup.ensureNoExistingClientSession(", lock); //$NON-NLS-1$
        assertTrue("lock acquisition present", lock > 0); //$NON-NLS-1$
        assertTrue("readiness re-checked after the lock", recheck > lock); //$NON-NLS-1$
        assertTrue("and before the first side effect", sideEffect > recheck); //$NON-NLS-1$
    }

    /** Codex round 6 on #1074 (P1): an extension that gains an application of its own while waiting is refused. */
    @Test
    public void testAnInheritedCallIsRefusedWhenTheExtensionGainsItsOwnApplicationUnderTheLock() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        List<IApplication> baseApplications = List.of(mock(IApplication.class));
        when(manager.getApplications(trade)).thenReturn(baseApplications);
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade);
        UpdateDatabaseTool.Redirect redirect = new UpdateDatabaseTool.Redirect();
        UpdateDatabaseTool.Route route = UpdateDatabaseTool.route("Trade.Helper", extension, dependents, //$NON-NLS-1$
            name -> READY, p -> ownerOf(manager, p, dependents), redirect);
        assertEquals("Trade", route.projectName); //$NON-NLS-1$
        assertNull("nothing changed yet", redirect.recheck(name -> READY)); //$NON-NLS-1$

        List<IApplication> ownApplications = List.of(mock(IApplication.class));
        when(manager.getApplications(extension)).thenReturn(ownApplications);

        String underLock = redirect.recheck(name -> READY);
        assertNotNull(underLock);
        assertTrue(underLock, underLock.contains("application owner") && underLock.contains("changed")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Codex round 6 on #1074 (P1): the owner that cannot be resolved again under the lock fails closed. */
    @Test
    public void testAnOwnerThatCannotBeResolvedAgainUnderTheLockIsRefused() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        List<IApplication> baseApplications = List.of(mock(IApplication.class));
        when(manager.getApplications(trade)).thenReturn(baseApplications);
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade);
        UpdateDatabaseTool.Redirect redirect = new UpdateDatabaseTool.Redirect();
        boolean[] fail = {false};
        UpdateDatabaseTool.route("Trade.Helper", extension, dependents, name -> READY, //$NON-NLS-1$
            p -> {
                if (fail[0])
                {
                    throw new IllegalStateException("model unavailable"); //$NON-NLS-1$
                }
                return ownerOf(manager, p, dependents);
            }, redirect);
        fail[0] = true;

        String underLock = redirect.recheck(name -> READY);

        assertNotNull(underLock);
        assertTrue(underLock, underLock.contains("could not be resolved again")); //$NON-NLS-1$
    }

    /** #1056 audit: the readiness is checked AFTER the owner re-read, the only wait inside the re-check. */
    @Test
    public void testABaseThatStartsBuildingDuringTheOwnerReReadIsRefused() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        List<IApplication> baseApplications = List.of(mock(IApplication.class));
        when(manager.getApplications(extension)).thenReturn(List.of());
        when(manager.getApplications(trade)).thenReturn(baseApplications);
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade);
        UpdateDatabaseTool.Redirect redirect = new UpdateDatabaseTool.Redirect();
        int[] reads = {0};
        boolean[] building = {false};
        UpdateDatabaseTool.route("Trade.Helper", extension, dependents, name -> READY, p -> { //$NON-NLS-1$
            reads[0]++;
            building[0] = reads[0] > 1; // the base enters BUILDING while the owner is read again
            return ownerOf(manager, p, dependents);
        }, redirect);

        String underLock = redirect.recheck(
            name -> building[0] && "Trade".equals(name) ? "Project is building: model. Please wait and retry." : READY); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(2, reads[0]);
        assertNotNull(underLock);
        assertTrue(underLock, underLock.startsWith("Base project 'Trade' of 'Trade.Helper': ")); //$NON-NLS-1$
    }

    /** #1056 audit: the inherited application itself is confirmed again, not only its owner. */
    @Test
    public void testAnApplicationRemovedFromTheBaseWhileWaitingIsRefused() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        IApplication application = mock(IApplication.class);
        when(application.getId()).thenReturn("Infobase.Trade"); //$NON-NLS-1$
        IApplication other = mock(IApplication.class);
        when(other.getId()).thenReturn("Infobase.Other"); //$NON-NLS-1$
        List<IApplication> before = List.of(application);
        List<IApplication> after = List.of(other);
        when(manager.getApplications(extension)).thenReturn(List.of());
        when(manager.getApplications(trade)).thenReturn(before);
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade);
        UpdateDatabaseTool.Redirect redirect = new UpdateDatabaseTool.Redirect();
        UpdateDatabaseTool.route("Trade.Helper", extension, dependents, //$NON-NLS-1$
            name -> READY, p -> ownerOf(manager, p, dependents), redirect);
        redirect.application("Infobase.Trade", null); //$NON-NLS-1$
        assertNull("nothing changed yet", redirect.recheck(name -> READY)); //$NON-NLS-1$

        when(manager.getApplications(trade)).thenReturn(after);
        String underLock = redirect.recheck(name -> READY);

        assertNotNull(underLock);
        assertTrue(underLock, underLock.startsWith(
            "Application 'Infobase.Trade' is no longer among the applications of project 'Trade'")); //$NON-NLS-1$
    }

    /** #1056 audit: a configuration project closed while the update waited is refused, not updated. */
    @Test
    public void testAConfigurationProjectClosedWhileWaitingIsRefused()
    {
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        UpdateDatabaseTool.Redirect redirect = new UpdateDatabaseTool.Redirect();
        UpdateDatabaseTool.route("Trade", trade, new FakeDependentProjects(), name -> READY, //$NON-NLS-1$
            p -> { throw new AssertionError("a configuration project reads nothing"); }, redirect); //$NON-NLS-1$

        when(trade.isOpen()).thenReturn(false);
        String underLock = redirect.recheck(name -> READY);

        assertNotNull(underLock);
        assertTrue(underLock, underLock.contains("is no longer open")); //$NON-NLS-1$
    }

    /** #1056 audit: an extension whose kind changes while waiting (now external objects) is refused. */
    @Test
    public void testAProjectWhoseKindChangesWhileWaitingIsRefused() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        List<IApplication> baseApplications = List.of(mock(IApplication.class));
        when(manager.getApplications(extension)).thenReturn(List.of());
        when(manager.getApplications(trade)).thenReturn(baseApplications);
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade);
        UpdateDatabaseTool.Redirect redirect = new UpdateDatabaseTool.Redirect();
        UpdateDatabaseTool.route("Trade.Helper", extension, dependents, //$NON-NLS-1$
            name -> READY, p -> ownerOf(manager, p, dependents), redirect);

        dependents.externalObjects(extension, trade);
        String underLock = redirect.recheck(name -> READY);

        assertNotNull(underLock);
        assertTrue(underLock, underLock.startsWith("The kind of project 'Trade.Helper'")); //$NON-NLS-1$
    }

    private static String updateToolSource() throws Exception
    {
        java.io.File dir = new java.io.File(System.getProperty("user.dir")); //$NON-NLS-1$
        java.io.File source = null;
        for (int i = 0; i < 12 && dir != null && source == null; i++)
        {
            java.io.File candidate = new java.io.File(dir, "mcp/bundles/com.ditrix.edt.mcp.server/src/com/ditrix/edt/" //$NON-NLS-1$
                + "mcp/server/tools/launch/UpdateDatabaseTool.java"); //$NON-NLS-1$
            source = candidate.isFile() ? candidate : null;
            dir = dir.getParentFile();
        }
        assertTrue("UpdateDatabaseTool.java not found", source != null); //$NON-NLS-1$
        return java.nio.file.Files.readString(source.toPath(), java.nio.charset.StandardCharsets.UTF_8);
    }

    /**
     * #1056 audit, Codex round 8 (4747447637): the client termination, the session read, the server-name lookup,
     * the pre-flight and a recovery stop all wait - every update attempt runs the FULL shared re-check.
     */
    @Test
    public void testEveryUpdateAttemptRunsTheSharedTargetRecheck() throws Exception
    {
        String text = updateToolSource();
        int lock = text.indexOf("updateLock.tryAcquire("); //$NON-NLS-1$
        int lookup = text.indexOf("LaunchAttribution.attributionServerName(", lock); //$NON-NLS-1$
        int check = text.indexOf("new AttemptCheck(() -> redirect.recheck(readiness),", lock); //$NON-NLS-1$
        int update = text.indexOf("StandaloneServerStateRecovery.updateWithRecovery(", lock); //$NON-NLS-1$
        assertTrue("the attempt check is built behind the server-name lookup", lookup > lock && check > lookup); //$NON-NLS-1$
        assertTrue("and is the guard of every update attempt", //$NON-NLS-1$
            check < update && text.indexOf("attemptCheck);", update) > update); //$NON-NLS-1$
        assertEquals("no per-tool readiness re-check is left beside it", -1, //$NON-NLS-1$
            text.indexOf("strictWriteErrorOrNull(projectName)")); //$NON-NLS-1$
    }

    /**
     * #1074 review (1): the owner is never read while the auto-confirmer is armed. Only the attempt check arms it,
     * and it suspends it around its own owner read ({@link #testTheAttemptCheckReadsTheOwnerOnlyWhileTheConfirmerIsDisarmed}).
     */
    @Test
    public void testOnlyTheAttemptCheckArmsTheAutoConfirmer() throws Exception
    {
        String text = updateToolSource();
        int check = text.indexOf("new AttemptCheck(() -> redirect.recheck(readiness),"); //$NON-NLS-1$
        int update = text.indexOf("StandaloneServerStateRecovery.updateWithRecovery(", check); //$NON-NLS-1$
        int arm = text.indexOf("LaunchUpdateDialogAutoConfirmer.arm("); //$NON-NLS-1$
        assertTrue("the confirmer is armed through the attempt check", check > 0 && arm > check && arm < update); //$NON-NLS-1$
        assertEquals("and nowhere else", -1, text.indexOf("LaunchUpdateDialogAutoConfirmer.arm(", arm + 1)); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the end of the update releases what the check armed", //$NON-NLS-1$
            text.indexOf("attemptCheck.suspend();", update) > update); //$NON-NLS-1$
    }

    /** #1074 review (2): under the lock the re-check (an owner read) runs first, then the branch binding. */
    @Test
    public void testTheBranchBindingIsCheckedAfterTheRecheckUnderTheLock() throws Exception
    {
        String text = updateToolSource();
        int lock = text.indexOf("updateLock.tryAcquire("); //$NON-NLS-1$
        int recheck = text.indexOf("redirect.recheck(readiness)", lock); //$NON-NLS-1$
        int binding = text.indexOf("BranchInfobaseBinding.refusalOrNull(", lock); //$NON-NLS-1$
        int terminate = text.indexOf("LaunchSessionLookup.ensureNoExistingClientSession(", lock); //$NON-NLS-1$
        assertTrue(lock > 0 && recheck > lock);
        assertTrue("the binding is read after the owner re-read", recheck < binding); //$NON-NLS-1$
        assertTrue("and before the first side effect", binding < terminate); //$NON-NLS-1$
    }

    /** #1074 review (1): the read-free re-check of the redirect confirms the rest without a second owner read. */
    @Test
    public void testTheReadFreeRecheckOfARedirectDoesNotReadTheOwner() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        List<IApplication> baseApplications = List.of(mock(IApplication.class));
        when(manager.getApplications(extension)).thenReturn(List.of());
        when(manager.getApplications(trade)).thenReturn(baseApplications);
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade);
        UpdateDatabaseTool.Redirect redirect = new UpdateDatabaseTool.Redirect();
        int[] reads = {0};
        UpdateDatabaseTool.route("Trade.Helper", extension, dependents, name -> READY, p -> { //$NON-NLS-1$
            reads[0]++;
            return ownerOf(manager, p, dependents);
        }, redirect);
        assertNull(redirect.recheck(name -> READY));
        assertEquals(2, reads[0]);

        assertNull(redirect.recheckWithoutRead(name -> READY));
        assertNull(redirect.recheckWithoutRead(name -> READY));
        assertEquals("the guard reads nothing", 2, reads[0]); //$NON-NLS-1$

        dependents.dependent(extension, null); // still refused: the base no longer resolves
        String refusal = redirect.recheckWithoutRead(name -> READY);
        assertNotNull(refusal);
        assertTrue(refusal, refusal.contains("could not be resolved")); //$NON-NLS-1$
        assertEquals(2, reads[0]);
    }

    /** Codex round 6 on #1074 (P1): a failed workspace lookup is a refusal, not the "missing project" sentinel. */
    @Test
    public void testAFailedProjectLookupIsARefusalNotAbsence()
    {
        String json = UpdateDatabaseTool.lookupFailureRefusal("Trade.Helper", //$NON-NLS-1$
            new IllegalStateException("workspace is closed")); //$NON-NLS-1$

        String error = JsonParser.parseString(json).getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$
        assertTrue(error, error.startsWith("Cannot look up project 'Trade.Helper'")); //$NON-NLS-1$
        assertTrue(error, error.contains("NOT updated")); //$NON-NLS-1$
    }

    // ==================== #1056 round 8: pin before the first listing, read the owner after every wait ====================

    /** Codex round 8 on #1074 (4747447630): relinked while its own applications are listed - refused at routing. */
    @Test
    public void testAnExtensionRelinkedDuringItsOwnListingIsRefusedAtRouting() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject other = namedProject("Other"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        List<IApplication> otherApplications = List.of(mock(IApplication.class));
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade);
        when(manager.getApplications(extension)).thenAnswer(invocation -> {
            dependents.dependent(extension, other); // EDT relinks the extension during its own listing
            return List.of();
        });
        when(manager.getApplications(other)).thenReturn(otherApplications);
        UpdateDatabaseTool.Redirect redirect = new UpdateDatabaseTool.Redirect();

        UpdateDatabaseTool.Route route = UpdateDatabaseTool.route("Trade.Helper", extension, dependents, //$NON-NLS-1$
            name -> READY, p -> ownerOf(manager, p, dependents), redirect);

        assertNotNull("'Trade' was pinned before the listing, the applications came from 'Other'", route.errorJson); //$NON-NLS-1$
        String error = JsonParser.parseString(route.errorJson).getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$
        assertTrue(error, error.contains("was 'Trade' when the call was routed")); //$NON-NLS-1$
        assertTrue(error, error.contains("read from 'Other'")); //$NON-NLS-1$
        assertTrue(error, error.endsWith("The database was NOT updated.")); //$NON-NLS-1$
        assertNull("nothing was redirected to the other base", redirect.requestedProject()); //$NON-NLS-1$
        assertNotNull("and every later re-check refuses it too", redirect.recheck(name -> READY)); //$NON-NLS-1$
    }

    /** Codex round 8 on #1074 (4747447630): a base that started building during the owner listing stops the routing. */
    @Test
    public void testABaseThatStartsBuildingDuringTheOwnerListingIsRefusedAtRouting() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        List<IApplication> baseApplications = List.of(mock(IApplication.class));
        when(manager.getApplications(trade)).thenReturn(baseApplications);
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade);
        boolean[] listed = {false};

        UpdateDatabaseTool.Route route = UpdateDatabaseTool.route("Trade.Helper", extension, dependents, //$NON-NLS-1$
            name -> listed[0] && "Trade".equals(name) ? "Project is building: model. Please wait and retry." : READY, //$NON-NLS-1$ //$NON-NLS-2$
            p -> {
                ApplicationSupport.ApplicationOwner owner = ownerOf(manager, p, dependents);
                listed[0] = true;
                return owner;
            }, new UpdateDatabaseTool.Redirect());

        assertNotNull(route.errorJson);
        String error = JsonParser.parseString(route.errorJson).getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$
        assertTrue(error, error.startsWith("Base project 'Trade' of 'Trade.Helper': ")); //$NON-NLS-1$
    }

    /** Codex round 8 on #1074 (4747447637): every attempt check reads the owner again, with the confirmer disarmed. */
    @Test
    public void testTheAttemptCheckReadsTheOwnerOnlyWhileTheConfirmerIsDisarmed()
    {
        List<String> events = new ArrayList<>();
        boolean[] armed = {false};
        UpdateDatabaseTool.AttemptCheck check = new UpdateDatabaseTool.AttemptCheck(() -> {
            assertFalse("the owner is never read while the confirmer is armed", armed[0]); //$NON-NLS-1$
            events.add("read"); //$NON-NLS-1$
            return null;
        }, () -> {
            events.add("binding"); //$NON-NLS-1$
            return null;
        }, () -> {
            events.add("read-free"); //$NON-NLS-1$
            return null;
        }, () -> {
            events.add("arm"); //$NON-NLS-1$
            armed[0] = true;
            return true;
        }, () -> {
            events.add("disarm"); //$NON-NLS-1$
            armed[0] = false;
        });

        assertNull("before the pre-flight", check.preflightRefusalOrNull()); //$NON-NLS-1$
        assertFalse("nothing is armed across the pre-flight", armed[0]); //$NON-NLS-1$
        assertNull("before the attempt, behind the pre-flight", check.refusalOrNull()); //$NON-NLS-1$
        check.updateEntered();
        check.attemptFinished();
        assertFalse("nothing is armed across a recovery stop", armed[0]); //$NON-NLS-1$
        assertNull("before the retry, behind a recovery stop", check.refusalOrNull()); //$NON-NLS-1$
        check.updateEntered();
        check.attemptFinished();
        check.suspend();

        assertEquals(Arrays.asList("read", "binding", //$NON-NLS-1$ //$NON-NLS-2$
            "read", "binding", "arm", "read-free", "disarm", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "read", "binding", "arm", "read-free", "disarm"), events); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertTrue(check.entered());
        assertFalse(armed[0]);
    }

    /** Codex round 8 on #1074 (4747447637): an application gained during the pre-flight refuses the next attempt. */
    @Test
    public void testAnOwnApplicationGainedDuringThePreflightRefusesTheAttempt() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        IProject extension = namedProject("Trade.Helper"); //$NON-NLS-1$
        List<IApplication> baseApplications = List.of(mock(IApplication.class));
        when(manager.getApplications(trade)).thenReturn(baseApplications);
        FakeDependentProjects dependents = new FakeDependentProjects().dependent(extension, trade);
        UpdateDatabaseTool.Redirect redirect = new UpdateDatabaseTool.Redirect();
        UpdateDatabaseTool.route("Trade.Helper", extension, dependents, name -> READY, //$NON-NLS-1$
            p -> ownerOf(manager, p, dependents), redirect);
        int[] arms = {0};
        int[] disarms = {0};
        UpdateDatabaseTool.AttemptCheck check = new UpdateDatabaseTool.AttemptCheck(
            () -> redirect.recheck(name -> READY), () -> null, () -> redirect.recheckWithoutRead(name -> READY),
            () -> {
                arms[0]++;
                return true;
            }, () -> disarms[0]++);
        assertNull("before the pre-flight nothing changed", check.preflightRefusalOrNull()); //$NON-NLS-1$

        // While the pre-flight (or a recovery stop) waits, the extension gets an application of its own.
        List<IApplication> ownApplications = List.of(mock(IApplication.class));
        when(manager.getApplications(extension)).thenReturn(ownApplications);
        String refusal = check.refusalOrNull();

        assertNotNull("the owner read behind the last full re-check no longer stands for it", refusal); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("application owner") && refusal.contains("changed")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(refusal, refusal.endsWith("The infobase was not updated.")); //$NON-NLS-1$
        assertEquals("neither the pre-flight check nor a check refused by its read arms anything", 0, arms[0]); //$NON-NLS-1$
        check.suspend();
        assertEquals("so there is nothing to disarm", 0, disarms[0]); //$NON-NLS-1$
        assertFalse(check.entered());
    }

    /** A refusal of the binding or of the read-free re-check never leaves the confirmer armed behind the update. */
    @Test
    public void testARefusedAttemptCheckReleasesWhatItArmed()
    {
        int[] arms = {0};
        int[] disarms = {0};
        UpdateDatabaseTool.AttemptCheck unbound = new UpdateDatabaseTool.AttemptCheck(() -> null,
            () -> "Refusing to update: not bound.", () -> null, () -> { //$NON-NLS-1$
                arms[0]++;
                return true;
            }, () -> disarms[0]++);
        assertEquals("Refusing to update: not bound.", unbound.refusalOrNull()); //$NON-NLS-1$
        assertEquals("the binding refused before the confirmer was armed", 0, arms[0]); //$NON-NLS-1$

        UpdateDatabaseTool.AttemptCheck moved = new UpdateDatabaseTool.AttemptCheck(() -> null, () -> null,
            () -> "Project 'Trade.Helper' is no longer open, so the target cannot be confirmed.", () -> { //$NON-NLS-1$
                arms[0]++;
                return true;
            }, () -> disarms[0]++);
        String refusal = moved.refusalOrNull();
        assertTrue(refusal, refusal.endsWith("cannot be confirmed. The infobase was not updated.")); //$NON-NLS-1$
        assertEquals(1, arms[0]);
        assertEquals("a refusal behind the arming disarms before it returns: no attempt follows it", 1, disarms[0]); //$NON-NLS-1$
        moved.suspend();
        assertEquals("and the end of the update has nothing left to release", 1, disarms[0]); //$NON-NLS-1$

        UpdateDatabaseTool.AttemptCheck headless = new UpdateDatabaseTool.AttemptCheck(() -> null, () -> null,
            () -> null, () -> false, () -> disarms[0]++);
        assertNull(headless.refusalOrNull());
        headless.attemptFinished();
        headless.suspend();
        assertEquals("an arm that installed nothing owes no disarm", 1, disarms[0]); //$NON-NLS-1$
    }

    /** Codex round 8 on #1074 (4747447647): the bounded branch probe is not the last wait before an effect. */
    @Test
    public void testTheReadFreeRecheckFollowsTheBranchProbeAndTheClientTermination() throws Exception
    {
        String text = updateToolSource();
        int lock = text.indexOf("updateLock.tryAcquire("); //$NON-NLS-1$
        int binding = text.indexOf("BranchInfobaseBinding.refusalOrNull(", lock); //$NON-NLS-1$
        int afterProbe = text.indexOf("redirect.recheckWithoutRead(readiness)", binding); //$NON-NLS-1$
        int terminate = text.indexOf("LaunchSessionLookup.ensureNoExistingClientSession(", lock); //$NON-NLS-1$
        int afterTermination = text.indexOf("redirect.recheck(readiness)", terminate); //$NON-NLS-1$
        int sessions = text.indexOf("InfobaseSessionSupport.listSessions(application)", lock); //$NON-NLS-1$
        assertTrue("the target is confirmed again behind the probe, before the client termination", //$NON-NLS-1$
            binding > lock && afterProbe > binding && afterProbe < terminate);
        assertTrue("and in full behind the client termination, before the sessions of the target are read", //$NON-NLS-1$
            afterTermination > terminate && afterTermination < sessions);
    }

    /** Codex round 8 on #1074 (4747447654): an application derived from the project is derived again after a wait. */
    @Test
    public void testAnApplicationDerivedFromTheProjectIsDerivedAgainAfterAWait()
    {
        IProject trade = namedProject("Trade"); //$NON-NLS-1$
        UpdateDatabaseTool.Redirect redirect = new UpdateDatabaseTool.Redirect();
        UpdateDatabaseTool.route("Trade", trade, new FakeDependentProjects(), name -> READY, //$NON-NLS-1$
            p -> { throw new AssertionError("a configuration project reads nothing"); }, redirect); //$NON-NLS-1$
        String[] onlyApplication = {"Infobase.Trade"}; //$NON-NLS-1$
        redirect.application("Infobase.Trade", () -> onlyApplication[0]); //$NON-NLS-1$
        assertNull(redirect.recheck(name -> READY));

        // A second application appears while the job waits: "exactly one application" selects nothing now.
        onlyApplication[0] = null;
        String refusal = redirect.recheck(name -> READY);

        assertNotNull(refusal);
        assertTrue(refusal, refusal.contains("was 'Infobase.Trade'")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("now gives no application")); //$NON-NLS-1$
    }

    /** An attempt check that records what it does and whether the confirmer is armed while it does it. */
    private static UpdateDatabaseTool.AttemptCheck recordingCheck(List<String> events, boolean[] armed)
    {
        return new UpdateDatabaseTool.AttemptCheck(() -> {
            events.add("read" + (armed[0] ? "!armed" : "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            return null;
        }, () -> {
            events.add("binding" + (armed[0] ? "!armed" : "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            return null;
        }, () -> {
            events.add("read-free"); //$NON-NLS-1$
            return null;
        }, () -> {
            events.add("arm"); //$NON-NLS-1$
            armed[0] = true;
            return true;
        }, () -> {
            events.add("disarm"); //$NON-NLS-1$
            armed[0] = false;
        });
    }

    /**
     * Codex on #1074 (4748349936): the confirmer is armed for the platform update only. The check before the
     * server pre-flight arms nothing - the pre-flight can wait for a server for tens of seconds, and a dialog
     * raised meanwhile is not this update's - and the update's end disarms before control returns.
     */
    @Test
    public void testTheConfirmerIsArmedOnlyAroundThePlatformUpdate() throws Exception
    {
        List<String> events = new ArrayList<>();
        boolean[] armed = {false};
        IApplicationManager manager = mock(IApplicationManager.class);
        IApplication application = mock(IApplication.class);
        when(manager.update(application, null, null, null)).thenAnswer(invocation -> {
            events.add(armed[0] ? "update" : "update!disarmed"); //$NON-NLS-1$ //$NON-NLS-2$
            return ApplicationUpdateState.UPDATED;
        });

        ApplicationUpdateState state = com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery
            .updateWithRecovery(manager, mock(IProject.class), application, "Infobase.Trade", //$NON-NLS-1$
                new com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.UpdateRequest(null, null, null),
                recordingCheck(events, armed));

        assertEquals(ApplicationUpdateState.UPDATED, state);
        assertEquals(Arrays.asList("read", "binding", // the pre-flight check: nothing armed behind it //$NON-NLS-1$ //$NON-NLS-2$
            "read", "binding", "arm", "read-free", "update", "disarm"), events); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        assertFalse("nothing is armed once the update returned, before the caller's own cleanup", armed[0]); //$NON-NLS-1$
    }

    /** Codex on #1074 (4748349936): an update that throws leaves nothing armed for what follows it. */
    @Test
    public void testAPlatformUpdateThatThrowsLeavesNothingArmed() throws Exception
    {
        List<String> events = new ArrayList<>();
        boolean[] armed = {false};
        IApplicationManager manager = mock(IApplicationManager.class);
        IApplication application = mock(IApplication.class);
        when(manager.update(application, null, null, null)).thenAnswer(invocation -> {
            events.add("update"); //$NON-NLS-1$
            throw new IllegalStateException("the platform failed"); //$NON-NLS-1$
        });

        try
        {
            com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.updateWithRecovery(manager,
                mock(IProject.class), application, "Infobase.Trade", //$NON-NLS-1$
                new com.ditrix.edt.mcp.server.utils.StandaloneServerStateRecovery.UpdateRequest(null, null, null),
                recordingCheck(events, armed));
            fail("the failure of the update must reach the caller"); //$NON-NLS-1$
        }
        catch (IllegalStateException expected)
        {
            assertEquals("the platform failed", expected.getMessage()); //$NON-NLS-1$
        }
        assertEquals("disarm", events.get(events.size() - 1)); //$NON-NLS-1$
        assertEquals("update", events.get(events.size() - 2)); //$NON-NLS-1$
        assertFalse("the failed attempt disarmed before the failure left it", armed[0]); //$NON-NLS-1$
    }

    /** Codex on #1074 (4748349946): a confirmation that throws behind the arming disarms before it propagates. */
    @Test
    public void testACheckThatThrowsBehindTheArmingDisarmsBeforeItPropagates()
    {
        int[] arms = {0};
        int[] disarms = {0};
        UpdateDatabaseTool.AttemptCheck check = new UpdateDatabaseTool.AttemptCheck(() -> null, () -> null, () -> {
            throw new IllegalStateException("the workspace is closing"); //$NON-NLS-1$
        }, () -> {
            arms[0]++;
            return true;
        }, () -> disarms[0]++);

        try
        {
            check.refusalOrNull();
            fail("the failure must propagate: the recovery turns it into a refusal"); //$NON-NLS-1$
        }
        catch (IllegalStateException expected)
        {
            assertEquals("the workspace is closing", expected.getMessage()); //$NON-NLS-1$
        }
        assertEquals(1, arms[0]);
        assertEquals("disarmed at once, not at the end of the update", 1, disarms[0]); //$NON-NLS-1$
        check.suspend();
        assertEquals("and never a second time", 1, disarms[0]); //$NON-NLS-1$
    }

    /**
     * Codex on #1074 (4748349946): an arm that throws is atomic - it released what it had counted
     * ({@code LaunchUpdateDialogAutoConfirmerTest}) - so the check owes no disarm for it. A disarm here would
     * take the arm of a concurrent caller.
     */
    @Test
    public void testAnArmThatThrowsOwesNoDisarm()
    {
        int[] disarms = {0};
        boolean[] readFree = {false};
        UpdateDatabaseTool.AttemptCheck check = new UpdateDatabaseTool.AttemptCheck(() -> null, () -> null, () -> {
            readFree[0] = true;
            return null;
        }, () -> {
            throw new IllegalStateException("the UI thread refused the runnable"); //$NON-NLS-1$
        }, () -> disarms[0]++);

        try
        {
            check.refusalOrNull();
            fail("a failed arm must not let the attempt through"); //$NON-NLS-1$
        }
        catch (IllegalStateException expected)
        {
            assertEquals("the UI thread refused the runnable", expected.getMessage()); //$NON-NLS-1$
        }
        check.attemptFinished();
        check.suspend();
        assertEquals(0, disarms[0]);
        assertFalse("nothing is confirmed behind an arm that failed", readFree[0]); //$NON-NLS-1$
    }
}
