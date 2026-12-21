/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;

import org.osgi.framework.Bundle;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway.GatewayException;

/** Publishes the JShell chat session and retains its generated alias per gateway. */
final class WorkmateSessions
{
    private static final java.util.Set<Class<?>> CLOSED_SESSION_WARNED =
        java.util.concurrent.ConcurrentHashMap.newKeySet();
    /**
     * The id Workmate generated for the session published under {@link WorkmateGateway#CHAT_SESSION_ID},
     * remembered so that key can be kept warm too. Volatile: written by whichever thread
     * publishes, read by the next pass.
     */
    private volatile String generatedSessionId;

    private static final String SESSION_MANAGER =
        "com.e1c.edt.ai.tools.IJShellSessionManager"; //$NON-NLS-1$

    private static final String GUAVA_CACHE = "com.google.common.cache.Cache"; //$NON-NLS-1$
    String ensureChatSession() throws GatewayException
    {
        try
        {
            Bundle uiCommonBundle = WorkmateBundles.requireBundle(WorkmateBundles.UI_COMMON_BUNDLE);
            Object injector = WorkmateRuntime.resolveInjector(uiCommonBundle);
            Class<?> injectorClass = WorkmateBundles.requireClass(uiCommonBundle, WorkmateRuntime.GUICE_INJECTOR);
            Method getInstance = WorkmateReflection.requireMethod(injectorClass, "getInstance", Class.class); //$NON-NLS-1$

            Class<?> managerClass = WorkmateBundles.requireClass(uiCommonBundle, SESSION_MANAGER);
            Object manager = WorkmateReflection.invoke(getInstance, injector, managerClass);
            if (manager == null)
            {
                throw GatewayException.notReady("Workmate's JShell session manager is not " //$NON-NLS-1$
                    + "available yet"); //$NON-NLS-1$
            }

            Method getSession = WorkmateReflection.requireMethod(managerClass, "getSession", String.class); //$NON-NLS-1$

            if (!hasOpenChatSession(manager, getSession))
            {
                Object session = publishChatSession(uiCommonBundle, managerClass, manager);
                verifyChatSession(manager, getSession, session);
            }
            return WorkmateGateway.CHAT_SESSION_ID;
        }
        catch (GatewayException e)
        {
            throw e;
        }
        catch (RuntimeException e)
        {
            throw GatewayException.callFailed("could not register the chat JShell session: " //$NON-NLS-1$
                + e);
        }
    }

    private boolean hasOpenChatSession(Object manager, Method getSession) throws GatewayException
    {
        // Touch the id Workmate generated, so idle expiry does not drop THAT entry: the
        // session answers to two keys, and evicting either one runs Workmate's removal
        // listener, which CLOSES the shared session object.
        String generated = generatedSessionId;
        if (generated != null)
        {
            WorkmateReflection.invoke(getSession, manager, generated);
        }

        Object existing = WorkmateReflection.invoke(getSession, manager, WorkmateGateway.CHAT_SESSION_ID);
        // A present but CLOSED session is the case a plain null-check misses: the entry
        // still resolves, every JShell call against it fails, and nothing recreates it.
        return existing != null && !isClosedSession(existing);
    }

    private Object publishChatSession(Bundle uiCommonBundle, Class<?> managerClass, Object manager)
        throws GatewayException
    {
        // Resolve everything the re-keying needs BEFORE creating a session. Creating one
        // is a side effect that cannot be undone - invalidating a session key makes
        // Workmate's removal listener CLOSE it - so a structure mismatch discovered
        // afterwards would leave an orphan session behind on every retry.
        Field cacheField = WorkmateReflection.requirePrivateField(manager.getClass(), "cache"); //$NON-NLS-1$
        Object cache = WorkmateReflection.readField(cacheField, manager);
        if (cache == null)
        {
            throw GatewayException.incompatible("field '" //$NON-NLS-1$
                + manager.getClass().getName() + ".cache' is empty"); //$NON-NLS-1$
        }
        Class<?> cacheClass = WorkmateBundles.requireClass(uiCommonBundle, GUAVA_CACHE);
        Method put = WorkmateReflection.requireMethod(cacheClass, "put", Object.class, Object.class); //$NON-NLS-1$

        Method getOrCreate =
            WorkmateReflection.requireMethod(managerClass, "getOrCreateSession", String.class); //$NON-NLS-1$
        Object session = WorkmateReflection.invoke(getOrCreate, manager, (String)null);
        if (session == null)
        {
            throw GatewayException.notReady("Workmate returned no JShell session"); //$NON-NLS-1$
        }

        // The session now answers to TWO keys: the UUID Workmate generated for it, and
        // ours. The generated one is deliberately left in place - dropping it would run
        // the removal listener and close the session - so this costs one extra entry of
        // Workmate's 16, and both keys are kept warm on every pass above.
        WorkmateReflection.invoke(put, cache, WorkmateGateway.CHAT_SESSION_ID, session);
        generatedSessionId = readSessionId(getOrCreate.getReturnType(), session);
        return session;
    }

