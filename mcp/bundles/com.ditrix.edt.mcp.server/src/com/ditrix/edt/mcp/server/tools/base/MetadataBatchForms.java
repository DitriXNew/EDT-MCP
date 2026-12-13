// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import java.util.ArrayList;
import java.util.List;

import com.ditrix.edt.mcp.server.utils.MetadataBatchVirtualState;
import com.ditrix.edt.mcp.server.utils.MetadataDeleteBatch;

/** Checks form scope overlap before reusing a token from a delete preview. */
final class MetadataBatchForms
{
    private MetadataBatchForms()
    {
    }

    /**
     * Whether an earlier step of the batch targets the form this step reaches into: that step changes the form, so
     * its scope token from before the batch no longer describes it and is not passed to this step.
     */
    static boolean formTouchedEarlier(MetadataChangeBatch batch, MetadataChangeBatch.Step step)
    {
        for (String target : canonicalTargets(step))
        {
            String form = formPathOf(target);
            if (form == null)
            {
                continue;
            }
            String key = MetadataBatchVirtualState.key(form, true);
            if (overlapsEarlier(batch, step, key))
            {
                return true;
            }
        }
        return false;
    }

    private static boolean overlapsEarlier(MetadataChangeBatch batch, MetadataChangeBatch.Step step, String key)
    {
        for (MetadataChangeBatch.Step earlier : batch.steps())
        {
            if (earlier.index() >= step.index())
            {
                break;
            }
            for (String other : canonicalTargets(earlier))
            {
                String otherKey = MetadataBatchVirtualState.key(other, true);
                if (otherKey.equals(key) || otherKey.startsWith(key + '.') || key.startsWith(otherKey + '.'))
                {
                    return true;
                }
            }
        }
        return false;
    }

    static List<String> canonicalTargets(MetadataChangeBatch.Step step)
    {
        List<String> targets = new ArrayList<>();
        step.targets().forEach(target -> targets.add(MetadataDeleteBatch.canonicalFqn(target)));
        return targets;
    }

    /** Whether a delete step of the batch reaches into a form (its preview then carries a scope token). */
    static boolean hasScopedDelete(MetadataChangeBatch batch)
    {
        for (MetadataChangeBatch.Step step : batch.steps())
        {
            if (MetadataChangeBatch.ACTION_DELETE.equals(step.action())
                && canonicalTargets(step).stream().anyMatch(fqn -> formPathOf(fqn) != null))
            {
                return true;
            }
        }
        return false;
    }

    /** The form an address reaches INTO ({@code CommonForm.F} or {@code Type.Owner.Form.F}), or {@code null}. */
    static String formPathOf(String canonicalFqn)
    {
        String[] parts = canonicalFqn.split("\\.", -1); //$NON-NLS-1$
        if ("CommonForm".equalsIgnoreCase(parts[0])) //$NON-NLS-1$
        {
            return parts.length > 2 ? parts[0] + '.' + parts[1] : null;
        }
        for (int i = 2; i + 2 < parts.length; i += 2)
        {
            if ("Form".equalsIgnoreCase(parts[i])) //$NON-NLS-1$
            {
                return String.join(".", java.util.Arrays.copyOfRange(parts, 0, i + 2)); //$NON-NLS-1$
            }
        }
        return null;
    }
}
