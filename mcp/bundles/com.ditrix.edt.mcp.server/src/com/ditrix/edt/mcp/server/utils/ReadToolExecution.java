// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongPredicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.bm.integration.IBmModel;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** Shared host dispatch and BM read boundary; UI linkage stays in the windowed branch. */
public final class ReadToolExecution
{
    /** Settle budget before the one retry of a read that hit an EDT context restart. */
    static final long RESTART_SETTLE_TIMEOUT_MS = 10_000L;

    /**
     * Minimum pause before that retry: the settle may return at once when the project snapshot
     * already reads ready, yet EDT may still be wiring the restarted context.
     */
    static final long RESTART_RETRY_PAUSE_MS = 750L;

    /**
     * BSL parses that may run at once on caller threads. On the UI thread they ran one at a time;
     * off it, every execution slot could parse a multi-megabyte module at once (memory peak, and
     * competition with EDT's own linking pool). 3 is a starting value: tune it from measurements of
     * concurrent large-module parses, not by guess.
     */
    static final int HEAVY_PARSE_SLOTS = 3;

    /** Fair, so a short read is not overtaken indefinitely by later heavy ones. Package-visible for tests. */
    static final Semaphore PARSE_SLOTS = new Semaphore(HEAVY_PARSE_SLOTS, true);

    /** The slots the current thread already holds one of; a nested parse must not take a second. */
    private static final ThreadLocal<Semaphore> HELD_PARSE_SLOT = new ThreadLocal<>();

    private static final ThreadLocal<Map<IProject, IBmModel>> READ_SCOPES = new ThreadLocal<>();
    private ReadToolExecution() { }

    public static void dispatch(Runnable work)
    {
        dispatch(HostKind.current(), work, Windowed::dispatch);
    }

    /**
     * Runs a read on the calling thread in both hosts. For reads EDT supports off the UI thread:
     * the model is reached through {@link #readOnHost} / {@link #parseOnHost}, never through SWT.
     */
    public static void dispatchOnCaller(Runnable work)
    {
        work.run();
    }

    /**
     * {@link #readOnHost(String, String, Supplier)} while holding one of the
     * {@link #HEAVY_PARSE_SLOTS}: for a read that parses BSL on the calling thread. The slot is
     * taken before the BM read opens and released after it closes.
     */
    public static <T> T parseOnHost(String projectName, String taskName, Supplier<T> work)
    {
        return withParseSlot(PARSE_SLOTS, () -> readOnHost(projectName, taskName, work));
    }

    /** As {@link #parseOnHost(String, String, Supplier)} for a resolved project. */
    public static <T> T parseOnHost(IProject project, String taskName, Supplier<T> work)
    {
        return withParseSlot(PARSE_SLOTS, () -> readOnHost(project, taskName, work));
    }

    /**
     * Seam. Runs {@code work} holding a slot of {@code slots}; a thread that already holds one runs
     * it directly. Waiting is fair and interruptible: an interrupted caller keeps its interrupt flag
     * and gets a refusal instead of the read. The slot is released in {@code finally}.
     */
    static <T> T withParseSlot(Semaphore slots, Supplier<T> work)
    {
        if (HELD_PARSE_SLOT.get() == slots)
        {
            return work.get();
        }
        try
        {
            slots.acquire();
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw Refusals.state("The call was cancelled while it waited for a free BSL parse slot " //$NON-NLS-1$
                + "(other calls are parsing large modules). Retry the call."); //$NON-NLS-1$
        }
        return holdingParseSlot(slots, work);
    }

    /**
     * {@link #parseOnHost(IProject, String, Supplier)} for an optional enrichment the answer can do
     * without: the parse runs in a background job and the caller stops waiting at {@code deadline},
     * the wait for a parse slot included. Abandoned work takes no slot after the deadline, or ends its
     * parse and then releases the slot and its BM read.
     *
     * @return the value, or {@code null} when it was not ready by the deadline
     */
    public static <T> T parseOnHostBy(IProject project, String taskName, BoundedJob.Deadline deadline,
        Supplier<T> work)
    {
        return parseBy(PARSE_SLOTS, taskName, deadline, () -> readOnHost(project, taskName, work));
    }

