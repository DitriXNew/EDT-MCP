/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.settings;

import com.ditrix.edt.mcp.server.utils.privacy.PiiRuleCodec;

/**
 * Plugin preference constants.
 */
public final class PreferenceConstants
{
    /** MCP server port */
    public static final String PREF_PORT = "mcpServerPort"; //$NON-NLS-1$
    
    /** Auto-start on EDT startup */
    public static final String PREF_HTTP_ENABLED = "mcpServerHttpEnabled"; //$NON-NLS-1$
    public static final String PREF_AUTO_START = "mcpServerAutoStart"; //$NON-NLS-1$
    
    /** Plain text mode (legacy) - returns text instead of embedded resources */
    public static final String PREF_PLAIN_TEXT_MODE = "mcpPlainTextMode"; //$NON-NLS-1$

    /** Update check interval */
    public static final String PREF_UPDATE_CHECK_INTERVAL = "mcpUpdateCheckInterval"; //$NON-NLS-1$

    /** Update check interval values */
    public static final String UPDATE_CHECK_ON_STARTUP = "on_startup"; //$NON-NLS-1$
    public static final String UPDATE_CHECK_HOURLY    = "hourly"; //$NON-NLS-1$
    public static final String UPDATE_CHECK_DAILY     = "daily"; //$NON-NLS-1$
    public static final String UPDATE_CHECK_NEVER     = "never"; //$NON-NLS-1$

    /** Default update check interval */
    public static final String DEFAULT_UPDATE_CHECK_INTERVAL = UPDATE_CHECK_ON_STARTUP;
    
    /** Default port */
    public static final int DEFAULT_PORT = 8765;
    
    /** Default auto-start */
    public static final boolean DEFAULT_HTTP_ENABLED = true;
    public static final boolean DEFAULT_AUTO_START = false;
    
    /** Default plain text mode (disabled - use embedded resources by default) */
    public static final boolean DEFAULT_PLAIN_TEXT_MODE = false;

    // === Navigator preferences ===

    /** Enable this plugin's Navigator tree-structure contributions. */
    public static final String PREF_ENHANCE_NAVIGATOR = "navigator.enhance"; //$NON-NLS-1$

    /** Default: preserve the current enhanced Navigator behavior. */
    public static final boolean DEFAULT_ENHANCE_NAVIGATOR = true;
    
    // === Tag decoration preferences ===
    
    /** Show tags in navigator tree */
    public static final String PREF_TAGS_SHOW_IN_NAVIGATOR = "tags.showInNavigator"; //$NON-NLS-1$
    
    /** Tag decoration style */
    public static final String PREF_TAGS_DECORATION_STYLE = "tags.decorationStyle"; //$NON-NLS-1$
    
    /** Decoration style: show all tags as suffix */
    public static final String TAGS_STYLE_SUFFIX = "suffix"; //$NON-NLS-1$
    
    /** Decoration style: show only first tag */
    public static final String TAGS_STYLE_FIRST_TAG = "firstTag"; //$NON-NLS-1$
    
    /** Decoration style: show tag count */
    public static final String TAGS_STYLE_COUNT = "count"; //$NON-NLS-1$
    
    /** Default: show tags in navigator */
    public static final boolean DEFAULT_TAGS_SHOW_IN_NAVIGATOR = true;
    
    /** Default decoration style */
    public static final String DEFAULT_TAGS_DECORATION_STYLE = TAGS_STYLE_SUFFIX;

    // === Tool enablement preferences ===

    public static final String PREF_WORKMATE_TOOLS = "mcpWorkmateTools";

    /** Whether {@code ask_workmate} tells Workmate about this server's tools when the call does not say. */
    public static final String PREF_WORKMATE_SHARE_TOOLS = "mcpWorkmateShareTools"; //$NON-NLS-1$

    /** Default: off, the bridge instructions take up Workmate's context. */
    public static final boolean DEFAULT_WORKMATE_SHARE_TOOLS = false;

