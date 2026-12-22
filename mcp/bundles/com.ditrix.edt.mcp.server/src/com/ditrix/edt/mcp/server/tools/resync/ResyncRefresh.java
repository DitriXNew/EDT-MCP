/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.resync;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import com.ditrix.edt.mcp.server.utils.ProjectContext;

/** Rechecks file evidence after the export barrier, preserving earlier warnings. */
public final class ResyncRefresh
{
    private ResyncRefresh()
    {
    }

    public static String refresh(Map<String, String> params, String revalidated, boolean drainEstablished,
        java.util.function.Function<JsonObject, String> message)
    {

        // This tool REPORTS on disk, and it sampled disk inside executeOnUiThread - before the
        // export queue had drained. Anything it found "still missing" there may exist by the time
        // the caller reads the answer, so the sample is retaken now that the wait has finished.
        // Reporting the earlier moment would describe a state that no longer exists.
        String projectName = params.get(McpKeys.PROJECT_NAME);
        if (projectName == null || projectName.isEmpty())
        {
            return revalidated;
        }
        try
        {
            JsonObject json = JsonParser.parseString(revalidated).getAsJsonObject();
            JsonElement resaved = json.get(ResyncFields.KEY_RESAVED);
            if (resaved != null && resaved.isJsonArray())
            {
                ProjectContext context =
                    ProjectContext.of(projectName);
                File root = context.exists() ? ResyncDisk.projectRootOf(context.project()) : null;
                json.addProperty(McpKeys.MESSAGE, ResaveEvidence.settleResaved(resaved.getAsJsonArray(), root, drainEstablished));
                return GsonProvider.get().toJson(json);
            }
            return refreshMissing(json, projectName, revalidated, message);
        }
        catch (RuntimeException e)
        {
            // A result we cannot restate is still a valid result; never fail the call over the
            // freshness of a report field.
            Log.error("Could not refresh the resync disk report after the export wait", e); //$NON-NLS-1$
            return revalidated;
        }
    }

    private static String refreshMissing(JsonObject json, String projectName, String revalidated,
        java.util.function.Function<JsonObject, String> message)
    {
        JsonElement before = json.get("missingBefore"); //$NON-NLS-1$
        if (before == null || !before.isJsonArray() || before.getAsJsonArray().isEmpty())
        {
            return revalidated;
        }
        List<String> candidates = new ArrayList<>();
        before.getAsJsonArray().forEach(e -> candidates.add(e.getAsString()));
        // The listed set is CAPPED at ResyncFields.MAX_LISTED_FQNS, so on a large desync it is a subset,
        // and a subset cannot support a verdict about the WHOLE. Such a report is therefore
        // LABELLED rather than recomputed: silently returning the pre-barrier numbers was a
        // defect of its own (the caller was told files were absent that the barrier had in
        // fact waited out), but recomputing from the subset and publishing its count as the
        // project's would be worse - a response contradicting itself.
        JsonElement beforeCount = json.get("missingBeforeCount"); //$NON-NLS-1$
        boolean truncated = beforeCount != null && beforeCount.getAsInt() != candidates.size();

        // A TRUNCATED list cannot support a verdict about the whole project, and the structured
        // fields are documented as whole-project figures - so they are NOT overwritten from a
        // subset. Writing the subset's count into stillMissingCount would produce a response
        // that contradicts itself: missingBeforeCount 600 next to stillMissingCount 0 while
        // 100 unlisted files are still absent. The caveat is added FIRST, before any early
        // return, so it cannot be skipped by the "nothing changed" path below. It needs no
        // project either, so it is settled before the workspace is touched.
        if (truncated)
        {
            // Worded to SUPERSEDE, not merely to add: the summary above says "still missing
            // after export", and leaving that to stand next to a staleness note would make the
            // message argue with itself.
            json.addProperty(McpKeys.MESSAGE, message.apply(json)
                + " Correction to the figures above: missingBefore/stillMissing list at most " //$NON-NLS-1$
                + ResyncFields.MAX_LISTED_FQNS + " entries while " + beforeCount.getAsInt() //$NON-NLS-1$
                + " object(s) were missing, so stillMissing/stillMissingCount are the values " //$NON-NLS-1$
                + "sampled at the earlier check and were NOT re-read afterwards. They may or " //$NON-NLS-1$
                + "may not still hold; re-run resync_to_disk to get a current figure."); //$NON-NLS-1$
            return GsonProvider.get().toJson(json);
        }
        return compareMissing(json, projectName, revalidated, candidates);
    }

    private static String compareMissing(JsonObject json, String projectName, String revalidated,
        List<String> candidates)
    {
        ProjectContext context = ProjectContext.of(projectName);
        if (!context.exists())
        {
            // `revalidated`, not `result`: the revalidation may already have attached a warning,
            // and every other exit from here preserves it. Returning the pre-revalidation
            // payload would drop exactly the news the caller needs.
            return revalidated;
        }
        List<String> stillMissing = ResyncDisk.findMissingMdoFiles(context.project(), candidates);
        // Compared as a SET, not by size: one file arriving while another disappears leaves the
        // count equal and the named entries wrong, which is the failure this refresh exists to
        // prevent rather than one it may reproduce.
        JsonElement previous = json.get("stillMissing"); //$NON-NLS-1$
        List<String> previousMissing = new ArrayList<>();
        if (previous != null && previous.isJsonArray())
        {
            previous.getAsJsonArray().forEach(e -> previousMissing.add(e.getAsString()));
        }
        if (new LinkedHashSet<>(previousMissing).equals(new LinkedHashSet<>(stillMissing)))
        {
            return revalidated;
        }
        json.add("stillMissing", GsonProvider.get().toJsonTree(stillMissing)); //$NON-NLS-1$
        json.addProperty("stillMissingCount", stillMissing.size()); //$NON-NLS-1$
        json.addProperty(McpKeys.MESSAGE,
            ResyncReport.buildMessage(true, json.get("objectsExported").getAsInt(), //$NON-NLS-1$
                json.get(ResyncFields.KEY_FULL_EXPORT).getAsBoolean(), candidates.size(), stillMissing.size(),
                new ResyncReport.DanglingOutcome(json.get("danglingFound").getAsInt(), //$NON-NLS-1$
                    json.get("danglingRemovedCount").getAsInt() > 0, //$NON-NLS-1$
                    json.get(ResyncFields.KEY_CLEAN_DANGLING_REFERENCES).getAsBoolean()))
                + ResyncReport.orphanSummaryFrom(json));
        return GsonProvider.get().toJson(json);
    }
}