    /**
     * {@link #parseOnHostBy} whose parses read saved files, with the {@link SavedModuleSource} note. The scope opens on
     * the job worker that parses, and the workbench is asked after that worker has left its BM read: the UI thread
     * may be waiting for that very transaction.
     */
    public static String parseSavedOnHostBy(IProject project, String taskName, BoundedJob.Deadline deadline,
        Supplier<String> work)
    {
        return parseSavedBy(PARSE_SLOTS, taskName, deadline, SavedModuleSource::noteUnsavedEditors,
            read -> readOnHost(project, taskName, read), work);
    }

    /** Seam of {@link #parseSavedOnHostBy}: {@code note} stands for the saved-source scope, {@code bm} for the read. */
    static String parseSavedBy(Semaphore slots, String taskName, BoundedJob.Deadline deadline,
        Function<Supplier<String>, String> note, Function<Supplier<String>, String> bm, Supplier<String> work)
    {
        return parseBy(slots, taskName, deadline, () -> note.apply(() -> bm.apply(work)));
    }

    /** Seam of {@link #parseOnHostBy} with the slots injected; a failure of {@code work} is rethrown. */
    static <T> T parseBy(Semaphore slots, String taskName, BoundedJob.Deadline deadline, Supplier<T> work)
    {
        AtomicReference<T> value = new AtomicReference<>();
        BoundedJob.Result result = BoundedJob.runWithDeadline(taskName, deadline,
            monitor -> value.set(withParseSlotBy(slots, deadline, work)), null);
        if (result.getOutcome() != BoundedJob.Outcome.COMPLETED)
        {
            Log.warning(taskName + ": the optional parse was not ready in time (" //$NON-NLS-1$
                + result.getOutcome() + "); answering without it"); //$NON-NLS-1$
            return null;
        }
        if (result.getFailure() instanceof RuntimeException failure)
        {
            throw failure;
        }
        return value.get();
    }

    /**
     * On a fresh job worker: waits for a slot only while {@code deadline} admits; past it the work does
     * not run. Each wait lasts the deadline's remainder, re-read when it ends.
     */
    private static <T> T withParseSlotBy(Semaphore slots, BoundedJob.Deadline deadline, Supplier<T> work)
    {
        boolean acquired = false;
        try
        {
            while (!acquired && deadline.admit())
            {
                acquired = slots.tryAcquire(deadline.remainingMs(), TimeUnit.MILLISECONDS);
            }
        }
        catch (InterruptedException e) // NOSONAR the job ends here; a pooled Job worker must not keep the flag
        {
            return null;
        }
        if (!acquired)
        {
            return null;
        }
        if (!deadline.admit())
        {
            slots.release();
            return null;
        }
        return holdingParseSlot(slots, work);
    }

    private static <T> T holdingParseSlot(Semaphore slots, Supplier<T> work)
    {
        Semaphore previous = HELD_PARSE_SLOT.get();
        HELD_PARSE_SLOT.set(slots);
        try
        {
            return work.get();
        }
        finally
        {
            if (previous == null) { HELD_PARSE_SLOT.remove(); }
            else { HELD_PARSE_SLOT.set(previous); }
            slots.release();
        }
    }

    public static Consumer<Runnable> workbenchExecutor()
    {
        return HostKind.current() == HostKind.HEADLESS ? Runnable::run : Windowed.workbenchExecutor();
    }

    public static void dispatchOnDefaultDisplay(Runnable work)
    {
        dispatch(HostKind.current(), work, Windowed::dispatchOnDefaultDisplay);
    }

    public static void dispatchOnCurrentOrDefaultDisplay(Runnable work)
    {
        dispatch(HostKind.current(), work, Windowed::dispatchOnCurrentOrDefaultDisplay);
    }

