// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.host;

import org.eclipse.jface.preference.IPreferenceStore;
import org.osgi.framework.Bundle;

/** Eclipse state available while the bundle is active. */
public interface PluginContext
{
    String PLUGIN_ID = "com.ditrix.edt.mcp.server"; //$NON-NLS-1$

    IPreferenceStore getPreferenceStore();

    Bundle getBundle();

    org.eclipse.core.runtime.IPath getStateLocation();

    HeadlessLifetime getHeadlessLifetime();
}
