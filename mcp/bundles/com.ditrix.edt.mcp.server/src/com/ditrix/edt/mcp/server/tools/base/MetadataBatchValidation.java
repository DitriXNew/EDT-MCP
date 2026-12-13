// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.ditrix.edt.mcp.server.utils.MetadataBatchVirtualState;
import com.ditrix.edt.mcp.server.utils.MetadataDeleteBatch;

/** Simulates changes in order to detect conflicts and deletes that require a later preview. */
final class MetadataBatchValidation
{
    private MetadataBatchValidation()
    {
    }

    static List<Map<String, Object>> virtualProblems(MetadataChangeBatch batch,
        MetadataBatchVirtualState.ModelLookup lookup, Set<Integer> deleteOfCreated, Set<Integer> deferredDeletes)
    {
        MetadataBatchVirtualState state = new MetadataBatchVirtualState(lookup);
        List<Map<String, Object>> problems = new ArrayList<>();
        Set<String> createdKeys = new java.util.HashSet<>();
        for (MetadataChangeBatch.Step step : batch.steps())
        {
            boolean yo = com.ditrix.edt.mcp.server.protocol.JsonUtils.extractBooleanArgument(step.arguments(),
                "normalizeYo", true); //$NON-NLS-1$
            for (String target : step.targets())
            {
                String fqn = MetadataDeleteBatch.canonicalFqn(target);
                MetadataBatchVirtualState.Problem problem = apply(state, step, fqn, yo, createdKeys,
                    deleteOfCreated, deferredDeletes);
                if (problem != null)
                {
                    problems.add(MetadataChangeBatch.error(step.index(), problem.reason(), problem.message()));
                }
            }
        }
        return problems;
    }

    private static MetadataBatchVirtualState.Problem apply(MetadataBatchVirtualState state,
        MetadataChangeBatch.Step step, String fqn, boolean yo, Set<String> createdKeys,
        Set<Integer> deleteOfCreated, Set<Integer> deferredDeletes)
    {
        MetadataBatchVirtualState.Problem problem;
        switch (step.action())
        {
        case MetadataChangeBatch.ACTION_CREATE:
            problem = state.create(step.index(), fqn, yo);
            if (problem == null)
            {
                createdKeys.add(MetadataBatchVirtualState.key(fqn, true));
            }
            break;
        case MetadataChangeBatch.ACTION_MODIFY:
            problem = state.modify(step.index(), fqn, yo);
            break;
        default:
            if (state.createdByStep(fqn) != null)
            {
                deleteOfCreated.add(step.index());
            }
            else if (beneathCreated(createdKeys, fqn))
            {
                // Below an owner an earlier step creates (generated form content included): the original
                // model cannot show it, so it is previewed and consented when it runs, not in advance.
                deleteOfCreated.add(step.index());
                deferredDeletes.add(step.index());
            }
            problem = state.delete(step.index(), fqn, yo);
            break;
        }
        return problem;
    }

    private static boolean beneathCreated(Set<String> createdKeys, String fqn)
    {
        String key = MetadataBatchVirtualState.key(fqn, true);
        for (String created : createdKeys)
        {
            if (key.startsWith(created + '.'))
            {
                return true;
            }
        }
        return false;
    }
}