    public static Consumer<Runnable> defaultDisplayExecutor()
    {
        return HostKind.current() == HostKind.HEADLESS ? Runnable::run : Windowed.defaultDisplayExecutor();
    }

    public static boolean defaultDisplayAvailable()
    {
        return HostKind.current() == HostKind.HEADLESS || Windowed.defaultDisplayAvailable();
    }

    /** Renderers stay windowed; direct tool calls must not create an unpumped SWT display. */
    public static boolean dispatchRendering(Runnable work)
    {
        return HostKind.current() != HostKind.HEADLESS && Windowed.dispatchRendering(work);
    }

    /** Returns true for inline completion, false when the windowed work was queued. */
    public static boolean dispatchAsync(Runnable work)
    {
        if (HostKind.current() == HostKind.HEADLESS) { work.run(); return true; }
        return Windowed.dispatchAsync(work);
    }

    static void dispatch(HostKind kind, Runnable work, Consumer<Runnable> windowed)
    {
        if (kind == HostKind.HEADLESS) { work.run(); }
        else { windowed.accept(work); }
    }

    /**
     * Runs a tool read on the host (windowed: UI thread) and maps its failure. A failure that
     * {@link PlatformFailures#restartReason(Throwable, String)} recognises by signature or by
     * stackless shape plus a recent scoped lifecycle event is retried once after a bounded wait for the project
     * and its dependents (off the UI thread only); a second one answers the
     * retryable {@link #restartingError}. Lifecycle evidence that admitted the retry remains valid
     * for that retry even if the event expires during the wait; a fresh scoped event takes precedence.
     * A retained reason labels its event age as measured at the first attempt, not at the retry.
     * Every other failure is logged through
     * {@link Refusals#log} and mapped by the tool's own {@code failureJson}, exactly as before.
     *
     * @param projectName the project the read targets (used for the settle and the message)
     * @param logContext the {@link Refusals#log} context, e.g. "Error getting metadata objects"
     * @param read the read itself; it opens its own BM boundary
     * @param failureJson maps any other failure to the tool's error JSON
     * @return the read's JSON, or the mapped error
     */
    public static String dispatchReadTool(String projectName, String logContext,
        Supplier<String> read, Function<Exception, String> failureJson)
    {
        return dispatchReadTool(projectName, projectName, logContext, read, failureJson);
    }

    /**
     * As {@link #dispatchReadTool(String, String, Supplier, Function)}, for a read that can cross
     * into another project (an extension's adopted module is read from its base project): the
     * restart artifact may come from that other project, so the settle waits for
     * {@code settleProjectName} instead. The settle treats it as a base and includes its
     * dependents, so passing the base project also covers the extension. The retryable answer
     * still names {@code projectName}: the advice must target the project the caller asked about.
     * Lifecycle evidence checks only those captured names; the dependents discovered while settling
     * do not widen its scope.
     *
     * @param projectName the project the read was requested for
     * @param settleProjectName the project to settle (its scope must cover {@code projectName})
     *            (falls back to {@code projectName} when {@code null} or empty)
     * @param logContext the {@link Refusals#log} context
     * @param read the read itself; it opens its own BM boundary
     * @param failureJson maps any other failure to the tool's error JSON
     * @return the read's JSON, or the mapped error
     */
    public static String dispatchReadTool(String projectName, String settleProjectName,
        String logContext, Supplier<String> read, Function<Exception, String> failureJson)
    {
        return dispatchReadTool(projectName, settleProjectName, logContext, read, failureJson,
            ReadToolExecution::dispatch);
    }

    /**
     * As {@link #dispatchReadTool(String, String, String, Supplier, Function)}, but the read runs on
     * the calling thread in both hosts ({@link #dispatchOnCaller}): for reads EDT supports off the UI
     * thread. The read opens its own BM boundary as before, typically through {@link #parseOnHost}.
     */
    public static String dispatchReadToolOnCaller(String projectName, String settleProjectName,
        String logContext, Supplier<String> read, Function<Exception, String> failureJson)
    {
        return dispatchReadTool(projectName, settleProjectName, logContext, read, failureJson,
            ReadToolExecution::dispatchOnCaller);
    }

