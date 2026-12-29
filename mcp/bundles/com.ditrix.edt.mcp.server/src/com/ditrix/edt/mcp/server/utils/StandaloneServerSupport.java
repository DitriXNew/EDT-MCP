/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.LongConsumer;
import java.util.function.Predicate;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.Status;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.model.IProcess;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;

import com.ditrix.edt.mcp.server.host.Log;
import com.e1c.g5.dt.applications.ApplicationException;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;

/**
 * Reflective access to the EDT WST standalone-server feature, shared by the standalone-server
 * paths of {@code create_infobase} and {@code delete_infobase}.
 *
 * <p>Everything here is resolved REFLECTIVELY (OSGi service lookup by class NAME + {@code Method.invoke}),
 * with NO {@code Require-Bundle}/{@code Import-Package} on the standalone-server bundles. A hard
 * dependency on {@code com.e1c.g5.v8.dt.platform.standaloneserver.wst.core} would make the whole MCP
 * plugin fail to resolve on an EDT where that bundle does not: it needs snakeyaml 1 and a jackson-dataformat-yaml
 * that does too, which only EDT's third-party feature pins (#1677). Reflection keeps the plugin loadable
 * everywhere; the standalone-server paths degrade gracefully with an actionable error when the feature is
 * absent. All call wrappers return {@code null}/{@code false} (never throw) on a missing bundle/service.
 *
 * <p>Method signatures used here are {@code javap}-verified against EDT 2025.2
 * ({@code com.e1c.g5.v8.dt.platform.standaloneserver.wst.core_3.0.0}):
 * {@code IStandaloneServerService#deleteServer(IServer, IProgressMonitor):IStatus},
 * {@code #getServers():List<IServer>}; {@code IServerApplication#getServer():IServer},
 * {@code #getModule():IModule}; {@code StandaloneServerInfobase#getInfobaseId():UUID}.
 */
public final class StandaloneServerSupport
{
    /** Application type id of a standalone (WST) server application. */
    public static final String WST_SERVER_APP_TYPE = "com.e1c.g5.dt.applications.type.wst-server"; //$NON-NLS-1$

    /** Start and stop share this bound because both are self-contained EDT server operations. */
    public static final long SERVER_OPERATION_TIMEOUT_MS = 60_000L;

    /** Hard cap for retaining a start's targeted dialog guard after an inconclusive wait. */
    public static final long INCONCLUSIVE_START_GUARD_CAP_MS = 300_000L;

    /**
     * How long an explicit stop waits for the {@code ibsrv} process to exit after EDT reports
     * the server STOPPED. EDT's own process wait gives up after 6 seconds and then reports
     * STOPPED anyway, so this bound sits well above it.
     */
    public static final long PROCESS_EXIT_TIMEOUT_MS = 20_000L;

    /** How often {@link #awaitProcessExit} re-reads whether the process is still alive. */
    public static final long PROCESS_EXIT_POLL_MS = 250L;

    /**
     * Bound on reading the server process id. EDT's process {@code terminate()} holds the same
     * monitor {@code proceedSessionCleanup} takes for its whole process wait, so the read can
     * block while somebody else is stopping the server.
     */
    public static final long PID_READ_TIMEOUT_MS = 10_000L;

    /** Internal EDT interface matched by name to keep the WST implementation package optional. */
    private static final String STANDALONE_SERVER_PROCESS_INTERFACE =
        "com.e1c.g5.v8.dt.internal.platform.standaloneserver.wst.core.IStandaloneServerProcess"; //$NON-NLS-1$

    /** Symbolic name of the bundle that owns the standalone-server WST service. */
    private static final String WST_CORE_BUNDLE_ID =
        "com.e1c.g5.v8.dt.platform.standaloneserver.wst.core"; //$NON-NLS-1$

    /** FQN of the standalone-server service interface (looked up by NAME in the OSGi registry). */
    private static final String SERVICE_CLASS =
        "com.e1c.g5.v8.dt.platform.standaloneserver.wst.core.IStandaloneServerService"; //$NON-NLS-1$

    /** Symbolic name of the WST server-core bundle (owns {@code ServerPlugin}/{@code ModuleFactory}). */
    private static final String WST_SERVER_CORE_BUNDLE_ID = "org.eclipse.wst.server.core"; //$NON-NLS-1$

    /** Internal WST class exposing the module-factory registry. */
    private static final String SERVER_PLUGIN_CLASS =
        "org.eclipse.wst.server.core.internal.ServerPlugin"; //$NON-NLS-1$

    /** Module-factory id of the standalone-server infobase registry (owner of infobases.yaml). */
    private static final String MODULE_FACTORY_ID =
        "com.e1c.g5.v8.dt.platform.standaloneserver.moduleFactoryDelegate"; //$NON-NLS-1$

    /** Plugin id used for synthesized error statuses. */
    private static final String PLUGIN_ID = "com.ditrix.edt.mcp.server"; //$NON-NLS-1$

    /** Reflective method name: {@code getId()}, used across several unrelated reflected types. */
    private static final String METHOD_GET_ID = "getId"; //$NON-NLS-1$

    /** Outcome of the best-effort infobases.yaml registry cleanup. */
    public enum RegistryCleanup
    {
        /** The stale entry was found and removed from the registry. */
        REMOVED,
        /** There was nothing to remove (no entry for this infobase / no infobaseId) — not an error. */
        NOT_PRESENT,
        /** The cleanup could not run (reflective failure); the orphan self-heals on the next restart. */
        FAILED
    }

    /**
     * Result of one bounded standalone-application lookup, including every attribution value the
     * following start needs. Keeping the resolved server and names here prevents callers from
     * performing another synchronous {@code IApplicationManager} lookup outside the deadline.
     */
    public static record ApplicationLookup(IApplication application, Object server,
        String infobaseName, String serverName, String failure)
    {
    }

    /** Resolves one complete application snapshot; the caller supplies any required deadline. */
    public static ApplicationLookup lookupApplication(IApplicationManager manager, IProject project,
        String applicationId) throws ApplicationException
    {
        IApplication application = manager.getApplication(project, applicationId).orElse(null);
        if (application == null)
        {
            return new ApplicationLookup(null, null, null, null, null);
        }
        Object server = serverOfApplication(application);
        return new ApplicationLookup(application, server,
            LaunchAttribution.conflictAttributionName(application), nameOfServer(server), null);
    }

    /** Complete snapshot of one guarded, bounded standalone-server start. */
    public static final class GuardedStartResult
    {
        private final BoundedJob.Result bounded;
        private final IStatus status;
        private final String conflictFailure;
        private final boolean portsReassigned;
        private final boolean portReassignmentOutcomeUnknown;
        private final long accessDialogsBefore;
        private final long accessDialogsAfter;
        private final long timeoutMs;

