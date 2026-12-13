/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Optional;

import org.eclipse.core.resources.IProject;
import org.eclipse.debug.core.ILaunchConfiguration;

import com.ditrix.edt.mcp.server.host.Log;
import com.e1c.g5.dt.applications.ApplicationException;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.DefaultApplicationLookup;

/** Explicit and default application resolution. */
public final class LaunchApplications
{
    private LaunchApplications() { }

    /**
     * Resolves the effective application id for a launch: returns {@code applicationId}
     * unchanged when it is set, otherwise falls back to the project's <b>default</b>
     * application id.
     *
     * <p>Needed because a runtime-client launch configuration can be created WITHOUT
     * an explicit application binding (its {@code applicationId} attribute is empty).
     * In that case {@code updateBeforeLaunch} has no target to update, the programmatic
     * pre-launch update fails "Application not found", and the EDT launch delegate then
     * pops its interactive "Update infobase before launch?" modal — which blocks the MCP
     * call. Falling back to the project default (the same application
     * {@code get_applications} reports as {@code defaultApplicationId}) lets the update
     * run headlessly so no dialog appears.
     *
     * <p>Bounded (#622): the read is the wedge-prone one, and a fallback that never returns would
     * hold the launch open forever. This String-returning form degrades BOTH ways of not answering
     * — an expired deadline and an {@link ApplicationException} — to the id it was GIVEN, and
     * reports neither.
     *
     * <p><b>That degradation is only safe where a missing default is visible downstream.</b> The
     * degraded value is indistinguishable from "this project has no default", so a caller that
     * turns the result into a LOCK KEY, a mutual-exclusion identity or a measured fact must use
     * {@link #resolveDefaultApplication} instead and branch on
     * {@link DefaultApplicationLookup#inconclusive()} — an empty id keys a DIFFERENT
     * {@link LaunchLifecycleUtils#lockFor} mutex from the real application's, which silently removes the exclusion.
     *
     * @param project the resolved project (may be {@code null})
     * @param applicationId the id from the call / launch config (may be {@code null}/empty)
     * @param appManager the application manager (may be {@code null})
     * @return the given id when non-empty; else the project's default application id;
     *         else the original (possibly empty) value when no default exists
     */
    public static String resolveDefaultApplicationId(IProject project, String applicationId,
            IApplicationManager appManager)
    {
        return resolveDefaultApplication(project, applicationId, appManager,
            ApplicationSupport.LOOKUP_TIMEOUT_MS).id();
    }

    /**
     * Same fallback, reporting WHETHER the default-application read answered.
     *
     * <p>Three outcomes, not two: the id resolved, the project genuinely records no default (the
     * given id is handed back), or the read did not ANSWER — in which case the id handed back is
     * the given one purely as a degradation and says nothing about the project.
     *
     * <p>"Did not answer" covers both ways the read can fail to establish anything: the caller's
     * deadline expired, or the manager RAISED. Only the first outcome is a measured absence, so
     * both of the others set {@link DefaultApplicationLookup#inconclusive()}.
     *
     * @param project the resolved project (may be {@code null})
     * @param applicationId the id from the call / launch config (may be {@code null}/empty)
     * @param appManager the application manager (may be {@code null})
     * @param timeoutMs the caller-side deadline for the one bounded default-application read
     * @return the lookup, never {@code null}
     */
    public static DefaultApplicationLookup resolveDefaultApplication(IProject project,
            String applicationId, IApplicationManager appManager, long timeoutMs)
    {
        if (applicationId != null && !applicationId.isEmpty())
        {
            return new DefaultApplicationLookup(applicationId, null);
        }
        if (appManager == null || project == null)
        {
            return new DefaultApplicationLookup(applicationId, null);
        }
        ApplicationSupport.BoundedRead<Optional<IApplication>> read =
            ApplicationSupport.getDefaultApplicationBounded(appManager, project, timeoutMs);
        if (!read.concluded())
        {
            Log.warning("Error resolving default application for project " //$NON-NLS-1$
                + project.getName() + ": " + read.deadlineFailure()); //$NON-NLS-1$
            return new DefaultApplicationLookup(applicationId, read.deadlineFailure());
        }
        try
        {
            // getDefaultApplication may throw ApplicationException; degrade to the
            // original id (the caller then behaves exactly as before the fallback).
            return new DefaultApplicationLookup(read.valueOrRethrow()
                .map(IApplication::getId)
                .orElse(applicationId), null);
        }
        catch (ApplicationException e)
        {
            // A RAISED lookup establishes exactly as little as an expired one, so it is carried as
            // a failure too. The id handed back is still the degradation the caller arrived with,
            // and an IDENTITY taken from it keys a DIFFERENT lockFor mutex than the real
            // application's - the mutual exclusion #621 exists to preserve.
            Log.error("Error resolving default application for project " //$NON-NLS-1$
                + project.getName(), e);
            return new DefaultApplicationLookup(applicationId,
                defaultLookupRaisedFailure(project, e));
        }
    }

