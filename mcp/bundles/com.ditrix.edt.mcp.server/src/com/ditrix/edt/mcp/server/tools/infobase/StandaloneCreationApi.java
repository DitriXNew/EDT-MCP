/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationServices.STANDALONE_SERVER_INFOBASE_CLASS;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationServices.STANDALONE_SERVER_WST_CORE_BUNDLE_ID;
import static com.ditrix.edt.mcp.server.tools.infobase.StandaloneDatabaseTemplate.ssEnsureCreateTemplateDatabase;
import static com.ditrix.edt.mcp.server.tools.infobase.StandaloneDatabaseTemplate.ssSetCreateFlag;

import java.lang.reflect.Method;
import java.net.URI;
import java.util.Optional;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.Platform;
import org.osgi.framework.Bundle;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.StandaloneServerSupport;

/** Invokes the WST standalone server creation API and its behaviour delegate. */
final class StandaloneCreationApi
{
    private StandaloneCreationApi()
    {
    }

    /**
     * Reflective {@code IStandaloneServerService.findRuntime(versionMask, monitor).isPresent()} — true
     * when a matching standalone-server runtime is registered. Any reflective/availability failure is
     * treated as "no runtime" (the caller then fails fast).
     */
    static boolean ssHasRuntime(Object service, String versionMask)
    {
        try
        {
            Method m = service.getClass().getMethod("findRuntime", String.class, IProgressMonitor.class); //$NON-NLS-1$
            Object opt = m.invoke(service, versionMask, null);
            return (opt instanceof Optional) && ((Optional<?>)opt).isPresent();
        }
        catch (Throwable t) // NOSONAR deliberate catch-all at a reflective/best-effort boundary
        {
            Log.error("create_infobase: standalone-server runtime probe failed", t); //$NON-NLS-1$
            return false;
        }
    }

    /**
     * Reflective {@code IStandaloneServerService.createServerWithInfobase(...)}. Returns the resulting
     * {@code Pair<IServer, StandaloneServerInfobase>} as an {@code Object} (cast to {@code Pair} by the
     * caller). Unwraps and rethrows the real failure cause so the caller reports an honest error.
     */
    static Object ssCreateServerWithInfobase(Object service, ServerCreateArgs args,
            IProgressMonitor monitor) throws Exception // NOSONAR propagates checked exceptions across the reflective boundary by design
    {
        Method m = service.getClass().getMethod("createServerWithInfobase", //$NON-NLS-1$
            String.class, String.class, InfobaseReference.class, int.class, String.class, String.class,
            IProgressMonitor.class);
        try
        {
            return m.invoke(service, args.versionMask, args.projectName, args.ib, args.clusterPort,
                args.clusterRegistryDirectory, args.publicationPath, monitor);
        }
        catch (java.lang.reflect.InvocationTargetException ite)
        {
            Throwable cause = ite.getCause();
            if (cause instanceof Exception)
            {
                throw (Exception)cause;
            }
            throw new IllegalStateException(cause != null ? cause : ite);
        }
    }

    /**
     * Immutable parameter-object bundling the six positional arguments forwarded to the reflective
     * {@code IStandaloneServerService.createServerWithInfobase(...)} call (everything except the service
     * receiver and the progress monitor). Keeps {@link #ssCreateServerWithInfobase} under the
     * parameter-count threshold without changing the reflective invocation.
     */
    static final class ServerCreateArgs
    {
        final String versionMask;
        final String projectName;
        final InfobaseReference ib;
        final int clusterPort;
        final String clusterRegistryDirectory;
        final String publicationPath;

        ServerCreateArgs(String versionMask, String projectName, InfobaseReference ib, int clusterPort,
                String clusterRegistryDirectory, String publicationPath)
        {
            this.versionMask = versionMask;
            this.projectName = projectName;
            this.ib = ib;
            this.clusterPort = clusterPort;
            this.clusterRegistryDirectory = clusterRegistryDirectory;
            this.publicationPath = publicationPath;
        }
    }