    /** Comma-separated list of disabled tool names */
    public static final String PREF_DISABLED_TOOLS = "mcpDisabledTools"; //$NON-NLS-1$

    /** Stable ID of the selected tool preset; custom selections explicitly store "custom". */
    public static final String PREF_TOOL_PRESET_ID = "mcpToolPresetId"; //$NON-NLS-1$

    /**
     * Schema version of the tool-enablement preferences, so a NEW default-disabled tool also lands
     * disabled on an installation whose store already persisted an explicit {@link #PREF_DISABLED_TOOLS}
     * value (a fresh store gets it from the default; an upgraded one needs the migration).
     */
    public static final String PREF_TOOL_PREFS_MIGRATION = "mcpToolPrefsMigration"; //$NON-NLS-1$

    /**
     * Migration version this build applies: 1 = the 'git' tool ships disabled; 2 = a stored
     * Analysis Only / Code Review preset (saved before {@code apply_quick_fix} existed) gains it in
     * its disabled set; 3 = {@code ask_workmate} ships disabled; 4 = stored preset shapes gain the
     * tools newly disabled through group membership; 6 = a stored no-debug
     * preset gains {@code set_error_breakpoint}, a tool that did not exist when it was saved;
     * 7 = a stored Analysis Only / Code Review profile gains the destructive tools it missed -
     * {@code merge_rules} (new in the release after 2.15.1) and {@code delete_project}; 8 = those
     * stored read-only profiles gain the new destructive {@code infobase_sessions} tool; 9 = they
     * gain three older tools whose own descriptions declare them destructive; 10 = a stored
     * no-debug preset gains {@code debug_pause}, a tool that did not exist when it was saved;
     * 11 = stored read-only profiles gain the new {@code import_project_from_file} project importer;
     * 12 = they gain the new {@code export_configuration_to_file} infobase dump;
     * 13 = record preset provenance after the legacy migrations, without adding disabled tools;
     * 14 = a stored read-only profile, identified by its recorded provenance, gains the six
     * workspace/git writers the presets had missed;
     * 15 = every stored list gains the now-default-disabled {@code get_form_screenshot}.
     * 16 = recorded read-only presets gain the destructive {@code business_process_route_map}.
     * 17 = a stored read-only profile gains {@code project_checks}.
     * 18 = recorded read-only profiles gain {@code infobase_extensions}.
     * 19 = a stored Analysis Only profile gains {@code open_editor}.
     * 20 = recorded read-only profiles gain {@code clone_metadata_object}.
     * 21 = recorded read-only profiles gain {@code sort_metadata}.
     * 22 = recorded read-only profiles gain {@code edt_dialog}.
     * 23 = recorded read-only profiles gain {@code standalone_server};
     * 24 = recorded read-only profiles gain {@code manage_profiling_results} and {@code manage_tech_log};
     * 25 = recorded read-only profiles gain {@code template_content}, also disabled when its old
     * writer {@code modify_metadata} was disabled.
     * 26 = recorded read-only profiles gain {@code import_existing_project}.
     * 27 = recorded read-only profiles gain {@code set_extension_base_project}.
     * 28 = recorded read-only profiles and explicit {@code modify_metadata} disables gain
     * {@code set_extension_object_mapping}.
     * 29 = recorded read-only profiles gain {@code clone_metadata_set}.
     * 30 = recorded read-only profiles gain {@code apply_metadata_changes}.
     * 31 = recorded read-only profiles exclude semantic indexing; Analysis Only also excludes semantic search.
     * 32 = recorded read-only profiles exclude move_methods.
     */
    public static final int TOOL_PREFS_MIGRATION_VERSION = 32;

    /** Explicit opt-ins: raw git commands, the external Workmate agent and buffered form screenshots. */
    public static final String DEFAULT_DISABLED_TOOLS = String.join(",", ToolPolicy.DEFAULT_DISABLED); //$NON-NLS-1$

