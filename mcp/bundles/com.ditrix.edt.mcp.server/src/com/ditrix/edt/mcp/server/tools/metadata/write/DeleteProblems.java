/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.refactoring.core.IRefactoringProblem;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BmObjectAddress;
import com.ditrix.edt.mcp.server.utils.SkippedChecks;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;

/** Classifies deletion blockers and reports references separately from platform prohibitions. */
public final class DeleteProblems
{
    private DeleteProblems()
    {
    }

    /**
     * Puts the blocking-reference list and count onto {@code result} — the SINGLE place every response
     * branch (preview / blocked / forced execute / form previews) emits them, so the legacy aliases
     * below can never drift from the canonical keys. Package-visible for tests.
     */
    public static ToolResult putBlockingReferences(ToolResult result, List<Map<String, Object>> blocking)
    {
        return result
            .put("blockingReferences", blocking) //$NON-NLS-1$
            .put("blockingReferencesCount", blocking.size()) //$NON-NLS-1$
            // legacy aliases of blockingReferences*, kept for one release for wire compatibility (upstream review)
            .put("affectedReferences", blocking) //$NON-NLS-1$
            .put("affectedReferencesCount", blocking.size()); //$NON-NLS-1$
    }

    /** Emits the platform-prohibition side of the split. */
    private static ToolResult putPlatformProhibitions(ToolResult result,
        List<Map<String, Object>> prohibitions)
    {
        return result
            .put(DeleteMetadataService.KEY_PLATFORM_PROHIBITIONS, prohibitions)
            .put(DeleteMetadataService.KEY_PLATFORM_PROHIBITIONS_COUNT, prohibitions.size());
    }

    /** Emits both problem categories without changing the legacy reference aliases. */
    static ToolResult putRefactoringProblems(ToolResult result, RefactoringProblems problems)
    {
        putPlatformProhibitions(putBlockingReferences(result, problems.references), problems.prohibitions);
        return putBslScanState(result, problems);
    }

    /** Emits {@link #KEY_BSL_SCAN_COMPLETE} when a caller in BSL code may be missing. */
    static ToolResult putBslScanState(ToolResult result, RefactoringProblems problems)
    {
        return problems.bslScanIncomplete || problems.skippedChecks.any() ? result.put(KEY_BSL_SCAN_COMPLETE, false)
            : result;
    }

    /** Set to false when the incoming-BSL-reference scan did not complete or EDT skips the checks that feed it. */
    public static final String KEY_BSL_SCAN_COMPLETE = "bslReferenceScanComplete"; //$NON-NLS-1$

    /** The two semantically different categories returned by EDT's refactoring status. */
    public static final class RefactoringProblems
    {
        public final List<Map<String, Object>> references = new ArrayList<>();
        public final List<Map<String, Object>> prohibitions = new ArrayList<>();
        /** How many of {@link #prohibitions} are vendor-support locks, which force never overrides. */
        public int supportLocks;
        /** The incoming-BSL-reference scan did not complete: a caller in code may be missing. */
        public boolean bslScanIncomplete;
        /** Where EDT skips the checks that index BSL references. */
        public SkippedChecks skippedChecks = SkippedChecks.NONE;

        public boolean blocksDelete()
        {
            return !references.isEmpty() || !prohibitions.isEmpty();
        }
    }

    /** Prohibition key: set on an entry that is a vendor-support lock. */
    public static final String KEY_SUPPORT_LOCK = "supportLock"; //$NON-NLS-1$

    /**
     * Whether a refactoring problem is a vendor-support lock. EDT raises
     * {@link EditingForbiddenProblem} / {@link DeletionForbiddenProblem} from its editing-support
     * check, and once from a file-read failure; asking that check again about the problem's object
     * tells the two apart. Package-visible for tests.
     *
     * @param problem the refactoring problem
     * @return {@code true} for a support lock (including one the check cannot answer)
     */
    public static boolean isSupportLock(IRefactoringProblem problem)
    {
        return VendorSupportGuard.isSupportLockProblem(problem);
    }

    /**
     * Returns a human-readable FQN for a BM object. {@code bmGetFqn()} is only legal on top objects,
     * so for a nested object (e.g. a register dimension or a type item that holds the reference) we
     * climb to the owning top object and append the nested element's name when one is available.
     * Never throws.
     */
    static String bmFqnSafe(IBmObject obj)
    {
        return BmObjectAddress.labelOrNull(obj);
    }
}
