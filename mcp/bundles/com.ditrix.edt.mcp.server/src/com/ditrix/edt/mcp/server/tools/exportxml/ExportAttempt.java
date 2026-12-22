/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.exportxml;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Locale;
import java.util.function.BiFunction;
import java.util.function.LongPredicate;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressReporter;
import com.ditrix.edt.mcp.server.utils.BinaryToXmlConverter;
import com.ditrix.edt.mcp.server.utils.CliReflectionErrors;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.tools.exportxml.ExportPublication.PublicationRefusedException;

/** Runs the staged CLI call and its single retry, publishing only a proven export. */
final class ExportAttempt
{
    private final ExportSupport support;
    private final LongPredicate pause;
    private final BiFunction<String, Long, List<String>> settle;
    private final String projectName;
    private final Path outputPath;
    private final ProgressReporter progress;
    private final IProgressMonitor monitor;
    private final ExportState state;

    // Confined to one worker. Ownership transfers only after a successful publication.
    private Path staging;
    /** A call returned, so EDT did run an export and may have written: a later failure is no refusal to start. */
    private boolean callReturned;

    /** How the single retry waits: the pause before it and the settle of the project's snapshot. */
    record RetryPacing(LongPredicate pause, BiFunction<String, Long, List<String>> settle)
    {
    }

    /** What one attempt exports and publishes: the destination as read, its kind and the CLI method to call. */
    record Plan(BasicFileAttributes destination, ExportKind kind, boolean outsideWorkspace, Method method, Object api)
    {
    }

    ExportAttempt(ExportSupport support, RetryPacing pacing, String projectName, Path outputPath,
        ProgressReporter progress, IProgressMonitor monitor, ExportState state)
    {
        this.support = support;
        this.pause = pacing.pause();
        this.settle = pacing.settle();
        this.projectName = projectName;
        this.outputPath = outputPath;
        this.progress = progress;
        this.monitor = monitor;
        this.state = state;
    }

    void run(Plan plan)
    {
        ExportKind kind = plan.kind();
        Method method = plan.method();
        Object api = plan.api();
        try
        {
            checkBudget(monitor);
            staging = support.prepareStage(outputPath, () -> state.filesystemPrepared = true);
            progress.add("Exporting configuration to XML files."); //$NON-NLS-1$
            checkBudget(monitor);
            if (!state.tryEnter(monitor))
            {
                return;
            }
            invokeExport(method, api, projectName, staging);
            callReturned = true;
            List<String> roots = expectedRoots(kind);
            boolean rootsRefused = kind.externalObjects() && roots == null;
            if (rootsRefused || !confirmRoot(roots, method, api))
            {
                return;
            }
            publish(plan.destination(), kind.externalObjects(), roots, plan.outsideWorkspace());
        }
        catch (PublicationRefusedException refused)
        {
            // The filesystem state is fully known (nothing moved, or the previous output restored): a settled error.
            state.observeSettled(ToolResult.error(refused.getMessage() + " " //$NON-NLS-1$
                + McpConstants.EXPORT_NOT_PUBLISHED).toJson());
        }
        catch (Error e) // NOSONAR record the Error as the attempt's failure, then rethrow it
        {
            state.failure.set(e);
            throw e;
        }
        catch (Exception e)
        {
            if (interrupts(e) || !nothingWritten() || !refusedByUnstartedProject(e))
            {
                recordFailure(e);
            }
        }
        finally
        {
            // This is the bounded job's own finally, never the timed-out owner's cleanup.
            if (staging != null && !BinaryToXmlConverter.deleteQuietly(staging))
            {
                Log.warning("Cannot clean export staging directory: " + staging); //$NON-NLS-1$
            }
        }
    }

    /**
     * Settles the refusal when EDT failed before it wrote anything and keeps listing a temporary project it does not
     * start. Read only after EDT's own failure: EDT waits by itself for a project that is starting, however long it takes.
     */
    private boolean refusedByUnstartedProject(Exception failure)
    {
        List<String> unstarted = support.unstartedTemporaryProjects();
        for (int reading = 1; !unstarted.isEmpty() && reading < XmlExport.PROJECT_START_READS; reading++)
        {
            if (!pause.test(XmlExport.PROJECT_START_PAUSE_MS))
            {
                return false;
            }
            unstarted = unstarted.stream().filter(support.unstartedTemporaryProjects()::contains).toList();
        }
        if (unstarted.isEmpty())
        {
            return false;
        }
        state.observeSettled(ToolResult.error(String.format(Locale.ROOT,
            McpConstants.EXPORT_BLOCKED_BY_UNSTARTED_PROJECT, String.join(", ", unstarted), //$NON-NLS-1$
            PlatformFailures.describe(failure))).toJson());
        return true;
    }

    /** Whether EDT failed in its first call and left nothing in the staging directory. */
    private boolean nothingWritten()
    {
        try
        {
            return !callReturned && staging != null && ExportDestination.isEmptyDirectory(staging);
        }
        catch (IOException unreadable)
        {
            return false;
        }
    }

    private static boolean interrupts(Exception e)
    {
        return e instanceof OperationCanceledException || e instanceof InterruptedException;
    }