    /**
     * Physically creates the served file infobase for a standalone server that
     * {@link #ssCreateServerWithInfobase} just registered. That call builds the {@code StandaloneServerInfobase}
     * with the create-new-infobase flag {@code false}, so {@code ibcmd infobase create} (which writes
     * {@code 1Cv8.1CD}) never runs and the server fails to start with "Информационная база не обнаружена". This
     * flips that flag to {@code true} on the returned LIVE module — the same flag the EDT new-server wizard sets,
     * named {@code setCreate} on EDT 2025.2 and renamed (no back-compat alias) to {@code setCreateNewInfobase} on
     * 2026.1, resolved version-tolerantly by {@link StandaloneDatabaseTemplate#ssSetCreateFlag} — and invokes the WST behaviour delegate's
     * {@code createStandaloneServerInfobase} DIRECTLY (the only place that runs the create, gated by the flag's
     * getter; verified against EDT 2025.2 bytecode — no start/publish path creates the DB, and re-adding the
     * module via {@code modifyModules} is blocked by an "already have module" guard).
     *
     * <p>On 2026.1 there is a SECOND drift layer past the setter rename: {@code createServerWithInfobase}
     * builds the module config with a PLAIN {@code FileDatabase}, but the behaviour delegate's
     * {@code createStandaloneServerInfobase} now CASTS the config's database to
     * {@code ICreateTemplateDatabase} (live error: "FileDatabase cannot be cast to class
     * ...ICreateTemplateDatabase"). {@link StandaloneDatabaseTemplate#ssEnsureCreateTemplateDatabase} swaps in a
     * {@code FileCreateTemplateDatabase} (identical on both versions, harmless on 2025.2 — it IS a
     * {@code FileDatabase}) before the delegate runs.
     *
     * <p>Runs inside the create Job (with its monitor). Throws on failure so the caller reports an honest
     * error (the server is then registered without a DB; {@code delete_infobase} can clean it up).
     */
    static void ssMaterializeInfobase(Object service, Object server, Object infobase,
            IProgressMonitor monitor) throws Exception
    {
        if (infobase == null)
        {
            throw new IllegalStateException("createServerWithInfobase returned no infobase handle; " //$NON-NLS-1$
                + "the served infobase could not be created."); //$NON-NLS-1$
        }
        // Flip the create-new-infobase flag to true (the flag that gates the physical creation) on the
        // live module — version-tolerant name resolution, see ssSetCreateFlag. setExist=false mirrors the
        // EDT wizard's "new infobase" branch on 2025.2 and stays best-effort/optional: setExist was
        // REMOVED on 2026.1 with no replacement, and ssInvoke resolves a missing method to a silent
        // no-op (returns null, no exception, no log) — matching the clean log observed on a live 2026.1
        // register run.
        ssSetCreateFlag(infobase, true);
        ssInvoke(infobase, "setExist", 1, Boolean.FALSE); //$NON-NLS-1$

        // 2026.1's behaviour delegate casts the config's database to ICreateTemplateDatabase — make sure
        // it is one BEFORE invoking the delegate (a no-op when it already is; safe on 2025.2 too).
        ssEnsureCreateTemplateDatabase(infobase);

        // Resolve the WST behaviour delegate for this server and run the (otherwise publish-time) create now.
        Object delegate = ssInvoke(service, "findBehaviourDelegate", 1, server); //$NON-NLS-1$
        if (delegate == null)
        {
            throw new IllegalStateException("Standalone-server behaviour delegate is not available; " //$NON-NLS-1$
                + "the served infobase could not be created."); //$NON-NLS-1$
        }
        Method create = StandaloneServerSupport.findMethod(delegate.getClass(), "createStandaloneServerInfobase", 2); //$NON-NLS-1$
        if (create == null)
        {
            throw new IllegalStateException("createStandaloneServerInfobase was not found on the standalone-" //$NON-NLS-1$
                + "server behaviour delegate — the standalone-server API may have changed."); //$NON-NLS-1$
        }
        invokeCreate(create, delegate, infobase, monitor);
    }

