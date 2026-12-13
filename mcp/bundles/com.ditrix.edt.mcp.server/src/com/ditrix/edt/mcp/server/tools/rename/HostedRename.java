/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.ConsentOperationBudget;

/** Dispatches the rename and translates preview cancellation. */
public final class HostedRename
{
    private HostedRename()
    {
    }

    /**
     * {@code work} behind a refusal asked first, in the same thread: a refusal answers as error JSON and the work
     * never runs. Package-visible for tests.
     */
    public static RenameWork recheckedWork(java.util.function.Supplier<String> refusal, RenameWork work)
    {
        return (progress, monitor) -> {
            String refused = refusal.get();
            return refused != null ? ToolResult.error(refused).toJson() : work.run(progress, monitor);
        };
    }

    /** The rename service call itself, with the monitor its preview passes poll. */
    @FunctionalInterface
    public interface RenameWork
    {
        String run(RenameProgress progress, IProgressMonitor monitor) throws Exception; // NOSONAR arbitrary platform code
    }

    /**
     * Puts the rename on the thread it belongs to (issue #975).
     * <p>
     * A PREVIEW runs right here, on the bounded job's own thread, with that job's monitor: the same
     * shape as EDT's own rename, which builds its refactoring on a forked worker while the UI thread
     * keeps pumping, and as the headless host already did. EDT's UI thread is therefore free for the
     * whole preview - the platform code that needs it (an open editor's save or reconcile) dispatches
     * itself there and gets through - and the deadline's cancel reaches the passes that poll their
     * monitor. A preview stopped that way answers with an error saying so, not with a stack trace.
     * <p>
     * A CONFIRM goes through {@code uiExecutor}, EDT's UI thread on the windowed host, where EDT's
     * rename wizard applies a rename too, and with a never-cancelled monitor: what a confirm writes,
     * and when it stops, is exactly as before.
     *
     * @param objectFqn the rename target, for the stopped-preview message
     * @param newName the new name, for the stopped-preview message
     * @param confirm whether this is the apply call
     * @param uiExecutor runs the confirm on EDT's UI thread (inline on the headless host)
     * @param work the service call
     * @return the action the bounded job runs
     */
    public static IRenameAction hostedAction(String objectFqn, String newName, boolean confirm,
        Consumer<Runnable> uiExecutor, RenameWork work)
    {
        return (progress, monitor) -> {
            AtomicReference<String> resultRef = new AtomicReference<>();
            IProgressMonitor serviceMonitor = confirm ? new NullProgressMonitor() : monitor;
            Runnable body = () -> {
                try
                {
                    resultRef.set(work.run(progress, serviceMonitor));
                }
                catch (Exception e)
                {
                    if (!confirm && (serviceMonitor.isCanceled() || isCancellation(e)))
                    {
                        resultRef.set(ToolResult.error(previewStoppedError(objectFqn, newName)).toJson());
                        return;
                    }
                    Log.error("Error in rename_metadata_object", e); //$NON-NLS-1$
                    resultRef.set(ToolResult.error(e.getMessage()).toJson());
                }
            };
            if (confirm)
            {
                uiExecutor.accept(ConsentOperationBudget.bindCurrent(body));
            }
            else
            {
                body.run();
            }
            return resultRef.get();
        };
    }

    /** Whether {@code failure} is, or was caused by, a cancelled monitor. */
    static boolean isCancellation(Throwable failure)
    {
        int depth = 0;
        for (Throwable current = failure; current != null && depth < 16; current = current.getCause(), depth++)
        {
            if (current instanceof OperationCanceledException)
            {
                return true;
            }
        }
        return false;
    }

    /** The answer of a preview whose monitor was cancelled before it finished. */
    static String previewStoppedError(String objectFqn, String newName)
    {
        return "The preview of '" + objectFqn + "' -> '" + newName + "' was stopped at its " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "deadline or by cancel_job before EDT finished computing the change points. Nothing " //$NON-NLS-1$
            + "was renamed. Retry with a larger '" + RenameOptions.KEY_TIMEOUT + "', or rename the object in EDT's " //$NON-NLS-1$ //$NON-NLS-2$
            + "metadata editor."; //$NON-NLS-1$
    }

    /**
     * The rename action run under the deadline. Production runs a preview on the bounded job's own
     * thread and hands a confirm to the UI thread (see {@link #hostedAction}); tests substitute a
     * controllable action to exercise the deadline without a live workbench.
     */
    @FunctionalInterface
    public interface IRenameAction
    {
        /**
         * Performs the rename.
         *
         * @param progress the sink the work publishes its phase to
         * @param monitor the bounded job's monitor, cancelled at the deadline and when the job is
         *     interrupted; work that polls it stops early
         * @return the tool's response payload
         * @throws Exception any failure - captured by {@link com.ditrix.edt.mcp.server.utils.BoundedJob}, never propagated out of
         *     the job thread
         */
        String rename(RenameProgress progress, IProgressMonitor monitor) throws Exception; // NOSONAR the work is arbitrary platform code
    }
}
