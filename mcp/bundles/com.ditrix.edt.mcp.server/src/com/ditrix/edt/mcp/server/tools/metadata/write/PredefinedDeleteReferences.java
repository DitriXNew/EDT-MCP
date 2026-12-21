/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;


import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.metadata.mdclass.PredefinedItem;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceService;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.PredefinedLookup;
import com.ditrix.edt.mcp.server.utils.PredefinedTree;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter;
import com.ditrix.edt.mcp.server.utils.SkippedChecks;

/** Read-only incoming-reference scan for a predefined item and the descendants it would remove. */
public final class PredefinedDeleteReferences
{
    private static final String REFERENCE = "reference"; //$NON-NLS-1$


    private PredefinedDeleteReferences() {}

    /**
     * Result-size hint passed to {@link MetadataReferenceService#collectReferencesForObjectStrict} for a
     * predefined item's incoming-reference scan - generous enough that a real config never truncates it
     * (the collector's own internal cap is {@code limit * 10} per category), matching find_references'
     * own default ({@code FindReferencesTool}'s {@code limit} parameter default).
     */
    private static final int PREDEFINED_REF_SCAN_LIMIT = 100;

    /**
     * Collects incoming references to the predefined item {@code ref.itemName} on {@code owner} AND -
     * when it has children (a FOLDER, or a ChartOfAccounts parent account) - every descendant it would
     * cascade (issue #296 P1), REUSING the exact same
     * reference-collection engine {@code find_references} uses ({@link
     * MetadataReferenceService#collectReferencesForObjectStrict}, issue #293) rather than a hand-rolled
     * subset of it. This closes two gaps the former hand-rolled scan had: (1) it now ALSO covers BSL
     * code references - the SEPARATE Xtext-indexed mechanism the shared service wires in as its 5th
     * collection step ({@code collectBslReferences}), which a plain {@code IBmEngine.getBackReferences}
     * scan can never see; and (2) it no longer false-positives on the item's OWN owner showing up as a
     * "reference" through the derived predefined-data-source linkage (the EXACT {@code "source"}
     * feature, narrowed - a same-owner reference through any OTHER feature is a real dependency and
     * still blocks) - see {@link #isOwnerSelfReference}. Runs inside its own READ transaction,
     * re-fetching the owner by BM id (like every other transaction in this tool: an EMF object resolved
     * OUTSIDE a transaction is not valid to query INSIDE a different one). De-duplicated by
     * (referencingObject, reference, line).
     * <p>
     * FAILS CLOSED: returns {@link PredefinedRefScan#completed}=false (never throws) when the BM model
     * manager / model is unavailable, the owner/item cannot be re-fetched inside the transaction, a
     * per-item scan throws, the transaction itself throws, OR the BSL code-reference step of the scan
     * for the item OR any descendant did not itself complete ({@link
     * MetadataReferenceService.ReferenceScanResult#complete}={@code false} - an unavailable/throwing
     * Xtext reference index) - the caller must then treat the reference state as UNVERIFIED, not as
     * "zero references" (never silently treated as safe).
     * <p>
     * <b>BSL coverage (confirmed live):</b> a predefined item is exposed to BSL as a member of its
     * owner's manager (e.g. {@code Catalogs.Products.SomeItem}). The Xtext scope provider resolves that
     * usage to the {@code PredefinedItem}'s OWN EMF URI, so {@link
     * MetadataReferenceService#collectReferencesForObjectStrict}'s BSL step (which matches on {@code
     * EcoreUtil.getURI(target)}) DOES find it - verified end-to-end on the 2026.1 stand (a common
     * module reading a predefined item blocks the item's non-forced delete). The e2e suite fails hard
     * if this ever stops holding (a BSL URI-resolution / indexing regression), so this path can be
     * relied on to catch a BSL incoming reference to a predefined item.
     *
     * @param project the owning workspace project
     * @param owner the (already resolved) predefined-item owner
     * @param ref the parsed predefined-item FQN
     * @return the scan outcome (never {@code null}); {@code refs} is the de-duplicated blocking-reference
     *     rows, the same shape used for the generic-node delete path
     */
    static PredefinedRefScan scan(IProject project,
        long ownerBmId, PredefinedWriter.PredefinedRef ref)
    {
        try
        {
            BmModelResolver.Resolution modelResolution = BmModelResolver.resolve(project);
            if (!modelResolution.isAvailable())
            {
                return new PredefinedRefScan(Collections.emptyList(), false);
            }
            final IBmModel bmModel = modelResolution.getModel();
            return BmTransactions.<PredefinedRefScan>read(bmModel, "PredefinedItemBackReferences", //$NON-NLS-1$
                (tx, pm) ->
                {
                    EObject txOwner = (EObject)tx.getObjectById(ownerBmId);
                    if (txOwner == null)
                    {
                        return new PredefinedRefScan(Collections.emptyList(), false);
                    }
                    PredefinedItem item = PredefinedLookup.findByName(txOwner, ref.itemName);
                    if (item == null)
                    {
                        return new PredefinedRefScan(Collections.emptyList(), false);
                    }
                    MetadataReferenceService referenceService = new MetadataReferenceService();
                    List<Map<String, Object>> refs = new ArrayList<>();
                    java.util.Set<String> seen = new java.util.HashSet<>();
                    PredefinedRefScan scan = collectOnePredefinedItemReferences(referenceService, project,
                        bmModel, item, ownerBmId, seen, refs);
                    for (PredefinedItem descendant : PredefinedTree.descendants(item))
                    {
                        scan = scan.and(collectOnePredefinedItemReferences(referenceService, project, bmModel,
                            descendant, ownerBmId, seen, refs));
                    }
                    return scan;
                });
        }
        catch (Exception e)
        {
            Log.error("Error collecting predefined item back references; the reference check " //$NON-NLS-1$
                + "could not be completed", e); //$NON-NLS-1$
            return new PredefinedRefScan(Collections.emptyList(), false);
        }
    }

