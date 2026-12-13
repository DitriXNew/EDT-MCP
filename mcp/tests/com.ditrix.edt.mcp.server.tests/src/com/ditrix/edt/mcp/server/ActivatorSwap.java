/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.function.Consumer;

import org.eclipse.jface.preference.PreferenceStore;

import com.ditrix.edt.mcp.server.host.HeadlessLifetime;

/** Installs a mocked {@link Activator} as the plugin's instance, and restores the real one on close. */
public final class ActivatorSwap implements AutoCloseable
{
    private final Field plugin;

    private final Object saved;

    private ActivatorSwap(Activator activator) throws ReflectiveOperationException
    {
        plugin = Activator.class.getDeclaredField("plugin"); //$NON-NLS-1$
        plugin.setAccessible(true);
        saved = plugin.get(null);
        plugin.set(null, activator);
    }

    /**
     * Installs a mock stubbed before any other thread can see it.
     *
     * @param stubbing what the mock answers
     * @return the installed swap
     */
    public static ActivatorSwap install(Consumer<Activator> stubbing) throws ReflectiveOperationException
    {
        Activator activator = mock(Activator.class);
        stubbing.accept(activator);
        return new ActivatorSwap(activator);
    }

    /**
     * Installs a mock that carries a headless lifetime and a preference store of defaults.
     *
     * @param lifetime the lifetime the mock answers
     * @return the installed swap
     */
    public static ActivatorSwap headless(HeadlessLifetime lifetime) throws ReflectiveOperationException
    {
        return install(activator -> carries(activator, lifetime));
    }

    /**
     * Stubs a mock to carry a headless lifetime and a preference store of defaults.
     *
     * @param activator the mock
     * @param lifetime the lifetime it answers
     */
    public static void carries(Activator activator, HeadlessLifetime lifetime)
    {
        when(activator.getHeadlessLifetime()).thenReturn(lifetime);
        when(activator.getPreferenceStore()).thenReturn(new PreferenceStore());
    }

    @Override
    public void close() throws IllegalAccessException
    {
        plugin.set(null, saved);
    }
}