        private GuardedStartResult(BoundedJob.Result bounded, IStatus status,
            String conflictFailure, boolean portsReassigned,
            boolean portReassignmentOutcomeUnknown, AccessDialogCounts accessDialogs, long timeoutMs)
        {
            this.bounded = bounded;
            this.status = status;
            this.conflictFailure = conflictFailure;
            this.portsReassigned = portsReassigned;
            this.portReassignmentOutcomeUnknown = portReassignmentOutcomeUnknown;
            this.accessDialogsBefore = accessDialogs.before();
            this.accessDialogsAfter = accessDialogs.after();
            this.timeoutMs = timeoutMs;
        }

        /** The access-settings dialog auto-cancel counts read before and after the start. */
        private record AccessDialogCounts(long before, long after)
        {
        }

        /** Whether the underlying Job has definitely ended. */
        public boolean conclusive()
        {
            return !BoundedJob.isInconclusive(bounded.getOutcome());
        }

        /**
         * Whether the start may still run: the wait was cut short, or the start never entered its
         * work while a suspended Job manager may still hold it ({@link BoundedJob.Outcome#NOT_RUN}).
         */
        public boolean mayStillRun()
        {
            return !BoundedJob.provablyEnded(bounded)
                && bounded.getOutcome() != BoundedJob.Outcome.TIMED_OUT_BEFORE_START;
        }

        /** Known persistent port rewrite after a conclusive start. */
        public boolean portsReassigned()
        {
            return portsReassigned;
        }

        /** Whether an in-flight REASSIGN start may still rewrite the server configuration. */
        public boolean portReassignmentOutcomeUnknown()
        {
            return portReassignmentOutcomeUnknown;
        }

        /**
         * The start failure, preferring the captured port conflict and appending the repository's
         * established actionable explanation when an access-settings dialog was auto-cancelled.
         */
        public String failure()
        {
            String failure = conflictFailure;
            if (failure == null)
            {
                if (bounded.isSuccess())
                {
                    failure = statusFailure(status);
                }
                else
                {
                    failure = startFailureReason(bounded, timeoutMs);
                }
            }
            if (failure == null)
            {
                return null;
            }
            String note = InfobaseAuthDialogSuppressor.accessSettingsDialogFailureNote(
                accessDialogsBefore, accessDialogsAfter);
            return note.isEmpty() ? failure : failure + " " + note; //$NON-NLS-1$
        }

        /** The failure a completed start's status reports, or {@code null} when the status is OK. */
        private static String statusFailure(IStatus status)
        {
            if (status == null)
            {
                return "EDT returned no status from the standalone-server start"; //$NON-NLS-1$
            }
            return status.isOK() ? null : PlatformFailures.describeStatus(status);
        }
    }

    private StandaloneServerSupport()
    {
    }

    /**
     * Acquires the {@code IStandaloneServerService} from the OSGi registry BY CLASS NAME (reflectively).
     * Shared by creation and lifecycle tools without a compile/bundle dependency on the feature.
     * Returns {@code null} when the bundle or
     * service is unavailable (the caller then fails gracefully with an actionable error).
     *
     * @return the service object (call it reflectively), or {@code null} when unavailable
     */
    public static Object acquireService()
    {
        return acquireService("standalone-server", //$NON-NLS-1$
            "standalone-server: could not start the standalone-server bundle"); //$NON-NLS-1$
    }

    /** Acquires the same service while retaining the caller's diagnostic prefix and startup message. */
    public static Object acquireService(String diagnosticPrefix, String startupFailureMessage)
    {
        return acquireService(diagnosticPrefix, startupFailureMessage, Platform::getBundle);
    }

    static Object acquireService(String diagnosticPrefix, String startupFailureMessage,
            Function<String, Bundle> bundleLookup)
    {
        try
        {
            Bundle bundle = bundleLookup.apply(WST_CORE_BUNDLE_ID);
            if (bundle == null)
            {
                Log.error(diagnosticPrefix + ": bundle '" + WST_CORE_BUNDLE_ID //$NON-NLS-1$
                    + "' not found — the EDT standalone-server feature is not installed", null); //$NON-NLS-1$
                return null;
            }
            BundleContext context = bundle.getBundleContext();
            if (context == null)
            {
                context = startAndGetContext(bundle, startupFailureMessage);
            }
            if (context == null)
            {
                return null;
            }
            ServiceReference<?> ref = context.getServiceReference(SERVICE_CLASS);
            return ref != null ? context.getService(ref) : null;
        }
        catch (Throwable t)
        {
            Log.error(diagnosticPrefix + ": could not acquire the standalone-server service", t); //$NON-NLS-1$
            return null;
        }
    }

    /**
     * Transiently starts the given bundle and returns its (now hopefully available) {@link BundleContext}.
     * A start failure is logged and swallowed (best-effort): the returned context may still be {@code null},
     * which the caller already handles by failing gracefully.
     *
     * @param bundle the standalone-server bundle whose context was not yet available
     * @return the bundle context after the start attempt, or {@code null} when it is still unavailable
     */
    private static BundleContext startAndGetContext(Bundle bundle, String failureMessage)
    {
        try
        {
            bundle.start(Bundle.START_TRANSIENT);
            return bundle.getBundleContext();
        }
        catch (Exception startEx)
        {
            Log.error(failureMessage, startEx);
            return null;
        }
    }

    /**
     * Reflective {@code IStandaloneServerService.deleteServer(IServer, IProgressMonitor) -> IStatus}.
     * This one call stops the server, removes the WST {@code IServer} registration (servers.xml) and
     * deletes the server config folder (the {@code Серверы/…-config} project folder). It does NOT touch
     * the infobases.yaml registry — see {@link #removeFromInfobaseRegistry}.
     *
     * @return the resulting {@link IStatus} (inspect {@code isOK()}); an ERROR status when the
     *         {@code deleteServer} method itself could not be resolved (so a reflective miss is NOT
     *         mistaken for success). May be {@code null} only if the call returned a non-{@code IStatus}.
     * @throws Exception the real failure cause if {@code deleteServer} itself threw
     */
    public static IStatus deleteServer(Object service, Object server, IProgressMonitor monitor) throws Exception
    {
        Method del = findMethod(service.getClass(), "deleteServer", 2); //$NON-NLS-1$
        if (del == null)
        {
            Log.error("standalone-server: IStandaloneServerService.deleteServer not found", null); //$NON-NLS-1$
            return new Status(IStatus.ERROR, PLUGIN_ID,
                "IStandaloneServerService.deleteServer(IServer, IProgressMonitor) was not found in this " //$NON-NLS-1$
                    + "EDT — the standalone-server API may have changed."); //$NON-NLS-1$
        }
        try
        {
            Object status = del.invoke(service, server, monitor);
            return (status instanceof IStatus) ? (IStatus)status : null;
        }
        catch (InvocationTargetException ite)
        {
            Throwable cause = ite.getCause();
            if (cause instanceof Exception)
            {
                throw (Exception)cause;
            }
            throw new IllegalStateException(cause != null ? cause : ite);
        }
    }