    /**
     * Collects (into {@code out}, de-duplicated via {@code seen}) the non-owner-self references to a
     * single predefined item - reusing the SAME metadata+BSL reference-collection engine
     * find_references uses ({@link MetadataReferenceService#collectReferencesForObjectStrict}), which
     * already applies find_references' OWN technical-noise filter (a transient feature; a {@code
     * dbview} / {@code cmi}+{@code deriveddata} package reference - mirrors {@code
     * MetadataReferenceService.ReferenceCollector#isInternalReference}/{@code #isInternalPath}), and ALSO
     * reports whether its BSL code-reference step completed. This method adds ONE further exclusion on
     * top, specific to THIS delete safety check and NOT applied by the shared service (which
     * intentionally shows self-references in its own diagnostic view): a reference whose source object's
     * own top container IS the item's owner AND whose feature is the structural predefined-data-source
     * linkage is dropped - see {@link #isOwnerSelfReference}.
     *
     * @return {@code out} with {@code completed=true} when the scan for THIS item completed without error AND its BSL
     *     code-reference step ({@link MetadataReferenceService.ReferenceScanResult#complete}) itself ran
     *     to completion (issue #293 P1 fix-round: an unavailable/throwing BSL index now fails the scan
     *     CLOSED instead of silently reading as "no BSL references"), {@code false} when either {@link
     *     MetadataReferenceService#collectReferencesForObjectStrict} threw or its BSL step did not
     *     complete (in which case {@code out} may still hold whatever rows a previous item in the
     *     caller's loop already gathered - the caller ANDs this flag across every item/descendant it
     *     scans, per {@link PredefinedRefScan#completed})
     */
    private static PredefinedRefScan collectOnePredefinedItemReferences(MetadataReferenceService referenceService,
        IProject project, IBmModel bmModel, PredefinedItem item, long ownerTopId, java.util.Set<String> seen,
        List<Map<String, Object>> out)
    {
        MetadataReferenceService.ReferenceScanResult scanResult;
        try
        {
            scanResult = referenceService.collectReferencesForObjectStrict(project, bmModel,
                (IBmObject)item, PREDEFINED_REF_SCAN_LIMIT);
        }
        catch (Exception e)
        {
            Log.error("Error collecting references for predefined item '" + item.getName() //$NON-NLS-1$
                + "'", e); //$NON-NLS-1$
            return new PredefinedRefScan(out, false);
        }
        for (MetadataReferenceService.ReferenceInfo info : scanResult.refs)
        {
            if (isOwnerSelfReference(info, ownerTopId))
            {
                continue;
            }
            Map<String, Object> row = describePredefinedReferenceInfo(item, info);
            String key = row.get("referencingObject") + ":" + row.get(REFERENCE) + ":" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + row.get("line"); //$NON-NLS-1$
            if (seen.add(key))
            {
                out.add(row);
            }
        }
        return new PredefinedRefScan(out, scanResult.complete, scanResult.skippedChecks);
    }

