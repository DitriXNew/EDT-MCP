/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.preferences;

import org.eclipse.core.runtime.preferences.AbstractPreferenceInitializer;
import org.eclipse.jface.preference.IPreferenceStore;

import com.ditrix.edt.mcp.server.settings.PreferenceConstants;
import com.ditrix.edt.mcp.server.host.PluginState;
import com.ditrix.edt.mcp.server.utils.ToolParameterSettings;
import com.ditrix.edt.mcp.server.utils.ToolPreferences;
import com.ditrix.edt.mcp.server.history.HistoryConfig;

/**
 * Default preference initializer.
 */
public class PreferenceInitializer extends AbstractPreferenceInitializer
{
    @Override
    public void initializeDefaultPreferences()
    {
        IPreferenceStore store = PluginState.current().getPreferenceStore();
        store.setDefault(PreferenceConstants.PREF_PORT, PreferenceConstants.DEFAULT_PORT);
        store.setDefault(PreferenceConstants.PREF_HTTP_ENABLED, PreferenceConstants.DEFAULT_HTTP_ENABLED);
        store.setDefault(PreferenceConstants.PREF_AUTO_START, PreferenceConstants.DEFAULT_AUTO_START);
        store.setDefault(ToolPreferences.PREF_ALLOWED_ROOTS, ToolPreferences.DEFAULT_ALLOWED_ROOTS);
        store.setDefault(ToolPreferences.PREF_CHECKS_FOLDER, ToolPreferences.DEFAULT_CHECKS_FOLDER);
        store.setDefault(PreferenceConstants.PREF_PLAIN_TEXT_MODE, PreferenceConstants.DEFAULT_PLAIN_TEXT_MODE);
        store.setDefault(ToolPreferences.PREF_ALLOW_UI_NAVIGATION,
            ToolPreferences.DEFAULT_ALLOW_UI_NAVIGATION);

        // Navigator tree contributions
        store.setDefault(PreferenceConstants.PREF_ENHANCE_NAVIGATOR,
            PreferenceConstants.DEFAULT_ENHANCE_NAVIGATOR);
        
        // Tag decoration preferences
        store.setDefault(PreferenceConstants.PREF_TAGS_SHOW_IN_NAVIGATOR, 
            PreferenceConstants.DEFAULT_TAGS_SHOW_IN_NAVIGATOR);
        store.setDefault(PreferenceConstants.PREF_TAGS_DECORATION_STYLE, 
            PreferenceConstants.DEFAULT_TAGS_DECORATION_STYLE);

        // Update check interval
        store.setDefault(PreferenceConstants.PREF_UPDATE_CHECK_INTERVAL,
            PreferenceConstants.DEFAULT_UPDATE_CHECK_INTERVAL);

        // Tool enablement
        store.setDefault(PreferenceConstants.PREF_DISABLED_TOOLS,
            PreferenceConstants.DEFAULT_DISABLED_TOOLS);
        store.setDefault(PreferenceConstants.PREF_WORKMATE_SHARE_TOOLS,
            PreferenceConstants.DEFAULT_WORKMATE_SHARE_TOOLS);

        // Progressive tool disclosure (dynamic toolsets)
        store.setDefault(PreferenceConstants.PREF_PROGRESSIVE_DISCLOSURE,
            PreferenceConstants.DEFAULT_PROGRESSIVE_DISCLOSURE);

        // Security
        store.setDefault(PreferenceConstants.PREF_ALLOW_REMOTE_ACCESS,
            PreferenceConstants.DEFAULT_ALLOW_REMOTE_ACCESS);
        store.setDefault(PreferenceConstants.PREF_AUTH_TOKEN,
            PreferenceConstants.DEFAULT_AUTH_TOKEN);

        // Destructive-operation consent (default: always ask)
        store.setDefault(ToolPreferences.PREF_DESTRUCTIVE_CONSENT_LEVEL,
            ToolPreferences.DEFAULT_DESTRUCTIVE_CONSENT_LEVEL);
        store.setDefault(ToolPreferences.PREF_DESTRUCTIVE_ALLOWED_TOOLS,
            ToolPreferences.DEFAULT_DESTRUCTIVE_ALLOWED_TOOLS);
        store.setDefault(ToolPreferences.PREF_DESTRUCTIVE_CONSENT_WAIT_SECONDS,
            ToolPreferences.DEFAULT_DESTRUCTIVE_CONSENT_WAIT_SECONDS);

        // MCP request/response history recorder (record ON by default; file log OFF for privacy)
        HistoryConfig.initializeDefaults(store);

        // PII redaction rule table + pseudonymiser salt (the master toggle
        // PREF_PII_REDACTION_ENABLED stays OFF via the boolean default).
        store.setDefault(PreferenceConstants.PREF_PII_RULES_JSON,
            PreferenceConstants.DEFAULT_PII_RULES_JSON);
        store.setDefault(PreferenceConstants.PREF_PII_SALT,
            PreferenceConstants.DEFAULT_PII_SALT);

        // Per-tool parameter defaults
        ToolParameterSettings.getInstance().initializeDefaults(store);
    }
}
