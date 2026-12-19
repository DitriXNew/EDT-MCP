/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

/**
 * Canonical MCP key names shared across many tools.
 *
 * <p>Holds only the literals that recur as the SAME concept in three or more tool
 * classes — the canonical input-parameter names and the common output-result keys.
 * Keeping them here gives a single source of truth and prevents the per-tool drift
 * that {@code JsonUtils.discoveryHint(...)} already has to canonicalize after the fact.
 *
 * <p>File-specific keys and family-local vocabulary (e.g. the YAXUnit
 * {@code tests}/{@code modules}/{@code extensions} pair, or the step/wait
 * {@code timeout}/{@code reason} pair) stay as {@code private} constants in their own
 * tool — they are not promoted here until they prove genuinely cross-cutting.
 *
 * <p>The {@code error}/{@code success} result keys are owned by {@link ToolResult} and
 * must be written through it; {@link #ERROR} is only for the few sites that hand-build
 * an {@code "error"} field outside {@code ToolResult}.
 */
public final class McpKeys
{
    private McpKeys()
    {
        // Constants holder
    }

    // --- Canonical input-parameter names ---

    /** Input param: EDT workspace project name (the canonical project identifier). */
    public static final String PROJECT_NAME = "projectName"; //$NON-NLS-1$

    /** Input param: application (infobase) id, from {@code get_applications}. */
    public static final String APPLICATION_ID = "applicationId"; //$NON-NLS-1$

    /** Input param: BSL module path, replaced by {@link #FQN} + {@link #MODULE_TYPE}. */
    public static final String MODULE_PATH = "modulePath"; //$NON-NLS-1$
    public static final String PATH = "path"; //$NON-NLS-1$
    public static final String LOCATION = "location"; //$NON-NLS-1$

    /** Input param and answer key: a metadata object's FQN; for a module, the object that owns it. */
    public static final String FQN = "fqn"; //$NON-NLS-1$

    /** Input param and answer key: the module kind of the {@link #FQN} owner, e.g. {@code ObjectModule}. */
    public static final String MODULE_TYPE = "moduleType"; //$NON-NLS-1$

    /** Input param: the owner of a copy's source module. */
    public static final String FROM_FQN = "fromFqn"; //$NON-NLS-1$

    /** Input param: the module kind of {@link #FROM_FQN}. */
    public static final String FROM_MODULE_TYPE = "fromModuleType"; //$NON-NLS-1$

    /** Input param: several modules, each an object of {@link #FQN} and {@link #MODULE_TYPE}. */
    public static final String MODULES = "modules"; //$NON-NLS-1$

    /** Answer key: a resource outside the metadata tree, reported by its project-relative file name. */
    public static final String OUTSIDE_METADATA = "outsideMetadata"; //$NON-NLS-1$

    /** Input param: pagination page size shared by the paginated tools. */
    public static final String LIMIT = "limit"; //$NON-NLS-1$

    // --- Common output-result keys ---

    /** Output key: human-readable confirmation/result message. */
    public static final String MESSAGE = "message"; //$NON-NLS-1$

    /** Output key: the action a write tool performed (e.g. {@code created}, {@code deleted}). */
    public static final String ACTION = "action"; //$NON-NLS-1$

    /** Output key: the EDT project name a result pertains to (distinct from {@link #PROJECT_NAME}). */
    public static final String PROJECT = "project"; //$NON-NLS-1$

    /** Output key: an error field hand-built OUTSIDE {@link ToolResult} (see class javadoc). */
    public static final String ERROR = "error"; //$NON-NLS-1$

    // --- Members of a JSON-RPC message ---

    /** The protocol version of a JSON-RPC message. */
    public static final String JSONRPC = "jsonrpc"; //$NON-NLS-1$

    /** The id of a JSON-RPC request and of its response. */
    public static final String ID = "id"; //$NON-NLS-1$

    /** The method a JSON-RPC request or notification names. */
    public static final String METHOD = "method"; //$NON-NLS-1$

    /** The parameters of a JSON-RPC request or notification. */
    public static final String PARAMS = "params"; //$NON-NLS-1$

    /** The result of a JSON-RPC response that succeeded. */
    public static final String RESULT = "result"; //$NON-NLS-1$

    /** The code of the error of a JSON-RPC response that failed; its text is {@link #MESSAGE}. */
    public static final String CODE = "code"; //$NON-NLS-1$

    // --- Members of the params of a tools/call ---

    /** The tool a {@code tools/call} names. */
    public static final String NAME = "name"; //$NON-NLS-1$

    /** The arguments a {@code tools/call} passes to its tool. */
    public static final String ARGUMENTS = "arguments"; //$NON-NLS-1$

    // --- Members of an initialize and of a tools/list ---

    /** The protocol version an {@code initialize} asks for, and the one its result agrees on. */
    public static final String PROTOCOL_VERSION = "protocolVersion"; //$NON-NLS-1$

    /** The capabilities the params of an {@code initialize} declare. */
    public static final String CAPABILITIES = "capabilities"; //$NON-NLS-1$

    /** The descriptors the result of a {@code tools/list} holds. */
    public static final String TOOLS = "tools"; //$NON-NLS-1$
}
