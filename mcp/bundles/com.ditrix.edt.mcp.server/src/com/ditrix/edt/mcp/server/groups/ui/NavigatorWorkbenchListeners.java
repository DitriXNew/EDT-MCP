/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.groups.ui;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.eclipse.ui.IPageListener;
import org.eclipse.ui.IPartListener2;
import org.eclipse.ui.IViewPart;
import org.eclipse.ui.IWindowListener;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchPartReference;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.navigator.CommonNavigator;

import com.ditrix.edt.mcp.server.navigator.NavigatorConstants;
import java.util.function.Consumer;

/** Tracks Navigator views in open workbench windows and pages. */
final class NavigatorWorkbenchListeners
{
    private final Map<IWorkbenchWindow, IPageListener> pageListeners = new HashMap<>();
    private final Set<IWorkbenchPage> registeredPages = new HashSet<>();

    private IPartListener2 partListener;
    private IWindowListener windowListener;

    private final Consumer<CommonNavigator> callback;

    NavigatorWorkbenchListeners(Consumer<CommonNavigator> callback)
    {
        this.callback = callback;
    }

    void attach()
    {
        IWorkbench workbench = PlatformUI.getWorkbench();
        IWorkbenchWindow[] windows = workbench.getWorkbenchWindows();
        for (IWorkbenchWindow window : windows)
        {
            registerWindow(window);
        }
        workbench.addWindowListener(windowListener);
        applyToOpenNavigators();
    }

    void createListeners()
    {
        partListener = new IPartListener2()
        {
            private void apply(IWorkbenchPartReference partRef)
            {
                if (!NavigatorConstants.NAVIGATOR_VIEW_ID.equals(partRef.getId()))
                {
                    return;
                }
                if (partRef.getPart(false) instanceof CommonNavigator navigator)
                {
                    callback.accept(navigator);
                }
            }

            @Override
            public void partOpened(IWorkbenchPartReference partRef)
            {
                apply(partRef);
            }

            @Override
            public void partActivated(IWorkbenchPartReference partRef)
            {
                apply(partRef);
            }

            @Override
            public void partBroughtToTop(IWorkbenchPartReference partRef)
            {
                // Not needed.
            }

            @Override
            public void partClosed(IWorkbenchPartReference partRef)
            {
                // Not needed.
            }

            @Override
            public void partDeactivated(IWorkbenchPartReference partRef)
            {
                // Not needed.
            }

            @Override
            public void partHidden(IWorkbenchPartReference partRef)
            {
                // Not needed.
            }

            @Override
            public void partVisible(IWorkbenchPartReference partRef)
            {
                apply(partRef);
            }

            @Override
            public void partInputChanged(IWorkbenchPartReference partRef)
            {
                // Not needed.
            }
        };

        windowListener = new IWindowListener()
        {
            @Override
            public void windowOpened(IWorkbenchWindow window)
            {
                registerWindow(window);
            }

            @Override
            public void windowClosed(IWorkbenchWindow window)
            {
                unregisterWindow(window);
            }

            @Override
            public void windowActivated(IWorkbenchWindow window)
            {
                // Not needed.
            }

            @Override
            public void windowDeactivated(IWorkbenchWindow window)
            {
                // Not needed.
            }
        };
    }

    private void registerWindow(IWorkbenchWindow window)
    {
        if (pageListeners.containsKey(window))
        {
            return;
        }

        IPageListener pageListener = new IPageListener()
        {
            @Override
            public void pageOpened(IWorkbenchPage page)
            {
                registerPage(page);
                apply(page);
            }

            @Override
            public void pageClosed(IWorkbenchPage page)
            {
                unregisterPage(page);
            }

            @Override
            public void pageActivated(IWorkbenchPage page)
            {
                apply(page);
            }
        };

        pageListeners.put(window, pageListener);
        window.addPageListener(pageListener);
        for (IWorkbenchPage page : window.getPages())
        {
            registerPage(page);
            apply(page);
        }
    }

    private void unregisterWindow(IWorkbenchWindow window)
    {
        IPageListener pageListener = pageListeners.remove(window);
        if (pageListener != null)
        {
            window.removePageListener(pageListener);
        }
        for (IWorkbenchPage page : window.getPages())
        {
            unregisterPage(page);
        }
    }

    private void registerPage(IWorkbenchPage page)
    {
        if (registeredPages.add(page))
        {
            page.addPartListener(partListener);
        }
    }

    private void unregisterPage(IWorkbenchPage page)
    {
        if (registeredPages.remove(page))
        {
            page.removePartListener(partListener);
        }
    }

    void applyToOpenNavigators()
    {
        for (IWorkbenchWindow window : pageListeners.keySet())
        {
            for (IWorkbenchPage page : window.getPages())
            {
                apply(page);
            }
        }
    }

    private void apply(IWorkbenchPage page)
    {
        IViewPart view = page.findView(NavigatorConstants.NAVIGATOR_VIEW_ID);
        if (view instanceof CommonNavigator navigator)
        {
            callback.accept(navigator);
        }
    }

    void dispose()
    {
        try
        {
            IWorkbench workbench = PlatformUI.getWorkbench();
            if (windowListener != null)
            {
                workbench.removeWindowListener(windowListener);
            }
        }
        catch (RuntimeException e)
        {
            // Workbench may be closing.
        }

        for (Map.Entry<IWorkbenchWindow, IPageListener> entry : pageListeners.entrySet())
        {
            try
            {
                entry.getKey().removePageListener(entry.getValue());
            }
            catch (RuntimeException e)
            {
                // Window may be closing.
            }
        }
        pageListeners.clear();

        for (IWorkbenchPage page : registeredPages)
        {
            try
            {
                page.removePartListener(partListener);
            }
            catch (RuntimeException e)
            {
                // Page may be closing.
            }
        }
        registeredPages.clear();

    }

    void clear()
    {
        pageListeners.clear();
        registeredPages.clear();
        partListener = null;
        windowListener = null;
    }
}
