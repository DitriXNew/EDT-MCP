/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.SortedSet;
import java.util.TreeSet;

import com._1c.g5.v8.dt.refactoring.core.IRefactoring;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.ChangePoint;
import com.ditrix.edt.mcp.server.utils.ContentHash;

/** Verifies requested indices against the canonical signature of a freshly rebuilt plan. */
final class RenameSignature
{
    private final MetadataRenameService service;

    RenameSignature(MetadataRenameService service)
    {
        this.service = service;
    }

    /** Separates fields in the canonical change-point signature; not legal in the rendered values. */
    private static final char HASH_FIELD_SEPARATOR = '\u001f';

    /** Separates points in the canonical change-point signature; not legal in the rendered values. */
    private static final char HASH_POINT_SEPARATOR = '\u001e';

    /**
     * Computes the optimistic-lock token over the FULL canonical change-point list. Both preview and
     * confirm call this method, so the second refactoring tree is compared through the same
     * {@link RenameChanges#collectChangesAndProblems} / {@link RenameChanges#collectRefactoringItems} walk that assigned the
     * preview indices. Stable identities prove individual rows; an explicit no-identity marker keeps
     * an opaque row structurally distinct while that row remains unavailable to {@code disableIndices}.
     * <p>
     * The neutral inputs are deliberate. {@code exactMatches} is preview-only enrichment: it can fan
     * one leaf out into several context rows, suppress a fallback row, and replace project/FQN/line/
     * column. The supplemental EDT BSL list can replace those locations afterwards too. Neither is
     * available identically on confirm. Hashing the neutral collection on both calls locks the ordered tree
     * and every stable row without making metadata previews disagree with form previews or their own
     * confirm call.
     *
     * @param refactorings the freshly built refactoring tree
     * @return the opaque {@link ContentHash} token
     */
    String changePointContentHash(Collection<IRefactoring> refactorings)
    {
        return ContentHash.of(changePointSignatureFor(refactorings));
    }

    /**
     * Serializes every field that can change what an index means, plus the signature-only leaf
     * identity evidence. Optionality controls whether confirm may disable the current leaf. For a
     * native point, enabled is the leaf's default apply state and nativeItemChecked is the owning
     * item's independent execution gate; for a plain point, enabled remains the item's checked state
     * and nativeItemChecked is absent. The explicit native/plain state kind keeps those two meanings
     * from collapsing into one ambiguous boolean. An explicit id/noid kind likewise keeps an absent
     * stable identity from sharing a field layout with a present one. A stable identity distinguishes
     * leaves whose rendered fields happen to be equal; a point without one remains signed but cannot
     * itself be named in {@code disableIndices}.
     */
    private String changePointSignature(List<ChangePoint> changePoints)
    {
        // Lock the per-call policy even when no text leaf exists or EDT already disabled it.
        StringBuilder signature = new StringBuilder("textOccurrences=") //$NON-NLS-1$
            .append(service.excludeTextOccurrences ? "exclude" : "include").append(HASH_POINT_SEPARATOR); //$NON-NLS-1$ //$NON-NLS-2$
        boolean first = true;
        for (ChangePoint changePoint : changePoints)
        {
            if (!first)
            {
                signature.append(HASH_POINT_SEPARATOR);
            }
            String stableIdentity = hasStableIdentity(changePoint)
                ? changePoint.signatureIdentity.stableValue : null;
            signature.append(changePoint.index).append(HASH_FIELD_SEPARATOR)
                .append(hashValue(changePoint.type)).append(HASH_FIELD_SEPARATOR)
                .append(hashValue(changePoint.kind)).append(HASH_FIELD_SEPARATOR)
                .append(hashValue(changePoint.description)).append(HASH_FIELD_SEPARATOR)
                .append(hashValue(changePoint.project)).append(HASH_FIELD_SEPARATOR)
                .append(hashValue(changePoint.fqn)).append(HASH_FIELD_SEPARATOR)
                .append(changePoint.lineNumber).append(HASH_FIELD_SEPARATOR)
                .append(changePoint.columnNumber).append(HASH_FIELD_SEPARATOR)
                .append(changePoint.optional).append(HASH_FIELD_SEPARATOR)
                .append(changePoint.nativeItemChecked == null ? "plain" : "native") //$NON-NLS-1$ //$NON-NLS-2$
                .append(HASH_FIELD_SEPARATOR)
                .append(changePoint.enabled).append(HASH_FIELD_SEPARATOR)
                .append(changePoint.nativeItemChecked == null ? "" : changePoint.nativeItemChecked) //$NON-NLS-1$
                .append(HASH_FIELD_SEPARATOR)
                .append(stableIdentity == null ? "noid" : "id") //$NON-NLS-1$ //$NON-NLS-2$
                .append(HASH_FIELD_SEPARATOR)
                .append(stableIdentity == null ? "" : stableIdentity); //$NON-NLS-1$
            first = false;
        }
        return signature.toString();
    }