    private static void verifyChatSession(Object manager, Method getSession, Object session)
        throws GatewayException
    {
        // Publishing a CLOSED session would be worse than publishing none: the entry
        // resolves, so the next pass would accept it and every JShell call against it
        // would fail. A concurrent creation can evict - and therefore close - this very
        // session between its creation and this line, so the object itself is checked,
        // not merely the presence of the key.
        if (isClosedSession(session))
        {
            throw GatewayException.notReady("Workmate closed the new JShell session " //$NON-NLS-1$
                + "before it could be published (its session cache evicted it)"); //$NON-NLS-1$
        }

        // NOT_READY, not INCOMPATIBLE: the entry can also be missing because a concurrent
        // creation evicted it in the moment between the put above and this lookup, and
        // that race resolves itself on the next pass. INCOMPATIBLE would stop the
        // publisher for good, so the transient cause must not be able to reach it.
        if (WorkmateReflection.invoke(getSession, manager, WorkmateGateway.CHAT_SESSION_ID) == null)
        {
            throw GatewayException.notReady("the session did not become reachable " //$NON-NLS-1$
                + "under id '" + WorkmateGateway.CHAT_SESSION_ID //$NON-NLS-1$
                + "' (its session cache evicted the entry)"); //$NON-NLS-1$
        }
    }

    /** Reports the session state, refusing an unreadable state before reuse or publication. */
    private static boolean isClosedSession(Object session) throws GatewayException
    {
        try
        {
            Field closedField = session.getClass().getDeclaredField("isClosed");
            closedField.setAccessible(true); // NOSONAR Workmate exposes no public API for the closed state
            Object closed = closedField.get(session);
            if (closed instanceof AtomicBoolean flag) return flag.get();
            throw new IllegalStateException("isClosed is not an AtomicBoolean");
        }
        catch (ReflectiveOperationException | RuntimeException e)
        {
            if (CLOSED_SESSION_WARNED.add(session == null ? Void.class : session.getClass()))
            {
                Log.warning("Cannot read Workmate session member isClosed; state is unknown: " + e);
            }
            throw GatewayException.incompatible("cannot read session member isClosed; its state is unknown");
        }
    }

    /**
     * Reads the id Workmate assigned to a session, so both of its cache keys can be kept
     * warm. Returns {@code null} when unavailable; the caller then simply cannot touch it.
     *
     * @param sessionType public interface returned by the manager
     * @param session the session object to inspect
     * @return the session's own id, or {@code null}
     */
    static String readSessionId(Class<?> sessionType, Object session)
    {
        try
        {
            Object id = WorkmateReflection.invoke(WorkmateReflection.requireMethod(sessionType, "getSessionId"), session); //$NON-NLS-1$
            return id instanceof String ? (String)id : null;
        }
        catch (GatewayException | RuntimeException e)
        {
            return null;
        }
    }

    void discardChatSession()
    {
        try
        {
            Bundle uiCommonBundle = WorkmateBundles.requireBundle(WorkmateBundles.UI_COMMON_BUNDLE);
            Object injector = WorkmateRuntime.resolveInjector(uiCommonBundle);
            Class<?> injectorClass = WorkmateBundles.requireClass(uiCommonBundle, WorkmateRuntime.GUICE_INJECTOR);
            Method getInstance = WorkmateReflection.requireMethod(injectorClass, "getInstance", Class.class); //$NON-NLS-1$
            Class<?> managerClass = WorkmateBundles.requireClass(uiCommonBundle, SESSION_MANAGER);
            Object manager = WorkmateReflection.invoke(getInstance, injector, managerClass);
            if (manager == null)
            {
                return;
            }
            Method invalidate =
                WorkmateReflection.requireMethod(managerClass, "invalidateSession", String.class); //$NON-NLS-1$
            // Both keys: the constant one, and the id Workmate generated for the same
            // object, so its cache is not left holding an entry for a closed session.
            WorkmateReflection.invoke(invalidate, manager, WorkmateGateway.CHAT_SESSION_ID);
            String generated = generatedSessionId;
            if (generated != null)
            {
                WorkmateReflection.invoke(invalidate, manager, generated);
                generatedSessionId = null;
            }
        }
        catch (GatewayException | RuntimeException e)
        {
            // Teardown: nothing to report to, and Workmate being gone is expected.
        }
    }
}
