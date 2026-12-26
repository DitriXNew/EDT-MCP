/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.preferences;

import static org.junit.Assume.assumeTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;

import org.eclipse.jface.preference.PreferenceStore;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.junit.After;
import org.junit.Before;

import com.ditrix.edt.mcp.server.Activator;

/** A real Tools tab on a hidden shell, over an in-memory preference store. */
public abstract class ToolsTabWidgetTestSupport
{
    protected PreferenceStore store;
    private Field plugin;
    private Object previousPlugin;
    protected Display display;
    private boolean ownsDisplay;
    protected Shell shell;
    protected ToolsTab tab;

    @Before
    public void setUp() throws Exception
    {
        assumeTrue("SWT UI tests require Windows or an available display", //$NON-NLS-1$
            System.getProperty("os.name").startsWith("Windows") //$NON-NLS-1$ //$NON-NLS-2$
                || (System.getenv("DISPLAY") != null && !System.getenv("DISPLAY").isBlank()) //$NON-NLS-1$ //$NON-NLS-2$
                || (System.getenv("WAYLAND_DISPLAY") != null //$NON-NLS-1$
                    && !System.getenv("WAYLAND_DISPLAY").isBlank())); //$NON-NLS-1$
        store = new PreferenceStore();
        Activator activator = mock(Activator.class);
        when(activator.getPreferenceStore()).thenReturn(store);
        plugin = Activator.class.getDeclaredField("plugin"); //$NON-NLS-1$
        plugin.setAccessible(true);
        previousPlugin = plugin.get(null);
        plugin.set(null, activator);
        new PreferenceInitializer().initializeDefaultPreferences();
        display = Display.getCurrent();
        ownsDisplay = display == null;
        if (ownsDisplay)
        {
            display = new Display();
        }
        shell = new Shell(display);
        tab = new ToolsTab(shell);
    }

    @After
    public void tearDown() throws Exception
    {
        if (tab != null)
        {
            tab.dispose();
        }
        if (shell != null)
        {
            shell.dispose();
        }
        if (ownsDisplay && display != null)
        {
            display.dispose();
        }
        if (plugin != null)
        {
            plugin.set(null, previousPlugin);
        }
    }

    protected Object field(String name) throws Exception
    {
        Field field = ToolsTab.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(tab);
    }
}