    /** Reflectively calls the standalone-server service's three-argument start operation. */
    public static IStatus startServer(Object service, Object server, String launchMode,
        IProgressMonitor monitor) throws Exception
    {
        Method start = findMethod(service.getClass(), "startServer", 3); //$NON-NLS-1$
        if (start == null)
        {
            Log.error("standalone-server: IStandaloneServerService.startServer not found", null); //$NON-NLS-1$
            return new Status(IStatus.ERROR, PLUGIN_ID,
                "IStandaloneServerService.startServer(IServer, String, IProgressMonitor) was not " //$NON-NLS-1$
                    + "found in this EDT — the standalone-server API may have changed."); //$NON-NLS-1$
        }
        try
        {
            Object status = start.invoke(service, server, launchMode, monitor);
            return (status instanceof IStatus) ? (IStatus)status : null;
        }
        catch (InvocationTargetException ite)
        {
            Throwable cause = ite.getCause();
            if (cause instanceof Exception)
            {
                throw (Exception)cause;
            }
            if (cause instanceof Error)
            {
                throw (Error)cause;
            }
            throw new IllegalStateException(cause != null ? cause : ite);
        }
    }

    /**
     * Hands the live {@code ibsrv} process id of a running standalone server to {@code consumer}
     * through EDT's public {@code IStandaloneServerProcess.proceedSessionCleanup(LongConsumer)},
     * which calls back synchronously and only while the process still exists.
     *
     * <p>The process interface is matched by NAME, so the WST implementation package stays an
     * optional dependency. The callback runs under EDT's process monitor; keep it short.
     *
     * @param server the WST server object (never {@code null})
     * @param consumer receives the pid at most once
     * @return {@code true} when the server's launch carries a standalone-server process and EDT
     *     was asked for its pid; {@code false} when there is no live launch or no such process
     * @throws Exception the real failure of a platform accessor or of the callback
     */
    public static boolean proceedAtLivePid(Object server, LongConsumer consumer) throws Exception
    {
        Object launchObject = invokeNoArg(server, "getLaunch"); //$NON-NLS-1$
        if (!(launchObject instanceof ILaunch))
        {
            return false;
        }
        IProcess[] processes = ((ILaunch)launchObject).getProcesses();
        if (processes == null)
        {
            return false;
        }
        for (IProcess process : processes)
        {
            Class<?> processInterface = namedInterface(process == null ? null : process.getClass(),
                STANDALONE_SERVER_PROCESS_INTERFACE);
            if (processInterface == null)
            {
                continue;
            }
            try
            {
                Method proceed = processInterface.getMethod("proceedSessionCleanup", //$NON-NLS-1$
                    LongConsumer.class);
                proceed.invoke(process, consumer);
            }
            catch (InvocationTargetException e)
            {
                throwUnwrapped(e.getCause() != null ? e.getCause() : e);
            }
            return true;
        }
        return false;
    }

    /**
     * The live {@code ibsrv} process of a standalone server, read under
     * {@link #PID_READ_TIMEOUT_MS}.
     *
     * <p>The {@link ProcessHandle} is taken INSIDE EDT's callback, while EDT confirms the process
     * exists, and the caller keeps polling that one handle. A handle remembers its process's
     * start time, so it does not read a later, unrelated process that reuses the pid as alive -
     * which a fresh {@code ProcessHandle.of(pid)} per poll would.
     *
     * @param server the WST server object (may be {@code null})
     * @return the handle, or empty when no live server process is known or the read did not finish
     */
    public static Optional<ProcessHandle> liveProcess(Object server)
    {
        if (server == null)
        {
            return Optional.empty();
        }
        AtomicReference<ProcessHandle> captured = new AtomicReference<>();
        BoundedJob.Result result = BoundedJob.run("Read standalone-server process id", //$NON-NLS-1$
            PID_READ_TIMEOUT_MS, monitor -> proceedAtLivePid(server,
                pid -> ProcessHandle.of(pid).ifPresent(handle -> captured.compareAndSet(null, handle))));
        ProcessHandle handle = captured.get();
        if (!result.isSuccess() || handle == null)
        {
            if (result.getFailure() != null)
            {
                Log.error("standalone-server: the server process id could not be read", //$NON-NLS-1$
                    result.getFailure());
            }
            return Optional.empty();
        }
        return Optional.of(handle);
    }

