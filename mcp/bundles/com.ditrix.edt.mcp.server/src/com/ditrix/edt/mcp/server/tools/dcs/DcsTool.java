/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.dcs;

import static com.ditrix.edt.mcp.server.tools.dcs.DcsCallBudget.dispatchResult;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsCallBudget.monotonicMs;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsGetRequest.executeGet;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.ToolAnnotations;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.DcsAddress;
import com.ditrix.edt.mcp.server.utils.DcsXmlChunkUpload;
import com.google.gson.JsonParser;

/** Reads and authors DCS schemas, shared settings, form conditional appearance, and dynamic lists. */
public class DcsTool implements IMcpTool
{
    public static final String NAME = "dcs"; //$NON-NLS-1$

    static final String KEY_FQN = "fqn"; //$NON-NLS-1$
    static final String KEY_ACTION = "action"; //$NON-NLS-1$
    static final String KEY_TYPE = "type"; //$NON-NLS-1$
    static final String KEY_BODY = "body"; //$NON-NLS-1$
    static final String KEY_EXPECTED_HASH = "expectedHash"; //$NON-NLS-1$
    static final String KEY_LANGUAGE = "language"; //$NON-NLS-1$
    static final String KEY_FORMAT = "format"; //$NON-NLS-1$
    static final String KEY_OFFSET = "offset"; //$NON-NLS-1$

    static final String FORMAT_MD = "md"; //$NON-NLS-1$
    static final String FORMAT_XML = "xml"; //$NON-NLS-1$

    static final String ACTION_GET = "get"; //$NON-NLS-1$
    static final String ACTION_OPTIONS = "options"; //$NON-NLS-1$
    static final String ACTION_UPSERT = "upsert"; //$NON-NLS-1$
    static final String ACTION_UPDATE = "update"; //$NON-NLS-1$
    static final String ACTION_REPLACE = "replace"; //$NON-NLS-1$
    static final String ACTION_REMOVE = "remove"; //$NON-NLS-1$

    private static final String[] ACTIONS = {
        ACTION_GET, ACTION_OPTIONS, ACTION_UPSERT, ACTION_UPDATE, ACTION_REPLACE, ACTION_REMOVE
    };

    private static final String[] TYPES = {
        "schema", "dynamicList", //$NON-NLS-1$ //$NON-NLS-2$
        "dataSource", "dataSet", "field", "fieldFolder", "parameter", "calculatedField", "totalField", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
        "variant", "grouping", "selection", "filter", "dataParameter", "order", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        "conditionalAppearance", "table", "chart", "userField", "outputParameter", "userSettings" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
    };