    /**
     * The structural feature name of the predefined-data-source linkage: a derived-model back-reference
     * to a pristine {@link PredefinedItem} through this EXACT feature always resolves to the item's own
     * owner Catalog/ChartOfCharacteristicTypes - {@link PredefinedItem} itself declares no such feature
     * in {@code MdClass.xcore} (only {@code id}/{@code name}/{@code description}/{@code extension}), so
     * this back-reference is produced by a derived model the platform maintains alongside the raw
     * containment, not by any real dependency. Confirmed live (issue #293 P1): a fresh predefined item
     * with zero real references still surfaces exactly one back-reference whose feature name is this
     * constant and whose resolved source renders as the owner itself.
     */
    private static final String PREDEFINED_DATA_SOURCE_FEATURE = "source"; //$NON-NLS-1$

    /**
     * Whether {@code info} is the STRUCTURAL predefined-data-source self-reference to exclude (issue
     * #293 P1, narrowed): {@code true} ONLY when BOTH (a) {@code info}'s SOURCE object (a metadata
     * reference only - a BSL reference never carries one, see {@link
     * MetadataReferenceService.ReferenceInfo#sourceObject}) belongs to the SAME owner top-object as the
     * predefined item being deleted (walks the source object's container chain up to its OWN top {@code
     * IBmObject} and compares {@code bmGetId()} against {@code ownerTopId}), AND (b) the reference's
     * structural feature is exactly {@link #PREDEFINED_DATA_SOURCE_FEATURE}.
     * <p>
     * The feature check matters: matching on same-owner ALONE was too broad and discarded a REAL
     * same-owner reference - e.g. a Catalog attribute's fill value / {@code ReferenceValue} pointing at
     * a predefined item of the SAME catalog (feature "value"), or a {@code
     * ChartOfCalculationTypesPredefinedItem}'s {@code base}/{@code displaced}/{@code leading} referring
     * to a SIBLING predefined item - both of which must still BLOCK a delete. Only a same-owner
     * reference through the derived predefined-data-source linkage is purely structural (it exists
     * merely because the item lives inside that owner) and never an external dependency.
     * <p>
     * Deliberately NOT applied inside {@code MetadataReferenceService} itself - find_references
     * intentionally shows self-references in its own diagnostic view; this exclusion is specific to the
     * delete safety check. Package-visible for tests.
     *
     * @param info the collected reference (its {@code sourceObject} may be {@code null})
     * @param ownerTopId the {@code bmGetId()} of the predefined item's owner (a top object)
     * @return {@code true} when this reference is the structural predefined-data-source self-reference
     */
    public static boolean isOwnerSelfReference(MetadataReferenceService.ReferenceInfo info, long ownerTopId)
    {
        IBmObject source = info.sourceObject;
        if (source == null)
        {
            // A BSL reference (no live source object) - never an owner-self reference: a BSL module is
            // always a DIFFERENT top object from the predefined item's owner.
            return false;
        }
        if (!PREDEFINED_DATA_SOURCE_FEATURE.equals(info.feature))
        {
            // A REAL reference (value / fillValue / type / base / displaced / leading /
            // characteristicType / ...) must never be excluded, even from the same owner top-object.
            return false;
        }
        IBmObject top = findTopContainer(source);
        return top != null && top.bmGetId() == ownerTopId;
    }