    /** As {@link #dispatchReadToolOnCaller(String, String, String, Supplier, Function)} for one project. */
    public static String dispatchReadToolOnCaller(String projectName, String logContext,
        Supplier<String> read, Function<Exception, String> failureJson)
    {
        return dispatchReadToolOnCaller(projectName, projectName, logContext, read, failureJson);
    }

    private static String dispatchReadTool(String projectName, String settleProjectName,
        String logContext, Supplier<String> read, Function<Exception, String> failureJson,
        Consumer<Runnable> host)
    {
        // Captured here, on the executor thread: the probe must stay valid inside the runnable
        // that the UI thread runs later, where the thread-local lookup finds no call.
        BooleanSupplier responseDelivered = ExecutingToolCall.capture();
        return dispatchReadTool(projectName, settleProjectName, logContext, read, failureJson,
            host,
            new RetrySeams((name, budgetMs) -> ProjectStateChecker.awaitSearchScopeReady(name, budgetMs)
                .getNotReadyProjectNames(),
                () -> HostKind.current() == HostKind.HEADLESS || Windowed.notOnUiThread(),
                InterruptiblePause::pause, responseDelivered, ProjectRestartEvidence::forProject));
    }

    /**
     * The seams of the restart retry. {@code settle} maps (projectName, budgetMs) to the not-ready
     * project names, {@code mayWait} is false on the UI thread, {@code pause} sleeps the given
     * milliseconds and returns false when interrupted, {@code responseDelivered} tells whether the
     * executing call was already answered, {@code evidence} gives a project's lifecycle evidence.
     */
    record RetrySeams(BiFunction<String, Long, List<String>> settle, BooleanSupplier mayWait,
        LongPredicate pause, BooleanSupplier responseDelivered, UnaryOperator<String> evidence)
    {
        /** The seams without lifecycle evidence. */
        RetrySeams(BiFunction<String, Long, List<String>> settle, BooleanSupplier mayWait,
            LongPredicate pause, BooleanSupplier responseDelivered)
        {
            this(settle, mayWait, pause, responseDelivered, name -> null);
        }
    }

    /** Seam. {@code host} is how the read is dispatched; {@code seams} drive the restart retry. */
    static String dispatchReadTool(String projectName, String logContext, Supplier<String> read,
        Function<Exception, String> failureJson, Consumer<Runnable> host, RetrySeams seams)
    {
        return dispatchReadTool(projectName, projectName, logContext, read, failureJson, host, seams);
    }

