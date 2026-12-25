/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.dcs;

import static com.ditrix.edt.mcp.server.tools.dcs.DcsActionShape.validateActionShape;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsCallBudget.dispatchResult;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsCallBudget.monotonicMs;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsCallBudget.validationBudgetMs;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsGetRequest.executeGet;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsOptionsRequest.executeOptions;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.ACTION_GET;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.ACTION_OPTIONS;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.ACTION_REMOVE;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.ACTION_REPLACE;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.ACTION_SET;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.ACTION_UPDATE;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsTool.ACTION_UPSERT;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsWriteRequest.executeWrite;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsWriteValidation.appendValidation;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsXmlArguments.requestedLimit;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsXmlArguments.validateFormat;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

import com.ditrix.edt.mcp.server.tools.dcs.DcsWriteValidation.ValidationScope;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.ditrix.edt.mcp.server.utils.DcsAddress;
import com.ditrix.edt.mcp.server.utils.DcsXmlChunkUpload;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.WorkspacePaths;
import com.ditrix.edt.mcp.server.utils.WrittenObjectMarkers;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Resolves the addressed call before handing off to EDT and reporting validation. */
final class DcsDispatch
{
    private DcsDispatch() { }

    /**
     * The gate a mutation asks before any EDT hand-off, with the project name; {@code null} admits the write.
     * Replaceable by tests only.
     */
    /** Set while a chunked upload that passed the write gate in the same call commits its assembled document. */
    static final ThreadLocal<Boolean> GATE_PASSED = new ThreadLocal<>();

    static volatile UnaryOperator<String> writeGate = DcsDispatch::writeGateError; // NOSONAR a test seam, only ever replaced whole

    /**
     * The gate of the metadata writers: a project this server just switched to another branch still holds the
     * previous branch's model until EDT reloads it, and a DCS write now would be exported over the checked-out
     * files (#922); while EDT computes the model, the natural-key lookup of an upsert reads a model the other
     * writers refuse to touch.
     */
    static String writeGateError(String projectName)
    {
        String reload = ProjectStateChecker.checkoutReloadErrorOrNull(projectName);
        return reload != null ? reload : ProjectStateChecker.modelBuildingErrorOrNull(projectName);
    }

    /**
     * The answer to a name no project can have, asked before a chunk reaches the staging: it ends the upload with
     * this error, not with a project mismatch. Not a refusal of {@link #writeGate}, which keeps the upload for a retry.
     */
    static String illegalNameErrorOrNull(String projectName)
    {
        return WorkspacePaths.projectNameProblem(projectName) == null ? null
            : ToolResult.error(ProjectContext.notFoundMessage(projectName)).toJson();
    }

    record Call(String projectName, String rawFqn, String action, String type, String body,
        String expectedHash, String language, String format)
    {
        String executeAddressedCall(DcsTool tool, Map<String, String> params,
            boolean hasLimit, int rawLimit, int offset, long startedAtMs)
        {
            DcsAddress.ParseResult parsed = DcsAddress.parse(rawFqn);
            if (!parsed.isSuccess())
            {
                return ToolResult.error(parsed.failure().message()).toJson();
            }
            String formatError = validateFormat(format, action, type, parsed.address());
            if (formatError != null)
            {
                return formatError;
            }
            if (DcsXmlChunkUpload.isChunkBody(body))
            {
                return tool.executeChunk(params, this, parsed.address());
            }
            String shapeError = validateActionShape(params, action, type, body, expectedHash, parsed.address());
            if (shapeError != null)
            {
                return shapeError;
            }
            Integer limit = requestedLimit(format, hasLimit, rawLimit);
            return dispatchCall(parsed.address(), limit, offset, startedAtMs);
        }

        private String dispatchCall(DcsAddress address, Integer limit, int offset, long startedAtMs)
        {
            String nameError = illegalNameErrorOrNull(projectName);
            if (nameError != null)
            {
                return nameError;
            }
            if (isMutation(action) && !Boolean.TRUE.equals(GATE_PASSED.get()))
            {
                String refusal = writeGate.apply(projectName);
                if (refusal != null)
                {
                    return ToolResult.error(refusal).toJson();
                }
            }
            var display = ReadToolExecution.defaultDisplayExecutor();
            if (display == null)
            {
                return ToolResult.error("EDT workbench display is not available for dcs target '" + rawFqn
                    + "'. Open the project in EDT and retry action='" + action + "'.").toJson();
            }
            AtomicReference<String> result = new AtomicReference<>();
            AtomicReference<ValidationScope> validation = new AtomicReference<>();
            WriteScope scope = null;
            Runnable handoff;
            if (ACTION_GET.equals(action))
            {
                handoff = () -> display.accept(() -> result.set(executeGet(projectName,
                    address, type, language, format, limit, offset)));
            }
            else if (ACTION_OPTIONS.equals(action))
            {
                handoff = () -> display.accept(() -> result.set(executeOptions(projectName,
                    address, type, language, limit, offset)));
            }
            else if (isMutation(action))
            {
                JsonObject parsedBody = ACTION_REMOVE.equals(action) ? null
                    : JsonParser.parseString(body).getAsJsonObject();
                WriteScope writeScope = new WriteScope();
                scope = writeScope;
                handoff = () -> display.accept(() -> WriteScope.runWithScope(writeScope,
                    () -> result.set(executeWrite(projectName, new DcsWriteServices.Mutation(address, action,
                        type, parsedBody, expectedHash, language, validation)))));
            }
            else
            {
                // Unreachable: ACTION_SET is validated above, and every member of it is dispatched
                // by one of the branches. Kept so a future action added to ACTIONS without a branch
                // fails loudly instead of silently returning nothing.
                return ToolResult.error("Action '" + action //$NON-NLS-1$
                    + "' has no handler. Use one of: " + String.join(", ", ACTION_SET) //$NON-NLS-1$ //$NON-NLS-2$
                    + "; no model changes were made.").toJson(); //$NON-NLS-1$
            }
            String dispatched = dispatchResult(action, address, scope, result, handoff, startedAtMs);
            // After the export barrier, on the calling thread: outside SWT and every BM transaction.
            return appendValidation(dispatched, validation.get(), WrittenObjectMarkers.PLATFORM,
                validationBudgetMs(startedAtMs, monotonicMs()));
        }

        private static boolean isMutation(String action)
        {
            return ACTION_UPSERT.equals(action) || ACTION_UPDATE.equals(action)
                || ACTION_REPLACE.equals(action) || ACTION_REMOVE.equals(action);
        }
    }
}