    // === Progressive tool disclosure (dynamic toolsets) ===

    /**
     * Progressive tool disclosure: when on, {@code tools/list} exposes only the
     * core toolset (plus toolsets enabled at runtime via {@code enable_toolset}),
     * shrinking the always-loaded surface. When off (default), every enabled tool
     * is listed exactly as before.
     */
    public static final String PREF_PROGRESSIVE_DISCLOSURE = "mcpProgressiveDisclosure"; //$NON-NLS-1$

    /** Default: progressive disclosure off (full tool list, no behavior change). */
    public static final boolean DEFAULT_PROGRESSIVE_DISCLOSURE = false;

    // === Security preferences ===

    /** Allow remote (non-loopback) access: bind to all interfaces instead of 127.0.0.1 */
    public static final String PREF_ALLOW_REMOTE_ACCESS = "mcpAllowRemoteAccess"; //$NON-NLS-1$

    /** Shared auth token; an empty value disables authentication */
    public static final String PREF_AUTH_TOKEN = "mcpAuthToken"; //$NON-NLS-1$

    /** Default: loopback-only bind (secure) */
    public static final boolean DEFAULT_ALLOW_REMOTE_ACCESS = false;

    /** Default auth token (empty = authentication disabled) */
    public static final String DEFAULT_AUTH_TOKEN = ""; //$NON-NLS-1$

    // === PII redaction preferences ===

    /**
     * Master toggle for the PII redactor: when on, the result of every tool
     * flagged {@code returnsInfobaseData()} is passed through the redactor before it
     * leaves the server. The env kill-switch {@code EDT_MCP_PII_REDACTION}
     * (on/off) overrides this store value (see {@code PiiRedactionSettings}).
     */
    public static final String PREF_PII_REDACTION_ENABLED = "mcpPiiRedactionEnabled"; //$NON-NLS-1$

    /**
     * Default: PII redaction OFF, so infobase tool output is byte-identical to a
     * build without this feature until the user (or the env switch) turns it on.
     */
    public static final boolean DEFAULT_PII_REDACTION_ENABLED = false;

    /**
     * The user-configurable PII rule table, serialized as JSON. It replaces the old
     * hard-coded detection: the attribute-name dictionary and the content-regex
     * backstop are now driven by this table so an operator can add, remove or retune
     * rules from the Privacy preferences panel without a rebuild. The value is parsed
     * by {@code PiiRuleCodec}; {@link PiiRuleSettings} resolves it (with caching and a
     * headless default fallback) for the redactor.
     */
    public static final String PREF_PII_RULES_JSON = "mcpPiiRules"; //$NON-NLS-1$

    /**
     * Default rule table: the bundled default rules serialized to JSON
     * ({@link PiiRuleCodec#loadBundledDefaults()} re-encoded via {@code PiiRuleCodec.encode}),
     * which reproduce the previous hard-coded
     * PII detection. The packaged {@code pii-defaults.json} is the single source of
     * truth; this constant is its serialized form so an untouched store, and a headless
     * context with no store, both resolve to the same bundled rule set.
     */
    public static final String DEFAULT_PII_RULES_JSON =
        PiiRuleCodec.encode(PiiRuleCodec.loadBundledDefaults());

    /**
     * Salt for the PII pseudonymiser HMAC. When non-empty, the pseudonym tokens become
     * stable across server runs (deterministic key); the empty default keeps the
     * per-run random key, so tokens are stable within a run but NOT linkable across
     * runs. Resolved by {@link PiiRuleSettings#currentSalt()}.
     */
    public static final String PREF_PII_SALT = "mcpPiiSalt"; //$NON-NLS-1$

    /** Default salt (empty): keep the per-run random pseudonymiser key. */
    public static final String DEFAULT_PII_SALT = ""; //$NON-NLS-1$

    private PreferenceConstants()
    {
        // Utility class
    }
}