    /** Whether a change point carries stable identity evidence that confirm can prove again. */
    static boolean hasStableIdentity(ChangePoint changePoint)
    {
        return changePoint.signatureIdentity != null
            && changePoint.signatureIdentity.stableValue != null;
    }

    /** Canonical representation for an absent string field in the change-point signature. */
    private static String hashValue(String value)
    {
        return value == null ? "" : value; //$NON-NLS-1$
    }

    /**
     * Validates the preview token before consent or any mutation. A call without indices has no index
     * handle in play, so its token is deliberately optional and is not evaluated.
     *
     * @return an actionable refusal, or {@code null} when confirm may continue
     */
    String expectedHashError(Collection<IRefactoring> refactorings, DisableRequest disableRequest,
        String expectedHash)
    {
        if (disableRequest.isEmpty())
        {
            return null;
        }
        if (expectedHash == null || expectedHash.isBlank())
        {
            return MetadataRenameService.missingExpectedHashError();
        }
        List<ChangePoint> changePoints = changePointsForSignature(refactorings);
        String currentSignature = changePointSignature(changePoints);
        if (!ContentHash.matches(currentSignature, expectedHash))
        {
            return "expectedHash does not match the current ordered change-point list, so the " //$NON-NLS-1$
                + "preview is stale. Nothing was renamed. Re-read the rename_metadata_object " //$NON-NLS-1$
                + "preview and pass its new contentHash as expectedHash, because the same indices " //$NON-NLS-1$
                + "may now mean different change points."; //$NON-NLS-1$
        }
        SortedSet<Integer> unverifiableIndices = new TreeSet<>();
        for (ChangePoint changePoint : changePoints)
        {
            if (disableRequest.indices().contains(changePoint.index)
                && !hasStableIdentity(changePoint))
            {
                unverifiableIndices.add(changePoint.index);
            }
        }
        if (!unverifiableIndices.isEmpty())
        {
            String indices = RenameReport.formatIndexList(unverifiableIndices);
            return "disableIndices names change point indices " + indices //$NON-NLS-1$
                + ", but the preview marked them `Skippable: no` because those change points " //$NON-NLS-1$
                + "cannot be proven to be the same ones at confirm time. Nothing was renamed. " //$NON-NLS-1$
                + "Retry without indices " + indices + "; the rest of disableIndices will be " //$NON-NLS-1$ //$NON-NLS-2$
                + "skipped as asked."; //$NON-NLS-1$
        }
        return null;
    }

    /** Collects and signs the current canonical list for preview-side token creation. */
    private String changePointSignatureFor(Collection<IRefactoring> refactorings)
    {
        return changePointSignature(changePointsForSignature(refactorings));
    }

    /** Collects the neutral canonical list once for confirm-side hashing and index verification. */
    private List<ChangePoint> changePointsForSignature(Collection<IRefactoring> refactorings)
    {
        List<ChangePoint> changePoints = new ArrayList<>();
        service.changes.collectChangesAndProblems(refactorings, Collections.emptyMap(), changePoints,
            new ArrayList<>());
        return changePoints;
    }
}