    /**
     * Seam with a separate project to settle; see the public overload. The retryable answer
     * always names the REQUESTED project: the settle scope may be wider (a base whose scope
     * covers the extension), but the advice must target the project the caller asked about.
     * Inner catches use the same captured names on the host thread; final classification/logging
     * run after host dispatch and BM transactions, using this read's scope.
     */
    static String dispatchReadTool(String requestedProject, String settleProjectName,
        String logContext, Supplier<String> read, Function<Exception, String> failureJson,
        Consumer<Runnable> host, RetrySeams seams)
    {
        BiFunction<String, Long, List<String>> settle = seams.settle();
        BooleanSupplier mayWait = seams.mayWait();
        LongPredicate pause = seams.pause();
        BooleanSupplier responseDelivered = seams.responseDelivered();
        UnaryOperator<String> evidence = seams.evidence();
        String settleProject = settleProjectName == null || settleProjectName.isEmpty()
            ? requestedProject : settleProjectName;
        UnaryOperator<String> scopedEvidence =
            ProjectRestartEvidence.forRead(requestedProject, settleProject, evidence);
        ReadAttempt first = attemptRead(logContext, read, failureJson, host, null, requestedProject, scopedEvidence);
        if (first.restartArtifact == null)
        {
            return first.json;
        }
        if (!mayWait.getAsBoolean())
        {
            return restartingError(requestedProject, first.restartArtifact);
        }
        // Outside the host dispatch and any BM transaction, bounded: the retry gives EDT the
        // chance to finish wiring the restarted context. Pause first (the settle can return at
        // once), interruptibly; a caller that interrupted us gets the retryable error, no retry.
        if (!pause.test(RESTART_RETRY_PAUSE_MS))
        {
            return restartingError(requestedProject, first.restartArtifact);
        }
        settle.apply(settleProject, RESTART_SETTLE_TIMEOUT_MS);
        // The wait took time: a caller that was cancelled or already answered meanwhile gets the
        // retryable error, not a second read.
        if (Thread.currentThread().isInterrupted() || responseDelivered.getAsBoolean())
        {
            return restartingError(requestedProject, first.restartArtifact);
        }
        // The host may queue the runnable behind a busy UI thread, so the delivered check is
        // repeated inside it, right before the read (the captured probe works on any thread).
        UnaryOperator<String> retryEvidence = name -> {
            String fresh = scopedEvidence.apply(name);
            return fresh == null && first.lifecycleEvidence != null
                ? "retained from the first attempt (event age at first attempt): " //$NON-NLS-1$
                    + first.lifecycleEvidence
                : fresh;
        };
        ReadAttempt second = attemptRead(logContext, read, failureJson, host, responseDelivered,
            requestedProject, retryEvidence);
        if (second.skipped)
        {
            return restartingError(requestedProject, first.restartArtifact);
        }
        return second.restartArtifact == null
            ? second.json : restartingError(requestedProject, second.restartArtifact);
    }

    /** The retryable answer for a read that EDT failed while restarting the context. */
    public static String restartingError(String projectName, Throwable failure)
    {
        return ToolResult.error("EDT was restarting the context of project '" + projectName //$NON-NLS-1$
            + "' and failed the read inside EDT (" + PlatformFailures.describe(failure) //$NON-NLS-1$
            + "). The request itself is fine: wait until list_projects reads 'ready' for '" //$NON-NLS-1$
            + projectName + "' and retry. If it keeps failing once 'ready', run clean_project on '" //$NON-NLS-1$
            + projectName + "'.").toJson(); //$NON-NLS-1$
    }

    /** Outcome of one read attempt: the JSON, or the restart artifact that needs a retry. */
    private static final class ReadAttempt
    {
        volatile String json;
        final AtomicReference<Exception> failure = new AtomicReference<>();
        Exception restartArtifact;
        String lifecycleEvidence;
        volatile boolean skipped;
    }

    private static ReadAttempt attemptRead(String logContext, Supplier<String> read,
        Function<Exception, String> failureJson, Consumer<Runnable> host,
        BooleanSupplier skipWhen, String settleProject, UnaryOperator<String> evidence)
    {
        ReadAttempt attempt = new ReadAttempt();
        host.accept(() -> {
            // Only the probe is consulted here: this may be the UI thread, whose interrupt
            // flag is not the caller's.
            if (skipWhen != null && skipWhen.getAsBoolean())
            {
                attempt.skipped = true;
                return;
            }
            try
            {
                attempt.json = ProjectRestartEvidence.withReadEvidence(evidence, read);
            }
            catch (Exception e)
            {
                attempt.failure.set(e);
            }
        });
        Exception failure = attempt.failure.get();
        if (failure != null)
        {
            String reason = PlatformFailures.restartReason(failure, settleProject, evidence);
            Refusals.log(logContext, failure, reason);
            if (reason != null)
            {
                attempt.restartArtifact = failure;
                // A known stack signature alone must not become evidence for a stackless retry.
                if (PlatformFailures.isStacklessNpe(failure)) { attempt.lifecycleEvidence = reason; }
            }
            else
            {
                attempt.json = failureJson.apply(failure);
            }
        }
        return attempt;
    }

    /** Dispatches reads inside a BM boundary on either host. */
    public static void dispatchRead(String projectName, String taskName, Runnable work)
    {
        dispatch(() -> readOnHost(projectName, taskName, () -> { work.run(); return null; }));
    }

