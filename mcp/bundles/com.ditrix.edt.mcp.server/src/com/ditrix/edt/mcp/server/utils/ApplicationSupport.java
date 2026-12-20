/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.preferences.InstanceScope;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.e1c.g5.dt.applications.ApplicationException;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Shared resolution for the application/infobase tools ({@code get_applications},
 * {@code update_database}, …): resolves an OPEN project plus the EDT
 * {@code IApplicationManager}, returning the same actionable errors those tools
 * used inline. The application-domain counterpart to
 * {@link ProjectContext#resolveConfiguration(String)}.
 *
 * <h2>Bounded application reads</h2>
 * {@code getApplication} / {@code getDefaultApplication} / {@code getApplications} have NO
 * overload taking an {@link org.eclipse.core.runtime.IProgressMonitor} or a timeout, and all
 * three funnel into {@code ApplicationManager.getApplications}, which loops the provision
 * delegates; the WST delegate reaches {@code ServerCore.getServers()} →
 * {@code ResourceManager.init()}, a {@code synchronized} method that runs arbitrary
 * {@code IStartup} contributions. A slow contribution parks that monitor and every later read
 * blocks on it UNINTERRUPTIBLY. The only way to bound such a read is therefore to move it off
 * the caller's thread — see {@link #readBounded}.
 *
 * <h2>None of the three reads is side-effect-free</h2>
 * Read off EDT's own sources, not assumed. All three end in the infobase provision delegate's
 * {@code initIfNeeded}, which ASSIGNS a debug port to an application that has none: it scans up
 * to a hundred candidate ports by actually BINDING a {@code ServerSocket} on each, then stores
 * the winner through {@code setAttribute}, which flushes the preference store. The
 * default-application read adds one more — a registered default that no longer resolves is
 * cleared with an unconditional {@code setDefaultApplication(project, null)} remove.
 *
 * <p>So an abandoned read is not merely a question left unanswered: it can bind sockets, persist
 * a debug port and erase a stored default AFTER the caller has returned. Every message about an
 * expired deadline here therefore says the state MAY HAVE BEEN MUTATED — never that nothing
 * happened.
 */
public final class ApplicationSupport
{
    private static final String PROJECT_2 = "Project '"; //$NON-NLS-1$
    private static final String THE_BASE_PROJECT_OF = "The base project of '"; //$NON-NLS-1$

    public static final String MANAGER_UNAVAILABLE = "IApplicationManager service is not available"; //$NON-NLS-1$

    /**
     * Deadline for one application read on a caller that has no larger bounded phase of its own.
     *
     * <p>The same value {@code set_infobase_credentials} already bounds its
     * {@code getApplication} + store with: long enough that a healthy EDT — including one that
     * is still bringing its provision delegates up — always answers inside it, short enough that
     * an unattended call still gets an answer. Callers with a different contract (a tool that
     * advertises an answer in seconds, a best-effort cosmetic read) pass their own.
     */
    public static final long LOOKUP_TIMEOUT_MS = 30_000L;

    private ApplicationSupport()
    {
    }

    /**
     * Resolves an open project and the {@link IApplicationManager} service.
     *
     * @param projectName the MCP project name argument
     * @return a result carrying the project + manager on success, or the first
     *         matching error JSON (not found / closed / manager-unavailable)
     */
    public static ManagerResult resolveManager(String projectName)
    {
        ProjectContext ctx = ProjectContext.of(projectName);
        if (!ctx.exists())
        {
            return new ManagerResult(null, null, ToolResult.error(ProjectContext.notFoundMessage(projectName)).toJson());
        }
        if (!ctx.isOpen())
        {
            return new ManagerResult(null, null,
                ToolResult.error("Project is closed: " + projectName).toJson()); //$NON-NLS-1$
        }
        IProject project = ctx.project();

        IApplicationManager manager = EdtAccess.applications().getApplicationManager();
        if (manager == null)
        {
            return new ManagerResult(project, null,
                ToolResult.error(ApplicationSupport.MANAGER_UNAVAILABLE).toJson()); //$NON-NLS-1$
        }
        return new ManagerResult(project, manager, null);
    }

    /**
     * Resolves the explicit application, or the project's default application when
     * {@code applicationId} is blank, with one bounded read. Shared by the standalone-server tools
     * that address an application the same way ({@code infobase_sessions},
     * {@code standalone_server}).
     *
     * @param manager the resolved application manager (never {@code null})
     * @param project the resolved open project
     * @param projectName the project name echoed into the messages
     * @param applicationId the explicit application id, or {@code null}/blank for the default
     * @param timeoutMs the caller-side deadline for the one bounded application read
     * @param nothingDone the caller's sentence saying what it did NOT do, e.g.
     *     {@code "No session was listed or terminated"} (no trailing period)
     * @return the resolved application, or the error JSON to return verbatim
     */
    public static ApplicationResolution resolveApplication(IApplicationManager manager,
        IProject project, String projectName, String applicationId, long timeoutMs,
        String nothingDone)
    {
        boolean byDefault = applicationId == null || applicationId.isBlank();
        BoundedRead<Optional<IApplication>> read = byDefault
            ? getDefaultApplicationBounded(manager, project, timeoutMs)
            : getApplicationBounded(manager, project, applicationId, timeoutMs);
        if (!read.concluded())
        {
            // A refusal, not a not-found: the read never concluded, so whether the application
            // exists is unknown. The DEFAULT-application route also names the cheap way round it:
            // passing applicationId skips the wedge-prone default lookup entirely.
            return ApplicationResolution.error(ToolResult.error(read.deadlineFailure()
                + ". " + nothingDone + ", and this says nothing about whether " //$NON-NLS-1$ //$NON-NLS-2$
                + "the application exists. " //$NON-NLS-1$
                + (byDefault
                    ? "Pass applicationId explicitly (get_applications lists the ids) to skip the " //$NON-NLS-1$
                        + "default-application lookup, or retry once EDT is responsive." //$NON-NLS-1$
                    : "Retry once EDT is responsive.")).toJson()); //$NON-NLS-1$
        }
        Optional<IApplication> application = read.valueOrRethrow();
        if (application.isEmpty())
        {
            String target = byDefault
                ? PROJECT_2 + projectName + "' has no default application." //$NON-NLS-1$
                : "Application not found: " + applicationId + "."; //$NON-NLS-1$ //$NON-NLS-2$
            return ApplicationResolution.error(ToolResult.error(target
                + " Use get_applications to choose a standalone-server application.").toJson()); //$NON-NLS-1$
        }
        return ApplicationResolution.of(application.get());
    }

    /** Resolves an explicit id while preserving the caller's deadline and absence refusals. */
    public static ApplicationResolution resolveApplication(IApplicationManager manager, IProject project,
        String applicationId, long timeoutMs, UnaryOperator<String> incompleteError,
        String absentError)
    {
        BoundedRead<Optional<IApplication>> read = getApplicationBounded(manager, project, applicationId, timeoutMs);
        if (!read.concluded()) { return ApplicationResolution.error(incompleteError.apply(read.deadlineFailure())); }
        Optional<IApplication> application = read.valueOrRethrow();
        return application.isEmpty() ? ApplicationResolution.error(absentError)
            : ApplicationResolution.of(application.get());
    }

    /**
     * Outcome of {@link #resolveApplication}: exactly one of the application or the error JSON.
     *
     * @param application the resolved application, or {@code null} on error
     * @param errorJson the error JSON to return verbatim, or {@code null} on success
     */
    public static record ApplicationResolution(IApplication application, String errorJson)
    {
        static ApplicationResolution of(IApplication application)
        {
            return new ApplicationResolution(application, null);
        }

        static ApplicationResolution error(String errorJson)
        {
            return new ApplicationResolution(null, errorJson);
        }
    }

    /**
     * One {@link IApplicationManager} read, for {@link #readBounded} to run off the caller's
     * thread.
     *
     * @param <T> what the read returns
     */
    @FunctionalInterface
    public interface IApplicationRead<T>
    {
        /**
         * Performs the read.
         *
         * @return the manager's answer
         * @throws ApplicationException what the manager itself raises — reported as the read's
         *     failure, never converted into a deadline
         */
        T read() throws ApplicationException;
    }

    /**
     * Resolves one application by id under a caller-side deadline.
     *
     * <p><b>Not side-effect-free</b> (see the class comment): the resolution runs the provision
     * delegate's {@code initIfNeeded}, which may bind up to a hundred sockets looking for a free
     * debug port and then PERSIST the one it finds. A read abandoned at the deadline can do all
     * of that after this method returned, so an expired deadline means "no answer, and the
     * application's stored port may have changed" — never "nothing happened".
     *
     * @param manager the application manager (never {@code null}) — taken as a parameter, not
     *     looked up here, so a caller's test can drive this with a mock
     * @param project the project to resolve in
     * @param applicationId the application id
     * @param timeoutMs how long the CALLER waits
     * @return the bounded read; {@link BoundedRead#concluded()} first
     */
    public static BoundedRead<Optional<IApplication>> getApplicationBounded(IApplicationManager manager,
        IProject project, String applicationId, long timeoutMs)
    {
        return readBounded("Resolve EDT application: " + applicationId, //$NON-NLS-1$
            applicationTarget(applicationId), timeoutMs,
            () -> manager.getApplication(project, applicationId));
    }

    /**
     * Resolves the project's DEFAULT application under a caller-side deadline.
     *
     * <p><b>This read is not side-effect-free.</b> When the registered default is stale, EDT logs a
     * warning and calls {@code setDefaultApplication(project, null)}, notifying its listeners — so a
     * resolution this method abandoned at the deadline can still change the stored preference
     * afterwards. That is why an expired deadline means "unknown", never "the project has no
     * default application": the caller must not turn it into a not-found.
     *
     * <p><b>An expired deadline also leaves the STORED default indeterminate.</b> That late clear
     * is an unconditional remove, not a compare-and-set, and this plugin owns the partner write
     * ({@code create_infobase}'s {@code setDefaultApplication(project, newApp)}). A read abandoned
     * here can therefore land afterwards and erase a default the caller set in between. A caller
     * that writes a default after a non-concluded lookup must RE-READ it before trusting it —
     * and this method's own listing sibling is not a substitute, because the erase notifies with
     * the stale application.
     *
     * @param manager the application manager (never {@code null})
     * @param project the project whose default application is resolved
     * @param timeoutMs how long the CALLER waits
     * @return the bounded read; {@link BoundedRead#concluded()} first
     */
    public static BoundedRead<Optional<IApplication>> getDefaultApplicationBounded(IApplicationManager manager,
        IProject project, long timeoutMs)
    {
        String projectName = projectName(project);
        return readBounded("Resolve default EDT application: " + projectName, //$NON-NLS-1$
            "the EDT default-application lookup for project '" + projectName + "'", //$NON-NLS-1$ //$NON-NLS-2$
            timeoutMs, () -> manager.getDefaultApplication(project));
    }

    /** Resolves the effective default ID, retaining absence, failure and deadline as distinct outcomes. */
    public static BoundedRead<Optional<String>> getDefaultApplicationIdBounded(IApplicationManager manager,
            IProject project, long timeoutMs)
    {
        var read = getDefaultApplicationBounded(manager, project, timeoutMs);
        if (!read.concluded() || read.failure() != null)
        {
            // No answer to map: the deadline or the raised failure is the outcome, and
            // valueOrRethrow() reports it instead of a value.
            return BoundedRead.withoutValue(read.failure(), read.outcome(), read.deadlineFailure());
        }
        try
        {
            return new BoundedRead<>(read.valueOrRethrow().map(IApplication::getId), null, read.outcome(), null);
        }
        catch (ApplicationException unavailable)
        {
            return BoundedRead.withoutValue(unavailable, read.outcome(), null);
        }
    }

    /**
     * The id of the project's default application as EDT resolves it NOW, for a caller that re-runs the
     * "default application" selection after a wait ({@link PinnedTarget#application(String, Supplier)}).
     *
     * @param manager the application manager (never {@code null})
     * @param project the project that owns the applications
     * @param timeoutMs how long the caller waits
     * @return the id, or {@code null} when there is no default or the read did not conclude or failed
     */
    public static String defaultApplicationIdOrNull(IApplicationManager manager, IProject project, long timeoutMs)
    {
        BoundedRead<Optional<String>> read = getDefaultApplicationIdBounded(manager, project, timeoutMs);
        return read.concluded() && read.failure() == null ? read.valueOrRethrow().orElse(null) : null;
    }

    /** Read the stored explicit choice; EDT's effective-default getter can clear it or infer a sole app. */
    public static String getStoredDefaultApplicationId(IProject project)
    {
        return InstanceScope.INSTANCE
            .getNode("com.e1c.g5.dt.applications").node("applicationDefaults").node("applications") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .get(project.getName(), null);
    }

    /**
     * Lists the project's applications under a caller-side deadline.
     *
     * <p><b>Not side-effect-free</b> (see the class comment): the listing initialises EVERY
     * application it returns, so one call can run the bind-a-hundred-sockets port scan once per
     * application not yet carrying a port, and persist each result. A caller that POLLS this on
     * a freshly created application — {@code create_infobase}'s read-back is exactly that — pays
     * the scan on every poll, and a poll abandoned at the deadline can still allocate and store
     * a port afterwards.
     *
     * @param manager the application manager (never {@code null})
     * @param project the project to list
     * @param timeoutMs how long the CALLER waits
     * @return the bounded read; {@link BoundedRead#concluded()} first
     */
    public static BoundedRead<List<IApplication>> getApplicationsBounded(IApplicationManager manager,
        IProject project, long timeoutMs)
    {
        String projectName = projectName(project);
        return readBounded("List EDT applications: " + projectName, //$NON-NLS-1$
            "the EDT application list for project '" + projectName + "'", //$NON-NLS-1$ //$NON-NLS-2$
            timeoutMs, () -> manager.getApplications(project));
    }

    /**
     * Runs one application-manager read in a background {@link BoundedJob} and waits at most
     * {@code timeoutMs} for it.
     *
     * <p><b>The bound is on the CALLER, not on the work.</b> The platform blocks inside a
     * {@code synchronized} that no cancellation can preempt, so a read this method abandons keeps
     * running — possibly to completion, possibly with its own side effects. The caller gets an
     * answer on time; the read does not stop.
     *
     * <p>The caller's interrupt status is preserved: a thread that was already interrupted runs
     * the read exactly as the unbounded call did and comes back still interrupted, and a thread
     * interrupted while WAITING gets {@link BoundedJob.Outcome#INTERRUPTED} — which
     * {@link BoundedRead#interrupted()} separates from an expired deadline.
     *
     * <p>A {@code timeoutMs} of zero or less does not reach the job manager at all: it returns a
     * non-concluded read straight away. Scheduling one would be a mutating read abandoned a
     * millisecond later, not a cheap no-op.
     *
     * @param <T> what the read returns
     * @param jobName the job name shown in EDT's progress UI
     * @param target what the deadline sentence names, e.g. "the EDT application list for project 'P'"
     * @param timeoutMs how long the CALLER waits; zero or less is refused without scheduling
     * @param read the manager read to run
     * @return the bounded read, never {@code null}
     */
    public static <T> BoundedRead<T> readBounded(String jobName, String target, long timeoutMs,
        IApplicationRead<T> read)
    {
        return readBounded(jobName, target, timeoutMs, read, true);
    }

    /**
     * Same bounded read, with the pending-interrupt policy explicit.
     *
     * <p>{@code runWhenInterrupted=true} is what the tool entry points want: their callers do not
     * check the flag before the read, so consuming it here and letting the platform abort would
     * silently skip the work. A caller that was ALREADY written against the raw
     * {@code BoundedJob.run} — one that handles {@link BoundedJob.Outcome#INTERRUPTED} itself —
     * passes {@code false} and keeps exactly the behaviour it had, whatever the runtime's
     * {@code LockListener} makes of a pending interrupt.
     *
     * @param <T> what the read returns
     * @param jobName the job name shown in EDT's progress UI
     * @param target what the deadline sentence names
     * @param timeoutMs how long the CALLER waits
     * @param read the manager read to run
     * @param runWhenInterrupted {@code true} to take and restore a pending interrupt so the read
     *     still runs; {@code false} to let it surface as {@link BoundedJob.Outcome#INTERRUPTED}
     * @return the bounded read, never {@code null}
     */
    public static <T> BoundedRead<T> readBounded(String jobName, String target, long timeoutMs,
        IApplicationRead<T> read, boolean runWhenInterrupted)
    {
        return readBounded(jobName, target, timeoutMs, read, runWhenInterrupted, McpJobs::schedule);
    }

    /**
     * Same bounded read, notifying {@code completion} when the JOB ends rather than when the
     * caller stops waiting.
     *
     * <p>For a caller holding an unattended-safety guard — an armed dialog suppressor, an
     * auto-confirmer window — that must outlive an abandoned read: the read keeps running after
     * the deadline, and a guard released at the deadline leaves the dialog it was raised for with
     * nobody to answer. Pair it with {@link BoundedJob.DeferredCleanup}, exactly as
     * {@code StandaloneServerSupport} does.
     *
     * @param <T> what the read returns
     * @param jobName the job name shown in EDT's progress UI
     * @param target what the deadline sentence names
     * @param timeoutMs how long the CALLER waits; zero or less is refused without scheduling, and
     *     {@code completion} then runs before this returns
     * @param read the manager read to run
     * @param completion invoked exactly once when the job reaches its terminal state (or, for a
     *     read that was never scheduled, before this method returns)
     * @return the bounded read, never {@code null}
     */
    public static <T> BoundedRead<T> readBounded(String jobName, String target, long timeoutMs,
        IApplicationRead<T> read, Runnable completion)
    {
        return readBounded(jobName, target, timeoutMs, read, true, McpJobs::schedule, completion);
    }

    /**
     * Same bounded read with the job SCHEDULER supplied — the seam a test uses to drive the one
     * outcome a real job manager cannot be made to produce on demand: a schedule refused because
     * EDT is shutting down.
     *
     * @param <T> what the read returns
     * @param jobName the job name shown in EDT's progress UI
     * @param target what the deadline sentence names
     * @param timeoutMs how long the CALLER waits
     * @param read the manager read to run
     * @param runWhenInterrupted whether a pending interrupt is taken so the read still runs
     * @param scheduler how the job reaches the job manager
     * @return the bounded read, never {@code null}
     */
    static <T> BoundedRead<T> readBounded(String jobName, String target, long timeoutMs, // NOSONAR one argument per independent concern; a parameter object would only rename them
        IApplicationRead<T> read, boolean runWhenInterrupted, BoundedJob.IJobScheduler scheduler)
    {
        return readBounded(jobName, target, timeoutMs, read, runWhenInterrupted, scheduler, null);
    }

    /**
     * The one implementation behind every {@code readBounded} overload.
     *
     * @param <T> what the read returns
     * @param jobName the job name shown in EDT's progress UI
     * @param target what the deadline sentence names
     * @param timeoutMs how long the CALLER waits
     * @param read the manager read to run
     * @param runWhenInterrupted whether a pending interrupt is taken so the read still runs
     * @param scheduler how the job reaches the job manager
     * @param completion job-terminal callback, or {@code null}
     * @return the bounded read, never {@code null}
     */
    static <T> BoundedRead<T> readBounded(String jobName, String target, long timeoutMs, // NOSONAR one argument per independent concern; a parameter object would only rename them
        IApplicationRead<T> read, boolean runWhenInterrupted, BoundedJob.IJobScheduler scheduler,
        Runnable completion)
    {
        if (timeoutMs <= 0L)
        {
            // An exhausted budget must not SCHEDULE. BoundedJob clamps its join to 1 ms, but the
            // job itself still starts, and none of these reads is side-effect-free (see the class
            // comment): a 1 ms bound would bind up to a hundred sockets looking for a debug port,
            // persist the winner, or clear a stored default - and then be abandoned. Not asking is
            // the only way to leave the state alone.
            runCompletion(jobName, completion);
            return new BoundedRead<>(null, null, BoundedJob.Outcome.NOT_RUN,
                exhaustedBudgetFailure(target));
        }
        // A caller that arrives ALREADY interrupted must still RUN the read and leave still
        // interrupted. Read off org.eclipse.core.jobs 3.15.700 as shipped with EDT 2026.2:
        // Semaphore.acquire(long) first throws InterruptedException whenever Thread.interrupted
        // reports a pending interrupt, and JobManager.join rethrows that only when
        // LockManager.canBlock() — with a UILockListener installed that is true on every thread
        // but the UI one, while a runtime whose listener answers false (the headless test runtime
        // is one) swallows it and waits out the deadline instead, because the semaphore has by
        // then CLEARED the flag. So what the flag decides is platform-dependent; what is NOT is
        // that taking it here guarantees the read runs and the finally guarantees the caller's own
        // interruption checks stay armed.
        boolean interruptedOnEntry = runWhenInterrupted && Thread.interrupted();
        try
        {
            AtomicReference<T> value = new AtomicReference<>();
            BoundedJob.Result result;
            try
            {
                result = BoundedJob.run(jobName, timeoutMs, monitor -> value.set(read.read()),
                    completion, scheduler);
            }
            catch (IllegalStateException e)
            {
                // JobManager.scheduleInternal refuses every schedule once the job manager has been
                // shut down, and BoundedJob rethrows it. Before the read moved onto a Job this
                // call simply worked, so it must not now come out as an unhandled throw from a
                // shutting-down EDT: it is one more read that did not conclude, with its own
                // sentence, because no retry can help until EDT is running again.
                Log.error("Bounded application read could not be scheduled: " + jobName, e); //$NON-NLS-1$
                return new BoundedRead<>(null, null, BoundedJob.Outcome.NOT_RUN,
                    jobManagerUnavailableFailure(target));
            }
            if (result.getOutcome() != BoundedJob.Outcome.COMPLETED)
            {
                // NOT_RUN lands here too: a read that never entered the work measured nothing.
                return new BoundedRead<>(null, null, result.getOutcome(),
                    lookupDeadlineFailure(target, timeoutMs, result));
            }
            return new BoundedRead<>(value.get(), result.getFailure(), result.getOutcome(), null);
        }
        finally
        {
            if (interruptedOnEntry)
            {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Runs a job-terminal callback for a read that never reached the job manager, with the same
     * "a notification must not damage the caller" guard {@link BoundedJob} applies to its own.
     *
     * @param jobName the job that was not scheduled, for the log line
     * @param completion the callback, or {@code null}
     */
    private static void runCompletion(String jobName, Runnable completion)
    {
        if (completion == null)
        {
            return;
        }
        try
        {
            completion.run();
        }
        catch (RuntimeException | Error e) // NOSONAR the guard release must not replace the answer
        {
            Log.error("Bounded application read completion callback failed: " //$NON-NLS-1$
                + jobName, e);
        }
    }

    /**
     * The diagnosis for a read a caller asked for with NO time left. Deliberately not a deadline
     * sentence: the deadline was already gone when the call arrived, so the read was never
     * scheduled and — unlike every abandoned read here — it cannot have touched EDT's state.
     *
     * @param target what the sentence names, e.g. "the EDT application list for project 'P'"
     * @return the diagnosis sentence, never {@code null}
     */
    public static String exhaustedBudgetFailure(String target)
    {
        return target + " was not started: the caller had no time left to wait for it, and " //$NON-NLS-1$
            + "starting a read it would abandon immediately can still change EDT's stored state, " //$NON-NLS-1$
            + "so nothing was read and nothing was changed"; //$NON-NLS-1$
    }

    /**
     * The diagnosis for a read that could not even be SCHEDULED because EDT's background job
     * manager is shutting down. Kept apart from every deadline wording: no deadline expired, the
     * work never existed, and the only thing that changes the answer is EDT running again.
     *
     * @param target what the sentence names, e.g. "the EDT application list for project 'P'"
     * @return the diagnosis sentence, never {@code null}
     */
    public static String jobManagerUnavailableFailure(String target)
    {
        return target + " could not be started: EDT's background job manager has been shut down " //$NON-NLS-1$
            + "(EDT is stopping), so no application read can run until EDT is restarted"; //$NON-NLS-1$
    }

    /**
     * The established per-{@link BoundedJob.Outcome} wording for an application read that did not
     * conclude. Shared so that every bounded application read diagnoses itself the same way — and
     * so that none of them can word a deadline as a measured "not found".
     *
     * @param target what the sentence names, e.g. "the EDT application lookup for application 'X'"
     * @param timeoutMs the deadline that expired
     * @param result the bounded outcome (never {@link BoundedJob.Outcome#COMPLETED} here)
     * @return the diagnosis sentence, never {@code null}
     */
    public static String lookupDeadlineFailure(String target, long timeoutMs, BoundedJob.Result result)
    {
        String deadline = timeoutMs % 1000L == 0L
            ? (timeoutMs / 1000L) + "s" : timeoutMs + "ms"; //$NON-NLS-1$ //$NON-NLS-2$
        if (result.getOutcome() == BoundedJob.Outcome.TIMED_OUT)
        {
            // What wedges these reads is a MONITOR inside EDT's application registry, so a repeat
            // of the same read queues behind the same holder and blocks exactly as long - and
            // parks one more Eclipse worker thread doing it. Saying only "retry" would therefore
            // send the caller into the one loop that cannot end; the restart has to be named.
            return target + " did not finish within " //$NON-NLS-1$
                + deadline + " and may still be running, so it may yet change EDT's stored state; " //$NON-NLS-1$
                + "an immediate retry queues behind the same wedge, and if it keeps expiring EDT " //$NON-NLS-1$
                + "has to be restarted"; //$NON-NLS-1$
        }
        if (result.getOutcome() == BoundedJob.Outcome.INTERRUPTED)
        {
            return "the wait for " + target //$NON-NLS-1$
                + " was interrupted and the lookup may still be running"; //$NON-NLS-1$
        }
        if (result.getOutcome() == BoundedJob.Outcome.TIMED_OUT_BEFORE_START)
        {
            // Cancelling it at the start line is what kept it from running, so NOTHING was read
            // and nothing is in flight. The old wording sent the caller to wait for "a responsive
            // Job queue", a condition that cannot produce this outcome for a rule-less job.
            return target + " did not start within " //$NON-NLS-1$
                + deadline + " and was cancelled before it began, so it read nothing and changed " //$NON-NLS-1$
                + "nothing; retrying is safe"; //$NON-NLS-1$
        }
        return target + " never ran: it left EDT's background job queue without entering the " //$NON-NLS-1$
            + "work, so something other than this call's deadline cancelled it and nothing was " //$NON-NLS-1$
            + "read"; //$NON-NLS-1$
    }

    /**
     * The {@code target} phrase naming one application lookup.
     *
     * @param applicationId the application id being looked up
     * @return the phrase for {@link #lookupDeadlineFailure}
     */
    public static String applicationTarget(String applicationId)
    {
        return "the EDT application lookup for application '" + applicationId + "'"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String projectName(IProject project)
    {
        return project == null ? "<null>" : project.getName(); //$NON-NLS-1$
    }

    /**
     * Outcome of one bounded {@link IApplicationManager} read: the manager's answer, the failure it
     * raised, or the sentence saying the caller's deadline expired first.
     *
     * <p>Check {@link #concluded()} first. A read that did NOT conclude says nothing about the
     * application — it is "unknown", not "absent" — and {@link #valueOrRethrow()} refuses to hand
     * out a value for it rather than let a deadline pass for a measured not-found.
     *
     * @param <T> what the read returns
     */
    public static final class BoundedRead<T>
    {
        private final T value;
        private final Throwable failure;
        private final BoundedJob.Outcome outcome;
        private final String deadlineFailure;

        BoundedRead(T value, Throwable failure, BoundedJob.Outcome outcome, String deadlineFailure)
        {
            this.value = value;
            this.failure = failure;
            this.outcome = outcome;
            this.deadlineFailure = deadlineFailure;
        }

        /**
         * A read that produced no value: it raised {@code failure}, or the caller's deadline
         * ({@code deadlineFailure}) came first. {@link #valueOrRethrow()} never hands out a value
         * for it, so the empty slot is unreachable rather than a stand-in for "absent".
         */
        static <T> BoundedRead<T> withoutValue(Throwable failure, BoundedJob.Outcome outcome, String deadlineFailure)
        {
            return new BoundedRead<>(null, failure, outcome, deadlineFailure);
        }

        /** @return {@code true} when the read returned or raised before the deadline. */
        public boolean concluded()
        {
            return deadlineFailure == null;
        }

        /** @return how the bounded run ended; {@code COMPLETED} exactly when {@link #concluded()}. */
        public BoundedJob.Outcome outcome()
        {
            return outcome;
        }

        /**
         * Whether the caller's WAIT was interrupted rather than its deadline expiring.
         *
         * <p>A caller that already distinguishes "cut short" from "failed" needs this: an
         * interrupted wait is the caller's own doing and nothing failed, so blaming it on an
         * EDT failure would send the reader to a log entry nobody wrote.
         *
         * @return {@code true} only for {@link BoundedJob.Outcome#INTERRUPTED}
         */
        public boolean interrupted()
        {
            return outcome == BoundedJob.Outcome.INTERRUPTED;
        }

        /** @return the deadline diagnosis, or {@code null} when the read {@link #concluded()}. */
        public String deadlineFailure()
        {
            return deadlineFailure;
        }

        /** @return what the read raised, or {@code null} when it returned or did not conclude. */
        public Throwable failure()
        {
            return failure;
        }

        /**
         * @return the manager's answer
         * @throws IllegalStateException when the read did not conclude — the caller must branch on
         *     {@link #concluded()} first, because there is no value to stand in for a deadline
         */
        public T valueOrRethrow()
        {
            if (deadlineFailure != null)
            {
                throw new IllegalStateException(deadlineFailure);
            }
            if (failure instanceof RuntimeException)
            {
                // The manager's own ApplicationException, surfaced exactly as the unbounded call
                // surfaced it — a raised read is a conclusion, not a deadline.
                throw (RuntimeException)failure;
            }
            if (failure != null)
            {
                throw new IllegalStateException(failure);
            }
            return value;
        }
    }

    /**
     * The dependent-project queries the application tools need, behind a seam so a test can drive
     * the resolution without a live EDT. The production instance is {@link #EDT_DEPENDENT_PROJECTS}.
     */
    public interface DependentProjects
    {
        /** @return whether the project is an extension or external-objects project */
        boolean isDependent(IProject project);

        /**
         * @return whether the project cannot be classified as dependent or not (no runtime project and its
         *         natures cannot be read), so a caller about to write must refuse instead of guessing
         */
        default boolean isClassificationUnknown(IProject project)
        {
            return false;
        }

        /** @return whether the project is a loaded external-objects project (dependent, not an extension) */
        boolean isExternalObjects(IProject project);

        /** @return the runtime base project, or {@code null} when it does not resolve */
        IProject baseOf(IProject project);

        /** @return whether the project's manifest declares a base project */
        ExtensionOriginUtils.DeclaredBaseProject declaredBase(IProject project);

        /** @return the base project name the manifest declares, or {@code null} */
        String declaredBaseName(IProject project);
    }

    /** {@link DependentProjects} backed by {@link ExtensionOriginUtils}. */
    public static final DependentProjects EDT_DEPENDENT_PROJECTS = new DependentProjects()
    {
        @Override
        public boolean isDependent(IProject project)
        {
            return ExtensionOriginUtils.isDependentProject(project);
        }

        @Override
        public boolean isClassificationUnknown(IProject project)
        {
            return ExtensionOriginUtils.isClassificationUnknown(project);
        }

        @Override
        public boolean isExternalObjects(IProject project)
        {
            return ExtensionOriginUtils.isExternalObjectsProject(project);
        }

        @Override
        public IProject baseOf(IProject project)
        {
            return ExtensionOriginUtils.resolveBaseProject(project);
        }

        @Override
        public ExtensionOriginUtils.DeclaredBaseProject declaredBase(IProject project)
        {
            return ExtensionOriginUtils.readDeclaredBaseProject(project);
        }

        @Override
        public String declaredBaseName(IProject project)
        {
            return ExtensionOriginUtils.declaredBaseProjectName(project);
        }
    };

    /** Output key naming the base project whose applications a dependent project resolved to. */
    public static final String KEY_INHERITED_FROM_PROJECT = "inheritedFromProject"; //$NON-NLS-1$

    /**
     * The applications a project resolves to: its own, or - for a dependent project that has none -
     * those of its base project. This is the one rule {@code get_applications} and the tools that
     * address an application ({@code infobase_sessions}, {@code update_database},
     * {@code get_event_log}) share.
     *
     * @param applications the listing; {@code null} when the read did not conclude
     * @param applicationsProject the project that supplied {@code applications}
     * @param inheritedFromProject the base project name when inherited, otherwise {@code null}
     * @param deadlineFailure the deadline diagnosis, or {@code null} when both listings concluded
     */
    public static record InheritedApplications(List<IApplication> applications,
        IProject applicationsProject, String inheritedFromProject, String deadlineFailure)
    {
        /** @return {@code true} when every listing concluded inside its deadline */
        public boolean concluded()
        {
            return deadlineFailure == null;
        }
    }

    /**
     * Lists the project's own applications and, when it has none and has an open base project, the
     * base project's. Each listing is bounded separately; an unconcluded one is reported through
     * {@link InheritedApplications#deadlineFailure()}, never as an empty list.
     *
     * @param manager the application manager (never {@code null})
     * @param project the named project
     * @param timeoutMs the caller-side deadline of each listing
     * @param dependents how the base project is found
     * @return the resolved applications; for no applications at all, the named project's empty list
     */
    public static InheritedApplications listApplicationsInheriting(IApplicationManager manager,
        IProject project, long timeoutMs, DependentProjects dependents)
    {
        BoundedRead<List<IApplication>> own = getApplicationsBounded(manager, project, timeoutMs);
        if (!own.concluded())
        {
            return new InheritedApplications(null, project, null, own.deadlineFailure());
        }
        List<IApplication> ownApplications = own.valueOrRethrow();
        if (ownApplications != null && !ownApplications.isEmpty())
        {
            return new InheritedApplications(ownApplications, project, null, null);
        }
        IProject base = dependents.baseOf(project);
        return listBaseApplications(manager, project, timeoutMs, ownApplications, base);
    }

    private static InheritedApplications listBaseApplications(IApplicationManager manager, IProject project, long timeoutMs,
        List<IApplication> ownApplications, IProject base)
    {
        if (base != null && base.exists() && base.isOpen())
        {
            BoundedRead<List<IApplication>> inherited = getApplicationsBounded(manager, base, timeoutMs);
            if (!inherited.concluded())
            {
                return new InheritedApplications(null, base, null, inherited.deadlineFailure());
            }
            List<IApplication> baseApplications = inherited.valueOrRethrow();
            if (baseApplications != null && !baseApplications.isEmpty())
            {
                return new InheritedApplications(baseApplications, base, base.getName(), null);
            }
        }
        return new InheritedApplications(ownApplications, project, null, null);
    }

    /**
     * The project that owns the applications of the requested project.
     *
     * @param project the project whose applications are addressed; the base project on inheritance
     * @param inheritedFromProject the base project name when the request was redirected, else {@code null}
     * @param errorJson the refusal to return verbatim, or {@code null} on success
     * @param applications the owner's applications as listed while resolving it, or {@code null} when none
     *     were read (a configuration project, a refusal)
     */
    public static record ApplicationOwner(IProject project, String inheritedFromProject, String errorJson,
        List<IApplication> applications)
    {
        /**
         * An owner without the listing it was resolved from (a configuration project reads none).
         *
         * @param project the owning project, or {@code null} on a refusal
         * @param inheritedFromProject the base project name when redirected, else {@code null}
         * @param errorJson the refusal, or {@code null}
         */
        public ApplicationOwner(IProject project, String inheritedFromProject, String errorJson)
        {
            this(project, inheritedFromProject, errorJson, null);
        }

        /** @return {@code true} when an owner resolved */
        public boolean ok()
        {
            return errorJson == null;
        }
    }

    /**
     * Finds the project that owns the applications a request addresses. A configuration project
     * owns its own, with no read. A dependent project (extension, external objects) that has none
     * resolves to its base project - the rule {@code get_applications} applies - and a dependent
     * project whose base cannot supply applications is refused with the reason, so the caller never
     * meets a bare "no default application" about a project that cannot have one.
     *
     * @param manager the application manager (never {@code null})
     * @param project the requested open project
     * @param timeoutMs the caller-side deadline of each listing
     * @param nothingDone the caller's sentence saying what it did NOT do (no trailing period)
     * @param dependents how dependent projects and their base are found
     * @return the owner, or the refusal to return verbatim
     */
    public static ApplicationOwner resolveApplicationOwner(IApplicationManager manager, IProject project,
        long timeoutMs, String nothingDone, DependentProjects dependents)
    {
        if (!dependents.isDependent(project))
        {
            return new ApplicationOwner(project, null, null);
        }
        String name = projectName(project);
        InheritedApplications found;
        try
        {
            found = listApplicationsInheriting(manager, project, timeoutMs, dependents);
        }
        catch (ApplicationException e)
        {
            Log.error("Could not list the applications of dependent project " + name, e); //$NON-NLS-1$
            return refusedOwner("Could not list the applications of project '" + name //$NON-NLS-1$
                + "' or of its base project: " + e.getMessage() + ". " + nothingDone //$NON-NLS-1$ //$NON-NLS-2$
                + ". Retry once EDT is responsive."); //$NON-NLS-1$
        }
        if (!found.concluded())
        {
            return refusedOwner(found.deadlineFailure() + ". " + nothingDone //$NON-NLS-1$
                + ", and this says nothing about whether project '" + name //$NON-NLS-1$
                + "' or its base project has applications. Retry once EDT is responsive."); //$NON-NLS-1$
        }
        if (found.inheritedFromProject() != null)
        {
            return new ApplicationOwner(found.applicationsProject(), found.inheritedFromProject(), null,
                found.applications());
        }
        if (found.applications() != null && !found.applications().isEmpty())
        {
            return new ApplicationOwner(project, null, null, found.applications());
        }
        return refusedOwner(noApplicationsReason(project, dependents) + " " + nothingDone + "."); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The refusal for a dependent project whose own listing and base listing both concluded empty,
     * for a caller that already holds those listings ({@link #listApplicationsInheriting}) and must
     * not read them a second time.
     *
     * @param project the requested dependent project
     * @param nothingDone the caller's sentence saying what it did NOT do (no trailing period)
     * @param dependents how the base project is found
     * @return the error JSON to return verbatim
     */
    public static String noApplicationsRefusal(IProject project, String nothingDone,
        DependentProjects dependents)
    {
        return refusedOwner(noApplicationsReason(project, dependents) + " " + nothingDone + ".").errorJson(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static ApplicationOwner refusedOwner(String message)
    {
        return new ApplicationOwner(null, null, ToolResult.error(message).toJson());
    }

    /** Why a dependent project with no applications of its own resolved none through its base. */
    private static String noApplicationsReason(IProject project, DependentProjects dependents)
    {
        String name = projectName(project);
        IProject base = dependents.baseOf(project);
        if (base == null)
        {
            ExtensionOriginUtils.DeclaredBaseProject declaration = dependents.declaredBase(project);
            switch (declaration == null ? ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE : declaration)
            {
                case NONE:
                    return PROJECT_2 + name + "' is an extension/external-objects project that is not " //$NON-NLS-1$
                        + "linked to any base configuration project and has no applications of its own. " //$NON-NLS-1$
                        + "Link it to a base project in EDT, or pass the base configuration project name."; //$NON-NLS-1$
                case DECLARED:
                    String declared = dependents.declaredBaseName(project);
                    return PROJECT_2 + name + "' is linked to base project " //$NON-NLS-1$
                        + (declared == null ? "(named in its manifest)" : "'" + declared + "'") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        + " but EDT has not resolved it: that project is closed, missing from the " //$NON-NLS-1$
                        + "workspace, or still loading (for example while EDT restarts). Open it or " //$NON-NLS-1$
                        + "retry once it is loaded."; //$NON-NLS-1$
                default:
                    return THE_BASE_PROJECT_OF + name + "' could not be determined (its " //$NON-NLS-1$
                        + "DT-INF/PROJECT.PMF manifest is missing or unreadable) and the project has no " //$NON-NLS-1$
                        + "applications of its own. Retry once the project has settled, or pass the " //$NON-NLS-1$
                        + "base configuration project name."; //$NON-NLS-1$
            }
        }
        return explainBaseAvailability(name, base);
    }

    private static String explainBaseAvailability(String name, IProject base)
    {
        if (!base.exists() || !base.isOpen())
        {
            return "Base project '" + base.getName() + "' of '" + name + "' is " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + (base.exists() ? "closed" : "missing from the workspace") //$NON-NLS-1$ //$NON-NLS-2$
                + ", so its applications cannot be read. Open it and retry."; //$NON-NLS-1$
        }
        return "Neither project '" + name + "' nor its base project '" + base.getName() //$NON-NLS-1$ //$NON-NLS-2$
            + "' has applications. get_applications lists them; create_infobase on '" //$NON-NLS-1$
            + base.getName() + "' adds one."; //$NON-NLS-1$
    }

    /**
     * The name of the runtime-resolved, OPEN base project of a dependent project, or {@code null} when
     * there is none. A base named only by the manifest is not a base here: it proves nothing about the
     * project EDT would act through.
     *
     * @param project the dependent project
     * @param dependents how the base project is found
     * @return the open base project's name, or {@code null}
     */
    public static String runtimeBaseName(IProject project, DependentProjects dependents)
    {
        IProject base = dependents.baseOf(project);
        return base != null && base.exists() && base.isOpen() ? base.getName() : null;
    }

    /**
     * The first not-ready verdict of the requested project and then of its base project, naming the one
     * that is not ready; with no base project the plain verdict of the project is returned unchanged.
     *
     * @param projectName the requested project
     * @param baseProject its base project, or {@code null}
     * @param state the readiness check of a project name ({@code null} = ready)
     * @return the refusal text, or {@code null} when both are ready
     */
    public static String notReadyRefusal(String projectName, String baseProject, UnaryOperator<String> state)
    {
        boolean related = baseProject != null && !baseProject.equals(projectName);
        String own = state.apply(projectName);
        if (own != null)
        {
            return related ? PROJECT_2 + projectName + "': " + own : own; //$NON-NLS-1$
        }
        if (related)
        {
            String inherited = state.apply(baseProject);
            if (inherited != null)
            {
                return "Base project '" + baseProject + "' of '" + projectName + "': " + inherited; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            }
        }
        return null;
    }

    /**
     * The application target a request was routed to, pinned when it was routed so that it can be
     * confirmed again after every wait. This is the ONE re-check the application tools
     * ({@code update_database}, {@code infobase_sessions}, {@code get_event_log}) run.
     *
     * <h2>What is pinned, and when</h2>
     * <ul>
     *   <li>BEFORE the first wait - the first bounded listing of the applications included -
     *       {@link #capture} pins the requested project, its kind (configuration / extension / external
     *       objects) and its runtime base.</li>
     *   <li>{@link #owner(ApplicationOwner, Supplier)} adds the owner that first listing resolved ("own
     *       applications first"). An owner inherited from any project but the base pinned before the listing
     *       means the link changed while the applications were being listed, and is refused.</li>
     *   <li>{@link #application(String, Supplier)} adds the application and HOW it was chosen: named by the
     *       caller, or selected by a rule (the default application, the only application). A rule is run
     *       again after every wait and must select the same application.</li>
     * </ul>
     *
     * <h2>The invariant</h2>
     * A tool calls {@link #recheck(UnaryOperator)} after its LAST wait - a consent prompt, the update job
     * queue, a lock, a bounded application read, a session listing, a server stop - and immediately before
     * its FIRST side effect, and again before every later effect that a wait separates from the previous
     * check. Nothing the routing saw is trusted across a wait: the requested project must still be open and
     * of the same kind, its runtime base must still be the one pinned before the first listing, the owner of
     * the application must re-resolve to the same project, the application must still be among the owner's
     * applications and still be the one the selection rule picks, and the requested project and the base
     * must be ready. Any change, and any check that cannot run, is a refusal (fail closed); the caller
     * returns it without acting. {@link #recheckWithoutRead} confirms all of it without reading again: for
     * the first owner read itself, and for a point that only a wait of the confirmation sequence (below)
     * separates from the last {@link #recheck}.
     *
     * <h2>What no re-check can close</h2>
     * EDT has no lock or snapshot over project links, natures or its application registry, and the owner
     * and the selection can only be confirmed by reading (a bounded wait). The reads therefore run first
     * and every non-blocking check follows them. What remains is (a) the time between the last non-blocking
     * check and the platform call that acts ({@code IApplicationManager.update}, an {@code ibcmd} process);
     * (b) inside one owner read, the time between the listing of the project's own applications and the
     * listing of its base's - EDT offers no atomic read of both; (c) a confirmation that itself blocks -
     * the owner read, the directory probe of the branch binding, arming the update dialog auto-confirmer on
     * the UI thread - cannot be the last one twice: the caller runs them in that order and follows them with
     * {@link #recheckWithoutRead}, so only the application listing is not read a second time behind the
     * (bounded) probe and arming. None of these windows contains a consent, queue, lock, process or server
     * wait.
     */
    public static final class PinnedTarget
    {
        private final String requestedProject;
        private final IProject project;
        private final DependentProjects dependents;
        private final boolean dependent;
        private final boolean externalObjects;
        private final String routedBase;
        private final boolean requireBase;
        private String inheritedFromProject;
        private Supplier<ApplicationOwner> ownerReader;
        private ApplicationOwner lastOwner;
        private String applicationId;
        private Supplier<String> selection;
        private String lastSelected;

        private PinnedTarget(String requestedProject, IProject project, DependentProjects dependents, // NOSONAR the routing facts, captured together
            boolean dependent, boolean externalObjects, String routedBase, boolean requireBase)
        {
            this.requestedProject = requestedProject;
            this.project = project;
            this.dependents = dependents;
            this.dependent = dependent;
            this.externalObjects = externalObjects;
            this.routedBase = routedBase;
            this.requireBase = requireBase;
        }

        /**
         * Captures what the routing of a request sees, BEFORE the owner of the application is read.
         *
         * @param requestedProject the project name the caller passed
         * @param project the open requested project, or {@code null} when it is missing or closed
         * @param dependents how dependent projects and their base are found
         * @param requireBase {@code true} when a dependent project needs a resolved base even with
         *     applications of its own (an update goes through the base); {@code false} when only an
         *     inherited application needs it
         * @return the pinned target
         */
        public static PinnedTarget capture(String requestedProject, IProject project, DependentProjects dependents,
            boolean requireBase)
        {
            boolean dependent = project != null && dependents.isDependent(project);
            boolean externalObjects = dependent && dependents.isExternalObjects(project);
            String routedBase = dependent ? runtimeBaseName(project, dependents) : null;
            return new PinnedTarget(requestedProject, project, dependents, dependent, externalObjects, routedBase,
                requireBase);
        }

        /**
         * Records the owner the first read resolved, and how to resolve it again. That first read is a wait
         * too: a caller follows it with {@link #recheckWithoutRead}, which confirms it against what
         * {@link #capture} pinned before it.
         *
         * @param resolved the owner as first resolved; {@code null} when none was read yet (the read-free
         *     re-check then fails closed)
         * @param reader re-resolves the owner of the requested project (a wait of the re-check)
         */
        public void owner(ApplicationOwner resolved, Supplier<ApplicationOwner> reader)
        {
            this.lastOwner = resolved != null && resolved.ok() ? resolved : null;
            this.inheritedFromProject = lastOwner == null ? null : lastOwner.inheritedFromProject();
            this.ownerReader = reader;
        }

        /** @param id the application the caller NAMED, once resolved ({@code null} = not checked) */
        public void application(String id)
        {
            application(id, null);
        }

        /**
         * Records the application the request acts on and the rule that chose it. An application the
         * caller did not name - the default application, the only application of the project - is whatever
         * the rule picks at the moment it runs, so the rule runs again in every {@link #recheck} and a
         * different (or no) pick is a refusal: a fresh call would act on another application.
         *
         * @param id the application the request acts on
         * @param rule runs the selection again and returns the id it picks now, {@code null} for none (a
         *     wait of the re-check); {@code null} when the caller named the application
         */
        public void application(String id, Supplier<String> rule)
        {
            this.applicationId = id;
            this.selection = rule;
            this.lastSelected = id;
        }

        /** @return the project name the caller passed, as pinned at routing */
        public String requestedProject()
        {
            return requestedProject;
        }

        /** @return whether the requested project was a dependent (extension / external-objects) project */
        public boolean dependent()
        {
            return dependent;
        }

        /** @return whether the requested project was an external-objects project */
        public boolean externalObjects()
        {
            return externalObjects;
        }

        /** @return the runtime-resolved open base seen when routed, or {@code null} */
        public String routedBase()
        {
            return routedBase;
        }

        /** @return the base project the application was inherited from, or {@code null} */
        public String inheritedFromProject()
        {
            return inheritedFromProject;
        }

        /**
         * The re-check of the invariant (see the class comment).
         *
         * @param state the readiness check of a project name ({@code null} = ready), or {@code null} for a
         *     caller that does not gate on readiness
         * @return the refusal sentence (the caller appends what it did not do), or {@code null} when the
         *     target is unchanged and ready
         */
        public String recheck(UnaryOperator<String> state)
        {
            return run(state, true);
        }

        /**
         * The same re-check without its reads: the owner and the selection of the LAST read stand for them.
         * For the first owner read itself (pinned base, kind and readiness against what was just listed), and
         * for a point that only a bounded wait of the confirmation sequence - the branch binding probe, arming
         * the update dialog auto-confirmer, during which the owner must not be read - separates from the last
         * {@link #recheck}: everything else - project open, kind, base, application id, readiness - is
         * confirmed again. Fails closed when no owner was read.
         *
         * @param state the readiness check of a project name ({@code null} = ready), or {@code null}
         * @return the refusal sentence, or {@code null} when the target is unchanged and ready
         */
        public String recheckWithoutRead(UnaryOperator<String> state)
        {
            return run(state, false);
        }

        private String run(UnaryOperator<String> state, boolean readAgain)
        {
            try
            {
                return check(state, readAgain);
            }
            catch (RuntimeException e)
            {
                Log.error("Error re-checking the application target of " + requestedProject, e); //$NON-NLS-1$
                return "The target of '" + requestedProject + "' could not be checked again (" //$NON-NLS-1$ //$NON-NLS-2$
                    + e.getClass().getSimpleName() + "), so it cannot be confirmed."; //$NON-NLS-1$
            }
        }

        private String check(UnaryOperator<String> state, boolean readAgain)
        {
            // The waits of the check run first: everything after them is non-blocking.
            if (readAgain)
            {
                runReads();
            }
            if (project == null || !project.exists() || !project.isOpen())
            {
                return PROJECT_2 + requestedProject + "' is no longer open, so the target cannot be confirmed."; //$NON-NLS-1$
            }
            boolean nowDependent = dependents.isDependent(project);
            if (nowDependent != dependent || (dependent && dependents.isExternalObjects(project) != externalObjects))
            {
                return "The kind of project '" + requestedProject + "' (configuration, extension or " //$NON-NLS-1$ //$NON-NLS-2$
                    + "external objects) changed while the call was waiting; call again."; //$NON-NLS-1$
            }
            if (!dependent)
            {
                return independentRefusal(state);
            }
            String fresh = runtimeBaseName(project, dependents);
            boolean baseNeeded = inheritedFromProject != null || requireBase;
            String baseRefusal = baseRefusal(fresh, baseNeeded);
            if (baseRefusal != null)
            {
                return baseRefusal;
            }
            String ownerRefusal = ownerRefusal(lastOwner);
            if (ownerRefusal != null)
            {
                return ownerRefusal;
            }
            String reselected = selectionRefusal();
            if (reselected != null)
            {
                return reselected;
            }
            if (state == null)
            {
                return null;
            }
            return notReadyRefusal(requestedProject, baseNeeded ? fresh : null, state);
        }

        /** The re-check of a project that was not a dependent one when routed. */
        private String independentRefusal(UnaryOperator<String> state)
        {
            if (inheritedFromProject != null)
            {
                // The applications came from a base, yet the project was not a dependent one when routed.
                return "The kind of project '" + requestedProject + "' (configuration, extension or " //$NON-NLS-1$ //$NON-NLS-2$
                    + "external objects) was not confirmed when its applications were read from base project '" //$NON-NLS-1$
                    + inheritedFromProject + "'; call again."; //$NON-NLS-1$
            }
            String reselected = selectionRefusal();
            if (reselected != null)
            {
                return reselected;
            }
            return state == null ? null : notReadyRefusal(requestedProject, null, state);
        }

        /** Why the dependent project's base no longer confirms the target, or {@code null} when it does. */
        private String baseRefusal(String fresh, boolean baseNeeded)
        {
            if (fresh == null && baseNeeded)
            {
                return THE_BASE_PROJECT_OF + requestedProject + "' could not be resolved (EDT may still be " //$NON-NLS-1$
                    + "loading it, or the base project is closed), so the target cannot be confirmed."; //$NON-NLS-1$
            }
            if (inheritedFromProject != null && !inheritedFromProject.equals(routedBase))
            {
                // The base pinned BEFORE the first listing decides: applications listed from another project
                // mean the link changed during that listing, however consistent everything looks since.
                return THE_BASE_PROJECT_OF + requestedProject + "' was " //$NON-NLS-1$
                    + (routedBase == null ? "not resolved" : "'" + routedBase + "'") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + " when the call was routed, but its applications were read from '" + inheritedFromProject //$NON-NLS-1$
                    + "': the link changed while they were being listed; call again."; //$NON-NLS-1$
            }
            if (fresh != null && routedBase != null && !routedBase.equals(fresh))
            {
                return THE_BASE_PROJECT_OF + requestedProject + "' changed from '" + routedBase //$NON-NLS-1$
                    + "' to '" + fresh + "' while the call was waiting; call again."; //$NON-NLS-1$ //$NON-NLS-2$
            }
            return null;
        }

        /** The reads of the re-check: the owner, then - for an owner that still resolves - the selection rule. */
        private void runReads()
        {
            if (dependent)
            {
                readOwner();
            }
            if (selection != null && (!dependent || lastOwner != null))
            {
                readSelection();
            }
        }

        /** Resolves the owner again; none is remembered when it cannot be (no reader, a refusal, a throw). */
        private void readOwner()
        {
            lastOwner = null;
            if (ownerReader == null)
            {
                return;
            }
            try
            {
                ApplicationOwner owner = ownerReader.get();
                lastOwner = owner != null && owner.ok() ? owner : null;
            }
            catch (RuntimeException e)
            {
                // A failed read is not "no owner": it proves nothing, so the target is refused.
                Log.error("Error re-resolving the application owner of " + requestedProject, e); //$NON-NLS-1$
            }
        }

        /** Runs the selection rule again; no pick is remembered when it fails. */
        private void readSelection()
        {
            lastSelected = null;
            try
            {
                lastSelected = selection.get();
            }
            catch (RuntimeException e)
            {
                // A rule that could not run selected nothing: the target is refused, never assumed unchanged.
                Log.error("Error re-selecting the application of " + requestedProject, e); //$NON-NLS-1$
            }
        }

        private String selectionRefusal()
        {
            if (selection == null || Objects.equals(applicationId, lastSelected))
            {
                return null;
            }
            return "The application this call selected for project '" //$NON-NLS-1$
                + (inheritedFromProject == null ? requestedProject : inheritedFromProject) + "' was '" //$NON-NLS-1$
                + applicationId + "', but the same selection now gives " //$NON-NLS-1$
                + (lastSelected == null ? "no application (or could not run)" : "'" + lastSelected + "'") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "; call again, or pass applicationId to name the application."; //$NON-NLS-1$
        }

        private String ownerRefusal(ApplicationOwner owner)
        {
            if (owner == null)
            {
                return "The application owner of '" + requestedProject + "' could not be resolved again " //$NON-NLS-1$ //$NON-NLS-2$
                    + "after the wait, so the target infobase cannot be confirmed."; //$NON-NLS-1$
            }
            String now = owner.inheritedFromProject();
            if (!Objects.equals(now, inheritedFromProject))
            {
                return "The application owner of '" + requestedProject + "' changed from " + ownerName(inheritedFromProject) //$NON-NLS-1$ //$NON-NLS-2$
                    + " to " + ownerName(now) + " while the call was waiting; call again."; //$NON-NLS-1$ //$NON-NLS-2$
            }
            if (applicationId != null && owner.applications() != null
                && owner.applications().stream().noneMatch(a -> a != null && applicationId.equals(a.getId())))
            {
                return "Application '" + applicationId + "' is no longer among the applications of project '" //$NON-NLS-1$ //$NON-NLS-2$
                    + (now == null ? requestedProject : now) + "'; call again."; //$NON-NLS-1$
            }
            return null;
        }

        private static String ownerName(String inheritedFrom)
        {
            return inheritedFrom == null ? "the project itself" : "its base project '" + inheritedFrom + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
    }

    /**
     * Marks a tool result that was produced for the base project on behalf of a dependent project:
     * names the base project under {@code inheritedFromProject}, echoes the REQUESTED project under
     * {@code project} when the result carries one, and appends {@code messageNote} to a success
     * {@code message} (once: marking a marked result again changes nothing). A {@code null} base
     * project, or a payload that is not a JSON object, passes through unchanged.
     *
     * @param json the tool result
     * @param requestedProject the project name the caller passed
     * @param baseProject the base project the applications came from, or {@code null}
     * @param messageNote text appended to a success {@code message}, or {@code null}
     * @return the annotated result
     */
    public static String markInherited(String json, String requestedProject, String baseProject,
        String messageNote)
    {
        if (baseProject == null || json == null)
        {
            return json;
        }
        try
        {
            JsonObject object = JsonParser.parseString(json).getAsJsonObject();
            // ToolResult.parse keeps explicit nulls, so a redirected result has the same shape as
            // the one the tool produced.
            ToolResult result = ToolResult.parse(json);
            if (object.has(McpKeys.PROJECT))
            {
                result.put(McpKeys.PROJECT, requestedProject);
            }
            result.put(KEY_INHERITED_FROM_PROJECT, baseProject);
            JsonElement success = object.get("success"); //$NON-NLS-1$
            JsonElement message = object.get(McpKeys.MESSAGE);
            if (messageNote != null && success != null && success.isJsonPrimitive()
                && success.getAsJsonPrimitive().isBoolean() && success.getAsBoolean()
                && message != null && message.isJsonPrimitive()
                && !message.getAsString().contains(messageNote))
            {
                result.put(McpKeys.MESSAGE, message.getAsString() + " " + messageNote); //$NON-NLS-1$
            }
            return result.toJson();
        }
        catch (RuntimeException e) // NOSONAR a result that cannot be annotated is still returned as it was
        {
            return json;
        }
    }

    /**
     * Outcome of resolving an open project + its {@link IApplicationManager}: either
     * the project and manager, or an actionable error JSON. Check {@link #ok()} first;
     * on failure return {@link #errorJson()} verbatim.
     */
    public static final class ManagerResult
    {
        private final IProject project;
        private final IApplicationManager manager;
        private final String errorJson;

        private ManagerResult(IProject project, IApplicationManager manager, String errorJson)
        {
            this.project = project;
            this.manager = manager;
            this.errorJson = errorJson;
        }

        /** @return {@code true} when the project and manager resolved (no error). */
        public boolean ok()
        {
            return errorJson == null;
        }

        /** @return the resolved project (may be {@code null} on a not-found/closed error). */
        public IProject project()
        {
            return project;
        }

        /** @return the resolved application manager, or {@code null} on error. */
        public IApplicationManager manager()
        {
            return manager;
        }

        /** @return the error JSON to return from {@code execute}, or {@code null} on success. */
        public String errorJson()
        {
            return errorJson;
        }
    }
}
