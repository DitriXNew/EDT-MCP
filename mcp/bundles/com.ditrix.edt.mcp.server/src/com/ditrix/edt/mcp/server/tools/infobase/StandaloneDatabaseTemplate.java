/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import static com.ditrix.edt.mcp.server.tools.infobase.StandaloneCreationApi.ssInvoke;
import static com.ditrix.edt.mcp.server.tools.infobase.StandaloneCreationApi.ssMethodAny;

import java.lang.reflect.Method;

import com.ditrix.edt.mcp.server.host.Log;

/** Adapts database template fields to the installed EDT version. */
final class StandaloneDatabaseTemplate
{
    private StandaloneDatabaseTemplate()
    {
    }

    /**
     * FQN of the create-template file database ({@code FileCreateTemplateDatabase extends FileDatabase
     * implements ICreateTemplateDatabase}; javap-verified IDENTICAL on EDT 2025.2 and 2026.1, bundle
     * {@code com.e1c.g5.v8.dt.platform.standaloneserver.core}). Loaded via the LIVE database object's
     * own classloader (same bundle) — never {@code Class.forName}: this plugin has no dependency on
     * that bundle. See {@link #ssEnsureCreateTemplateDatabase}.
     */
    static final String CREATE_TEMPLATE_DATABASE_CLASS =
        "com.e1c.g5.v8.dt.platform.standaloneserver.core.config.FileCreateTemplateDatabase"; //$NON-NLS-1$

    /**
     * SIMPLE name of the create-template marker interface
     * ({@code com.e1c.g5.v8.dt.platform.standaloneserver.core.config.ICreateTemplateDatabase}).
     * {@link #ssIsCreateTemplateDatabase} matches it by simple name so the decision logic is
     * unit-testable with headless stub interfaces (the platform ships no other type with this name).
     */
    static final String CREATE_TEMPLATE_DATABASE_INTERFACE = "ICreateTemplateDatabase"; //$NON-NLS-1$

