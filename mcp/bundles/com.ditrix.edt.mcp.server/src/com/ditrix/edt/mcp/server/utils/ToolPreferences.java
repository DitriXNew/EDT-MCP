/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Arrays;
import java.util.Collections;
import java.util.Set;
import java.util.stream.Collectors;

/** Preference keys, bounds and storage format shared by tool runtime and settings UI. */
public final class ToolPreferences
{
    /** {@code name=folder;...}, read through {@link AllowedRoots}. Empty selects the workspace and its parent. */
    public static final String PREF_ALLOWED_ROOTS = "mcpAllowedRoots"; //$NON-NLS-1$
    public static final String DEFAULT_ALLOWED_ROOTS = ""; //$NON-NLS-1$

    /** Explicit opt-in for MCP calls that open editors in the EDT workbench. */
    public static final String PREF_ALLOW_UI_NAVIGATION = "mcpAllowUiNavigation";
    public static final boolean DEFAULT_ALLOW_UI_NAVIGATION = false;

    /** Path to check descriptions folder */
    public static final String PREF_CHECKS_FOLDER = "mcpChecksFolder"; //$NON-NLS-1$

    /** Default checks folder (empty - the descriptions shipped in the plugin are used) */
    public static final String DEFAULT_CHECKS_FOLDER = ""; //$NON-NLS-1$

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
     * at the {@link #CONSENT_LEVEL_PER_TOOL} level (cloned from {@code mcpDisabledTools}).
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
    public static final int MAX_DESTRUCTIVE_CONSENT_WAIT_SECONDS = ServerTiming.MAX_TOOL_WAIT_SECONDS
        - (int)((3 * ApplicationSupport.LOOKUP_TIMEOUT_MS + DestructiveConsentGate.SHELL_PROBE_TIMEOUT_MS
            + ToolWaitBudget.PHASE_SLACK_MS + 999L) / 1000L);

    /**
     * Parses a comma-separated string of tool names.
     */
    public static Set<String> parseToolNames(String value)
    {
        if (value == null || value.isBlank())
        {
            return Collections.emptySet();
        }
        return Arrays.stream(value.split(",")) //$NON-NLS-1$
            .map(String::trim)
            .filter(s -> !s.isEmpty())
            .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * Serializes a set of tool names to a comma-separated string.
     */
    public static String serializeToolNames(Set<String> tools)
    {
        if (tools == null || tools.isEmpty())
        {
            return ""; //$NON-NLS-1$
        }
        return tools.stream()
            .sorted()
            .collect(Collectors.joining(",")); //$NON-NLS-1$
    }

    private ToolPreferences()
    {
    }
}