    /**
     * The diagnosis for a default-application lookup that RAISED, worded alongside
     * {@link ApplicationSupport#lookupDeadlineFailure} so both ways of not answering read the same
     * to a caller: nothing about the project was established.
     *
     * @param project the project whose default was being resolved (never {@code null} here)
     * @param failure what the manager raised
     * @return the diagnosis sentence, never {@code null}
     */
    private static String defaultLookupRaisedFailure(IProject project, Throwable failure)
    {
        return "the EDT default-application lookup for project '" + project.getName() //$NON-NLS-1$
            + "' failed: " + PlatformFailures.describe(failure); //$NON-NLS-1$
    }

    /**
     * Resolves the application id EXACTLY the way EDT's launch delegate's
     * {@code findConfiguredApplicationIdentifier} does: the config's persisted
     * {@code ATTR_APPLICATION_ID} when present, else the project's
     * {@code IApplicationManager.getDefaultApplication(project)} id. NOT the
     * synthetic {@code launch:<configName>} our {@code getApplicationIdFor} mints
     * when no real id is persisted — that synthetic id is what once made the duplicate
     * guard miss the delegate's session (and what let the YAXUnit
     * debug path's {@code prepareForFreshLaunch} sweep miss a UI-started session:
     * it never equals the delegate's real/default app id). Returns
     * {@code null} if the id cannot be resolved (no persisted id and no default
     * application).
     *
     * <p>{@code null} now also covers a default-application read that did NOT conclude (#622),
     * and each caller degrades differently: the fresh-run sweep loses its delegate-keyed half, so
     * EDT's code-1003 "Debug session already exists" modal can fire; the standalone pre-flight
     * short-circuits, so the stale-server check it exists for is skipped. Neither is a
     * correctness hole, but both are silent — a caller that needs to SAY so reads the default
     * through {@link #resolveDefaultApplication} instead.
     */
    public static String resolveDelegateApplicationId(ILaunchConfiguration config, String projectName)
    {
        ProjectContext ctx = ProjectContext.of(projectName);
        if (!ctx.isOpen())
        {
            return resolveDelegateApplicationId(config, null, null);
        }
        IApplicationManager appManager = EdtAccess.applications().getApplicationManager();
        return resolveDelegateApplicationId(config, ctx.project(), appManager);
    }

    /**
     * Same delegate-id rule with the project and manager already resolved by the caller.
     *
     * <p>The default-application read gets the full {@link ApplicationSupport#LOOKUP_TIMEOUT_MS}
     * from every caller, including the attribution path. Charging it a smaller share so a later
     * step could keep the rest was tried and reverted: this step's answer is what the later step
     * LOOKS UP, so starving it produces the very {@code null} name the attribution exists to
     * avoid.
     *
     * @param config the launch configuration
     * @param project the resolved project (may be {@code null})
     * @param appManager the application manager (may be {@code null})
     * @return the delegate's application id, or {@code null} when it cannot be resolved
     */
    public static String resolveDelegateApplicationId(ILaunchConfiguration config, IProject project,
        IApplicationManager appManager)
    {
        String realId = LaunchConfigUtils.readAttribute(config,
            LaunchConfigUtils.ATTR_APPLICATION_ID, ""); //$NON-NLS-1$
        if (realId != null && !realId.isEmpty())
        {
            return realId;
        }
        if (project == null || appManager == null)
        {
            return null;
        }
        // resolveDefaultApplication returns the original (empty) value when there is
        // no default — normalize that to null so findRuntimeClientDebugTarget's
        // empty-id guard short-circuits instead of matching on "".
        String resolved = resolveDefaultApplication(project, null, appManager,
            ApplicationSupport.LOOKUP_TIMEOUT_MS).id();
        return resolved != null && !resolved.isEmpty() ? resolved : null;
    }
}