    /**
     * The roots this export must prove: {@code null} for a configuration; for external objects the model's roots,
     * read now when EDT had not started the project before handoff. Unreadable or empty roots settle a refusal.
     */
    private List<String> expectedRoots(ExportKind kind)
    {
        if (!kind.externalObjects())
        {
            return null; // NOSONAR null selects the Configuration.xml root
        }
        List<String> roots = kind.externalRoots();
        String refusal = null;
        try
        {
            roots = roots != null ? roots : support.externalRoots(projectName);
        }
        catch (IllegalStateException unreadable)
        {
            refusal = unreadable.getMessage();
        }
        if (refusal == null && roots == null)
        {
            refusal = ProjectContext.unreadableExternalRootMessage(projectName);
        }
        else if (refusal == null && roots.isEmpty())
        {
            refusal = XmlExport.emptyExternalProject(projectName);
        }
        if (refusal != null)
        {
            state.observeSettled(ToolResult.error(refusal + " " + McpConstants.EXPORT_NOT_PUBLISHED).toJson()); //$NON-NLS-1$
            return null; // NOSONAR the settled refusal is the answer
        }
        return roots;
    }

    private boolean confirmRoot(List<String> externalRoots, Method method, Object api) throws Exception
    {
        ExportRoot root = ExportRoot.inspect(staging, externalRoots);
        boolean retried = false;
        List<String> notReady = List.of();

        if (root == ExportRoot.MISSING && !monitor.isCanceled() && awaitRetry())
        {
            notReady = settle.apply(projectName, Math.min(XmlExport.RETRY_SETTLE_TIMEOUT_MS, progress.remainingMillis()));
            root = ExportRoot.inspect(staging, externalRoots);
            if (root == ExportRoot.MISSING && !monitor.isCanceled())
            {
                resetStage();
                retried = true;
                checkBudget(monitor);
                if (!state.tryEnter(monitor))
                {
                    return false;
                }
                invokeExport(method, api, projectName, staging);
                root = ExportRoot.inspect(staging, externalRoots);
            }
        }
        checkBudget(monitor);
        if (root == ExportRoot.PARTIAL)
        {
            state.observeSettled(ToolResult.error(ExportReport.partialExportError(projectName,
                ExportRoot.missing(staging, externalRoots), externalRoots.size())).toJson());
        }
        else if (root != ExportRoot.PROVEN)
        {
            String expected = ExportRoot.expected(outputPath, externalRoots);
            state.observeSettled(ToolResult.error(ExportReport.notExportedError(expected, projectName, retried, notReady))
                .toJson());
        }
        return root == ExportRoot.PROVEN;
    }

    private boolean awaitRetry()
    {
        progress.add("No root XML was written; settling project before the single retry."); //$NON-NLS-1$
        return pause.test(Math.min(XmlExport.RETRY_PAUSE_MS, progress.remainingMillis())) && !monitor.isCanceled();
    }

    private void resetStage() throws IOException
    {
        // Never mix the first attempt's subordinate files into the retry.
        if (!BinaryToXmlConverter.deleteQuietly(staging))
        {
            throw new IOException("Cannot clean export staging directory: " + staging); //$NON-NLS-1$
        }
        staging = null;
        checkBudget(monitor);
        staging = support.prepareStage(outputPath, () -> state.filesystemPrepared = true);
    }

    private void publish(BasicFileAttributes destination, boolean externalObjects, List<String> externalRoots,
        boolean outsideWorkspace) throws IOException
    {
        String completed = ExportReport.success(projectName, outputPath, externalRoots, outsideWorkspace);
        if (!state.allowPublication(monitor))
        {
            return;
        }
        // Rename whole directories so the destination never contains files from both exports.
        Path retired = support.publish(staging, outputPath, destination, externalObjects,
            pending -> state.observeSettled(pending == null ? completed : completed + "\n\n> " //$NON-NLS-1$
                + String.format(Locale.ROOT, McpConstants.EXPORT_RETIRED_CLEANUP_PENDING, pending)));
        staging = null;
        if (retired != null)
        {
            try
            {
                state.retirementFinished(completed, retired, support.cleanRetired(retired));
            }
            catch (RuntimeException cleanupFailure)
            {
                state.retirementFinished(completed, retired, false);
            }
        }
    }

    static void checkBudget(IProgressMonitor monitor)
    {
        if (monitor.isCanceled())
        {
            throw new OperationCanceledException();
        }
    }

    /** One CLI call; EDT reports failures by exception, an interrupt flag is left untouched. */
    private static void invokeExport(Method method, Object api, String projectName, Path outputPath)
        throws Exception // NOSONAR rethrows the reflective call's own checked exception unchanged
    {
        try
        {
            method.invoke(api, projectName, outputPath);
        }
        catch (InvocationTargetException wrapped)
        {
            Throwable cause = wrapped;
            while (cause instanceof InvocationTargetException invocation && invocation.getCause() != null)
            {
                cause = invocation.getCause();
            }
            if (cause instanceof Exception exception)
            {
                throw exception;
            }
            if (cause instanceof Error error)
            {
                throw error;
            }
            throw wrapped;
        }
    }

    private void recordFailure(Exception e)
    {
        if (e instanceof InterruptedException)
        {
            Thread.currentThread().interrupt();
        }
        state.failure.set(e);
        if (!interrupts(e))
        {
            state.operationError = CliReflectionErrors.toErrorJson(e, "Export", "CLI"); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }
}
