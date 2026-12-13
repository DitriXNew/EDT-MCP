/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.preferences;

import com.ditrix.edt.mcp.server.McpServer;
import com.ditrix.edt.mcp.server.utils.ApplicationSupport;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.ToolWaitBudget;
import com.ditrix.edt.mcp.server.utils.privacy.PiiRuleCodec;

/**
 * Plugin preference constants.
 */
public final class PreferenceConstants
{
    /** Explicit opt-in for MCP calls that open editors in the EDT workbench. */
    public static final String PREF_ALLOW_UI_NAVIGATION = "mcpAllowUiNavigation";
    public static final boolean DEFAULT_ALLOW_UI_NAVIGATION = false;

    /** MCP server port */
    public static final String PREF_PORT = "mcpServerPort"; //$NON-NLS-1$
    
    /** Auto-start on EDT startup */
    public static final String PREF_HTTP_ENABLED = "mcpServerHttpEnabled"; //$NON-NLS-1$
    public static final String PREF_AUTO_START = "mcpServerAutoStart"; //$NON-NLS-1$
    
    /** Semicolon-separated absolute directories. Empty selects the workspace and its parent. */
    public static final String PREF_ALLOWED_ROOTS = "mcpAllowedRoots"; //$NON-NLS-1$
    public static final String DEFAULT_ALLOWED_ROOTS = ""; //$NON-NLS-1$

    /** Path to check descriptions folder */
    public static final String PREF_CHECKS_FOLDER = "mcpChecksFolder"; //$NON-NLS-1$
    
    /** Plain text mode (Cursor compatibility) - returns text instead of embedded resources */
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
    
    /** Default checks folder (empty - the descriptions shipped in the plugin are used) */
    public static final String DEFAULT_CHECKS_FOLDER = ""; //$NON-NLS-1$
    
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
     * tools newly disabled through group membership; 5 = the renamed {@code debug_launch} entry
     * becomes {@code launch}, so a deliberate disable survives the rename; 6 = a stored no-debug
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
     */
    public static final int TOOL_PREFS_MIGRATION_VERSION = 31;

    /** Explicit opt-ins: raw git commands, the external Workmate agent and buffered form screenshots. */
    public static final String DEFAULT_DISABLED_TOOLS = "git,ask_workmate,get_form_screenshot"; //$NON-NLS-1$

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

    // === Destructive-operation consent preferences ===

    /**
     * Consent level for destructive MCP write operations. One of the level tokens
     * below; controls whether the human is asked for consent before a destructive
     * write (see {@code DestructiveConsentGate}).
     */
    public static final String PREF_DESTRUCTIVE_CONSENT_LEVEL = "mcpDestructiveConsentLevel"; //$NON-NLS-1$

    /** Consent level: always ask for consent before any destructive write (default). */
    public static final String CONSENT_LEVEL_ASK_ALWAYS = "ask_always"; //$NON-NLS-1$

    /** Consent level: allow every destructive write without asking. */
    public static final String CONSENT_LEVEL_ALLOW_ALL = "allow_all"; //$NON-NLS-1$

    /** Consent level: ask, except for tools explicitly allowed in {@link #PREF_DESTRUCTIVE_ALLOWED_TOOLS}. */
    public static final String CONSENT_LEVEL_PER_TOOL = "per_tool"; //$NON-NLS-1$

    /** Default consent level: always ask. */
    public static final String DEFAULT_DESTRUCTIVE_CONSENT_LEVEL = CONSENT_LEVEL_ASK_ALWAYS;

    /**
     * Comma-separated list of tool names allowed to run destructively without consent
     * at the {@link #CONSENT_LEVEL_PER_TOOL} level (cloned from {@link #PREF_DISABLED_TOOLS}).
     */
    public static final String PREF_DESTRUCTIVE_ALLOWED_TOOLS = "mcpDestructiveAllowedTools"; //$NON-NLS-1$

    /** Default: no tools allowed without consent (empty string). */
    public static final String DEFAULT_DESTRUCTIVE_ALLOWED_TOOLS = ""; //$NON-NLS-1$

    /**
     * How long, in seconds, the consent dialog waits for an answer before the gated call is refused
     * (see {@code DestructiveConsentGate}). Read through
     * {@code ConsentSettingsService#getPromptWaitSeconds()}, which clamps it to
     * {@link #MIN_DESTRUCTIVE_CONSENT_WAIT_SECONDS}..{@link #MAX_DESTRUCTIVE_CONSENT_WAIT_SECONDS}.
     */
    public static final String PREF_DESTRUCTIVE_CONSENT_WAIT_SECONDS = "mcpDestructiveConsentWaitSeconds"; //$NON-NLS-1$

    /**
     * Default consent wait: 45 s. A refusal is only useful when it reaches the caller, and many MCP
     * clients give up on a call after about 60 s (Claude Code's default first-response budget for an
     * HTTP server) - the same bound that limits a background job's {@code waitSeconds} to 45 s
     * (issue #803). With the former 120 s the client timed out first and saw no reason at all
     * (issue #997).
     */
    public static final int DEFAULT_DESTRUCTIVE_CONSENT_WAIT_SECONDS = 45;

    /** Shortest accepted consent wait, in seconds: enough to read the preview and press a button. */
    public static final int MIN_DESTRUCTIVE_CONSENT_WAIT_SECONDS = 15;

    /**
     * Longest prompt wait: reserve application resolution plus delete_infobase's shared-database
     * check (one lookup plus two lookups), the gate's shell probe and the consent phase's slack for
     * dialog setup/teardown, in addition to the queue/setup/response allowance in MAX_TOOL_WAIT_SECONDS
     * (MetadataCascadeBudget.Path.CONSENT_STANDALONE).
     * This is the prompt budget, not a bound on the mutation performed after consent is granted.
     */
    public static final int MAX_DESTRUCTIVE_CONSENT_WAIT_SECONDS = McpServer.MAX_TOOL_WAIT_SECONDS
        - (int)((3 * ApplicationSupport.LOOKUP_TIMEOUT_MS + DestructiveConsentGate.SHELL_PROBE_TIMEOUT_MS
            + ToolWaitBudget.PHASE_SLACK_MS + 999L) / 1000L);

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