    /**
     * Converts one {@link MetadataReferenceService.ReferenceInfo} (from {@link
     * MetadataReferenceService#collectReferencesForObjectStrict}) into this tool's block-row map shape - the
     * SAME {@code problemType} / {@code referencingObject} / {@code reference} / {@code targetObject}
     * fields the generic refactoring report builds for the generic-node delete path - so the wire contract
     * ({@code blockingReferences}) is unchanged regardless of which collector produced the row.
     * {@code problemType} carries the reference's CATEGORY (e.g. "BSL modules", "Documents", "Common
     * modules") - more specific than the single "PredefinedItemReference" constant the former
     * hand-rolled collector used, since the shared service already classifies every reference it finds.
     * A BSL reference additionally carries its {@code line} number (a metadata reference has none - it
     * carries a {@code reference} feature name instead). Package-visible for tests.
     */
    public static Map<String, Object> describePredefinedReferenceInfo(PredefinedItem item,
        MetadataReferenceService.ReferenceInfo info)
    {
        return BslDeleteReferences.describe(item.getName(), info);
    }

    /**
     * Result of the predefined-item incoming-reference scan: the collected blocking-reference rows,
     * and whether the scan RAN TO COMPLETION. {@code completed=false} (a partial/failed scan) is NOT
     * the same as "genuinely zero references" - it means the reference state is UNVERIFIED, which
     * fail-closes a non-forced delete (see {@link #predefinedDeleteWouldBlock}). Package-visible so the
     * pure block-decision it feeds is unit-testable.
     */
    public static final class PredefinedRefScan
    {
        public final List<Map<String, Object>> refs;
        public final boolean completed;
        /** Where EDT skips the checks that index BSL references; disclosed, never a reason to block. */
        public final SkippedChecks skippedChecks;

        public PredefinedRefScan(List<Map<String, Object>> refs, boolean completed)
        {
            this(refs, completed, SkippedChecks.NONE);
        }

        public PredefinedRefScan(List<Map<String, Object>> refs, boolean completed, SkippedChecks skippedChecks)
        {
            this.refs = refs;
            this.completed = completed;
            this.skippedChecks = skippedChecks;
        }

        /** This scan together with the one of a nested item over the same rows and the same project. */
        private PredefinedRefScan and(PredefinedRefScan nested)
        {
            return new PredefinedRefScan(refs, completed && nested.completed,
                skippedChecks.any() ? skippedChecks : nested.skippedChecks);
        }
    }

    /**
     * The SINGLE fail-closed decision for a predefined-item delete: whether a {@code confirm=true}
     * delete would be BLOCKED for this reference scan. A non-forced delete blocks when the scan did NOT
     * complete (the reference state is UNVERIFIED - safer to refuse than to delete blind) OR when it
     * completed and found at least one blocking reference. {@code force=true} bypasses both. Both the
     * confirm path and the preview's {@code blocking} flag route through this ONE method, so the
     * behaviour cannot drift between them and a regression that inverts it fails the unit test.
     * Package-visible for testing.
     *
     * @param scan the reference scan result
     * @param force the caller's {@code force} flag
     * @return {@code true} when a non-forced delete must be blocked
     */
    public static boolean predefinedDeleteWouldBlock(PredefinedRefScan scan, boolean force)
    {
        if (force)
        {
            return false;
        }
        return !scan.completed || !scan.refs.isEmpty();
    }

    /**
     * Walks {@code object}'s container chain up to (and including) its own top {@link IBmObject} -
     * mirrors {@code MetadataReferenceService.ReferenceCollector#findTopContainer} (private to a
     * different package, so this is a small, deliberate duplicate: the owner-self exclusion belongs in
     * THIS delete path, not the shared find_references service - see {@link #isOwnerSelfReference}).
     * Guarded by an IDENTITY visited-set (not a depth cap): a genuine {@code eContainer()} CYCLE
     * terminates and returns {@code null}, while every finite chain reaches its real top. Returns
     * {@code null} on a top-less / cyclic chain - NOT the last reached non-top object:
     * {@link #isOwnerSelfReference} then treats it as "not owner-self" and KEEPS the reference (a
     * delete over-blocks rather than deleting a possibly referenced item - the fail-safe direction).
     * The ONLY non-null return is a real top object.
     */
    static IBmObject findTopContainer(IBmObject object)
    {
        if (object == null)
        {
            return null;
        }
        if (object.bmIsTop())
        {
            return object;
        }
        java.util.Set<EObject> visited =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        EObject current = (EObject)object;
        while (current != null && visited.add(current))
        {
            if (current instanceof IBmObject && ((IBmObject)current).bmIsTop())
            {
                return (IBmObject)current;
            }
            current = current.eContainer();
        }
        return null;
    }
}