    /**
     * Resolves and invokes the version-tolerant "create a new infobase" flag setter on the live
     * {@code StandaloneServerInfobase} module: {@code setCreate(boolean)} on EDT 2025.2, renamed with no
     * back-compat alias to {@code setCreateNewInfobase(boolean)} on EDT 2026.1 ({@code isCreate}/
     * {@code getInfobaseId} renames are the sibling cases of the same 2026.1 API drift — see
     * {@link com.ditrix.edt.mcp.server.utils.StandaloneServerSupport#infobaseIdOf}). Package-private for direct unit testing with stub
     * classes exposing one name, the other, or neither.
     *
     * @param infobase the live {@code StandaloneServerInfobase} module returned by
     *            {@link StandaloneCreationApi#ssCreateServerWithInfobase}
     * @param value the flag value to set (always {@code true} from {@link StandaloneCreationApi#ssMaterializeInfobase})
     * @throws IllegalStateException when NEITHER setter name resolves — names both tried methods so the
     *             failure is diagnosable without a javap session
     */
    static void ssSetCreateFlag(Object infobase, boolean value)
        throws Exception // NOSONAR propagates checked exceptions across the reflective boundary by design
    {
        Method setter = ssMethodAny(infobase.getClass(), 1, "setCreate", "setCreateNewInfobase"); //$NON-NLS-1$ //$NON-NLS-2$
        if (setter == null)
        {
            throw new IllegalStateException(
                "Neither StandaloneServerInfobase.setCreate nor setCreateNewInfobase was found — " //$NON-NLS-1$
                    + "the standalone-server API may have changed; the served infobase could not be " //$NON-NLS-1$
                    + "created."); //$NON-NLS-1$
        }
        try
        {
            setter.invoke(infobase, Boolean.valueOf(value));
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
     * Ensures the module config's database IS a create-template one before the behaviour delegate runs
     * the physical create. On EDT 2026.1 {@code createServerWithInfobase} builds the config with a PLAIN
     * {@code FileDatabase}, but the delegate's {@code createStandaloneServerInfobase} casts the config's
     * database to {@code ICreateTemplateDatabase} — a live {@code ClassCastException} without this swap.
     * When needed, a {@code FileCreateTemplateDatabase} (javap-verified identical on 2025.2 and 2026.1;
     * it {@code extends FileDatabase}, so the swap is harmless on 2025.2 too) is instantiated via the
     * live database object's OWN classloader (same bundle — never {@code Class.forName}), the directory
     * is copied across the {@code getConfigDirectory}/{@code getPath} rename
     * ({@link #ssCopyDatabaseDirectory}), and {@code Config.setDatabase} (present on both versions)
     * installs it. ONLY the mode='create' materialization path calls this — the register path must
     * NEVER get a create-template database.
     *
     * <p>Decision logic ({@code null} database untouched — the delegate then fails with its own honest
     * error; already-a-create-template database untouched — the 2025.2-compatible/future-proof path) is
     * split into the headless-testable {@link #ssIsCreateTemplateDatabase}/{@link #ssCopyDatabaseDirectory};
     * the bundle class-loading step itself is live-verified only. BEST-EFFORT: any failure is logged and
     * swallowed — on 2025.2 a plain {@code FileDatabase} still materializes fine (never regress that),
     * and on 2026.1 the delegate then surfaces its own cast error.
     *
     * @param infobase the live {@code StandaloneServerInfobase} module returned by
     *            {@link StandaloneCreationApi#ssCreateServerWithInfobase}
     */
    static void ssEnsureCreateTemplateDatabase(Object infobase)
    {
        try
        {
            Object cfg = ssInvoke(infobase, "getStandaloneServerConfiguration", 0); //$NON-NLS-1$
            if (cfg == null)
            {
                return;
            }
            Object db = ssInvoke(cfg, "getDatabase", 0); //$NON-NLS-1$
            if (db == null)
            {
                // Leave as-is: the behaviour delegate fails with its own honest error on a missing DB.
                return;
            }
            if (ssIsCreateTemplateDatabase(db.getClass()))
            {
                // Already create-template capable — nothing to do (also future-proof).
                return;
            }
            Class<?> templateClass =
                db.getClass().getClassLoader().loadClass(CREATE_TEMPLATE_DATABASE_CLASS);
            Object templateDb = templateClass.getDeclaredConstructor().newInstance();
            ssCopyDatabaseDirectory(db, templateDb);
            ssInvoke(cfg, "setDatabase", 1, templateDb); //$NON-NLS-1$
        }
        catch (Throwable t) // NOSONAR deliberate catch-all at a reflective/best-effort boundary
        {
            Log.error("create_infobase: could not swap the standalone-server database to a " //$NON-NLS-1$
                + "FileCreateTemplateDatabase (best-effort; on 2026.1 the create may fail with an " //$NON-NLS-1$
                + "ICreateTemplateDatabase cast error)", t); //$NON-NLS-1$
        }
    }

    /**
     * Whether {@code cls} (or any superclass / (super)interface of it) is the create-template marker
     * interface {@code ICreateTemplateDatabase} — matched by SIMPLE name (the live FQN is
     * {@code com.e1c.g5.v8.dt.platform.standaloneserver.core.config.ICreateTemplateDatabase}; the type
     * is intentionally not imported, so {@code instanceof} is impossible, and the simple-name match
     * keeps the check unit-testable with stub interfaces). Package-private for direct unit testing.
     */
    static boolean ssIsCreateTemplateDatabase(Class<?> cls)
    {
        if (cls == null)
        {
            return false;
        }
        if (cls.isInterface() && CREATE_TEMPLATE_DATABASE_INTERFACE.equals(cls.getSimpleName()))
        {
            return true;
        }
        for (Class<?> iface : cls.getInterfaces())
        {
            if (ssIsCreateTemplateDatabase(iface))
            {
                return true;
            }
        }
        return ssIsCreateTemplateDatabase(cls.getSuperclass());
    }

    /**
     * Copies the file database's on-disk directory from {@code from} to {@code to}, version-tolerant
     * across the {@code FileDatabase} 2025.2 -> 2026.1 accessor rename: read via
     * {@code getConfigDirectory()} (2025.2) OR {@code getPath()} (2026.1), write via
     * {@code setConfigDirectory(String)} OR {@code setPath(String)} — each side resolved independently
     * with {@link StandaloneCreationApi#ssMethodAny}. A missing accessor on either side, or a {@code null} directory value,
     * degrades to a no-op (best-effort — the caller already treats the whole swap as best-effort).
     * Package-private for direct unit testing with stubs exposing either accessor generation.
     */
    static void ssCopyDatabaseDirectory(Object from, Object to)
        throws Exception // NOSONAR propagates checked exceptions across the reflective boundary by design
    {
        Method read = ssMethodAny(from.getClass(), 0, "getConfigDirectory", "getPath"); //$NON-NLS-1$ //$NON-NLS-2$
        Method write = ssMethodAny(to.getClass(), 1, "setConfigDirectory", "setPath"); //$NON-NLS-1$ //$NON-NLS-2$
        if (read == null || write == null)
        {
            return;
        }
        try
        {
            Object dir = read.invoke(from);
            if (dir != null)
            {
                write.invoke(to, dir);
            }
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
}
