/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.groups.ui;

import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.util.IPropertyChangeListener;
import org.eclipse.swt.SWTException;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.navigator.CommonNavigator;

import com.ditrix.edt.mcp.server.host.PluginState;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.settings.PreferenceConstants;

/**
 * Applies the Enhance Navigator preference to every EDT Navigator content service.
 */
public final class NavigatorEnhancementManager
{
    private static NavigatorEnhancementManager instance;

    private final NavigatorWorkbenchListeners listeners = new NavigatorWorkbenchListeners(this::apply);
    private IPropertyChangeListener preferenceListener;
    private IPreferenceStore store;
    private Display display;
    private volatile boolean initialized;
    private boolean disposePending;

    private NavigatorEnhancementManager()
    {
    }

    public static synchronized NavigatorEnhancementManager getInstance()
    {
        if (instance == null)
        {
            instance = new NavigatorEnhancementManager();
        }
        return instance;
    }

    /**
     * Starts preference and workbench listeners. Must be called on the UI thread.
     */
    public synchronized void initialize()
    {
        if (initialized || disposePending)
        {
            return;
        }

        display = Display.getCurrent();
        if (display == null || display.isDisposed())
        {
            return;
        }

        store = PluginState.current().getPreferenceStore();
        initialized = true;
        listeners.createListeners();
        preferenceListener = event -> {
            if (PreferenceConstants.PREF_ENHANCE_NAVIGATOR.equals(event.getProperty()))
            {
                scheduleApply();
            }
        };
        store.addPropertyChangeListener(preferenceListener);

        listeners.attach();
    }

    private void scheduleApply()
    {
        Display uiDisplay = display;
        if (uiDisplay == null || uiDisplay.isDisposed())
        {
            return;
        }
        if (Display.getCurrent() == uiDisplay)
        {
            listeners.applyToOpenNavigators();
        }
        else
        {
            uiDisplay.asyncExec(() -> {
                if (initialized)
                {
                    listeners.applyToOpenNavigators();
                }
            });
        }
    }

    private void apply(CommonNavigator navigator)
    {
        if (!initialized)
        {
            return;
        }

        try
        {
            NavigatorGroupPreferences.applyPreference(store, navigator.getNavigatorContentService(),
                navigator.getCommonViewer());
        }
        catch (RuntimeException e)
        {
            Log.error("Failed to apply Enhance Navigator preference", e); //$NON-NLS-1$
        }
    }

    /** Removes workbench and preference listeners. */
    public void dispose()
    {
        Display uiDisplay;
        IPreferenceStore preferenceStore;
        IPropertyChangeListener propertyChangeListener;
        synchronized (this)
        {
            if (!initialized || disposePending)
            {
                return;
            }
            initialized = false;
            disposePending = true;
            uiDisplay = display;
            preferenceStore = store;
            propertyChangeListener = preferenceListener;
        }

        clearInstance(this);
        if (preferenceStore != null && propertyChangeListener != null)
        {
            preferenceStore.removePropertyChangeListener(propertyChangeListener);
        }

        if (uiDisplay == null || uiDisplay.isDisposed())
        {
            clearReferences();
        }
        else if (Display.getCurrent() == uiDisplay)
        {
            disposeWorkbenchListeners();
        }
        else
        {
            try
            {
                uiDisplay.asyncExec(this::disposeWorkbenchListeners);
            }
            catch (SWTException e)
            {
                // The display was disposed between the check and asyncExec.
                clearReferences();
            }
        }
    }

    private void disposeWorkbenchListeners()
    {
        listeners.dispose();
        clearReferences();
    }

    private synchronized void clearReferences()
    {
        listeners.clear();
        preferenceListener = null;
        store = null;
        display = null;
        disposePending = false;
    }

    private static synchronized void clearInstance(NavigatorEnhancementManager manager)
    {
        if (instance == manager)
        {
            instance = null;
        }
    }
}
