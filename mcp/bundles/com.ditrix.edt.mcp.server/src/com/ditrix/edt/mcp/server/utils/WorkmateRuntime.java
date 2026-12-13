/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicReference;

import org.osgi.framework.Bundle;

import com.ditrix.edt.mcp.server.utils.WorkmateGateway.GatewayException;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway.ProgressListener;

/** Resolves a fresh injector and verifies the Workmate settings before each request. */
final class WorkmateRuntime
{
    private WorkmateRuntime()
    {
    }

    private static final String BASE_ACTIVATOR = "com.e1c.edt.ai.ui.BaseActivator"; //$NON-NLS-1$
    static final String GUICE_INJECTOR = "com.google.inject.Injector"; //$NON-NLS-1$

    private static final String SETTINGS = "com.e1c.edt.ai.ISettings"; //$NON-NLS-1$
    /** The injector belongs to this invocation only, so a bundle refresh cannot leave a cached one. */
    record WorkmateAccess(Bundle aiBundle, Bundle uiCommonBundle, Object injector, Method getInstance)
    {
        Object requireInstance(Class<?> type, String name) throws GatewayException
        {
            Object instance = WorkmateReflection.invoke(getInstance, injector, type);
            if (instance == null)
            {
                throw GatewayException.notReady("Guice returned no " + name); //$NON-NLS-1$
            }
            return instance;
        }
    }

    static WorkmateAccess authorizedWorkmate(ProgressListener progress) throws GatewayException
    {
        Bundle aiBundle = WorkmateBundles.requireBundle(WorkmateBundles.AI_BUNDLE);
        Bundle uiCommonBundle = WorkmateBundles.requireBundle(WorkmateBundles.UI_COMMON_BUNDLE);
        WorkmateBundles.requireBundle(WorkmateBundles.UI_BUNDLE);
        progress.onProgress("Located the 1C:Workmate plugin."); //$NON-NLS-1$

        Object injector = resolveInjector(uiCommonBundle);

        Class<?> injectorClass = WorkmateBundles.requireClass(uiCommonBundle, GUICE_INJECTOR);
        Method getInstance = WorkmateReflection.requireMethod(injectorClass, "getInstance", Class.class); //$NON-NLS-1$

        // Refuse BEFORE building a request: an off switch or a missing key is a
        // user-fixable setup problem, and Workmate's own cloud call would otherwise fail
        // deep inside the future with a message that does not name the fix.
        requireEnabledAndAuthorized(aiBundle, injector, getInstance);
        progress.onProgress("Verified that Workmate is enabled and holds an access key."); //$NON-NLS-1$
        return new WorkmateAccess(aiBundle, uiCommonBundle, injector, getInstance);
    }

    /**
     * Reads Workmate's live Guice injector out of its bundle activator.
     * <p>
     * This is the one place that touches a private member. {@code BaseActivator} exposes
     * {@code injectMembers(Object)} but no injector getter, and using {@code injectMembers} would
     * require compiling against Workmate's types - which this project deliberately does not do, so
     * that the Workmate bundles stay out of the target platform and CI never depends on 1C's
     * server. Keeping the reflection here means a Workmate refactoring breaks exactly one method,
     * with an INCOMPATIBLE refusal that names the member it could not find.
     *
     * @param uiCommonBundle the {@code com.e1c.edt.ai.ui.common} bundle
     * @return Workmate's live injector, never {@code null}
     * @throws GatewayException when the activator or the field is missing, or no injector exists yet
     */
    static Object resolveInjector(Bundle uiCommonBundle) throws GatewayException
    {
        Class<?> baseActivatorClass = WorkmateBundles.requireClass(uiCommonBundle, BASE_ACTIVATOR);
        Object activator = WorkmateReflection.invoke(WorkmateReflection.requireMethod(baseActivatorClass, "getDefault"), null); //$NON-NLS-1$
        if (activator == null)
        {
            throw GatewayException.notReady("BaseActivator.getDefault() returned null"); //$NON-NLS-1$
        }
        Field injectorRefField = WorkmateReflection.requirePrivateField(baseActivatorClass, "injectorRef"); //$NON-NLS-1$
        Object injectorReference = WorkmateReflection.readField(injectorRefField, activator);
        if (!(injectorReference instanceof AtomicReference<?>))
        {
            throw GatewayException.incompatible("field '" + BASE_ACTIVATOR //$NON-NLS-1$
                + ".injectorRef' has unexpected type " + WorkmateFailures.typeName(injectorReference)); //$NON-NLS-1$
        }
        Object injector = ((AtomicReference<?>)injectorReference).get();
        if (injector == null)
        {
            throw GatewayException.notReady("field '" + BASE_ACTIVATOR //$NON-NLS-1$
                + ".injectorRef' is empty"); //$NON-NLS-1$
        }
        return injector;
    }

    /**
     * Refuses when Workmate is installed but cannot answer: switched off, or holding no access
     * key. Both are read through Workmate's own PUBLIC {@code ISettings} contract
     * ({@code isEnabled()} / {@code hasClientToken()}), not through a preference key of ours, so
     * the answer is whatever Workmate itself would act on.
     *
     * @param aiBundle the {@code com.e1c.edt.ai} bundle
     * @param injector Workmate's live Guice injector
     * @param getInstance the resolved {@code Injector.getInstance(Class)} method
     * @throws GatewayException when Workmate is disabled, unauthorized, or shaped unexpectedly
     */
    private static void requireEnabledAndAuthorized(Bundle aiBundle, Object injector,
        Method getInstance) throws GatewayException
    {
        Class<?> settingsClass = WorkmateBundles.requireClass(aiBundle, SETTINGS);
        Object settings = WorkmateReflection.invoke(getInstance, injector, settingsClass);
        if (settings == null)
        {
            throw GatewayException.notReady("Guice returned no " + SETTINGS); //$NON-NLS-1$
        }
        if (!readBoolean(settingsClass, settings, "isEnabled")) //$NON-NLS-1$
        {
            throw GatewayException.disabled(SETTINGS + ".isEnabled() is false"); //$NON-NLS-1$
        }
        if (!readBoolean(settingsClass, settings, "hasClientToken")) //$NON-NLS-1$
        {
            throw GatewayException.noClientToken(SETTINGS + ".hasClientToken() is false"); //$NON-NLS-1$
        }
    }

    /** Reads a no-argument boolean getter, refusing a non-boolean answer as a shape change. */
    private static boolean readBoolean(Class<?> type, Object target, String methodName)
        throws GatewayException
    {
        Object value = WorkmateReflection.invoke(WorkmateReflection.requireMethod(type, methodName), target);
        if (!(value instanceof Boolean))
        {
            throw GatewayException.incompatible("method '" + type.getName() + '.' + methodName //$NON-NLS-1$
                + "' returned " + WorkmateFailures.typeName(value) + " instead of boolean"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return ((Boolean)value).booleanValue();
    }
}
