/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import com._1c.g5.v8.dt.core.platform.ProjectManifest;
import org.eclipse.core.resources.IFile;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.eclipse.core.resources.IProject;
import com._1c.g5.v8.dt.lifecycle.ServiceState;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.junit.Test;

import com._1c.g5.v8.dt.core.lifecycle.ProjectContext;
import com._1c.g5.v8.dt.core.lifecycle.WorkspaceProjectStartRequest;
import com._1c.g5.v8.dt.lifecycle.IServiceContextLifecycleListener;
import com._1c.g5.v8.dt.lifecycle.IServicesOrchestrator;
import com.ditrix.edt.mcp.server.ActivatorSwap;
import com.ditrix.edt.mcp.server.utils.LifecycleWaiter;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IWorkspaceOrchestrator;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.CleanCollection;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.ProjectCleanInfo;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool.RestartSupport;
import com.ditrix.edt.mcp.server.utils.LifecycleWaiter.ProjectRestartWaiter;
import com.ditrix.edt.mcp.server.utils.BuildUtils.DerivedDataState;
import com.ditrix.edt.mcp.server.utils.CleanRestartEpoch;
import com.ditrix.edt.mcp.server.utils.CleanRestartTestJob;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com._1c.g5.v8.dt.core.lifecycle.ProjectRestartJob;
import com.ditrix.edt.mcp.server.utils.RestartJobFailureSignal;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Exercises admission through the production recovery adapter and workspace-start call. */
public class CleanProjectToolRecoveryAdmissionTest
{
    private static IDtProject project(String name)
    {
        IProject resource = mock(IProject.class);
        when(resource.getName()).thenReturn(name);
        when(resource.exists()).thenReturn(true);
        when(resource.isOpen()).thenReturn(true);
        IDtProject dt = mock(IDtProject.class);
        when(dt.getName()).thenReturn(name);
        when(dt.getWorkspaceProject()).thenReturn(resource);
        return dt;
    }

