/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Optional;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.debug.core.ILaunchConfiguration;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.AttributionNames;
import com.ditrix.edt.mcp.server.utils.LaunchLifecycleUtils.DefaultApplicationLookup;

/** Target identity used to attribute EDT update dialogs. */
public final class LaunchAttribution
{
    private LaunchAttribution() { }

    /**
     * Resolves BOTH attribution names from ONE bounded application read.
     *
     * <p>The two names come off the same {@link IApplication}, so reading it twice doubled the
     * cost of a wedged manager for no new information: a launch arms both matchers, and the pair
     * is what the launch actually pays. One read, one budget
     * ({@link LaunchLifecycleUtils#ATTRIBUTION_LOOKUP_TIMEOUT_MS}).
     *
     * <p>The result separates "this application has no such name" from "the read did not
     * conclude". That distinction is NOT cosmetic, which is why it is carried out of here: a null
     * infobase name degrades the caller's {@code externalInfobaseChanges} policy to {@code cancel}
     * in {@code LaunchUpdateDialogAutoConfirmer}, and the advice attached to that cancel
     * ("retrying will not help") is true for an application that resolves no infobase and FALSE
     * for a ten-second deadline.
     *
     * @param appManager the EDT application manager (may be {@code null})
     * @param project the project the application belongs to (may be {@code null})
     * @param applicationId the application id (may be {@code null})
     * @return the names, never {@code null}
     */
    public static AttributionNames attributionNames(IApplicationManager appManager,
        IProject project, String applicationId)
    {
        return attributionNames(appManager, project, applicationId,
            LaunchLifecycleUtils.ATTRIBUTION_LOOKUP_TIMEOUT_MS);
    }

    /**
     * Attribution names for the application a launch configuration's DELEGATE starts: its persisted
     * {@code ATTR_APPLICATION_ID}, else the project's default. Unlike feeding
     * {@link LaunchApplications#resolveDelegateApplicationId} into {@link #attributionNames}, a default lookup that
     * did not answer stays INCONCLUSIVE instead of collapsing into a definitive "no name".
     *
     * @param config the launch configuration (may be {@code null})
     * @param project the resolved project (may be {@code null})
     * @param appManager the application manager (may be {@code null})
     * @return the names, never {@code null}
     */
    public static AttributionNames delegateAttributionNames(ILaunchConfiguration config,
        IProject project, IApplicationManager appManager)
    {
        String realId = null;
        if (config != null)
        {
            try
            {
                realId = config.getAttribute(LaunchConfigUtils.ATTR_APPLICATION_ID, ""); //$NON-NLS-1$
            }
            catch (CoreException e)
            {
                // The persisted id was never read, so a default lookup would answer a different question.
                Log.error("Attribution: could not read the launch configuration's application id", e); //$NON-NLS-1$
                return attributionUnanswered();
            }
        }
        if (realId != null && !realId.isEmpty())
        {
            return attributionNames(appManager, project, realId);
        }
        return inheritedApplicationId(project, appManager);
    }

    private static AttributionNames inheritedApplicationId(IProject project, IApplicationManager appManager)
    {
        if (project == null || appManager == null)
        {
            return attributionNames(null, null, null);
        }
        DefaultApplicationLookup lookup = LaunchApplications.resolveDefaultApplication(project, null, appManager,
            ApplicationSupport.LOOKUP_TIMEOUT_MS);
        if (lookup.inconclusive())
        {
            return attributionUnanswered();
        }
        String defaultId = lookup.id();
        return attributionNames(appManager, project,
            defaultId != null && !defaultId.isEmpty() ? defaultId : null);
    }

    /**
     * The names for a lookup that did not ANSWER (deadline or raise): unknown, not absent, so the
     * caller does not attach the permanent "retrying will not help" advice to it.
     *
     * @return inconclusive names, never {@code null}
     */
    public static AttributionNames attributionUnanswered()
    {
        return new AttributionNames(null, null, true);
    }