    public static <T> T readOnHost(String projectName, String taskName, Supplier<T> work)
    {
        ProjectContext context = ProjectContext.of(projectName);
        if (context.exists()) return readModel(context.project(), taskName, work);
        return work.get();
    }

    public static <T> T readOnHost(IProject project, String taskName, Supplier<T> work)
    {
        return project != null && project.exists()
            ? readModel(project, taskName, work) : work.get();
    }

    public static String read(String projectName, String taskName, Supplier<String> work)
    {
        ProjectContext context = ProjectContext.of(projectName);
        if (!context.exists()) { return ToolResult.error(ProjectContext.notFoundMessage(projectName)).toJson(); }
        return read(context.project(), taskName, work);
    }

    public static String read(IProject project, String taskName, Supplier<String> work)
    {
        return readModel(project, taskName, work);
    }

    public static <T> T readModel(IProject project, String taskName, Supplier<T> work)
    {
        return readModel(project, taskName, model -> work.get());
    }

    public static <T> T readModel(IProject project, String taskName, Function<IBmModel, T> work)
    {
        Map<IProject, IBmModel> active = READ_SCOPES.get();
        IBmModel captured = active == null ? null : active.get(project);
        if (captured != null) return work.apply(captured);
        var manager = EdtAccess.projects().getBmModelManager();
        var model = BmModelResolver.resolve(project, manager).getModel();
        if (model == null)
        {
            throw Refusals.state("BM model is unavailable for project '" + project.getName()
                + "'. Check list_projects, wait for project loading and retry.");
        }
        return BmTransactions.read(model, taskName, (tx, monitor) -> {
            Map<IProject, IBmModel> scope = READ_SCOPES.get();
            if (scope == null)
            {
                scope = new HashMap<>();
                READ_SCOPES.set(scope);
            }
            scope.put(project, model);
            try { return work.apply(model); }
            finally
            {
                scope.remove(project);
                if (scope.isEmpty()) READ_SCOPES.remove();
            }
        });
    }

    private static final class Windowed
    {
        private static boolean notOnUiThread()
        {
            return org.eclipse.swt.widgets.Display.getCurrent() == null;
        }

        private static Consumer<Runnable> workbenchExecutor()
        {
            var display = org.eclipse.ui.PlatformUI.getWorkbench().getDisplay();
            return display::syncExec;
        }

        private static void dispatch(Runnable work)
        {
            org.eclipse.ui.PlatformUI.getWorkbench().getDisplay().syncExec(work);
        }

        private static void dispatchOnDefaultDisplay(Runnable work)
        {
            var display = org.eclipse.swt.widgets.Display.getDefault();
            if (display.getThread() == Thread.currentThread()) work.run();
            else display.syncExec(work);
        }

        private static void dispatchOnCurrentOrDefaultDisplay(Runnable work)
        {
            if (org.eclipse.swt.widgets.Display.getCurrent() != null) work.run();
            else org.eclipse.swt.widgets.Display.getDefault().syncExec(work);
        }

        private static Consumer<Runnable> defaultDisplayExecutor()
        {
            var display = org.eclipse.swt.widgets.Display.getDefault();
            return display == null || display.isDisposed() ? null : display::syncExec;
        }

        private static boolean defaultDisplayAvailable()
        {
            var display = org.eclipse.swt.widgets.Display.getDefault();
            return display != null && !display.isDisposed();
        }

        private static boolean dispatchRendering(Runnable work)
        {
            var display = org.eclipse.swt.widgets.Display.getDefault();
            if (display == null || display.isDisposed()) return false;
            display.syncExec(work);
            return true;
        }

        private static boolean dispatchAsync(Runnable work)
        {
            var display = org.eclipse.ui.PlatformUI.getWorkbench().getDisplay();
            if (display.getThread() == Thread.currentThread()) { work.run(); return true; }
            display.asyncExec(work);
            return false;
        }
    }
}
