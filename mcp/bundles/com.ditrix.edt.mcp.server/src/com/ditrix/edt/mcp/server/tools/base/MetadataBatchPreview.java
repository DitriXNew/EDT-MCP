// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.base.MetadataBatchRunner.Env;
import com.ditrix.edt.mcp.server.utils.WriteOutcome;
import com.google.gson.JsonObject;

/** Obtains scoped delete previews and builds the preview-only response. */
final class MetadataBatchPreview
{
    private static final String CONTENT_HASH = "contentHash"; //$NON-NLS-1$

    private MetadataBatchPreview()
    {
    }

    static String previewAnswer(Env env, MetadataChangeBatch batch, Set<Integer> deleteOfCreated,
        Set<Integer> deferred, BooleanSupplier cancelled)
    {
        Map<Integer, String> previews = deletePreviews(env, batch, deleteOfCreated, cancelled);
        List<Map<String, Object>> entries = new ArrayList<>();
        for (MetadataChangeBatch.Step step : batch.steps())
        {
            if (!MetadataChangeBatch.ACTION_DELETE.equals(step.action()))
            {
                entries.add(MetadataBatchAnswers.entry(step, "checked", null)); //$NON-NLS-1$
            }
            else if (deleteOfCreated.contains(step.index()))
            {
                Map<String, Object> entry = MetadataBatchAnswers.entry(step, "previewUnavailable", null); //$NON-NLS-1$
                entry.put(McpKeys.MESSAGE, deferred.contains(step.index())
                    ? "the target lies beneath an object created by an earlier step of this batch: it is " //$NON-NLS-1$
                        + "previewed and asks its own confirmation when it runs" //$NON-NLS-1$
                    : "the target is created by an earlier step of this batch"); //$NON-NLS-1$
                entries.add(entry);
            }
            else
            {
                String answer = previews.get(step.index());
                entries.add(MetadataBatchAnswers.entry(step, ToolResult.isErrorPayload(answer) ? "previewFailed" : "previewed", answer)); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        Integer failed = failedPreview(previews);
        Map<String, Object> out = new LinkedHashMap<>();
        if (failed != null)
        {
            // A delete that cannot even be previewed must not be confirmable: no hash, nothing to confirm.
            out.put(MetadataBatchRunner.KEY_SUCCESS, false);
            out.put(McpKeys.ACTION, "preview"); //$NON-NLS-1$
            out.put(MetadataBatchRunner.KEY_REASON, "previewFailed"); //$NON-NLS-1$
            out.put(ToolResult.KEY_ERROR, "The preview of delete step " + failed + " failed: " //$NON-NLS-1$ //$NON-NLS-2$
                + MetadataChangeBatch.messageOf(previews.get(failed)) + " Nothing changed; correct that step and " //$NON-NLS-1$
                + "preview the batch again."); //$NON-NLS-1$
            out.put("stepCount", batch.steps().size()); //$NON-NLS-1$
            out.put("steps", entries); //$NON-NLS-1$
            out.put(MetadataBatchRunner.KEY_PERSISTENCE, "unchanged"); //$NON-NLS-1$
            return com.ditrix.edt.mcp.server.protocol.GsonProvider.toJson(out);
        }
        String hash = batch.contentHash(scopeHashes(previews));
        out.put(MetadataBatchRunner.KEY_SUCCESS, true);
        out.put(McpKeys.ACTION, "preview"); //$NON-NLS-1$
        out.put(CONTENT_HASH, hash);
        out.put("stepCount", batch.steps().size()); //$NON-NLS-1$
        out.put("steps", entries); //$NON-NLS-1$
        out.put("checks", "arguments and step targets only; each tool's own checks run at execution"); //$NON-NLS-1$ //$NON-NLS-2$
        out.put(McpKeys.MESSAGE, "Nothing changed. Call again with confirm=true" //$NON-NLS-1$
            + (batch.hasDelete() ? " and expectedHash=" + hash : "") + " to run it."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return com.ditrix.edt.mcp.server.protocol.GsonProvider.toJson(out);
    }

    /** The delegated delete preview of every delete step whose target exists before the batch, by step index. */
    static Map<Integer, String> deletePreviews(Env env, MetadataChangeBatch batch, Set<Integer> deleteOfCreated,
        BooleanSupplier cancelled)
    {
        Map<Integer, String> previews = new LinkedHashMap<>();
        for (MetadataChangeBatch.Step step : batch.steps())
        {
            if (MetadataChangeBatch.ACTION_DELETE.equals(step.action()) && !deleteOfCreated.contains(step.index()))
            {
                Map<String, String> params = MetadataBatchSteps.stepParams(batch, step, false);
                params.put(MetadataBatchRunner.KEY_CONFIRM, "false"); //$NON-NLS-1$
                AbstractMetadataWriteTool.WriteRun run = new AbstractMetadataWriteTool.WriteRun(0L, () -> true,
                    cancelled, () -> null);
                previews.put(step.index(), env.steps().execute(env.tools().apply(step.toolName()), params, run));
            }
        }
        return previews;
    }

    /** The first delete step whose preview is an error, or {@code null}. */
    static Integer failedPreview(Map<Integer, String> previews)
    {
        for (Map.Entry<Integer, String> preview : previews.entrySet())
        {
            if (ToolResult.isErrorPayload(preview.getValue()) || WriteOutcome.parse(preview.getValue()) == null)
            {
                return preview.getKey();
            }
        }
        return null;
    }

    /** The form-scope token ({@code contentHash}) of each delete preview that has one, by step index. */
    static Map<Integer, String> scopeHashes(Map<Integer, String> previews)
    {
        Map<Integer, String> hashes = new java.util.TreeMap<>();
        previews.forEach((index, answer) -> {
            JsonObject json = WriteOutcome.parse(answer);
            if (json != null && json.has(CONTENT_HASH) && json.get(CONTENT_HASH).isJsonPrimitive())
            {
                hashes.put(index, json.get(CONTENT_HASH).getAsString());
            }
        });
        return hashes;
    }
}