    /**
     * Same lookup with the deadline explicit, so a test can drive the non-concluded branch without
     * waiting out {@link LaunchLifecycleUtils#ATTRIBUTION_LOOKUP_TIMEOUT_MS}. Production always calls the overload
     * above.
     *
     * @param appManager the EDT application manager (may be {@code null})
     * @param project the project the application belongs to (may be {@code null})
     * @param applicationId the application id (may be {@code null})
     * @param timeoutMs the caller-side deadline for the one bounded application read
     * @return the names, never {@code null}
     */
    public static AttributionNames attributionNames(IApplicationManager appManager,
        IProject project, String applicationId, long timeoutMs)
    {
        if (appManager == null || project == null || applicationId == null || applicationId.isEmpty())
        {
            // Nothing to look up: definitively unattributable, and no read was attempted.
            return new AttributionNames(null, null, false);
        }
        try
        {
            ApplicationSupport.BoundedRead<Optional<IApplication>> read =
                ApplicationSupport.getApplicationBounded(appManager, project, applicationId,
                    timeoutMs);
            if (!read.concluded())
            {
                // Logged, not swallowed: this is the read whose failure silently degrades a
                // writing policy to 'cancel', so it must leave a trace the reader can find.
                Log.warning("Attribution lookup for application '" + applicationId //$NON-NLS-1$
                    + "' did not conclude: " + read.deadlineFailure()); //$NON-NLS-1$
                return new AttributionNames(null, null, true);
            }
            if (read.failure() != null)
            {
                // A RAISED read answered nothing either. Folding it into "this application has no
                // name" would attach the permanent advice ("retrying will not help") to a
                // manager failure that a retry may well get past.
                Log.error("Attribution lookup for application '" + applicationId //$NON-NLS-1$
                    + "' failed", read.failure()); //$NON-NLS-1$
                return new AttributionNames(null, null, true);
            }
            // Both failure channels are already handled above, so this cannot rethrow.
            Optional<IApplication> app = read.valueOrRethrow();
            return new AttributionNames(app.map(LaunchAttribution::conflictAttributionName)
                .orElse(null), app.map(LaunchAttribution::serverNameOf).orElse(null), false);
        }
        catch (Exception e) // NOSONAR a best-effort hint must never break a launch
        {
            // Only what happens AFTER the read concluded lands here (name extraction is
            // reflective), and that really is "no such name": the application resolved.
            return new AttributionNames(null, null, false);
        }
    }

    /**
     * Resolves the WST server's own name for {@code applicationId} — the string EDT quotes in its
     * standalone-server port-conflict modal.
     *
     * <p>Read from the server, never parsed out of the dialog. EDT builds that title as
     * {@code "<localized prefix> <infobase>"}, so recognising it by the infobase alone accepts a
     * DIFFERENT server whose name merely ends the same way ("Base" matches "… for My Base") - and
     * the answer this name authorises REWRITES the named server's configuration.
     *
     * @param appManager the EDT application manager (may be {@code null})
     * @param project the project the application belongs to (may be {@code null})
     * @param applicationId the application id (may be {@code null})
     * @return the server name, or {@code null} when it cannot be resolved
     */
    public static String attributionServerName(IApplicationManager appManager, IProject project,
        String applicationId)
    {
        return attributionNames(appManager, project, applicationId).serverName();
    }

    /**
     * Reflective {@code IServerApplication.getServer().getName()}. Reflective because the WST
     * server types are not on this bundle's classpath, and best-effort because a name that will
     * not resolve must degrade to "cannot attribute", never to a failed launch.
     *
     * @param application the application (may be {@code null})
     * @return the backing server's name, or {@code null}
     */
    private static String serverNameOf(IApplication application)
    {
        if (application == null)
        {
            return null;
        }
        try
        {
            Object server = application.getClass().getMethod("getServer").invoke(application); //$NON-NLS-1$
            if (server == null)
            {
                return null;
            }
            Object name = server.getClass().getMethod("getName").invoke(server); //$NON-NLS-1$
            return name == null ? null : trimToNullName(name.toString());
        }
        catch (Exception | LinkageError e) // NOSONAR not a server application, or an older API
        {
            return null;
        }
    }

    /** {@code null} for a blank name, the trimmed value otherwise. */
    private static String trimToNullName(String value)
    {
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * Resolves the name EDT interpolates into its "Infobase \"<name>\" configuration was
     * changed…" conflict modal: the bound {@link com._1c.g5.v8.dt.platform.services.model
     * .InfobaseReference}'s name, since an application's own (localized) name can differ from
     * the infobase registered in EDT. Falls back to the application name when no reference
     * resolves. Both are only attribution HINTS — a {@code null} simply means "cannot attribute".
     *
     * @param application the application being updated (may be {@code null})
     * @return the infobase name, or {@code null}
     */
    public static String conflictAttributionName(IApplication application)
    {
        try
        {
            InfobaseReference ref = InfobaseAccessSupport.resolveInfobaseReference(application);
            if (ref != null)
            {
                String name = ref.getName();
                if (name != null && !name.trim().isEmpty())
                {
                    return name.trim();
                }
            }
        }
        catch (Exception e) // NOSONAR a best-effort hint must never break the update
        {
            Log.info("Conflict attribution: no infobase reference for the application"); //$NON-NLS-1$
        }
        return safeApplicationName(application);
    }

    /**
     * Returns the application's display name — the string EDT interpolates into its
     * "Infobase \"<name>\" configuration was changed…" conflict modal — or {@code null} when
     * it cannot be read. Fully guarded: a name is only an attribution HINT, never a
     * precondition of the update itself.
     *
     * @param application the application being updated (may be {@code null})
     * @return the name, or {@code null}
     */
    private static String safeApplicationName(IApplication application)
    {
        if (application == null)
        {
            return null;
        }
        try
        {
            return application.getName();
        }
        catch (RuntimeException e) // NOSONAR a hint must never break the update
        {
            return null;
        }
    }
}