    static void invokeCreate(Method create, Object delegate, Object infobase,
        IProgressMonitor monitor) throws Exception // NOSONAR wraps calls that throw unrelated checked exceptions and passes them on unchanged
    {
        try
        {
            create.invoke(delegate, infobase, monitor);
        }
        catch (java.lang.reflect.InvocationTargetException ite)
        {
            Throwable cause = ite.getCause();
            if (cause instanceof Exception)
            {
                throw (Exception)cause;
            }
            throw new IllegalStateException(cause != null ? cause : ite);
        }
    }

    /** Reflectively invokes the first public method of {@code target} matching name + arg count. */
    static Object ssInvoke(Object target, String name, int argCount, Object... args)
        throws Exception // NOSONAR propagates checked exceptions across the reflective boundary by design
    {
        Method m = StandaloneServerSupport.findMethod(target.getClass(), name, argCount);
        if (m == null)
        {
            return null;
        }
        try
        {
            return m.invoke(target, args);
        }
        catch (java.lang.reflect.InvocationTargetException ite)
        {
            Throwable cause = ite.getCause();
            if (cause instanceof Exception)
            {
                throw (Exception)cause;
            }
            throw new IllegalStateException(cause != null ? cause : ite);
        }
    }

    /**
     * First public method on {@code cls} (incl. inherited) matching any of {@code names} (tried in
     * order) and the given parameter count — a version-tolerant lookup for an API whose method name was
     * RENAMED across EDT platform versions with no back-compat alias (e.g. {@code setCreate} on 2025.2 /
     * {@code setCreateNewInfobase} on 2026.1). Returns the first match by name-priority order, or
     * {@code null} when none of {@code names} resolve. Package-private for direct unit testing with stub
     * classes exposing one name, the other, or neither.
     */
    static Method ssMethodAny(Class<?> cls, int paramCount, String... names)
    {
        for (String name : names)
        {
            Method m = StandaloneServerSupport.findMethod(cls, name, paramCount);
            if (m != null)
            {
                return m;
            }
        }
        return null;
    }

    /**
     * Reflective {@code IStandaloneServerService.getInfobaseUrl(standaloneServerInfobase)} — the web URL
     * for HTTP testing. Returns {@code null} on any failure (non-fatal: the server is already created).
     */
    static URI ssGetInfobaseUrl(Object service, Object standaloneServerInfobase)
    {
        try
        {
            Bundle bundle = Platform.getBundle(STANDALONE_SERVER_WST_CORE_BUNDLE_ID);
            Class<?> ssInfobaseClass = bundle.loadClass(STANDALONE_SERVER_INFOBASE_CLASS);
            Method m = service.getClass().getMethod("getInfobaseUrl", ssInfobaseClass); //$NON-NLS-1$
            Object url = m.invoke(service, standaloneServerInfobase);
            return (url instanceof URI) ? (URI)url : null;
        }
        catch (Throwable t)
        {
            Log.error("create_infobase: could not resolve standalone-server web URL", t); //$NON-NLS-1$
            return null;
        }
    }

    /**
     * Reflective {@code StandaloneServerInfobase.getName()} — the name EDT actually assigned to the new
     * standalone-server infobase (read back from the create result). Used for the application read-back
     * match and the reported {@code infobaseName} so they reflect what EDT stored, not what was
     * requested. Returns {@code null} on any failure (the caller then falls back to the requested name).
     */
    static String ssGetInfobaseName(Object standaloneServerInfobase)
    {
        try
        {
            Method m = standaloneServerInfobase.getClass().getMethod("getName"); //$NON-NLS-1$
            Object name = m.invoke(standaloneServerInfobase);
            return (name instanceof String) ? (String)name : null;
        }
        catch (Throwable t) // NOSONAR deliberate catch-all at a reflective/best-effort boundary
        {
            Log.error("create_infobase: could not read standalone-server infobase name", t); //$NON-NLS-1$
            return null;
        }
    }
}