    /**
     * Waits, bounded, for a process to exit.
     *
     * @param alive answers whether the process is still running (never {@code null})
     * @param timeoutMs the bound on the wait
     * @param pollMs how often {@code alive} is asked
     * @return {@code true} when the process was observed gone before the bound elapsed
     */
    public static boolean awaitProcessExit(BooleanSupplier alive, long timeoutMs, long pollMs)
    {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, timeoutMs));
        while (true)
        {
            if (!alive.getAsBoolean())
            {
                return true;
            }
            if (System.nanoTime() - deadline >= 0L)
            {
                return false;
            }
            try
            {
                Thread.sleep(Math.max(1L, pollMs));
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                return !alive.getAsBoolean();
            }
        }
    }

    /**
     * Reflective {@code IStandaloneServerService.getInfobaseUrl(StandaloneServerInfobase)}: the URL
     * clients connect to. Best-effort.
     *
     * @param service the standalone-server service (may be {@code null})
     * @param module the application's {@code StandaloneServerInfobase} module (may be {@code null})
     * @return the URL text, or {@code null} when it could not be read
     */
    public static String infobaseUrlOf(Object service, Object module)
    {
        if (service == null || module == null)
        {
            return null;
        }
        try
        {
            Method getUrl = findMethod(service.getClass(), "getInfobaseUrl", 1); //$NON-NLS-1$
            Object url = getUrl == null ? null : getUrl.invoke(service, module);
            return url == null ? null : url.toString();
        }
        catch (Exception | LinkageError e) // NOSONAR best-effort report field, never a precondition
        {
            return null;
        }
    }

    /** Invokes a public no-argument accessor and unwraps the platform's real failure. */
    private static Object invokeNoArg(Object target, String methodName) throws Exception // NOSONAR rethrows the invoked method's own checked exception unchanged
    {
        try
        {
            return target.getClass().getMethod(methodName).invoke(target);
        }
        catch (InvocationTargetException e)
        {
            // As the session commands always read this accessor: an Exception passes through,
            // anything else (an Error) is wrapped, never rethrown bare.
            Throwable cause = e.getCause();
            if (cause instanceof Exception)
            {
                throw (Exception)cause;
            }
            throw new IllegalStateException(cause != null ? cause : e);
        }
    }

    /** Rethrows a reflective failure as itself. */
    private static void throwUnwrapped(Throwable failure) throws Exception // NOSONAR rethrows the invoked method's own checked exception unchanged
    {
        if (failure instanceof Exception)
        {
            throw (Exception)failure;
        }
        if (failure instanceof Error)
        {
            throw (Error)failure;
        }
        throw new IllegalStateException(failure);
    }

    /** Finds an implemented interface recursively by its fully qualified name. */
    private static Class<?> namedInterface(Class<?> type, String interfaceName)
    {
        if (type == null)
        {
            return null;
        }
        for (Class<?> candidate : type.getInterfaces())
        {
            if (interfaceName.equals(candidate.getName()))
            {
                return candidate;
            }
            Class<?> nested = namedInterface(candidate, interfaceName);
            if (nested != null)
            {
                return nested;
            }
        }
        return namedInterface(type.getSuperclass(), interfaceName);
    }

    /**
     * Resolves an EDT application without letting its synchronous UI-thread hop hold the caller
     * beyond {@code timeoutMs}.
     *
     * <p>Use this when the caller does not already own a larger bounded preparation phase.
     *
     * <p>A PENDING interrupt is left for the PLATFORM to act on rather than taken and restored:
     * this entry point calls {@code BoundedJob.run} exactly as it did before the read moved into
     * {@code ApplicationSupport}, so a cancelled {@code build_external_objects} recovery keeps
     * whatever abort behaviour it had. What that behaviour is depends on the runtime's
     * {@code LockListener} (see {@code ApplicationSupport.readBounded}), which is precisely why
     * the decision is left where it was instead of being changed on this consumer's behalf.
     */
    public static ApplicationLookup lookupApplicationBounded(IApplicationManager manager,
        IProject project, String applicationId, long timeoutMs)
    {
        ApplicationSupport.BoundedRead<ApplicationLookup> read = ApplicationSupport.readBounded(
            "Resolve standalone-server application: " + applicationId, //$NON-NLS-1$
            ApplicationSupport.applicationTarget(applicationId), timeoutMs,
            () -> lookupApplication(manager, project, applicationId), false);
        if (!read.concluded())
        {
            return failedApplicationLookup(read.deadlineFailure());
        }
        if (read.failure() != null)
        {
            return failedApplicationLookup("the application could not be resolved: " //$NON-NLS-1$
                + PlatformFailures.describe(read.failure()));
        }
        return read.valueOrRethrow();
    }

    /**
     * Retains the established lookup-timeout wording for callers with a larger bounded phase.
     *
     * @param applicationId the application the lookup was for
     * @param timeoutMs the deadline that expired
     * @param result the bounded outcome
     * @return the shared diagnosis sentence
     */
    public static String applicationLookupFailure(String applicationId, long timeoutMs,
        BoundedJob.Result result)
    {
        return ApplicationSupport.lookupDeadlineFailure(
            ApplicationSupport.applicationTarget(applicationId), timeoutMs, result);
    }

    /** Describes a larger bounded precondition phase that did not complete. */
    public static String boundedPhaseFailure(String target, long timeoutMs,
        BoundedJob.Result result)
    {
        String deadline = timeoutMs % 1000L == 0L
            ? (timeoutMs / 1000L) + "s" : timeoutMs + "ms"; //$NON-NLS-1$ //$NON-NLS-2$
        if (result.getOutcome() == BoundedJob.Outcome.TIMED_OUT)
        {
            return target + " did not finish within " + deadline //$NON-NLS-1$
                + " and may still be running"; //$NON-NLS-1$
        }
        if (result.getOutcome() == BoundedJob.Outcome.INTERRUPTED)
        {
            return "the wait for " + target + " was interrupted; it may still be running"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (result.getOutcome() == BoundedJob.Outcome.TIMED_OUT_BEFORE_START)
        {
            return target + " did not start within " + deadline //$NON-NLS-1$
                + "; retry when EDT's background Job queue is responsive"; //$NON-NLS-1$
        }
        return target + " never ran (" + result.getOutcome() + ")"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static ApplicationLookup failedApplicationLookup(String failure)
    {
        return new ApplicationLookup(null, null, null, null, failure);
    }

    /** Best-effort reflective {@code IServer.getName()} for an already-resolved server. */
    public static String nameOfServer(Object server)
    {
        if (server == null)
        {
            return null;
        }
        try
        {
            Object name = server.getClass().getMethod("getName").invoke(server); //$NON-NLS-1$
            if (name == null)
            {
                return null;
            }
            String trimmed = name.toString().trim();
            return trimmed.isEmpty() ? null : trimmed;
        }
        catch (Exception | LinkageError e) // NOSONAR best-effort attribution, never a precondition
        {
            return null;
        }
    }

    /**
     * Arms every unattended guard required by a bounded standalone-server start and ties all of
     * them to the underlying Job's lifetime.
     *
     * <p>The port-conflict confirmer, its conflict watch, and the nested infobase-auth suppression
     * count are one lifecycle here. A conclusive result releases them before returning; a timeout
     * or interruption keeps every one armed until {@code completion} reports the Job finished, or
     * until the shared safety cap expires. Keeping this composition in one helper prevents direct
     * starts and restoration starts from drifting apart again.
     */
    public static GuardedStartResult startServerGuarded(Object service, Object server,
        String operationName, String launchMode, ConflictGuard conflictGuard, StartBounds bounds)
    {
        return startServerGuarded(service, server, operationName, launchMode, conflictGuard, bounds,
            new OperationClaim(null, null));
    }

    /**
     * The port-conflict guard of a start: the infobase and server its answers are scoped to, and
     * how a port conflict is answered ({@code null} policy: no conflict watch).
     */
    public record ConflictGuard(String infobaseName, String serverName,
        StandaloneServerPortConflictPolicy portPolicy)
    {
    }

    /** The bound on waiting for a start, and the safety cap of its unattended guards. */
    public record StartBounds(long timeoutMs, long cleanupCapMs)
    {
    }

    /**
     * Another operation claim tied to the start Job's lifecycle. {@code cleanup} releases it (or
     * {@code null} for none), {@code installed} runs once the cleanup is installed (or {@code null}).
     * With {@code untilJobFinished} the claim is released only on the start Job's terminal
     * notification (never by the cleanup cap), while the unattended dialog guards keep their cap:
     * for an explicit start whose claim must outlive an inconclusive wait for as long as the start
     * can still run.
     */
    public record OperationClaim(Runnable cleanup, Runnable installed, boolean untilJobFinished)
    {
        /** A claim released with the guards, by their cap at the latest. */
        public OperationClaim(Runnable cleanup, Runnable installed)
        {
            this(cleanup, installed, false);
        }
    }

    /** Same guarded start with another operation claim tied to the Job's lifecycle. */
    public static GuardedStartResult startServerGuarded(Object service, Object server,
        String operationName, String launchMode, ConflictGuard conflictGuard, StartBounds bounds,
        OperationClaim claim)
    {
        long accessDialogsBefore = InfobaseAuthDialogSuppressor.accessSettingsAutoCancelCount();
        String infobaseName = conflictGuard.infobaseName();
        String serverName = conflictGuard.serverName();
        StandaloneServerPortConflictPolicy portPolicy = conflictGuard.portPolicy();
        long timeoutMs = bounds.timeoutMs();
        Runnable operationCleanup = claim.cleanup();
        Runnable cleanupInstalled = claim.installed();
        LaunchUpdateDialogAutoConfirmer.ConflictWatch conflicts = portPolicy == null
            ? null : LaunchConflictWatches.beginConflictWatch(infobaseName, serverName);
        boolean autoConfirmerArmed = LaunchUpdateDialogAutoConfirmer.arm(false, false, false, null,
            infobaseName, portPolicy, serverName);
        InfobaseAuthDialogSuppressor.markActivityStart();
        Runnable guardsCleanup = () -> releaseStartGuards(autoConfirmerArmed, infobaseName, portPolicy, serverName,
            conflicts);
        boolean separateOperation = claim.untilJobFinished() && operationCleanup != null;
        Runnable cleanup = operationCleanup == null || separateOperation ? guardsCleanup : () -> {
            try
            {
                guardsCleanup.run();
            }
            finally
            {
                operationCleanup.run();
            }
        };
        BoundedJob.DeferredCleanup deferredCleanup = new BoundedJob.DeferredCleanup(cleanup,
            bounds.cleanupCapMs(), operationName + " unattended-guard safety cap"); //$NON-NLS-1$
        BoundedJob.DeferredCleanup operationOwnership = separateOperation
            ? BoundedJob.DeferredCleanup.untilJobFinished(operationCleanup) : null;
        IStatus[] status = new IStatus[1];
        BoundedJob.Result bounded = null;
        try
        {
            if (cleanupInstalled != null)
            {
                cleanupInstalled.run();
            }
            bounded = BoundedJob.run(operationName, timeoutMs,
                monitor -> status[0] = startServer(service, server, launchMode, monitor),
                () -> startJobFinished(deferredCleanup, operationOwnership));
            // For a job-bound start (explicit), a start a suspended Job manager still holds
            // (NOT_RUN) may still run and rewrite the ports, so its port outcome is unknown too;
            // the capped callers keep their established classification.
            boolean conclusive = separateOperation
                ? BoundedJob.provablyEnded(bounded)
                    || bounded.getOutcome() == BoundedJob.Outcome.TIMED_OUT_BEFORE_START
                : !BoundedJob.isInconclusive(bounded.getOutcome());
            String conflictFailure = conflicts != null && conflicts.portConflicted()
                ? LaunchPortConflictMessages.portConflictError(
                    conflicts.portConflictDetail(), conflicts.portConflictReason())
                : null;
            boolean portsReassigned = conclusive && conflicts != null
                && conflicts.portsReassigned();
            boolean portReassignmentOutcomeUnknown = !conclusive
                && portPolicy == StandaloneServerPortConflictPolicy.REASSIGN;
            return new GuardedStartResult(bounded, status[0], conflictFailure, portsReassigned,
                portReassignmentOutcomeUnknown, new GuardedStartResult.AccessDialogCounts(accessDialogsBefore,
                    InfobaseAuthDialogSuppressor.accessSettingsAutoCancelCount()), timeoutMs);
        }
        finally
        {
            releaseAfterBoundedWait(bounded, separateOperation, deferredCleanup, operationOwnership);
        }
    }

    /** Releases a start's guards: disarms the auto-confirmer, closes the conflict watch, ends the activity. */
    private static void releaseStartGuards(boolean autoConfirmerArmed, String infobaseName,
        StandaloneServerPortConflictPolicy portPolicy, String serverName,
        LaunchUpdateDialogAutoConfirmer.ConflictWatch conflicts)
    {
        try
        {
            if (autoConfirmerArmed)
            {
                LaunchUpdateDialogAutoConfirmer.disarm(false, false, false, null, infobaseName,
                    portPolicy, serverName);
            }
        }
        finally
        {
            try
            {
                if (conflicts != null)
                {
                    conflicts.close();
                }
            }
            finally
            {
                InfobaseAuthDialogSuppressor.markActivityEnd();
            }
        }
    }

    /** The start Job's terminal notification: hands it to the guards' cleanup, then to the operation claim. */
    private static void startJobFinished(BoundedJob.DeferredCleanup deferredCleanup,
        BoundedJob.DeferredCleanup operationOwnership)
    {
        try
        {
            deferredCleanup.jobFinished();
        }
        finally
        {
            if (operationOwnership != null)
            {
                operationOwnership.jobFinished();
            }
        }
    }

    /** After the bounded wait: tells the guards' cleanup, then the operation claim, whether the start has ended. */
    private static void releaseAfterBoundedWait(BoundedJob.Result bounded, boolean separateOperation,
        BoundedJob.DeferredCleanup deferredCleanup, BoundedJob.DeferredCleanup operationOwnership)
    {
        // BoundedJob rethrows Error only after its Job has already terminated. Otherwise its
        // concrete outcome is the sole authority on whether the guards may be released now.
        boolean ended = bounded == null || !BoundedJob.isInconclusive(bounded.getOutcome());
        try
        {
            // A job-bound (explicit) start's guards follow its claim: a start a suspended Job
            // manager still holds (NOT_RUN) runs after the resume and must find its port and
            // auth-dialog answers armed. They keep their safety cap (see the caller), because
            // a globally armed dialog suppressor must not outlive a start that never runs.
            deferredCleanup.afterBoundedWait(separateOperation
                ? BoundedJob.provablyEnded(bounded) : ended);
        }
        finally
        {
            if (operationOwnership != null)
            {
                // Job-bound ownership is released early only for a run that provably ended.
                operationOwnership.afterBoundedWait(BoundedJob.provablyEnded(bounded));
            }
        }
    }

    /** Describes an unsuccessful bounded start without hiding an operation still in flight. */
    public static String startFailureReason(BoundedJob.Result result, long timeoutMs)
    {
        BoundedJob.Outcome outcome = result.getOutcome();
        switch (outcome)
        {
        case TIMED_OUT:
            long actualTimeoutMs = Math.max(1L, timeoutMs);
            String deadline = actualTimeoutMs % 1000L == 0L
                ? (actualTimeoutMs / 1000L) + "s" : actualTimeoutMs + "ms"; //$NON-NLS-1$ //$NON-NLS-2$
            return "starting it did not finish within " //$NON-NLS-1$
                + deadline + " and may still be running"; //$NON-NLS-1$
        case TIMED_OUT_BEFORE_START:
            return "the bounded start timed out before it began"; //$NON-NLS-1$
        case INTERRUPTED:
            return "the wait for the standalone-server start was interrupted; " //$NON-NLS-1$
                + "the start may still be running"; //$NON-NLS-1$
        default:
            break;
        }
        if (result.getFailure() != null)
        {
            return PlatformFailures.describe(result.getFailure());
        }
        return "the standalone-server start did not run (" + outcome + ")"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Reflective {@code IServerApplication.getServer()} on a wst-server {@link IApplication} — the WST
     * {@code IServer} backing the application. Returns {@code null} on any failure (the caller then falls
     * back to a name scan via {@link #findServerByModuleName}).
     */
    public static Object serverOfApplication(IApplication app)
    {
        try
        {
            Method m = app.getClass().getMethod("getServer"); //$NON-NLS-1$
            return m.invoke(app);
        }
        catch (Throwable t)
        {
            Log.error("standalone-server: IServerApplication.getServer() refl failed", t); //$NON-NLS-1$
            return null;
        }
    }

    /**
     * Reflective {@code IServerApplication.getModule()} — the {@code StandaloneServerInfobase} module of a
     * wst-server application (used to read the infobaseId for the infobases.yaml cleanup). May be
     * {@code null}.
     *
     * <p>An application that simply HAS no {@code getModule()} is not a failure and is not logged:
     * callers routinely probe a plain infobase application with this (see
     * {@code InfobaseAccessSupport.resolveInfobaseReference}), and logging that would put an ERROR
     * in the workbench log for an ordinary, expected answer.
     */
    public static Object moduleOfApplication(IApplication app)
    {
        try
        {
            return moduleOrThrow(app);
        }
        catch (Throwable t) // NOSONAR a failed reflective read is logged and treated as no module
        {
            Log.error("standalone-server: IServerApplication.getModule() refl failed", t); //$NON-NLS-1$
            return null;
        }
    }

    /**
     * {@link #moduleOfApplication}, but a failed read RAISES; only an application with no
     * {@code getModule()} at all answers {@code null}.
     *
     * @param app the application (never {@code null})
     * @return the module, or {@code null} when the application has none
     * @throws ReflectiveOperationException when {@code getModule()} exists but could not be invoked
     */
    public static Object moduleOrThrow(IApplication app) throws ReflectiveOperationException
    {
        Method m;
        try
        {
            m = app.getClass().getMethod("getModule"); //$NON-NLS-1$
        }
        catch (NoSuchMethodException e) // NOSONAR not a server application - an expected answer, not a failure
        {
            return null;
        }
        return m.invoke(app);
    }

    /**
     * Reflective infobase-id read, version-tolerant across the {@code StandaloneServerInfobase}
     * 2025.2 -> 2026.1 API rename — the key under which the entry is stored in infobases.yaml (a raw
     * id STRING on both shapes):
     * <ul>
     *   <li>2025.2: {@code getInfobaseId(): UUID} — read directly, then {@code toString()}'d.</li>
     *   <li>2026.1: {@code getInfobaseId()} was REMOVED with no replacement; the raw id instead lives
     *   at {@code getStandaloneServerConfiguration().getInfobase().getId(): String}, resolved
     *   null-safely at each hop.</li>
     * </ul>
     * Returns {@code null} on failure/absence of BOTH shapes, never throwing; an error is logged only
     * when neither shape resolved (so a single-shape EDT version never logs spuriously).
     */
    public static String infobaseIdOf(Object standaloneServerInfobaseModule)
    {
        try
        {
            Object id = standaloneServerInfobaseModule.getClass().getMethod("getInfobaseId") //$NON-NLS-1$
                .invoke(standaloneServerInfobaseModule);
            return id != null ? id.toString() : null;
        }
        catch (NoSuchMethodException e)
        {
            // 2025.2 shape absent -> try the 2026.1 shape (getInfobaseId() was removed with no
            // direct replacement; the raw id moved under the standalone-server configuration).
            String id = infobaseIdViaConfiguration(standaloneServerInfobaseModule);
            if (id == null)
            {
                Log.error("standalone-server: could not read standalone-server infobaseId " //$NON-NLS-1$
                    + "(neither getInfobaseId() nor getStandaloneServerConfiguration()." //$NON-NLS-1$
                    + "getInfobase().getId() resolved)", null); //$NON-NLS-1$
            }
            return id;
        }
        catch (Throwable t) // NOSONAR deliberate catch-all at a reflective/best-effort boundary
        {
            Log.error("standalone-server: could not read standalone-server infobaseId", t); //$NON-NLS-1$
            return null;
        }
    }

    /**
     * 2026.1 fallback shape for {@link #infobaseIdOf}:
     * {@code getStandaloneServerConfiguration().getInfobase().getId(): String}. Null-safe at each hop;
     * returns {@code null} on any missing hop or reflective failure (never throws — the caller decides
     * whether to log).
     */
    private static String infobaseIdViaConfiguration(Object standaloneServerInfobaseModule)
    {
        try
        {
            Object cfg = standaloneServerInfobaseModule.getClass()
                .getMethod("getStandaloneServerConfiguration").invoke(standaloneServerInfobaseModule); //$NON-NLS-1$
            if (cfg == null)
            {
                return null;
            }
            Object infobase = cfg.getClass().getMethod("getInfobase").invoke(cfg); //$NON-NLS-1$
            if (infobase == null)
            {
                return null;
            }
            Object id = infobase.getClass().getMethod(METHOD_GET_ID).invoke(infobase);
            return (id instanceof String) ? (String)id : null;
        }
        catch (Throwable t) // NOSONAR deliberate catch-all at a reflective/best-effort boundary
        {
            return null;
        }
    }

    /**
     * Reflective {@code StandaloneServerInfobase.getStandaloneServerConfiguration().getDatabase()} →, for a
     * FILE-backed standalone server, the on-disk directory of the served database — read via
     * {@code FileDatabase.getConfigDirectory()} (2025.2) or {@code getPath()} (the 2026.1 rename of the
     * same accessor) — (= {@code database.path} in config.yaml = the {@code infobaseFile} that was
     * passed to {@code create_infobase}). This is SEPARATE from the {@code Серверы/…-config} folder that
     * {@code deleteServer} removes — {@code deleteServer} never deletes the served database, so this is how
     * {@code deleteDatabaseFiles=true} finds the directory to remove. Must be read BEFORE {@code deleteServer}
     * (the config is torn down after). Returns {@code null} for an RDBMS-backed server (no local directory)
     * or on any reflective failure.
     */
    public static String databaseDirOf(Object standaloneServerInfobaseModule)
    {
        try
        {
            return databaseDirOrThrow(standaloneServerInfobaseModule);
        }
        catch (Throwable t) // NOSONAR deliberate catch-all at a reflective/best-effort boundary
        {
            Log.error("standalone-server: could not read standalone-server database directory", t); //$NON-NLS-1$
            return null;
        }
    }

    /**
     * {@link #databaseDirOf}, but a failed read RAISES instead of answering {@code null}, so a caller
     * that must not read "unreadable" as "no local directory" can tell the two apart.
     *
     * @param standaloneServerInfobaseModule the server's infobase module (never {@code null})
     * @return the served database directory, or {@code null} ONLY for an RDBMS-backed server
     * @throws ReflectiveOperationException when the platform accessors could not be invoked
     * @throws IllegalStateException when the configuration or its database is missing
     */
    public static String databaseDirOrThrow(Object standaloneServerInfobaseModule)
        throws ReflectiveOperationException
    {
        Object cfg = standaloneServerInfobaseModule.getClass()
            .getMethod("getStandaloneServerConfiguration").invoke(standaloneServerInfobaseModule); //$NON-NLS-1$
        if (cfg == null)
        {
            throw new IllegalStateException("the standalone server has no configuration"); //$NON-NLS-1$
        }
        Object db = cfg.getClass().getMethod("getDatabase").invoke(cfg); //$NON-NLS-1$
        if (db == null)
        {
            throw new IllegalStateException("the standalone server configuration names no database"); //$NON-NLS-1$
        }
        // A FILE database (and its create-template subclass FileCreateTemplateDatabase) carries the
        // on-disk directory in getConfigDirectory() (2025.2), renamed to getPath() on 2026.1; an
        // RDBMS database has neither accessor nor a local directory. Detect the file kind by the
        // PRESENCE of either accessor rather than by the class name: the type is platform-internal
        // and intentionally not imported (no Require-Bundle), so instanceof is impossible, and a
        // name match would be fragile.
        Method dirGetter = findMethod(db.getClass(), "getConfigDirectory", 0); //$NON-NLS-1$
        if (dirGetter == null)
        {
            dirGetter = findMethod(db.getClass(), "getPath", 0); //$NON-NLS-1$
        }
        if (dirGetter == null)
        {
            // Not a file-backed database — nothing on the local disk to resolve.
            return null;
        }
        Object dir = dirGetter.invoke(db);
        if (!(dir instanceof String))
        {
            throw new IllegalStateException("the file-backed server's directory is unreadable: " + dir); //$NON-NLS-1$
        }
        return (String)dir;
    }

    /**
     * The on-disk directory of the database a wst-server application serves: {@link #moduleOrThrow} then
     * {@link #databaseDirOrThrow}, the one place that chains the two steps (shared by
     * {@code delete_infobase}, the branch-binding check and {@code get_event_log}). The caller has
     * already established that the application is of type {@link #WST_SERVER_APP_TYPE}.
     *
     * <p>The configured path is NOT trimmed: a trailing blank can be part of a real directory name, and
     * every caller must compare the very same raw value (a trimmed one would hide a shared directory).
     *
     * @param app the standalone-server application (never {@code null})
     * @return the served database directory, or {@code null} ONLY for an RDBMS-backed server
     * @throws ReflectiveOperationException when the platform accessors could not be invoked
     * @throws IllegalStateException when the server exposes no module, or the file-backed server names no
     *             readable directory
     */
    public static Path servedDatabaseDirOrThrow(IApplication app) throws ReflectiveOperationException
    {
        Object module = moduleOrThrow(app);
        if (module == null)
        {
            throw new IllegalStateException("the standalone server exposes no module"); //$NON-NLS-1$
        }
        String dir = databaseDirOrThrow(module);
        if (dir == null)
        {
            return null;
        }
        if (dir.isBlank())
        {
            throw new IllegalStateException("the file-backed server names no directory"); //$NON-NLS-1$
        }
        return Paths.get(dir);
    }

    /**
     * Fallback lookup: scans {@code IStandaloneServerService.getServers()} for the {@code IServer} whose
     * module display name equals {@code appName}. Used when {@link #serverOfApplication} fails.
     *
     * @return the matching {@code IServer} object, or {@code null} if none matched
     */
    public static Object findServerByModuleName(Object service, String appName)
    {
        try
        {
            Method getServers = findMethod(service.getClass(), "getServers", 0); //$NON-NLS-1$
            if (getServers == null)
            {
                return null;
            }
            Object result = getServers.invoke(service);
            if (!(result instanceof List))
            {
                return null;
            }
            for (Object server : (List<?>)result)
            {
                if (server == null)
                {
                    continue;
                }
                Object modules = server.getClass().getMethod("getModules").invoke(server); //$NON-NLS-1$
                if (modules instanceof Object[])
                {
                    for (Object module : (Object[])modules)
                    {
                        Object name = module.getClass().getMethod("getName").invoke(module); //$NON-NLS-1$
                        if (appName.equals(name))
                        {
                            return server;
                        }
                    }
                }
            }
        }
        catch (Throwable t) // NOSONAR deliberate catch-all at a reflective/best-effort boundary
        {
            Log.error("standalone-server: server-by-name scan failed", t); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Best-effort removal of the orphaned infobases.yaml entry that {@code deleteServer} leaves behind
     * (EDT never removes it — a confirmed platform gap). Reflectively reaches the
     * {@code StandaloneServerInfobaseModuleFactoryDelegate} via the WST module-factory registry, removes
     * the entry from its in-memory {@code modules} map, and re-serializes the remaining entries to
     * infobases.yaml exactly as the delegate's own {@code saveModule} does.
     *
     * <p><strong>Version-proof removal (issue #273):</strong> the delegate's map KEY scheme differs per
     * EDT version — 2025.2 keys by the raw {@code getInfobaseId().toString()} uuid (proven live when
     * this cleanup shipped), while 2026.1 keys by {@code StandaloneServerInfobase.getId()}, a PREFIXED
     * module-id string built over the raw config id — so a key-based remove by the raw id silently
     * misses on 2026.1. Guessing key schemes per version is fragile; the primary strategy is therefore
     * removal BY VALUE ({@link #removeModuleEntries}): (1) reference identity with the passed live
     * {@code module} (the map holds the same instance), (2) reflective {@code getId()} String equality,
     * (3) only then the raw-id key fallback that preserves the proven 2025.2 behavior even when the
     * instance differs.
     *
     * <p>NON-FATAL: any failure is logged and ignored — the server itself is already deleted, the app is
     * gone from {@code get_applications}, and the orphan self-heals on the next workbench start (the
     * delegate's {@code initialize()} drops config-less entries from its map).
     *
     * @param module the live {@code StandaloneServerInfobase} module of the deleted server (from
     *            {@link #moduleOfApplication}, read BEFORE deletion); may be {@code null}
     * @param infobaseId the raw infobase id string (from {@link #infobaseIdOf}) — the 2025.2 map key,
     *            kept as the final fallback; may be {@code null}
     * @return {@link RegistryCleanup#REMOVED} if a stale entry was removed, {@link RegistryCleanup#NOT_PRESENT}
     *         when there was nothing to clean (no matching entry), or {@link RegistryCleanup#FAILED} on
     *         a reflective failure / when both {@code module} and {@code infobaseId} are {@code null}
     *         (nothing to target)
     */
    public static RegistryCleanup removeFromInfobaseRegistry(Object module, String infobaseId,
        IProgressMonitor monitor)
    {
        if (module == null && infobaseId == null)
        {
            // We could resolve neither the module nor its raw id, so we cannot target the entry —
            // report FAILED (honest: "could not clean, self-heals on restart") rather than implying
            // there was nothing to clean.
            return RegistryCleanup.FAILED;
        }
        try
        {
            Bundle wst = Platform.getBundle(WST_SERVER_CORE_BUNDLE_ID);
            if (wst == null)
            {
                return RegistryCleanup.FAILED;
            }
            Class<?> serverPlugin = wst.loadClass(SERVER_PLUGIN_CLASS);
            Object[] factories = (Object[])serverPlugin.getMethod("getModuleFactories").invoke(null); //$NON-NLS-1$
            Object factory = null;
            for (Object f : factories)
            {
                Object id = f.getClass().getMethod(METHOD_GET_ID).invoke(f);
                if (MODULE_FACTORY_ID.equals(id))
                {
                    factory = f;
                    break;
                }
            }
            if (factory == null)
            {
                return RegistryCleanup.FAILED;
            }
            Method getDelegate = findMethod(factory.getClass(), "getDelegate", 1); //$NON-NLS-1$
            if (getDelegate == null)
            {
                return RegistryCleanup.FAILED;
            }
            Object delegate = getDelegate.invoke(factory, monitor);
            if (delegate == null)
            {
                return RegistryCleanup.FAILED;
            }

            Field modulesF = findField(delegate.getClass(), "modules"); //$NON-NLS-1$
            Field mapperF = findField(delegate.getClass(), "objectMapper"); //$NON-NLS-1$
            Field locF = findField(delegate.getClass(), "location"); //$NON-NLS-1$
            if (modulesF == null || mapperF == null || locF == null)
            {
                return RegistryCleanup.FAILED;
            }
            modulesF.setAccessible(true); // NOSONAR reflective access is required (EDT internals, no Require-Bundle)
            mapperF.setAccessible(true); // NOSONAR reflective access is required (EDT internals, no Require-Bundle)
            locF.setAccessible(true); // NOSONAR reflective access is required (EDT internals, no Require-Bundle)

            @SuppressWarnings("unchecked")
            Map<Object, Object> modules = (Map<Object, Object>)modulesF.get(delegate);
            if (modules == null)
            {
                return RegistryCleanup.FAILED;
            }
            if (removeModuleEntries(modules, module, infobaseId) == 0)
            {
                // Already gone (e.g. the delegate's initialize() self-healed it) — not an error.
                return RegistryCleanup.NOT_PRESENT;
            }

            Object mapper = mapperF.get(delegate);
            Object location = locF.get(delegate); // java.nio.file.Path
            File file = (File)location.getClass().getMethod("toFile").invoke(location); //$NON-NLS-1$
            List<Object> remaining = new ArrayList<>(modules.values());
            mapper.getClass().getMethod("writeValue", File.class, Object.class) //$NON-NLS-1$
                .invoke(mapper, file, remaining);
            return RegistryCleanup.REMOVED;
        }
        catch (Throwable t)
        {
            Log.error("standalone-server: best-effort infobases.yaml cleanup failed " //$NON-NLS-1$
                + "(non-fatal — the server is deleted; the orphan self-heals on restart)", t); //$NON-NLS-1$
            return RegistryCleanup.FAILED;
        }
    }

    /**
     * The map surgery of {@link #removeFromInfobaseRegistry}, extracted as a pure (headless-testable)
     * decision: removes the deleted server's entry/entries from the delegate's {@code modules} map and
     * returns how many were removed. Three strategies, tried in order (each only when the previous
     * removed nothing) because the map's KEY scheme differs per EDT version (2025.2 = raw uuid string,
     * 2026.1 = the prefixed {@code getId()} module-id string):
     * <ol>
     *   <li>VALUE reference identity with {@code module} — version-proof: the live map holds the very
     *   instance {@link #moduleOfApplication} returned, whatever the key scheme;</li>
     *   <li>value {@code getId()} String equality with {@code module}'s own reflective {@code getId()}
     *   — catches a re-created (non-identical) instance for the same module id;</li>
     *   <li>key-based {@code remove(infobaseId)} — the original raw-id removal, preserving the proven
     *   2025.2 behavior even when the instance differs and {@code getId()} is unavailable.</li>
     * </ol>
     *
     * @param modules the delegate's live modules map (never {@code null})
     * @param module the deleted server's module instance; may be {@code null} (strategies 1-2 skipped)
     * @param infobaseId the raw infobase id (the 2025.2 key); may be {@code null} (strategy 3 skipped)
     * @return the number of entries removed (0 = nothing matched)
     */
    static int removeModuleEntries(Map<Object, Object> modules, Object module, String infobaseId)
    {
        int removed = 0;
        if (module != null)
        {
            removed = removeByValue(modules, value -> value == module);
        }
        if (removed == 0 && module != null)
        {
            String moduleId = idOf(module);
            if (moduleId != null)
            {
                removed = removeByValue(modules, value -> moduleId.equals(idOf(value)));
            }
        }
        if (removed == 0 && infobaseId != null && modules.remove(infobaseId) != null)
        {
            removed = 1;
        }
        return removed;
    }

    /** Removes every map entry whose VALUE matches the predicate; returns the removed count. */
    private static int removeByValue(Map<Object, Object> modules, Predicate<Object> valueMatches)
    {
        int removed = 0;
        for (Iterator<Map.Entry<Object, Object>> it = modules.entrySet().iterator(); it.hasNext();)
        {
            if (valueMatches.test(it.next().getValue()))
            {
                it.remove();
                removed++;
            }
        }
        return removed;
    }

    /**
     * Reflective {@code getId()} of a registry module as a String (on 2026.1 this is the delegate's
     * map key — the prefixed module-id). Returns {@code null} when the object is {@code null}, the
     * method is absent (possible on older versions) or the read fails — the caller then just skips the
     * id-equality strategy.
     */
    private static String idOf(Object module)
    {
        if (module == null)
        {
            return null;
        }
        try
        {
            Method m = findMethod(module.getClass(), METHOD_GET_ID, 0);
            if (m == null)
            {
                return null;
            }
            Object id = m.invoke(module);
            return id != null ? id.toString() : null;
        }
        catch (Throwable t) // NOSONAR deliberate catch-all at a reflective/best-effort boundary
        {
            return null;
        }
    }

    /** First public method on {@code cls} (incl. inherited) with the given name and parameter count. */
    public static Method findMethod(Class<?> cls, String name, int paramCount)
    {
        for (Method m : cls.getMethods())
        {
            if (m.getName().equals(name) && m.getParameterCount() == paramCount)
            {
                return m;
            }
        }
        return null;
    }

    /** Declared field {@code name} on {@code cls} or any superclass; {@code null} if absent. */
    private static Field findField(Class<?> cls, String name)
    {
        for (Class<?> c = cls; c != null; c = c.getSuperclass())
        {
            try
            {
                return c.getDeclaredField(name);
            }
            catch (NoSuchFieldException e)
            {
                // keep climbing
            }
        }
        return null;
    }
}
