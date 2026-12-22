/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseAssociation.createInfobaseDirectory;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationServices.resolveCreationOperation;

import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import org.eclipse.core.runtime.jobs.Job;

import com._1c.g5.v8.dt.platform.services.core.operations.IInfobaseCreationOperation;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.v8.dt.platform.services.model.ModelFactory;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.InfobaseBindings;
import com.ditrix.edt.mcp.server.utils.McpJobs;

/** Creates the database with the platform job and waits for a bounded interval. */
final class InfobaseCreationJob
{
    private InfobaseCreationJob()
    {
    }

    /** Background-Job timeout for the actual infobase creation (1cv8 process). */
    static final long CREATE_TIMEOUT_SECONDS = 120;

    /**
     * Creates a brand-new database via the platform creation operation (mode='create', step 6). Probes
     * for a registered platform runtime first (fail fast, no hang), asks {@code commit} right before the first
     * change ({@code false} changes nothing), creates the directory, then runs {@code perform()} in a
     * bounded background Job (never on the UI thread) — the {@code perform} side effect and the Job
     * schedule stay inline here at the SAME sequence point. Returns a ready error tool-result JSON on
     * the SAME early-return cases (no runtime / timeout / interrupted / job error) the inline code
     * produced, else {@code null}.
     */
    static String createDatabase(InfobaseReference ibRef, String platform,
            String infobaseName, Path infobaseDir, BooleanSupplier commit)
    {
        IInfobaseCreationOperation creationOp = resolveCreationOperation();
        if (creationOp == null)
        {
            return noPlatformError();
        }

        final IInfobaseCreationOperation.Descriptor descriptor =
            buildCreationDescriptor(ibRef, platform);

        if (!commit.getAsBoolean())
        {
            return ToolResult.error(McpConstants.NOTHING_RAN).toJson();
        }
        String directoryError = createInfobaseDirectory(infobaseDir);
        if (directoryError != null)
        {
            return directoryError;
        }

        final IInfobaseCreationOperation finalOp = creationOp;
        final AtomicReference<Exception> jobError = new AtomicReference<>();
        final String jobInfobaseName = infobaseName;

        Job createJob = new Job("Create infobase: " + jobInfobaseName) //$NON-NLS-1$
        {
            @Override
            protected org.eclipse.core.runtime.IStatus run(
                    org.eclipse.core.runtime.IProgressMonitor monitor)
            {
                try
                {
                    InfobaseBindings.mutate(monitor, nativeMonitor -> finalOp.perform(descriptor, nativeMonitor));
                }
                catch (Exception e)
                {
                    jobError.set(e);
                }
                return org.eclipse.core.runtime.Status.OK_STATUS;
            }
        };
        createJob.setUser(false);
        createJob.setSystem(true);
        McpJobs.schedule(createJob);

        String waitError = awaitCreateJob(createJob, infobaseDir);
        if (waitError != null)
        {
            return waitError;
        }

        if (jobError.get() != null)
        {
            Exception ex = jobError.get();
            Log.error("create_infobase: creation failed for " + infobaseDir, ex); //$NON-NLS-1$
            return ToolResult.error("Infobase creation failed: " + ex.getMessage() //$NON-NLS-1$
                + ". Verify that a compatible 1C platform is installed and that the " //$NON-NLS-1$
                + "target directory '" + infobaseDir + "' is accessible.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }

        Log.info("create_infobase: infobase created at " + infobaseDir); //$NON-NLS-1$
        return null;
    }

    /** @return the refusal of mode='create' without a registered platform runtime */
    static String noPlatformError()
    {
        return ToolResult.error("No 1C platform runtime is registered in EDT - cannot " //$NON-NLS-1$
            + "create a new infobase. Register a 1C:Enterprise platform installation in EDT " //$NON-NLS-1$
            + "(Window -> Preferences -> 1C:Enterprise -> Installed Installations) and retry, " //$NON-NLS-1$
            + "or use mode='register' for an existing infobase.").toJson(); //$NON-NLS-1$
    }

    /**
     * Joins the create Job with the bounded {@link #CREATE_TIMEOUT_SECONDS} timeout and maps the
     * outcome to the SAME error tool-result JSON the inline code produced: a timeout message (Job
     * cancelled) when it did not finish, or an interrupted message (interrupt flag restored) when the
     * join threw. Returns {@code null} when the Job finished within the budget. The {@code InterruptedException}
     * from {@code join} is handled inline here (not propagated) exactly as before.
     */
    static String awaitCreateJob(Job createJob, Path infobaseDir)
    {
        return awaitCreationJob(createJob, () -> "Infobase creation timed out after " //$NON-NLS-1$
            + CREATE_TIMEOUT_SECONDS + " seconds. The 1cv8 process may still be running. " //$NON-NLS-1$
            + "Check the EDT log and the target directory '" + infobaseDir //$NON-NLS-1$
            + "' for partial results.", () -> "Infobase creation was interrupted."); //$NON-NLS-1$ //$NON-NLS-2$
    }

    static String awaitCreationJob(Job createJob, Supplier<String> timeoutMessage,
            Supplier<String> interruptedMessage)
    {
        return awaitCreationJob(createJob, TimeUnit.SECONDS.toMillis(CREATE_TIMEOUT_SECONDS),
            timeoutMessage, interruptedMessage);
    }

    static String awaitCreationJob(Job createJob, long timeoutMs, Supplier<String> timeoutMessage,
            Supplier<String> interruptedMessage)
    {
        try
        {
            if (!createJob.join(timeoutMs, null))
            {
                createJob.cancel();
                return ToolResult.error(timeoutMessage.get()).toJson();
            }
        }
        catch (InterruptedException interrupted)
        {
            Thread.currentThread().interrupt();
            return ToolResult.error(interruptedMessage.get()).toJson();
        }
        return null;
    }

    /**
     * Builds the {@link IInfobaseCreationOperation.Descriptor} for the create Job (read-only
     * construction — no platform call is made here). The optional platform mask is applied only when
     * non-empty, identical to the inline builder.
     */
    static IInfobaseCreationOperation.Descriptor buildCreationDescriptor(InfobaseReference ibRef,
            String platform)
    {
        IInfobaseCreationOperation.Builder builder = new IInfobaseCreationOperation.Builder()
            .infobaseReference(ibRef)
            .createNew(true)
            .addReference(true)
            .arguments(ModelFactory.eINSTANCE.createCreateInfobaseArguments());
        if (platform != null && !platform.isEmpty())
        {
            builder.platform(platform);
        }
        return builder.build();
    }
}
