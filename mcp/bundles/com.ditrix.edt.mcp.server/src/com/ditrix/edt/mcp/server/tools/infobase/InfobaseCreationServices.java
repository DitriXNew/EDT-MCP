/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseSetupContext.resolveApplicationContext;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.Platform;
import org.osgi.framework.Bundle;

import com._1c.g5.v8.dt.platform.services.core.operations.IInfobaseCreationOperation;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.infobase.InfobaseSetupContext.ApplicationContext;
import com.ditrix.edt.mcp.server.utils.StandaloneServerSupport;
import com.e1c.g5.dt.applications.IApplicationManager;

/** Resolves the platform creation operation and standalone service without caching trackers. */
final class InfobaseCreationServices
{
    private InfobaseCreationServices()
    {
    }

    /** Symbolic name of the bundle that owns the standalone-server WST service. */
    static final String STANDALONE_SERVER_WST_CORE_BUNDLE_ID =
        "com.e1c.g5.v8.dt.platform.standaloneserver.wst.core"; //$NON-NLS-1$

    /** FQN of the StandaloneServerInfobase type (the Pair's second element; getInfobaseUrl's argument). */
    static final String STANDALONE_SERVER_INFOBASE_CLASS =
        "com.e1c.g5.v8.dt.platform.standaloneserver.wst.core.StandaloneServerInfobase"; //$NON-NLS-1$

    /** Symbolic name of the bundle that owns the internal PlatformServicesCore (and its Guice injector). */
    static final String PLATFORM_SERVICES_CORE_BUNDLE_ID =
        "com._1c.g5.v8.dt.platform.services.core"; //$NON-NLS-1$

    /** Internal singleton holding the platform-services Guice injector (loaded via the owning bundle). */
    static final String PLATFORM_SERVICES_CORE_CLASS =
        "com._1c.g5.v8.dt.internal.platform.services.core.PlatformServicesCore"; //$NON-NLS-1$

    /**
     * Resolves the configuration project, the {@link IApplicationManager} and the (reflective)
     * standalone-server service for {@link StandaloneCreation#createStandaloneServer} (steps 1-2; read-only). Returns a
     * {@link StandaloneContext} whose {@code error} field carries the tool-result JSON for the SAME
     * early-return cases the inline code produced (project missing / closed; {@code IApplicationManager}
     * unavailable; standalone-server service unavailable); otherwise {@code error} is {@code null} and
     * the {@code project}/{@code appManager}/{@code serverService} fields are populated.
     */
    static StandaloneContext resolveStandaloneContext(String projectName)
    {
        ApplicationContext application = resolveApplicationContext(projectName);
        if (application.error() != null)
        {
            return StandaloneContext.failed(application.error());
        }

        Object serverService = StandaloneServerSupport.acquireService("create_infobase", //$NON-NLS-1$
            "create_infobase: could not start standalone-server bundle"); //$NON-NLS-1$
        if (serverService == null)
        {
            return StandaloneContext.failed(ToolResult.error("Standalone-server service is not available; the EDT " //$NON-NLS-1$
                + "standalone-server feature is missing. Install a 1C platform >= 8.3.23 with the " //$NON-NLS-1$
                + "standalone server and ensure the EDT standalone-server plugins are present.") //$NON-NLS-1$
                .toJson());
        }

        return StandaloneContext.of(application.project(), application.manager(), serverService);
    }

    /**
     * Holder for the project + {@link IApplicationManager} + standalone-server service resolved by
     * {@link #resolveStandaloneContext(String)}. When {@code error} is non-null it carries a ready
     * tool-result JSON and the other fields are unset; otherwise {@code error} is {@code null} and the
     * fields are populated.
     */
    static final class StandaloneContext
    {
        final String error;
        final IProject project;
        final IApplicationManager appManager;
        final Object serverService;

        private StandaloneContext(String error, IProject project, IApplicationManager appManager,
                Object serverService)
        {
            this.error = error;
            this.project = project;
            this.appManager = appManager;
            this.serverService = serverService;
        }

