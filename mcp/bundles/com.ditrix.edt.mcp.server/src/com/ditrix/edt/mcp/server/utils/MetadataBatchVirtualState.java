// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * The model as an {@code apply_metadata_changes} batch will leave it after each step, checked before anything is
 * written (#582): which targets exist, which a step creates and which a step deletes. Pure: the real model is behind
 * one lookup, asked at most once per FQN.
 * <p>
 * It covers each step's target and its owner chain only. A reference inside a VALUE (a type, a content entry, a
 * right's object) is checked by the step's own pre-flight when it runs, never simulated here. The lookup may answer
 * "unknown" ({@code null}) for an address it cannot judge (a form member); the state then accepts it and leaves the
 * decision to the step.
 */
public final class MetadataBatchVirtualState
{
    /** Why a step cannot run as written. */
    public record Problem(String reason, String message)
    {
    }

    /** The step cannot work now, whatever the earlier steps do. */
    public static final String INVALID_NOW = "invalidNow"; //$NON-NLS-1$

    /** The step fails because an earlier step of the batch deleted what it needs. */
    public static final String DEPENDS_ON_PRIOR = "dependsOnPriorOperation"; //$NON-NLS-1$

    private final Function<String, Boolean> modelHas;
    private final Map<String, Boolean> overlay = new HashMap<>();
    private final Map<String, Integer> deletedBy = new HashMap<>();
    private final Map<String, Boolean> modelCache = new HashMap<>();
    private final Map<String, Integer> createdBy = new HashMap<>();

    /**
     * @param modelHas whether the real model holds an FQN (canonical English): {@code TRUE}, {@code FALSE}, or
     *            {@code null} when it cannot tell
     */
    public MetadataBatchVirtualState(Function<String, Boolean> modelHas)
    {
        this.modelHas = modelHas;
    }

    /**
     * The comparison key of an FQN: lower-case, and the letter yo folded to ye when the step normalises it.
     *
     * @param canonicalFqn the canonical English FQN
     * @param normalizeYo whether the step's tool folds yo
     * @return the key
     */
    public static String key(String canonicalFqn, boolean normalizeYo)
    {
        String folded = normalizeYo ? canonicalFqn.replace('ё', 'е').replace('Ё', 'Е') : canonicalFqn;
        return folded.toLowerCase(Locale.ROOT);
    }

    /** The step creates {@code fqn}. */
    public Problem create(int step, String fqn, boolean normalizeYo)
    {
        String owner = ownerOf(fqn);
        if (owner != null)
        {
            Boolean ownerThere = present(owner, normalizeYo);
            if (Boolean.FALSE.equals(ownerThere))
            {
                return absent(step, "create", fqn, "its owner " + owner, owner, normalizeYo);
            }
        }
        if (Boolean.TRUE.equals(present(fqn, normalizeYo)))
        {
            return new Problem(INVALID_NOW, "step " + step + " (create): " + fqn + " already exists. If an earlier "
                + "run of this batch created it, check that job with get_job_status before sending the batch again.");
        }
        overlay.put(key(fqn, normalizeYo), Boolean.TRUE);
        createdBy.put(key(fqn, normalizeYo), step);
        return null;
    }

    /** The step modifies {@code fqn}. */
    public Problem modify(int step, String fqn, boolean normalizeYo)
    {
        if (Boolean.FALSE.equals(present(fqn, normalizeYo)))
        {
            return absent(step, "modify", fqn, fqn, fqn, normalizeYo);
        }
        return null;
    }

    /** The step deletes {@code fqn} and everything under it. */
    public Problem delete(int step, String fqn)
    {
        if (Boolean.FALSE.equals(present(fqn, false)))
        {
            return absent(step, "delete", fqn, fqn, fqn, false);
        }
        String key = key(fqn, false);
        overlay.put(key, Boolean.FALSE);
        deletedBy.put(key, step);
        return null;
    }

    /**
     * The step that created {@code fqn} in this batch, if it still exists because of that step.
     *
     * @param fqn the canonical English FQN
     * @return the step index, or {@code null}
     */
    public Integer createdByStep(String fqn)
    {
        String key = key(fqn, true);
        return Boolean.TRUE.equals(overlay.get(key)) ? createdBy.get(key) : null;
    }

    private Problem absent(int step, String action, String fqn, String what, String missing, boolean normalizeYo)
    {
        Integer by = deletedByStep(missing, normalizeYo);
        if (by != null)
        {
            return new Problem(DEPENDS_ON_PRIOR, "step " + step + " (" + action + " " + fqn + "): " + what
                + " is deleted by step " + by + " of this batch.");
        }
        return new Problem(INVALID_NOW, "step " + step + " (" + action + " " + fqn + "): " + what
            + " does not exist, and no earlier step of this batch creates it.");
    }

    /** The step that deleted {@code fqn} or one of its owners, or {@code null}. */
    private Integer deletedByStep(String fqn, boolean normalizeYo)
    {
        for (String candidate = fqn; candidate != null; candidate = ownerOf(candidate))
        {
            Integer by = deletedBy.get(key(candidate, normalizeYo));
            if (by != null && !Boolean.TRUE.equals(overlay.get(key(candidate, normalizeYo))))
            {
                return by;
            }
        }
        return null;
    }

    /** Whether {@code fqn} exists after the steps so far; {@code null} when it cannot be told. */
    private Boolean present(String fqn, boolean normalizeYo)
    {
        String key = key(fqn, normalizeYo);
        Boolean own = overlay.get(key);
        if (own != null)
        {
            return own;
        }
        // Whatever sits under a deleted owner is gone with it; a re-created owner is a new, empty one.
        for (String owner = ownerOf(fqn); owner != null; owner = ownerOf(owner))
        {
            if (deletedBy.containsKey(key(owner, normalizeYo)))
            {
                return Boolean.FALSE;
            }
        }
        return modelCache.computeIfAbsent(key, k -> modelHas.apply(fqn));
    }

    /** The owner of an address: the address without its last two segments, or {@code null} for a top object. */
    static String ownerOf(String fqn)
    {
        int last = fqn.lastIndexOf('.');
        if (last <= 0)
        {
            return null;
        }
        int previous = fqn.lastIndexOf('.', last - 1);
        return previous <= 0 ? null : fqn.substring(0, previous);
    }
}
