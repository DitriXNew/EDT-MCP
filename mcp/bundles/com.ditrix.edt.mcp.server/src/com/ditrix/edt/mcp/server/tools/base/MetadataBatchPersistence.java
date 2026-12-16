// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.ditrix.edt.mcp.server.tools.base.MetadataBatchResult.BatchStop;
import com.ditrix.edt.mcp.server.utils.WriteOutcome;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Aggregates persistence status and written projects from the individual step results. */
final class MetadataBatchPersistence
{
    private static final String PERSISTED = "persisted"; //$NON-NLS-1$
    private static final String WRITTEN_PROJECTS = "writtenProjects"; //$NON-NLS-1$

    private MetadataBatchPersistence()
    {
    }

    static String persistence(List<Map<String, Object>> entries, BatchStop failure)
    {
        int worst = -1;
        for (Map<String, Object> entry : entries)
        {
            worst = Math.max(worst, persistenceRank(entry));
        }
        if (failure != null && failure.kind() == WriteOutcome.Kind.OUTCOME_UNKNOWN)
        {
            worst = Math.max(worst, 2);
        }
        return worst < 0 ? "unchanged" : worst == 0 ? PERSISTED : worst == 1 ? "exportPending" : "unknown"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private static int persistenceRank(Map<String, Object> entry)
    {
        Object status = entry.get(MetadataBatchRunner.KEY_STATUS);
        if (!"applied".equals(status) && !"appliedNotPersisted".equals(status)) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return -1;
        }
        String state = "applied".equals(status) ? PERSISTED : "exportPending"; //$NON-NLS-1$ //$NON-NLS-2$
        if (entry.get(MetadataBatchRunner.KEY_RESULT) instanceof JsonObject result && result.has(MetadataBatchRunner.KEY_PERSISTENCE)
            && result.get(MetadataBatchRunner.KEY_PERSISTENCE).isJsonPrimitive())
        {
            state = result.get(MetadataBatchRunner.KEY_PERSISTENCE).getAsString();
        }
        return rank(state);
    }

    private static int rank(String state)
    {
        return PERSISTED.equals(state) ? 0 : "unknown".equals(state) ? 2 : 1; //$NON-NLS-1$
    }

    static List<String> written(List<Map<String, Object>> entries)
    {
        Set<String> projects = new LinkedHashSet<>();
        for (Map<String, Object> entry : entries)
        {
            if (entry.get(MetadataBatchRunner.KEY_RESULT) instanceof JsonObject result && result.has(WRITTEN_PROJECTS)
                && result.get(WRITTEN_PROJECTS).isJsonArray())
            {
                for (JsonElement project : result.getAsJsonArray(WRITTEN_PROJECTS))
                {
                    projects.add(project.getAsString());
                }
            }
        }
        return new ArrayList<>(projects);
    }
}