        static StandaloneContext failed(String error)
        {
            return new StandaloneContext(error, null, null, null);
        }

        static StandaloneContext of(IProject project, IApplicationManager appManager,
                Object serverService)
        {
            return new StandaloneContext(null, project, appManager, serverService);
        }
    }

    /**
     * Starts {@code bundle} transiently (so its services register / its activator runs) and reports
     * whether the start succeeded. On failure {@code errorMessage} is logged and {@code false} is
     * returned; the caller decides how to proceed.
     *
     * @param bundle       the bundle to start (must not be {@code null})
     * @param errorMessage message logged when the start throws
     * @return {@code true} when the bundle started without error, {@code false} otherwise
     */
    static boolean startBundleTransiently(Bundle bundle, String errorMessage)
    {
        try
        {
            bundle.start(Bundle.START_TRANSIENT);
            return true;
        }
        catch (Exception startEx)
        {
            Log.error(errorMessage, startEx);
            return false;
        }
    }

    /**
     * Attempts to resolve an {@link IInfobaseCreationOperation} instance from the
     * ps-core Guice injector via reflection.
     *
     * <p>This is the standard pattern for non-OSGi-service Guice prototype operations
     * (mirrors {@code EdtServices.getModelObjectFactory()} which does the same for the
     * MD language injector). Returns {@code null} if the platform-services plugin is
     * not loaded, if the injector is not available, or if the class is not bound — so
     * the caller can treat {@code null} as "platform not ready" and return an actionable
     * error without crashing.
     *
     * @return operation instance, or {@code null} when unavailable
     */
    static IInfobaseCreationOperation resolveCreationOperation()
    {
        try
        {
            // PlatformServicesCore is an INTERNAL class of the platform-services.core bundle; // NOSONAR explanatory comment, not commented-out code
            // it is not exported, so Class.forName via OUR bundle classloader cannot see it.
            // Load it through the OWNING bundle's classloader instead (the same pattern
            // EdtServices uses for the form bundle's internal service class).
            Bundle psCoreBundle = Platform.getBundle(PLATFORM_SERVICES_CORE_BUNDLE_ID);
            if (psCoreBundle == null)
            {
                Log.error("create_infobase: bundle '" + PLATFORM_SERVICES_CORE_BUNDLE_ID //$NON-NLS-1$
                    + "' not found — the EDT platform-services plugin is not installed", null); //$NON-NLS-1$
                return null;
            }
            // Touching a class trips the bundle's lazy activation so getDefault() is populated.
            Class<?> coreClass = psCoreBundle.loadClass(PLATFORM_SERVICES_CORE_CLASS);
            java.lang.reflect.Method getDefault = coreClass.getDeclaredMethod("getDefault"); //$NON-NLS-1$
            getDefault.setAccessible(true); // NOSONAR reflective access is required (EDT internals, no Require-Bundle)
            Object coreInstance = getDefault.invoke(null);
            if (coreInstance == null)
            {
                // Bundle not active yet — start it transiently and retry once.
                startBundleTransiently(psCoreBundle,
                    "create_infobase: could not start platform-services.core bundle"); //$NON-NLS-1$
                coreInstance = getDefault.invoke(null);
                if (coreInstance == null)
                {
                    return null;
                }
            }
            java.lang.reflect.Method getInjector =
                coreClass.getDeclaredMethod("getInjector"); //$NON-NLS-1$
            getInjector.setAccessible(true); // NOSONAR reflective access is required (EDT internals, no Require-Bundle)
            Object injector = getInjector.invoke(coreInstance);
            if (injector == null)
            {
                return null;
            }
            com.google.inject.Injector guiceInjector = (com.google.inject.Injector) injector;
            return guiceInjector.getInstance(IInfobaseCreationOperation.class);
        }
        catch (Exception e)
        {
            Log.error(
                "create_infobase: platform probe failed — could not resolve the infobase " //$NON-NLS-1$
                    + "creation operation (a 1C platform may not be registered in EDT)", e); //$NON-NLS-1$
            return null;
        }
    }
}
