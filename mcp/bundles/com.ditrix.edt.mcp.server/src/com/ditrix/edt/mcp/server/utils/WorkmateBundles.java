/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;

import com.ditrix.edt.mcp.server.utils.WorkmateGateway.GatewayException;

/** Finds installed Workmate bundles and reports their versions and lifecycle states. */
final class WorkmateBundles
{
    private WorkmateBundles()
    {
    }

    static final String AI_BUNDLE = "com.e1c.edt.ai"; //$NON-NLS-1$
    static final String UI_COMMON_BUNDLE = "com.e1c.edt.ai.ui.common"; //$NON-NLS-1$
    static final String UI_BUNDLE = "com.e1c.edt.ai.ui"; //$NON-NLS-1$
    private static final String CONTEXT_BUNDLE = "com.e1c.edt.ai.context"; //$NON-NLS-1$

    /**
     * Appends runtime evidence to every structure refusal, including failures outside the
     * two version probes. Diagnostics must identify the installation that was actually seen.
     */
    static String installedWorkmateBundles()
    {
        try
        {
            Bundle owner = FrameworkUtil.getBundle(WorkmateGateway.class);
            if (owner == null)
            {
                return " (installed: unavailable; EDT-MCP is not loaded as an OSGi bundle)"; //$NON-NLS-1$
            }
            BundleContext context = owner.getBundleContext();
            if (context == null)
            {
                return " (installed: unavailable; EDT-MCP BundleContext is null)"; //$NON-NLS-1$
            }
            Bundle[] bundles = context.getBundles();
            if (bundles == null)
            {
                return " (installed: unavailable; BundleContext returned no bundle list)"; //$NON-NLS-1$
            }
            String[] workmateBundleNames = {
                AI_BUNDLE, UI_BUNDLE, UI_COMMON_BUNDLE, CONTEXT_BUNDLE
            };
            StringBuilder detected = new StringBuilder();
            for (String symbolicName : workmateBundleNames)
            {
                appendBundleInfo(detected, symbolicName, bundles);
            }
            return detected.length() == 0
                ? " (installed: no known 1C:Workmate bundles detected)" //$NON-NLS-1$
                : " (installed: " + detected + ')'; //$NON-NLS-1$
        }
        catch (RuntimeException | LinkageError e) // NOSONAR diagnostics must never hide the refusal
        {
            return " (installed: bundle discovery failed with " //$NON-NLS-1$
                + e.getClass().getSimpleName() + ')';
        }
    }

    private static void appendBundleInfo(StringBuilder detected, String symbolicName, Bundle[] bundles)
    {
        for (Bundle bundle : bundles)
        {
            if (symbolicName.equals(bundle.getSymbolicName()))
            {
                if (detected.length() > 0)
                {
                    detected.append(", "); //$NON-NLS-1$
                }
                // The STATE belongs here as much as the version. "class not found" has
                // two very different causes - the build genuinely does not carry that
                // class, or the bundle never resolved and can load nothing - and only
                // the state tells them apart. Without it the same sentence sends the
                // reader to reinstall Workmate in both cases.
                detected.append(symbolicName)
                    .append(' ')
                    .append(bundle.getVersion())
                    .append(" [") //$NON-NLS-1$
                    .append(bundleStateName(bundle.getState()))
                    .append(']');
                break;
            }
        }
    }

    /**
     * Names an OSGi bundle state for the diagnostics above.
     *
     * @param state the value returned by {@code Bundle.getState()}
     * @return the OSGi name of that state, or the raw number when it is not a known one
     */
    static String bundleStateName(int state)
    {
        switch (state)
        {
            case Bundle.UNINSTALLED:
                return "UNINSTALLED"; //$NON-NLS-1$
            case Bundle.INSTALLED:
                return "INSTALLED"; //$NON-NLS-1$
            case Bundle.RESOLVED:
                return "RESOLVED"; //$NON-NLS-1$
            case Bundle.STARTING:
                return "STARTING"; //$NON-NLS-1$
            case Bundle.STOPPING:
                return "STOPPING"; //$NON-NLS-1$
            case Bundle.ACTIVE:
                return "ACTIVE"; //$NON-NLS-1$
            default:
                return "state " + state; //$NON-NLS-1$
        }
    }

    static Bundle requireBundle(String symbolicName) throws GatewayException
    {
        Bundle owner = FrameworkUtil.getBundle(WorkmateGateway.class);
        BundleContext context = owner != null ? owner.getBundleContext() : null;
        if (context == null)
        {
            throw GatewayException.notInstalled(
                "EDT-MCP is not running in an active OSGi BundleContext"); //$NON-NLS-1$
        }
        for (Bundle bundle : context.getBundles())
        {
            if (symbolicName.equals(bundle.getSymbolicName()))
            {
                return bundle;
            }
        }
        throw GatewayException.notInstalled("required OSGi bundle '" + symbolicName //$NON-NLS-1$
            + "' was not found"); //$NON-NLS-1$
    }

    static Class<?> requireClass(Bundle bundle, String className) throws GatewayException
    {
        try
        {
            return bundle.loadClass(className);
        }
        catch (ClassNotFoundException | LinkageError e)
        {
            throw GatewayException.incompatible("class '" + className + "' was not found"); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }
}
