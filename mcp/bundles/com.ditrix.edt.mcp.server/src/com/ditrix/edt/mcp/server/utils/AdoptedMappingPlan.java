// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;

/** Plain-data mapping plan. No model object or transaction escapes into this value. */
public record AdoptedMappingPlan(String operation, AdoptedMappingPlan.Context context,
    List<AdoptedMappingPlan.Row> rows, String contentHash)
{
    public static final int CHANGE_LIMIT = 5000;
    public static final int PAGE_LIMIT = 500;
    public static final String DISABLE = "disable"; //$NON-NLS-1$
    public static final String RELINK = "relink"; //$NON-NLS-1$
    public static final String NONE = "None"; //$NON-NLS-1$
    public static final String CHECKED = "Checked"; //$NON-NLS-1$

    /** Identities and settings that must still hold in the write transaction. */
    public record Context(String project, UUID rootUuid, String baseProject, String declaredBase,
        UUID baseUuid, boolean baseAvailable, boolean keepMappingByIds)
    {
    }

    /** The raw UUID is retained to detect concurrent edits, even when None hides it on disk. */
    public record Ref(String fqn, String owner, String state, UUID rawLink, boolean stateAvailable,
        boolean checkedOffered)
    {
    }

    /** The effective link ignores the stale in-memory UUID at None. */
    public record Row(Ref ref, UUID baseUuid, String link, String to, String result, String reason)
    {
        public boolean changes()
        {
            return "change".equals(result); //$NON-NLS-1$
        }
    }

    public AdoptedMappingPlan
    {
        rows = List.copyOf(rows);
    }

    /** Stable full-plan hash; page coordinates and input traversal order never enter it. */
    public static AdoptedMappingPlan build(String operation, Context context, List<Ref> refs,
        Map<String, UUID> baseIndex)
    {
        if (!DISABLE.equals(operation) && !RELINK.equals(operation))
        {
            throw new IllegalArgumentException("Unknown operation '" + operation //$NON-NLS-1$
                + "'; use disable or relink."); //$NON-NLS-1$
        }
        if (RELINK.equals(operation) && !context.baseAvailable())
        {
            throw new IllegalArgumentException("Base '" + context.baseProject() //$NON-NLS-1$
                + "' is unavailable; open it or use set_extension_base_project."); //$NON-NLS-1$
        }
        Comparator<Ref> order = Comparator.comparing((Ref ref) -> !"Configuration".equals(ref.fqn())); //$NON-NLS-1$
        List<Row> rows = refs.stream().sorted(order.thenComparing(Ref::fqn))
            .map(ref -> row(operation, context, ref, baseIndex)).toList();
        long changes = rows.stream().filter(Row::changes).count();
        if (changes > CHANGE_LIMIT)
        {
            throw new IllegalArgumentException("Plan changes " + changes //$NON-NLS-1$
                + " objects; the limit is " + CHANGE_LIMIT //$NON-NLS-1$
                + ". Narrow with objectFqns and preview again."); //$NON-NLS-1$
        }
        String hash = ContentHash.of(GsonProvider.toJson(List.of(operation, context, rows)));
        return new AdoptedMappingPlan(operation, context, rows, hash);
    }

    private static Row row(String operation, Context context, Ref ref, Map<String, UUID> baseIndex)
    {
        UUID base = baseIndex.get(ref.fqn());
        UUID effective = NONE.equals(ref.state()) ? null : ref.rawLink();
        String link;
        if (!context.baseAvailable())
        {
            link = "baseUnavailable"; //$NON-NLS-1$
        }
        else if (base == null)
        {
            link = "missing"; //$NON-NLS-1$
        }
        else if (effective == null)
        {
            link = "matchedByName"; //$NON-NLS-1$
        }
        else
        {
            link = effective.equals(base) ? "linked" : "uuidDiffers"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        String to = DISABLE.equals(operation) ? NONE : CHECKED;
        boolean offered = ref.stateAvailable() && (DISABLE.equals(operation) || ref.checkedOffered());
        return describeOffer(operation, ref, base, link, to, offered);
    }

    private static Row describeOffer(String operation, Ref ref, UUID base, String link, String to, boolean offered)
    {
        String reason;
        if (!offered)
        {
            reason = "stateNotOffered"; //$NON-NLS-1$
        }
        else
        {
            reason = RELINK.equals(operation) && base == null ? "missingInBase" : null; //$NON-NLS-1$
        }
        boolean changes = reason == null && (!to.equals(ref.state())
            || RELINK.equals(operation) && !Objects.equals(ref.rawLink(), base));
        String outcome;
        if (reason != null)
        {
            outcome = "skip"; //$NON-NLS-1$
        }
        else
        {
            outcome = changes ? "change" : "unchanged"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return new Row(ref, base, link, to, outcome, reason);
    }

    public int changedCount()
    {
        return (int)rows.stream().filter(Row::changes).count();
    }

    public Map<String, Long> skipped()
    {
        Map<String, Long> counts = new TreeMap<>();
        rows.stream().filter(row -> row.reason() != null)
            .forEach(row -> counts.merge(row.reason(), 1L, Long::sum));
        return counts;
    }

    public List<String> fileOwners()
    {
        return rows.stream().filter(Row::changes).map(row -> row.ref().owner()).distinct().sorted().toList();
    }

    public List<Row> page(int offset, int limit)
    {
        if (offset < 0 || limit < 1 || limit > PAGE_LIMIT)
        {
            throw new IllegalArgumentException("Use offset >= 0 and limit in 1..500; preview again."); //$NON-NLS-1$
        }
        int start = Math.min(offset, rows.size());
        return rows.subList(start, (int)Math.min((long)start + limit, rows.size()));
    }
}
