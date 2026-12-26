/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.git;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.egit.core.op.BranchOperation;
import org.eclipse.jgit.api.CheckoutResult;
import org.eclipse.jgit.lib.Repository;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.PendingInterrupt;
import com.ditrix.edt.mcp.server.utils.WriteStartGate;

/**
 * Owns one EGit operation and the evidence read by both completion paths.
 * EGit applies workspace scheduling rules and refreshes mapped projects during checkout.
 * Keep that dependency here so the reload policy only needs the JGit result.
 */
// EGit exposes checkout with workspace refresh only through its internal BranchOperation.
@SuppressWarnings("restriction")
final class EGitCheckoutJob extends Job
{
    private final IProject project;
    private final Repository repository;
    private final BranchOperation operation;
    private final WriteStartGate start = WriteStartGate.within(
        TimeUnit.SECONDS.toMillis(GitCheckoutSupport.CHECKOUT_TIMEOUT_SECONDS));
    private final AtomicReference<Exception> failure = new AtomicReference<>();

    EGitCheckoutJob(IProject project, Repository repository, String fullRef)
    {
        super("Checkout git branch: " + fullRef); //$NON-NLS-1$
        this.project = project;
        this.repository = repository;
        operation = new BranchOperation(repository, fullRef)
        {
            @Override
            public ISchedulingRule getSchedulingRule()
            {
                // execute() asks again for the rule it passes to IWorkspace.run. Refuse here, before the
                // workspace runnable, never on an IllegalArgumentException or NOT_TRIED after possible writes.
                ISchedulingRule required = super.getSchedulingRule();
                ISchedulingRule held = EGitCheckoutJob.this.getRule();
                if (start.entered() && required != null && (held == null || !held.contains(required)))
                {
                    throw new GitModelGuard.Refusal("The checkout now covers additional workspace projects"); //$NON-NLS-1$
                }
                return required;
            }
        };
        // The caller already holds BranchBindingLock. Acquire EGit's rule before run(), never the lock from run().
        setRule(operation.getSchedulingRule());
        setUser(false);
        setSystem(true);
    }

    @Override
    protected IStatus run(IProgressMonitor monitor)
    {
        try
        {
            // BranchOperation.execute nests its workspace operation under the rule this Job now holds.
            GitModelGuard.checkCheckout(project, repository.getWorkTree());
            if (monitor.isCanceled() || !start.enter())
            {
                return Status.CANCEL_STATUS;
            }
            operation.execute(monitor);
        }
        catch (CoreException | GitModelGuard.Refusal e)
        {
            // A waiter that already stopped this checkout owns the refusal.
            if (!failure.compareAndSet(null, e))
            {
                return Status.CANCEL_STATUS;
            }
        }
        return Status.OK_STATUS;
    }

    boolean entered()
    {
        // The scheduling gate can admit execute() but its nested rule can still exclude the checkout.
        return start.entered() && !(failure.get() instanceof GitModelGuard.Refusal);
    }

    /** A cancelled rule wait can end without run() ever being called. Exclude a later start before reporting it. */
    boolean stopBeforeEntry()
    {
        if (!start.giveUp())
        {
            return false;
        }
        if (failure.compareAndSet(null, new GitModelGuard.Refusal("The wait for other work on these projects to end was cancelled or timed out")) //$NON-NLS-1$
            && getState() != Job.NONE)
        {
            // The gate has already excluded the write. Cancellation only frees the queue slot.
            PendingInterrupt.setAside(this::cancel);
        }
        return true;
    }

    Exception failure()
    {
        return failure.get();
    }

    CheckoutResult checkoutResult()
    {
        return entered() ? operation.getResult(repository) : null;
    }

    /** JGit's status after a late checkout, or {@code null} when it has none (or cannot be read). */
    CheckoutResult.Status lateStatus()
    {
        try
        {
            CheckoutResult result = checkoutResult();
            return result == null ? null : result.getStatus();
        }
        catch (RuntimeException e) // NOSONAR an unreadable status is concluded as unknown (pinned)
        {
            Log.error("git checkout: the result of a late checkout could not be read", e); //$NON-NLS-1$
            return null;
        }
    }
}
