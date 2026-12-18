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
    private static final String STEP = "step "; //$NON-NLS-1$

    /** Why a step cannot run as written. */
    public record Problem(String reason, String message)
    {
    }

    /** The step cannot work now, whatever the earlier steps do. */
    public static final String INVALID_NOW = "invalidNow"; //$NON-NLS-1$

    /** The step fails because an earlier step of the batch deleted what it needs. */
    public static final String DEPENDS_ON_PRIOR = "dependsOnPriorOperation"; //$NON-NLS-1$

    /** The real model behind the state. */
    @FunctionalInterface
    public interface ModelLookup
    {
        /**
         * Whether the model holds {@code fqn}.
         *
         * @param fqn the canonical English FQN
         * @param normalizeYo whether the step reads yo as ye (its tool's yo fallback)
         * @return {@code TRUE}, {@code FALSE}, or {@code null} when the lookup cannot tell
         */
        Boolean has(String fqn, boolean normalizeYo);
    }

    private final ModelLookup modelHas;
    private final Map<String, Boolean> overlay = new HashMap<>();
    private final Map<String, Integer> deletedBy = new HashMap<>();
    private final Map<String, Boolean> modelCache = new HashMap<>();
    private final Map<String, Integer> createdBy = new HashMap<>();

    /**
     * @param modelHas whether the real model holds an FQN (canonical English): {@code TRUE}, {@code FALSE}, or
     *            {@code null} when it cannot tell
     */
    public MetadataBatchVirtualState(Function<String, Boolean> modelHas) // NOSONAR tri-state: null when the model cannot tell
    {
        this((fqn, yo) -> modelHas.apply(fqn));
    }

    /**
     * @param modelHas the real model, asked with the step's yo reading
     */
    public MetadataBatchVirtualState(ModelLookup modelHas)
    {
        this.modelHas = modelHas;
    }

    /**
     * The comparison key of an FQN: lower-case, and the letter yo folded to ye when asked. A created target is
     * recorded under the name its tool stores (folded when that step normalises yo, exact otherwise); a later step
     * finds it the way its own tool would: by the exact spelling, then - when that step reads yo as ye - by the
     * folded one. Every record (created, deleted, the delete's look-back) goes through that one rule.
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
        // The direct tool checks the address with its new leaf normalized (CreateMetadataTool#normalizeLeafName).
        if (Boolean.TRUE.equals(present(normalizedLeaf(fqn, normalizeYo), false)))
        {
            return new Problem(INVALID_NOW, STEP + step + " (create): " + fqn + " already exists. If an earlier "
                + "run of this batch created it, check that job with get_job_status before sending the batch again.");
        }
        String stored = storedKey(fqn, owner, normalizeYo);
        overlay.put(stored, Boolean.TRUE);
        createdBy.put(stored, step);
        return null;
    }

    private static String normalizedLeaf(String fqn, boolean normalizeYo)
    {
        if (!normalizeYo)
        {
            return fqn;
        }
        int dot = fqn.lastIndexOf('.');
        return fqn.substring(0, dot + 1) + fqn.substring(dot + 1).replace('ё', 'е').replace('Ё', 'Е');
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

    /** The step deletes {@code fqn} and everything under it (the delete tool reads yo as ye when exact misses). */
    public Problem delete(int step, String fqn)
    {
        return delete(step, fqn, true);
    }

    /** The step deletes {@code fqn} and everything under it, with the step's yo reading. */
    public Problem delete(int step, String fqn, boolean normalizeYo)
    {
        if (Boolean.FALSE.equals(present(fqn, normalizeYo)))
        {
            return absent(step, "delete", fqn, fqn, fqn, normalizeYo);
        }
        String key = resolvedKey(fqn, normalizeYo);
        // Everything created or deleted under the owner goes with it: a later create establishes a fresh entry.
        forgetDescendants(key(fqn, false) + '.');
        forgetDescendants(key(fqn, true) + '.');
        forgetDescendants(key + '.');
        overlay.put(key, Boolean.FALSE);
        deletedBy.put(key, step);
        return null;
    }

    private void forgetDescendants(String prefix)
    {
        overlay.keySet().removeIf(k -> k.startsWith(prefix));
        createdBy.keySet().removeIf(k -> k.startsWith(prefix));
    }

    /**
     * The key a create is recorded under: the resolved owner's own spelling, then the new leaf only, folded the way
     * the create tool names it ({@code CreateMetadataTool#normalizeLeafName}). A later step with the other yo
     * setting still finds the member under the owner's spelling.
     */
    private String storedKey(String fqn, String owner, boolean normalizeYo)
    {
        if (owner == null)
        {
            return key(fqn, normalizeYo);
        }
        String rest = fqn.substring(owner.length());
        int leafDot = rest.lastIndexOf('.');
        String leaf = rest.substring(leafDot + 1);
        return resolvedKey(owner, normalizeYo) + key(rest.substring(0, leafDot + 1), false)
            + key(leaf, normalizeYo);
    }

    /** The record key of an address a step finds: the existing record, else how the real model spells it. */
    private String resolvedKey(String fqn, boolean normalizeYo)
    {
        String key = recordKey(fqn, normalizeYo);
        if (!overlay.containsKey(key) && !deletedBy.containsKey(key) && normalizeYo
            && !Boolean.TRUE.equals(modelHas(fqn, false)))
        {
            key = key(fqn, true); // the model holds it under its yo-folded name
        }
        return key;
    }

    /**
     * The step that created {@code fqn} in this batch, if it still exists because of that step.
     *
     * @param fqn the canonical English FQN
     * @return the step index, or {@code null}
     */
    public Integer createdByStep(String fqn)
    {
        String key = recordKey(fqn, true);
        return Boolean.TRUE.equals(overlay.get(key)) ? createdBy.get(key) : null;
    }

    private Problem absent(int step, String action, String fqn, String what, String missing, boolean normalizeYo)
    {
        Integer by = deletedByStep(missing, normalizeYo);
        if (by != null)
        {
            return new Problem(DEPENDS_ON_PRIOR, STEP + step + " (" + action + " " + fqn + "): " + what
                + " is deleted by step " + by + " of this batch.");
        }
        return new Problem(INVALID_NOW, STEP + step + " (" + action + " " + fqn + "): " + what
            + " does not exist, and no earlier step of this batch creates it.");
    }

    /** The step that deleted {@code fqn} or one of its owners, or {@code null}. */
    private Integer deletedByStep(String fqn, boolean normalizeYo)
    {
        for (String candidate = fqn; candidate != null; candidate = ownerOf(candidate))
        {
            String key = recordKey(candidate, normalizeYo);
            Integer by = deletedBy.get(key);
            if (by != null && !Boolean.TRUE.equals(overlay.get(key)))
            {
                return by;
            }
        }
        return null;
    }

    /** Whether {@code fqn} exists after the steps so far; {@code null} when it cannot be told. */
    private Boolean present(String fqn, boolean normalizeYo)
    {
        Boolean own = overlay.get(recordKey(fqn, normalizeYo));
        if (own != null)
        {
            return own;
        }
        // Whatever sits under a deleted owner is gone with it; a re-created owner is a new, empty one.
        for (String owner = ownerOf(fqn); owner != null; owner = ownerOf(owner))
        {
            if (deletedBy.containsKey(recordKey(owner, normalizeYo)))
            {
                return Boolean.FALSE;
            }
        }
        // Whatever sits beneath an owner this batch created is not modelled here (a form's generated content adds
        // members the batch never names): the step's own tool decides.
        for (String owner = ownerOf(fqn); owner != null; owner = ownerOf(owner))
        {
            if (Boolean.TRUE.equals(overlay.get(recordKey(owner, normalizeYo))))
            {
                return null; // NOSONAR tri-state: null = cannot be told, the step decides
            }
        }
        return modelHas(fqn, normalizeYo);
    }

    private Boolean modelHas(String fqn, boolean normalizeYo)
    {
        return modelCache.computeIfAbsent(key(fqn, false) + (normalizeYo ? "|yo" : "|exact"), //$NON-NLS-1$ //$NON-NLS-2$
            k -> modelHas.has(fqn, normalizeYo));
    }

    /** The record key a step finds {@code fqn} under: the exact spelling, else the folded one when it reads yo. */
    private String recordKey(String fqn, boolean normalizeYo)
    {
        String exact = key(fqn, false);
        if (!normalizeYo || overlay.containsKey(exact) || deletedBy.containsKey(exact))
        {
            return exact;
        }
        String folded = key(fqn, true);
        return overlay.containsKey(folded) || deletedBy.containsKey(folded) ? folded : exact;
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