    private static void await(CountDownLatch latch)
    {
        try
        {
            assertTrue("test operation must be released", latch.await(10, TimeUnit.SECONDS));
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private static Job pendingRestart()
    {
        return new Job("marker restart")
        {
            @Override protected IStatus run(IProgressMonitor monitor) { return Status.OK_STATUS; }
        };
    }

    private static final class Workspace
    {
        final IDtProject target = project("Target");
        final IDtProject sibling = project("Sibling");
        final IDtProject other = project("OtherSibling");
        final IWorkspaceOrchestrator orchestrator = mock(IWorkspaceOrchestrator.class);
        final Map<IDtProject, Boolean> started = new ConcurrentHashMap<>();
        final List<String> starts = new CopyOnWriteArrayList<>();
        Consumer<String> onStart = name -> {};

        Workspace()
        {
            started.put(target, true);
            started.put(sibling, false);
            started.put(other, false);
            doAnswer(call -> {
                Collection<WorkspaceProjectStartRequest> requests = call.getArgument(0);
                assertEquals("each admission covers one start", 1, requests.size());
                String name = requests.iterator().next().getWorkspaceProject().getName();
                starts.add(name);
                onStart.accept(name);
                started.put(name.equals("Sibling") ? sibling : other, true);
                return null;
            }).when(orchestrator).startWorkspaceProjects(anyCollection(), any());
        }
    }

    private static class Platform extends RestartSupport
    {
        final Workspace workspace;
        final RestartJobFailureSignal failure = mock(RestartJobFailureSignal.class);
        final AtomicReference<Job> pending = new AtomicReference<>();
        Consumer<IDtProject> onProbe = project -> {};
        List<IDtProject> siblings;

        Platform(Workspace workspace)
        {
            super(null, workspace.orchestrator);
            this.workspace = workspace;
            siblings = List.of(workspace.sibling);
            when(failure.hasFailed()).thenReturn(true);
            when(failure.getFailure()).thenReturn("earlier restart failed");
            when(failure.getSeverity()).thenReturn(IStatus.ERROR);
            when(failure.hasPendingRestartJobs()).thenAnswer(call -> {
                Job job = pending.get();
                return job != null && job.getState() != Job.NONE;
            });
        }

        @Override Collection<IDtProject> dependents(IDtProject project) { return siblings; }
        @Override ProjectRestartWaiter prepare(IDtProject project)
        {
            ProjectRestartWaiter waiter = mock(ProjectRestartWaiter.class);
            when(waiter.awaitUntil(anyLong(), any(), any())).thenReturn(true);
            return waiter;
        }
        @Override long restartQuietMs() { return 10; }
        CleanRestartEpoch receipt;
        @Override CleanRestartEpoch beginClean(ProjectCleanInfo info, RestartJobFailureSignal signal)
        {
            receipt = CleanRestartTestJob.receipt(info.name, true, List.of(info.name),
                siblings.stream().map(IDtProject::getName).toList());
            return receipt;
        }
        @Override RestartJobFailureSignal watchFailures(CleanProjectTool.RestartScope scope) { return failure; }
        @Override IDtProject recover(ProjectCleanInfo info, WorkspaceProjectStartRequest request,
            IProgressMonitor monitor)
        {
            IDtProject issued = super.recover(info, request, monitor);
            if (issued != null)
            {
                receipt.recoveryEvent(CleanRestartTestJob.startContext(issued, request), ServiceState.STARTED);
            }
            return issued;
        }
        @Override DerivedDataState awaitDerivedData(IProject project, long timeoutMs)
        {
            return DerivedDataState.COMPUTED;
        }
        final Map<String, Boolean> queued = new ConcurrentHashMap<>();
        volatile ProjectCleanInfo base;
        Runnable onClean = () -> {};
        @Override Collection<String> queuedNames()
        {
            return queued.keySet().stream().filter(queued::get).toList();
        }
        @Override List<ProjectCleanInfo> relatedProjects(CleanProjectTool.RestartScope scope)
        {
            List<ProjectCleanInfo> result = new java.util.ArrayList<>(super.relatedProjects(scope));
            if (base != null) { result.add(base); }
            return result;
        }
        @Override Boolean contextStarted(ProjectCleanInfo info) { return isStarted(info.dtProject); }
        boolean isStarted(IDtProject project)
        {
            boolean current = workspace.started.get(project);
            onProbe.accept(project);
            return current;
        }


        JsonObject run(long timeoutMs)
        {
            return run(timeoutMs, CleanProjectTool.CleanJobHooks.sync(timeoutMs));
        }

        JsonObject run(long timeoutMs, CleanProjectTool.CleanJobHooks hooks)
        {
            CleanCollection collection = new CleanCollection();
            collection.projectsToClean.add(new ProjectCleanInfo(workspace.target.getWorkspaceProject(),
                workspace.target, "Target"));
            collection.projectNamesList.add("Target");
            return JsonParser.parseString(CleanProjectTool.runCleanLifecycle(collection, timeoutMs, 0,
                (info, monitor) -> onClean.run(), this, targets -> null, hooks)).getAsJsonObject();
        }
    }

    /**
     * The recovery start runs in a platform job that can outlive its bounded wait: it must keep the job's admission
     * slot until it ENDS, like the clean build does, so a second clean cannot start on top of a start still in flight.
     */
    @Test
    public void recoveryStartRetainsTheSlotUntilItEnds() throws Exception
    {
        Workspace work = new Workspace();
        Platform platform = new Platform(work);
        List<String> progress = new CopyOnWriteArrayList<>();
        List<String> retainedAfter = new CopyOnWriteArrayList<>();
        CountDownLatch released = new CountDownLatch(2);
        var hooks = new CleanProjectTool.CleanJobHooks(() -> true, () -> {
            retainedAfter.add(progress.isEmpty() ? "" : progress.get(progress.size() - 1));
            return released::countDown;
        }, progress::add, System.nanoTime() + TimeUnit.SECONDS.toNanos(30));
        JsonObject result = platform.run(5_000, hooks);
        assertTrue(result.toString(), result.get("success").getAsBoolean());
        assertEquals("[\"Sibling\"]", result.getAsJsonArray("recovered").toString());
        assertTrue("the recovery start must retain the slot, after its progress line: " + retainedAfter,
            retainedAfter.stream().anyMatch(line -> line.startsWith("Recovery start")));
        await(released);
    }

    @Test
    public void cleanReportsTheDependentRecoveredAfterItsAsynchronousWorkspaceStart() throws Exception
    {
        Workspace work = new Workspace();
        var services = mock(IServicesOrchestrator.class);
        var listeners = new CopyOnWriteArrayList<IServiceContextLifecycleListener>();
        doAnswer(call -> listeners.add(call.getArgument(0))).when(services).addListener(any());
        doAnswer(call -> listeners.remove((Object)call.getArgument(0))).when(services).removeListener(any());
        var sent = new AtomicReference<WorkspaceProjectStartRequest>();
        doAnswer(call -> {
            Collection<WorkspaceProjectStartRequest> batch = call.getArgument(0);
            sent.set(batch.iterator().next());
            return null; // The workspace accepts the request and starts its context later.
        }).when(work.orchestrator).startWorkspaceProjects(anyCollection(), any());
        var adapter = new RestartSupport(null, work.orchestrator);
        Job starter = Job.create("EDT starter", monitor -> {
            ProjectContext context = CleanRestartTestJob.startContext(work.sibling, sent.get());
            work.started.put(work.sibling, true);
            listeners.forEach(listener -> listener.contextStateChanged(context, ServiceState.STARTED));
        });
        Platform platform = new Platform(work)
        {
            @Override ProjectRestartWaiter prepare(IDtProject project)
            {
                return LifecycleWaiter.prepareForRestart(project);
            }

            @Override IDtProject recover(ProjectCleanInfo info, WorkspaceProjectStartRequest request,
                IProgressMonitor monitor)
            {
                return adapter.recover(info, request, monitor);
            }

            @Override boolean awaitStarted(CleanRestartEpoch.Recovery attempt, long timeoutMs)
            {
                starter.schedule();
                return super.awaitStarted(attempt, timeoutMs);
            }
        };
        // The fixture already supplies a failed native receipt, including the sibling's own STOPPED.
        doAnswer(call -> platform.receipt.recoveryEvent(call.getArgument(0), call.getArgument(1)))
            .when(platform.failure).lifecycleEvent(any(ProjectContext.class), any());
        try (var swap = ActivatorSwap.install(a -> when(a.getServicesOrchestrator()).thenReturn(services)))
        {
            JsonObject result = platform.run(5000);
            starter.join();
            assertTrue(result.toString(), result.get("success").getAsBoolean());
            assertEquals("[\"Sibling\"]", result.getAsJsonArray("recovered").toString());
            verify(work.orchestrator).startWorkspaceProjects(anyCollection(), any());
        }
        finally
        {
            starter.cancel();
            starter.join();
        }
    }

    /**
     * b1106q: the first sibling's CLEAN_IMPORT failed in INITIALIZATION and EDT reported STOPPED on the context
     * our request created. That STOPPED is our own start's event; read as foreign evidence it refused the
     * admission of every later sibling, which then stayed stopped.
     */
    @Test
    public void aFailedRecoveryStartIsOursAndDoesNotBlockTheNextSibling() throws Exception
    {
        Workspace work = new Workspace();
        var real = new RestartJobFailureSignal(Job.getJobManager(), job -> job instanceof ProjectRestartJob);
        Platform platform = new Platform(work)
        {
            final RestartSupport adapter = new RestartSupport(null, work.orchestrator);

            @Override CleanRestartEpoch beginClean(ProjectCleanInfo info, RestartJobFailureSignal signal)
            {
                receipt = CleanRestartTestJob.receipt(real, info.name, true, List.of(info.name),
                    siblings.stream().map(IDtProject::getName).toList());
                return receipt;
            }

            @Override IDtProject recover(ProjectCleanInfo info, WorkspaceProjectStartRequest request,
                IProgressMonitor monitor)
            {
                return adapter.recover(info, request, monitor);
            }
        };
        platform.siblings = List.of(work.sibling, work.other);
        doAnswer(call -> {
            real.lifecycleEvent((ProjectContext)call.getArgument(0), (ServiceState)call.getArgument(1));
            return null;
        }).when(platform.failure).lifecycleEvent(any(ProjectContext.class), any());
        when(platform.failure.hasForeignCompletion()).thenAnswer(call -> real.hasForeignCompletion());
        doAnswer(call -> {
            Collection<WorkspaceProjectStartRequest> batch = call.getArgument(0);
            WorkspaceProjectStartRequest request = batch.iterator().next();
            String name = request.getWorkspaceProject().getName();
            work.starts.add(name);
            IDtProject project = name.equals("Sibling") ? work.sibling : work.other;
            if (project == work.sibling)
            {
                platform.failure.lifecycleEvent(CleanRestartTestJob.startContext(project, request),
                    ServiceState.STOPPED);
                throw new IllegalStateException("Failed to perform phase INITIALIZATION");
            }
            work.started.put(project, true);
            platform.failure.lifecycleEvent(CleanRestartTestJob.startContext(project, request),
                ServiceState.STARTED);
            return null;
        }).when(work.orchestrator).startWorkspaceProjects(anyCollection(), any());
        try
        {
            JsonObject result = platform.run(5_000);
            assertEquals(List.of("Sibling", "OtherSibling"), work.starts);
            assertFalse(result.toString(), result.get("success").getAsBoolean());
            assertEquals("[\"OtherSibling\"]", result.getAsJsonArray("recovered").toString());
            assertEquals("[\"Sibling\"]", result.getAsJsonArray("notRestarted").toString());
            assertFalse(real.hasForeignCompletion());
        }
        finally
        {
            real.close();
        }
    }

    /**
     * b1106q: a dependent stranded by an EARLIER call is unregistered, so no restart of this call reaches it and
     * every project of the scope is confirmed - yet it is not available, and the call must not answer success.
     */
    @Test
    public void aDependentLeftUnstartedBeforeTheCleanIsNamedNotPassedOver()
    {
        for (Boolean started : new Boolean[] {Boolean.FALSE, null, Boolean.TRUE})
        {
            JsonObject result = unregisteredDependent(Boolean.TRUE,
                new ExtensionOriginUtils.DeclaredBase(ExtensionOriginUtils.DeclaredBaseProject.DECLARED, "Target"),
                started);
            assertEquals(result.toString(), Boolean.TRUE.equals(started), result.get("success").getAsBoolean());
            if (!Boolean.TRUE.equals(started))
            {
                assertUnstartedDependent(result);
            }
        }
    }

    @Test
    public void anUnknownNatureStillChecksTheDeclaredTargetBase()
    {
        for (Boolean started : new Boolean[] {Boolean.FALSE, null, Boolean.TRUE})
        {
            JsonObject result = unregisteredDependent(null,
                new ExtensionOriginUtils.DeclaredBase(ExtensionOriginUtils.DeclaredBaseProject.DECLARED, "Target"),
                started);
            assertEquals(result.toString(), Boolean.TRUE.equals(started), result.get("success").getAsBoolean());
            if (!Boolean.TRUE.equals(started))
            {
                assertUnstartedDependent(result);
            }
        }
    }

    @Test
    public void anUnknownNatureAndUnreadableManifestCannotExcludeADependent()
    {
        assertUnknownDependent(unregisteredDependent(null,
            new ExtensionOriginUtils.DeclaredBase(ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE, null),
            Boolean.FALSE));
    }

    @Test
    public void aKnownBmNatureAndUnreadableManifestCannotExcludeADependent()
    {
        assertUnknownDependent(unregisteredDependent(Boolean.TRUE,
            new ExtensionOriginUtils.DeclaredBase(ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE, null),
            Boolean.FALSE));
    }

    @Test
    public void aDefinitelyAbsentBmNatureSkipsTheManifest()
    {
        JsonObject result = unregisteredDependent(Boolean.FALSE, null, Boolean.FALSE);
        assertTrue(result.toString(), result.get("success").getAsBoolean());
        assertFalse(result.toString(), result.has("notRestarted"));
    }

    @Test
    public void anUnknownNatureWithAProvenUnrelatedManifestCanBeExcluded()
    {
        for (var declared : List.of(
            new ExtensionOriginUtils.DeclaredBase(ExtensionOriginUtils.DeclaredBaseProject.NONE, null),
            new ExtensionOriginUtils.DeclaredBase(ExtensionOriginUtils.DeclaredBaseProject.DECLARED, "Elsewhere")))
        {
            JsonObject result = unregisteredDependent(null, declared, Boolean.FALSE);
            assertTrue(result.toString(), result.get("success").getAsBoolean());
            assertFalse(result.toString(), result.has("notRestarted"));
        }
    }

    /** The kinds of targets one call cleans. */
    enum Targets
    {
        PLAIN, EDT, MIXED
    }

    /** The state of one other open project of the workspace that is not part of the scope. */
    enum Other
    {
        /** Unregistered, unknown nature, manifest that cannot be read: it may depend on anything. */
        UNREADABLE_MANIFEST,
        /** Unregistered, declares the EDT target as its base, no running context. */
        DECLARES_EDT_TARGET_NOT_STARTED,
        /** Unregistered, declares the EDT target, running context. */
        DECLARES_EDT_TARGET_STARTED,
        /** Unregistered, declares the PLAIN target's name as its base: a plain project is no EDT base. */
        DECLARES_PLAIN_TARGET_NOT_STARTED,
        /** Unregistered, declares another base, no running context. */
        FOREIGN_BASE_NOT_STARTED,
        /** Registered; EDT's graph names another parent; its manifest cannot be read. */
        REGISTERED_FOREIGN_PARENT_UNREADABLE,
        /** Registered; EDT's graph names the EDT target as its parent; no running context. */
        REGISTERED_TARGET_PARENT_NOT_STARTED,
        /** Not BM at all (definite FALSE nature) with an unreadable manifest. */
        NOT_BM_UNREADABLE,
        /** EDT's graph cannot be read for it; its manifest already names another base; no running context. */
        GRAPH_UNREADABLE_MANIFEST_FOREIGN_NOT_STARTED
    }

    /**
     * P7 applies only to lifecycle-applicable targets and only to projects that can depend on them (section 9 of
     * stand/work/1106/MODEL.md). Both sides: a plain-only clean never fails on another project's state, and every
     * project that does or may depend on an EDT target and is not running still refuses success.
     */
    @Test
    public void dependentCheckMatrixByTargetKindAndOtherProjectState()
    {
        List<String> failures = new java.util.ArrayList<>();
        int cases = 0;
        for (Targets targets : Targets.values())
        {
            for (Other other : Other.values())
            {
                cases++;
                String label = targets + "/" + other;
                JsonObject result = otherProject(targets, other);
                boolean edt = targets != Targets.PLAIN;
                Boolean expectedState = switch (other)
                {
                    case UNREADABLE_MANIFEST, GRAPH_UNREADABLE_MANIFEST_FOREIGN_NOT_STARTED -> null;
                    case DECLARES_EDT_TARGET_NOT_STARTED, REGISTERED_TARGET_PARENT_NOT_STARTED -> Boolean.FALSE;
                    default -> Boolean.TRUE; // not a dependent of a cleaned EDT target, or running
                };
                boolean refused = edt && !Boolean.TRUE.equals(expectedState);
                if (result.get("success").getAsBoolean() == refused)
                {
                    failures.add(label + ": expected " + (refused ? "refusal" : "success") + ": " + result);
                    continue;
                }
                if (refused)
                {
                    try
                    {
                        assertEquals("lifecycleRestart", result.get("phase").getAsString());
                        assertEquals("[\"Other\"]", result.getAsJsonArray("notRestarted").toString());
                        assertEquals(expectedState == null ? "unknown" : "false", result
                            .getAsJsonArray("restartStates").get(0).getAsJsonObject().get("contextStarted")
                            .getAsString());
                        assertTrue(result.get("cleanBuildCompleted").getAsBoolean());
                    }
                    catch (AssertionError e)
                    {
                        failures.add(label + ": " + e.getMessage() + ": " + result);
                    }
                }
                else
                {
                    if (result.has("notRestarted"))
                    {
                        failures.add(label + ": success must not name dependents: " + result);
                    }
                    String message = result.has("message") ? result.get("message").getAsString() : result.toString();
                    if (targets == Targets.PLAIN && !message.contains("not applicable"))
                    {
                        failures.add(label + ": a plain-only clean says lifecycle is not applicable: " + result);
                    }
                }
            }
        }
        assertEquals(Targets.values().length * Other.values().length, cases);
        assertTrue(String.join("\n", failures), failures.isEmpty());
    }

    private static JsonObject otherProject(Targets targets, Other other)
    {
        Workspace work = new Workspace();
        IProject plain = mock(IProject.class);
        when(plain.getName()).thenReturn("Plain");
        when(plain.exists()).thenReturn(true);
        when(plain.isOpen()).thenReturn(true);
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("Other");
        when(project.isOpen()).thenReturn(true);
        boolean registered = other == Other.REGISTERED_FOREIGN_PARENT_UNREADABLE
            || other == Other.REGISTERED_TARGET_PARENT_NOT_STARTED;
        var declared = switch (other)
        {
            case UNREADABLE_MANIFEST, REGISTERED_FOREIGN_PARENT_UNREADABLE, NOT_BM_UNREADABLE ->
                new ExtensionOriginUtils.DeclaredBase(ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE, null);
            case DECLARES_EDT_TARGET_NOT_STARTED, DECLARES_EDT_TARGET_STARTED, REGISTERED_TARGET_PARENT_NOT_STARTED ->
                new ExtensionOriginUtils.DeclaredBase(ExtensionOriginUtils.DeclaredBaseProject.DECLARED, "Target");
            case DECLARES_PLAIN_TARGET_NOT_STARTED ->
                new ExtensionOriginUtils.DeclaredBase(ExtensionOriginUtils.DeclaredBaseProject.DECLARED, "Plain");
            case FOREIGN_BASE_NOT_STARTED, GRAPH_UNREADABLE_MANIFEST_FOREIGN_NOT_STARTED ->
                new ExtensionOriginUtils.DeclaredBase(ExtensionOriginUtils.DeclaredBaseProject.DECLARED, "Elsewhere");
        };
        Platform platform = new Platform(work)
        {
            @Override CleanRestartEpoch beginClean(ProjectCleanInfo info, RestartJobFailureSignal signal)
            {
                assertTrue("a plain target issues no restart request", info.lifecycleApplicable);
                receipt = CleanRestartTestJob.receipt(info.name, false, List.of(info.name), List.of());
                return receipt;
            }
            @Override boolean graphAvailable() { return true; }
            @Override IProject[] workspaceProjects()
            {
                return new IProject[] {work.target.getWorkspaceProject(), plain, project};
            }
            @Override CleanProjectTool.RegisteredParent registeredParent(IProject candidate)
            {
                if (candidate == project && other == Other.GRAPH_UNREADABLE_MANIFEST_FOREIGN_NOT_STARTED)
                {
                    throw new IllegalStateException("project graph unreadable"); // I9: not "no parent"
                }
                if (candidate != project || !registered)
                {
                    return new CleanProjectTool.RegisteredParent(false, null);
                }
                return new CleanProjectTool.RegisteredParent(true,
                    other == Other.REGISTERED_TARGET_PARENT_NOT_STARTED ? "Target" : "Elsewhere");
            }
            @Override Boolean bmModelProject(IProject candidate)
            {
                if (candidate == plain)
                {
                    return Boolean.FALSE; // a plain Eclipse project
                }
                return candidate == project && other == Other.NOT_BM_UNREADABLE ? Boolean.FALSE
                    : candidate == project ? null : Boolean.TRUE;
            }
            @Override ExtensionOriginUtils.DeclaredBase declaredBase(IProject candidate)
            {
                if (candidate != project)
                {
                    throw new AssertionError("manifest of " + candidate.getName() + " read for " + other);
                }
                assertNotEquals("a definitely non-BM project skips its manifest", Other.NOT_BM_UNREADABLE, other);
                assertFalse("EDT's graph decides a registered project with a parent", registered);
                return declared;
            }
            @Override Boolean contextStarted(ProjectCleanInfo info)
            {
                if (info.project == project)
                {
                    return other == Other.DECLARES_EDT_TARGET_STARTED;
                }
                return super.contextStarted(info);
            }
        };
        platform.siblings = List.of();
        when(platform.failure.hasFailed()).thenReturn(false);
        CleanCollection collection = new CleanCollection();
        if (targets != Targets.EDT)
        {
            collection.projectsToClean.add(new ProjectCleanInfo(plain, null, "Plain", false));
            collection.projectNamesList.add("Plain");
        }
        if (targets != Targets.PLAIN)
        {
            collection.projectsToClean.add(new ProjectCleanInfo(work.target.getWorkspaceProject(), work.target,
                "Target"));
            collection.projectNamesList.add("Target");
        }
        JsonObject result = JsonParser.parseString(CleanProjectTool.runCleanLifecycle(collection, 5_000, 0,
            (info, monitor) -> {}, platform)).getAsJsonObject();
        assertTrue("no project may be recovered", work.starts.isEmpty());
        return result;
    }

    private static void assertUnstartedDependent(JsonObject result)
    {
        assertFalse(result.toString(), result.get("success").getAsBoolean());
        assertEquals("lifecycleRestart", result.get("phase").getAsString());
        assertEquals("[\"Stranded\"]", result.getAsJsonArray("notRestarted").toString());
        assertTrue(result.toString(), result.get("error").getAsString().contains("no running context"));
        assertTrue(result.toString(), result.get("cleanBuildCompleted").getAsBoolean());
        assertEquals(1, result.get("projectsCleaned").getAsInt());
    }

    private static void assertUnknownDependent(JsonObject result)
    {
        assertUnstartedDependent(result);
        assertEquals("unknown", result.getAsJsonArray("restartStates").get(0).getAsJsonObject()
            .get("contextStarted").getAsString());
    }

    private static JsonObject unregisteredDependent(Boolean nature, ExtensionOriginUtils.DeclaredBase declared,
        Boolean strandedStarted)
    {
        Workspace work = new Workspace();
        IProject stranded = mock(IProject.class);
        when(stranded.getName()).thenReturn("Stranded");
        when(stranded.isOpen()).thenReturn(true);
        IProject unrelated = mock(IProject.class);
        when(unrelated.getName()).thenReturn("Unrelated");
        when(unrelated.isOpen()).thenReturn(true);
        Platform platform = new Platform(work)
        {
            @Override CleanRestartEpoch beginClean(ProjectCleanInfo info, RestartJobFailureSignal signal)
            {
                receipt = CleanRestartTestJob.receipt(info.name, false, List.of(info.name), List.of());
                return receipt;
            }
            @Override boolean graphAvailable() { return true; }
            @Override IProject[] workspaceProjects()
            {
                return new IProject[] {work.target.getWorkspaceProject(), stranded, unrelated};
            }
            @Override Boolean bmModelProject(IProject project) { return project == stranded ? nature : Boolean.TRUE; }
            @Override ExtensionOriginUtils.DeclaredBase declaredBase(IProject project)
            {
                if (project == stranded)
                {
                    assertNotNull("a definitely non-BM project must skip the manifest", declared);
                    return declared;
                }
                return new ExtensionOriginUtils.DeclaredBase(
                    ExtensionOriginUtils.DeclaredBaseProject.DECLARED, "Elsewhere");
            }
            @Override Boolean contextStarted(ProjectCleanInfo info)
            {
                return info.project == stranded ? strandedStarted
                    : info.project == unrelated ? Boolean.FALSE : super.contextStarted(info);
            }
        };
        platform.siblings = List.of();
        when(platform.failure.hasFailed()).thenReturn(false);
        JsonObject result = platform.run(5_000);
        assertTrue("the unregistered project must not be recovered", work.starts.isEmpty());
        return result;
    }

    @Test
    public void testRestartScheduledAfterTheOldCheckPreventsAWorkspaceStart() throws Exception
    {
        Workspace workspace = new Workspace();
        Platform platform = new Platform(workspace);
        Job restart = pendingRestart();
        AtomicBoolean schedule = new AtomicBoolean(true);
        platform.onProbe = project -> {
            if (project == workspace.sibling && schedule.compareAndSet(true, false))
            {
                // waitForRestartJobs has already returned; the stranded-state scan is now in flight.
                restart.schedule(60_000);
                platform.pending.set(restart);
            }
        };
        try
        {
            JsonObject result = platform.run(5_000);
            assertEquals(Job.SLEEPING, restart.getState());
            assertTrue("a newly scheduled restart owns the project", workspace.starts.isEmpty());
            assertFalse(result.get("success").getAsBoolean());
            assertTrue(result.get("error").getAsString().contains("pending or unobservable restarts"));
        }
        finally
        {
            restart.cancel();
            restart.join();
        }
    }

    @Test
    public void testPendingRestartIsRecheckedBeforeEverySiblingStart() throws Exception
    {
        Workspace workspace = new Workspace();
        Platform platform = new Platform(workspace);
        platform.siblings = List.of(workspace.sibling, workspace.other);
        Job restart = pendingRestart();
        workspace.onStart = name -> {
            if (name.equals("Sibling"))
            {
                restart.schedule(60_000);
                platform.pending.set(restart);
            }
        };
        try
        {
            JsonObject result = platform.run(5_000);
            assertEquals(List.of("Sibling"), workspace.starts);
            assertEquals("[\"Target\",\"Sibling\",\"OtherSibling\"]",
                result.getAsJsonArray("notRestarted").toString());
        }
        finally
        {
            restart.cancel();
            restart.join();
        }
    }

    @Test
    public void testTwoConcurrentCallsDoNotStartTheSameSiblingTwice() throws Exception
    {
        Workspace workspace = new Workspace();
        Platform first = new Platform(workspace), second = new Platform(workspace);
        CountDownLatch firstStart = new CountDownLatch(1), secondSnapshot = new CountDownLatch(1);
        workspace.onStart = name -> {
            firstStart.countDown();
            await(secondSnapshot);
        };
        AtomicBoolean snapshot = new AtomicBoolean(true);
        second.onProbe = project -> {
            if (project == workspace.sibling && snapshot.compareAndSet(true, false))
            {
                // This probe returns the captured false even if the first call finishes now.
                secondSnapshot.countDown();
            }
        };
        FutureTask<JsonObject> firstCall = new FutureTask<>(() -> first.run(5_000));
        FutureTask<JsonObject> secondCall = new FutureTask<>(() -> second.run(5_000));
        Thread firstThread = new Thread(firstCall, "first clean"), secondThread = new Thread(secondCall, "second clean");
        try
        {
            firstThread.start();
            assertTrue(firstStart.await(5, TimeUnit.SECONDS));
            secondThread.start();
            assertTrue(firstCall.get(10, TimeUnit.SECONDS).get("success").getAsBoolean());
            assertFalse(secondCall.get(10, TimeUnit.SECONDS).get("success").getAsBoolean());
            assertEquals("separate adapters must share recovery admission", List.of("Sibling"), workspace.starts);
        }
        finally
        {
            secondSnapshot.countDown();
            firstThread.join(10_000);
            secondThread.join(10_000);
        }
    }

    @Test
    public void testAProjectStartedAfterTheSnapshotIsNotStartedAgain()
    {
        Workspace workspace = new Workspace();
        Platform platform = new Platform(workspace);
        platform.onProbe = project -> {
            if (project == workspace.sibling) { workspace.started.put(project, true); }
        };
        assertFalse(platform.run(5_000).get("success").getAsBoolean());
        assertTrue("admission must use the live state", workspace.starts.isEmpty());
    }

    @Test public void aContextThatBecomesUnreadableAtRecoveryAdmissionCannotBeStarted()
    {
        Workspace workspace = new Workspace();
        Platform platform = new Platform(workspace)
        {
            @Override Boolean contextStarted(ProjectCleanInfo info)
            {
                if (info.dtProject == workspace.sibling && Job.getJobManager().currentJob() != null)
                {
                    return null;
                }
                return super.contextStarted(info);
            }
        };
        assertFalse(platform.run(5_000).get("success").getAsBoolean());
        assertTrue(workspace.starts.isEmpty());
    }

    @Test
    public void testAProjectClosedAfterTheSnapshotIsNotStarted()
    {
        Workspace workspace = new Workspace();
        Platform platform = new Platform(workspace);
        AtomicBoolean close = new AtomicBoolean(true);
        when(workspace.sibling.getWorkspaceProject().isOpen()).thenAnswer(call -> {
            // The initial candidate collection saw an open resource; admission must ask again.
            return close.compareAndSet(true, false);
        });
        assertFalse(platform.run(5_000).get("success").getAsBoolean());
        assertTrue("closed resources cannot be recovered", workspace.starts.isEmpty());
    }

    @Test
    public void testTimedOutRecoveryKeepsTheLockUntilItsPlatformCallEnds() throws Exception
    {
        Workspace workspace = new Workspace();
        Platform first = new Platform(workspace), second = new Platform(workspace);
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        List<Job> workers = new CopyOnWriteArrayList<>();
        workspace.onStart = name -> {
            workers.add(Job.getJobManager().currentJob());
            entered.countDown();
            await(release); // Deliberately ignores monitor cancellation, like a stuck platform call.
        };
        try
        {
            JsonObject firstResult = first.run(1_000);
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertFalse(firstResult.get("success").getAsBoolean());
            long start = System.nanoTime();
            JsonObject secondResult = second.run(200);
            assertTrue("lock acquisition belongs to the existing recovery budget",
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 3_000);
            assertFalse(secondResult.get("success").getAsBoolean());
            assertEquals("a bounded caller must not release an active recovery's lock",
                List.of("Sibling"), workspace.starts);
        }
        finally
        {
            release.countDown();
            for (Job worker : workers) { worker.join(); }
        }
    }

    @Test
    public void testQueuedTargetOrBaseAfterInitialSnapshotsPreventsDependentRecovery()
    {
        for (String queuedProject : List.of("Target", "Base"))
        {
            Workspace workspace = new Workspace();
            Platform platform = new Platform(workspace);
            IDtProject base = project("Base");
            platform.base = new ProjectCleanInfo(base.getWorkspaceProject(), base, "Base");
            AtomicBoolean first = new AtomicBoolean(true);
            platform.onProbe = candidate -> {
                if (candidate == workspace.sibling && first.compareAndSet(true, false))
                {
                    // The earlier target/queue snapshots were idle; no EDT job exists yet.
                    platform.queued.put(queuedProject, true);
                }
            };
            JsonObject result = platform.run(1_000);
            assertFalse(result.toString(), result.get("success").getAsBoolean());
            assertTrue("whole-scope queue ownership prevents CLEAN_IMPORT", workspace.starts.isEmpty());
        }
    }

    @Test
    public void testABaseThatChangedDuringCleanBuildOwnsTheRecoveryAdmission()
    {
        Workspace workspace = new Workspace();
        Platform platform = new Platform(workspace);
        IDtProject newBase = project("NewBase");
        // The graph before CLEAN_BUILD has no such base; the import makes it the dependent's base.
        platform.onClean = () -> platform.base =
            new ProjectCleanInfo(newBase.getWorkspaceProject(), newBase, "NewBase");
        AtomicBoolean first = new AtomicBoolean(true);
        platform.onProbe = candidate -> {
            // Only the recovery admission runs in a job: quiescence and the snapshots were idle before it.
            if (candidate == workspace.sibling && Job.getJobManager().currentJob() != null
                && first.compareAndSet(true, false))
            {
                assertNotNull("the base is known only since CLEAN_BUILD", platform.base);
                platform.queued.put("NewBase", true);
            }
        };
        JsonObject result = platform.run(1_000);
        assertFalse(result.toString(), result.get("success").getAsBoolean());
        assertTrue("a request for the post-clean base refuses the competing CLEAN_IMPORT",
            workspace.starts.isEmpty());
        assertTrue(result.get("error").getAsString().contains("Recovery was not attempted for remaining"));
        assertEquals("earlier restart failed", result.get("restartFailure").getAsString());
    }

    private static final class Graph
    {
        final IDtProject target = project("Target"), dependent = project("Dependent");
        final IDtProject oldBase = project("OldBase"), newBase = project("NewBase");
        final com._1c.g5.v8.dt.core.platform.IDtProjectManager manager =
            mock(com._1c.g5.v8.dt.core.platform.IDtProjectManager.class);
        final com._1c.g5.v8.dt.core.lifecycle.IDtProjectResourceLifecycleBootstrap bootstrap =
            mock(com._1c.g5.v8.dt.core.lifecycle.IDtProjectResourceLifecycleBootstrap.class);
        final Map<String, com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils.DeclaredBase> manifests =
            new ConcurrentHashMap<>();
        final List<String> pendingNames = new java.util.ArrayList<>();
        final CleanProjectTool.RestartScope scope;
        final RestartSupport support;

        Graph()
        {
            for (IDtProject known : List.of(target, dependent, oldBase, newBase))
            {
                when(known.getWorkspaceProject().isAccessible()).thenReturn(true);
                when(manager.getDtProject(known.getWorkspaceProject())).thenReturn(known);
            }
            when(manager.getDependentProjects(target)).thenReturn(List.of(dependent));
            when(manager.findParentProject(dependent)).thenReturn(oldBase);
            scope = CleanProjectTool.registerRestartWaiters(
                List.of(new ProjectCleanInfo(target.getWorkspaceProject(), target, "Target")),
                dt -> List.of(dependent), dt -> null);
            scope.failure.set(mock(RestartJobFailureSignal.class));
            support = new RestartSupport(manager, null, bootstrap)
            {
                @Override Collection<String> queuedNames()
                {
                    return pendingNames;
                }
                @Override IProject projectNamed(String name)
                {
                    return name.equals("NewBase") ? newBase.getWorkspaceProject() : mock(IProject.class);
                }
                @Override com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils.DeclaredBase declaredBase(
                    IProject resource)
                {
                    return manifests.get(resource.getName());
                }
            };
        }

        void stop(IDtProject stopped)
        {
            when(manager.getDtProject(stopped.getWorkspaceProject())).thenReturn(null);
        }

        static com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils.DeclaredBase manifest(
            com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils.DeclaredBaseProject state, String name)
        {
            return new com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils.DeclaredBase(state, name);
        }
    }

    @Test
    public void testTheScopeFollowsARegisteredBaseChangeAndKeepsTheOldBase()
    {
        Graph graph = new Graph();
        assertEquals(Boolean.FALSE, graph.support.scopePending(graph.scope));
        assertEquals(List.of("Target", "Dependent", "OldBase"), List.copyOf(graph.scope.names()));
        // CLEAN_BUILD imported the dependent under another base.
        when(graph.manager.findParentProject(graph.dependent)).thenReturn(graph.newBase);
        graph.pendingNames.add("NewBase");
        assertEquals("a request for the new base is evidence of this call",
            Boolean.TRUE, graph.support.scopePending(graph.scope));
        assertEquals("either base can still be the one that restarts the dependent",
            List.of("Target", "Dependent", "OldBase", "NewBase"), List.copyOf(graph.scope.names()));
    }

    @Test
    public void testAStoppedProjectIsAskedForItsBaseThroughItsManifest()
    {
        Graph graph = new Graph();
        graph.stop(graph.dependent); // A recovery candidate: EDT has no registration to ask for its parent.
        graph.manifests.put("Dependent", Graph.manifest(
            com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils.DeclaredBaseProject.DECLARED, "NewBase"));
        graph.pendingNames.add("NewBase");
        assertEquals(Boolean.TRUE, graph.support.scopePending(graph.scope));
        assertTrue(graph.scope.names().contains("NewBase"));
    }

    @Test
    public void testAnUnreadableGraphIsUnknownNotIdle()
    {
        Graph graph = new Graph();
        when(graph.manager.findParentProject(graph.dependent)).thenThrow(new IllegalStateException("disposed"));
        assertNull("neither success nor recovery may rest on a scope that could not be read",
            graph.support.scopePending(graph.scope));
    }

    @Test
    public void testAStrandedDependentWithoutAManifestDoesNotMakeTheScopeUnknown()
    {
        // #789: the deleted manifest is what strands the dependent; EDT cannot start it under any base, and the
        // siblings stranded with it must still be recoverable.
        Graph graph = new Graph();
        graph.stop(graph.dependent);
        var manifest = mock(IFile.class);
        when(graph.dependent.getWorkspaceProject().getFile(
            ProjectManifest.DT_PROJECT_MANIFEST)).thenReturn(manifest);
        for (var state : List.of(com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE,
            com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils.DeclaredBaseProject.NONE))
        {
            graph.manifests.put("Dependent", Graph.manifest(state, null));
            assertEquals(Boolean.FALSE, graph.support.scopePending(graph.scope));
        }
        assertEquals(List.of("Target", "Dependent"), List.copyOf(graph.scope.names()));
    }

    @Test public void anUnreadableExistingManifestLeavesTheBaseUnknown()
    {
        Graph graph = new Graph();
        graph.stop(graph.dependent);
        var manifest = mock(IFile.class);
        when(graph.dependent.getWorkspaceProject().getFile(
            ProjectManifest.DT_PROJECT_MANIFEST)).thenReturn(manifest);
        when(manifest.exists()).thenReturn(true);
        graph.manifests.put("Dependent", Graph.manifest(
            com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE, null));
        assertNull(graph.support.scopePending(graph.scope));
    }

    @Test
    public void testAnOpenBaseNeverSeenRegisteredIsCoveredByTheExhaustiveQueue()
    {
        Graph graph = new Graph();
        graph.stop(graph.dependent);
        graph.stop(graph.newBase);
        graph.manifests.put("Dependent", Graph.manifest(
            com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils.DeclaredBaseProject.DECLARED, "NewBase"));
        graph.manifests.put("NewBase", Graph.manifest(
            com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils.DeclaredBaseProject.NONE, null));
        assertEquals(Boolean.FALSE, graph.support.scopePending(graph.scope));
        when(graph.newBase.getWorkspaceProject().isAccessible()).thenReturn(false);
        assertEquals("a closed base is restarted by nobody", Boolean.FALSE, graph.support.scopePending(graph.scope));
    }

    @Test
    public void testRecoveryScopeIncludesParentsOfTargetsAndDependents()
    {
        IDtProject target = project("Extension"), sibling = project("OtherExtension"), base = project("Base");
        com._1c.g5.v8.dt.core.platform.IDtProjectManager manager =
            mock(com._1c.g5.v8.dt.core.platform.IDtProjectManager.class);
        when(manager.getDtProject(target.getWorkspaceProject())).thenReturn(target);
        when(manager.getDtProject(sibling.getWorkspaceProject())).thenReturn(sibling);
        when(manager.findParentProject(target)).thenReturn(base);
        when(manager.findParentProject(sibling)).thenReturn(base);
        CleanProjectTool.RestartScope scope = CleanProjectTool.registerRestartWaiters(
            List.of(new ProjectCleanInfo(target.getWorkspaceProject(), target, "Extension")),
            dt -> List.of(sibling), dt -> null);
        List<ProjectCleanInfo> admission = new RestartSupport(manager, null).relatedProjects(scope);
        assertEquals(List.of("Extension", "OtherExtension", "Base"),
            admission.stream().map(info -> info.name).toList());
    }
}