    static final Set<String> ACTION_SET = new LinkedHashSet<>(Arrays.asList(ACTIONS));
    static final Set<String> TYPE_SET = new LinkedHashSet<>(Arrays.asList(TYPES));
    static final Set<String> FORMAT_SET = new LinkedHashSet<>(Arrays.asList(FORMAT_MD, FORMAT_XML));

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Read, author, and losslessly XML-round-trip 1C DCS schemas, settings variants, " //$NON-NLS-1$
            + "form conditional appearance, and form dynamic lists. " //$NON-NLS-1$
            + "Call action='get' first; every write into an existing schema requires its " //$NON-NLS-1$
            + "hash as expectedHash. Query autoFillFields=true fills and exports fields and parameters " //$NON-NLS-1$
            + "in this call. Writes wait for disk export and return EDT's validation problems of the " //$NON-NLS-1$
            + "schema. Call get_tool_guide('dcs') for body shapes."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME, "EDT project name.", true) //$NON-NLS-1$
            .stringProperty(KEY_FQN, "DCS root FQN, optionally followed by an RFC-6901 '#/...' pointer.", true) //$NON-NLS-1$
            .enumProperty(KEY_ACTION, "Operation; options lists version-aware writable vocabularies, " //$NON-NLS-1$
                + "replace resets omitted members, and remove deletes one node.", //$NON-NLS-1$
                true, ACTIONS)
            .enumProperty(KEY_TYPE, "Target kind; body shapes are in get_tool_guide('dcs').", true, TYPES) //$NON-NLS-1$
            .property(KEY_BODY, "Mutation body; forbidden for get/options/remove and " //$NON-NLS-1$
                + "required by the other mutations. insertPosition: 1-based new-item position for upsert "
                + "into an ordered settings collection.", Map.of("type", "object", "properties",
                    Map.of("insertPosition", Map.of("type", "integer", "minimum", 1))))
            .stringProperty(KEY_EXPECTED_HASH, "Hash from get; required by every write into an existing schema.") //$NON-NLS-1$
            .stringProperty(KEY_LANGUAGE, "Optional declared configuration language code for localized " //$NON-NLS-1$
                + "values and presentations; parameter names always use the configuration's default " //$NON-NLS-1$
                + "language code.") //$NON-NLS-1$
            .enumProperty(KEY_FORMAT, "Read output; defaults to md. xml is only for a bare schema get.", //$NON-NLS-1$
                false, FORMAT_MD, FORMAT_XML)
            .integerProperty(McpKeys.LIMIT,
                "Markdown collection/summary item count (default 100, maximum 1000), or " //$NON-NLS-1$
                    + "exact-value/XML chunk characters (default 40000, bounded by the output envelope).") //$NON-NLS-1$
            .integerProperty(KEY_OFFSET,
                "Zero-based item or character offset for get/options pagination.") //$NON-NLS-1$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.MARKDOWN;
    }

    @Override
    public ResponseType getResponseType(Map<String, String> params)
    {
        return FORMAT_XML.equals(JsonUtils.extractStringArgument(params, KEY_FORMAT))
            ? ResponseType.JSON : getResponseType();
    }

    @Override
    public ToolAnnotations getAnnotations()
    {
        return new ToolAnnotations(null, Boolean.FALSE, Boolean.TRUE, null, Boolean.FALSE);
    }

    @Override
    public String execute(Map<String, String> params)
    {
        try
        {
            String result = DcsCommands.executeCall(this, params);
            // Any refused chunked-upload call ends its upload, including a refusal returned before the
            // chunk reached the staging (bad action, type, fqn, format, language or limit/offset). The one
            // exception is a chunk the write gate refused: nothing is wrong with it, and it is sent again.
            if (!Boolean.TRUE.equals(CHUNK_WAITS.get()))
            {
                DcsXmlChunkUpload.SHARED.discardIfRefused(JsonUtils.extractStringArgument(params, KEY_BODY), result);
            }
            return result;
        }
        finally
        {
            CHUNK_WAITS.remove();
        }
    }

    /** Set while a chunk the write gate refused is answered, so its upload is kept for the retry. */
    private static final ThreadLocal<Boolean> CHUNK_WAITS = new ThreadLocal<>();

    /**
     * One part of a chunked {@code replace type='schema'}: staged without writing anything, or, for the
     * part that completes the document, committed by re-entering {@link #execute(Map)} as the
     * whole-document {@code body.xml} call - the one replace path with its hash, loss and export checks.
     */
    String executeChunk(Map<String, String> params, DcsDispatch.Call call, DcsAddress address)
    {
        String projectName = call.projectName();
        String nameError = DcsDispatch.illegalNameErrorOrNull(projectName);
        if (nameError != null)
        {
            return nameError;
        }
        // Before the staging: a refused chunk leaves the upload as it was, so the same chunk can be sent again.
        String refusal = DcsDispatch.writeGate.apply(projectName);
        if (refusal != null)
        {
            CHUNK_WAITS.set(Boolean.TRUE);
            return ToolResult.error(refusal).toJson();
        }
        var step = DcsXmlChunkUpload.SHARED.accept(
            new DcsXmlChunkUpload.Request(projectName, address.toString(),
                call.action(), call.type(), address.hasPointer(), call.expectedHash(),
                params.containsKey(McpKeys.LIMIT) || params.containsKey(KEY_OFFSET),
                JsonParser.parseString(call.body()).getAsJsonObject()),
            () -> probeCurrentHash(projectName, address, call.language()));
        if (!step.isComplete())
        {
            return step.response();
        }
        // This call has just passed the write gate, so the commit it starts does not ask again: a second
        // question could only refuse it after the staging had been handed over.
        DcsDispatch.GATE_PASSED.set(Boolean.TRUE);
        try
        {
            return commitAssembled(step.wholeDocumentParams(params));
        }
        finally
        {
            DcsDispatch.GATE_PASSED.remove();
        }
    }

    /** Commits an assembled chunked upload; a seam for tests, always the whole-document call. */
    String commitAssembled(Map<String, String> wholeDocumentParams)
    {
        return execute(wholeDocumentParams);
    }

    /** Reads the root's current hash the way a Markdown get does, before a first chunk is staged. */
    DcsXmlChunkUpload.ProbeResult probeCurrentHash(String projectName,
        DcsAddress address, String language)
    {
        var display = ReadToolExecution.defaultDisplayExecutor();
        if (display == null)
        {
            return DcsXmlChunkUpload.ProbeResult.error(ToolResult.error(
                "EDT workbench display is not available for dcs target '" + address //$NON-NLS-1$
                + "'. Open the project in EDT and retry the chunk at body.offset=0.").toJson()); //$NON-NLS-1$
        }
        AtomicReference<String> read = new AtomicReference<>();
        String failure = dispatchResult(ACTION_GET, address, null, read, () -> display.accept(() -> read.set(
            executeGet(projectName, address, "schema", language, FORMAT_MD, Integer.valueOf(1), 0))), //$NON-NLS-1$
            monotonicMs());
        return DcsXmlChunkUpload.ProbeResult.fromRootRead(failure);
    }
}
