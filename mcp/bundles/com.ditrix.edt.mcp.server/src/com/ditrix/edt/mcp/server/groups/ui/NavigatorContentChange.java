/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.groups.ui;

import org.eclipse.ui.navigator.INavigatorActivationService;

/** Activation transition for the Navigator group content extension. */
enum NavigatorContentChange
{
    NONE, ACTIVATE, DEACTIVATE;

    private static final String GROUPS_CONTENT_ID =
        "com.ditrix.edt.mcp.server.groups.navigatorContent"; //$NON-NLS-1$
    // The tag search filter is intentionally excluded: it is inert until a search starts with #.
    private static final String[] GROUPS_CONTENT_EXTENSION_IDS = {
        GROUPS_CONTENT_ID
    };

    static NavigatorContentChange plan(INavigatorActivationService activationService, boolean enabled)
    {
        for (String extensionId : GROUPS_CONTENT_EXTENSION_IDS)
        {
            if (activationService.isNavigatorExtensionActive(extensionId) != enabled)
            {
                return enabled ? ACTIVATE : DEACTIVATE;
            }
        }
        return NONE;
    }

    void apply(INavigatorActivationService activationService, Runnable updateFilter)
    {
        if (this == ACTIVATE)
        {
            activationService.activateExtensions(GROUPS_CONTENT_EXTENSION_IDS.clone(), false);
        }
        // Keep objects visible throughout the transition between groups and originals.
        updateFilter.run();
        if (this == DEACTIVATE)
        {
            activationService.deactivateExtensions(GROUPS_CONTENT_EXTENSION_IDS.clone(), false);
        }
    }
}
