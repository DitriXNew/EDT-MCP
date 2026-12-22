/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.MetadataPathResolver;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceService;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.SkippedChecks;

/**
 * Incoming BSL references to a node removed by EDT's delete refactoring. EDT neither rewrites nor reports
 * them, so the scan reuses find_references' collector and keeps only its BSL rows.
 */
public final class BslDeleteReferences
{
    private static final String REFERENCE = "reference"; //$NON-NLS-1$

    /** Result-size hint for the shared collector, matching find_references' default limit. */
    static final int SCAN_LIMIT = 100;

    /** The answer for a target the scan does not apply to. */
    public static final Scan NOT_SCANNED = new Scan(Collections.emptyList(), true);

    private BslDeleteReferences()
    {
    }

    /** The scan, injectable for tests. Runs inside the caller's read of {@code model}. */
    @FunctionalInterface
    public interface Scanner
    {
        Scan scan(IProject project, IBmModel model, MdObject object, String fqn);
    }

    /** Production scan; never throws, and a failure is reported as an incomplete scan. */
    public static Scan scan(IProject project, IBmModel model, MdObject object, String fqn)
    {
        if (!(object instanceof IBmObject target) || model == null)
        {
            return NOT_SCANNED;
        }
        try
        {
            MetadataReferenceService.ReferenceScanResult result = new MetadataReferenceService()
                .collectReferencesForObjectStrict(project, model, target, SCAN_LIMIT);
            return new Scan(keepIncomingBsl(result.refs, result.complete, fqn).rows, result.complete,
                result.skippedChecks);
        }
        catch (RuntimeException e)
        {
            Log.error("Could not scan BSL references to " + fqn + " before deleting it", e); //$NON-NLS-1$ //$NON-NLS-2$
            return new Scan(Collections.emptyList(), false);
        }
    }

    /**
     * The BSL rows of {@code result}, without the deleted object's own modules, which go with it.
     * Package-visible for tests.
     */
    static Scan keepIncomingBsl(List<MetadataReferenceService.ReferenceInfo> refs, boolean complete,
        String fqn)
    {
        String folder = ownedFolder(fqn);
        String ownPrefix = folder == null ? null : (folder + '/').toLowerCase(Locale.ROOT);
        String target = MetadataTypeUtils.toCanonicalEnglishFqn(fqn);
        List<Map<String, Object>> rows = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (MetadataReferenceService.ReferenceInfo info : refs)
        {
            if (isIncomingBsl(info, ownPrefix) && seen.add(info.identityPath + ':' + info.line))
            {
                rows.add(describe(target, info));
            }
        }
        return new Scan(rows, complete);
    }

    /** Whether {@code info} is a BSL row outside the deleted object's own folder {@code ownPrefix}. */
    private static boolean isIncomingBsl(MetadataReferenceService.ReferenceInfo info, String ownPrefix)
    {
        if (!info.isBslReference || info.sourcePath == null)
        {
            return false;
        }
        // A row of another project carries its project prefix, so it never matches the own folder.
        return ownPrefix == null || !info.sourcePath.toLowerCase(Locale.ROOT).startsWith(ownPrefix);
    }

    /**
     * The src/-relative folder holding every module the deleted node owns: {@code Type/Name}, then a
     * {@code Kinds/Name} pair per nested segment ({@code ExternalDataSources/E/Tables/T},
     * {@code CalculationRegisters/R/Recalculations/Rc}, {@code Catalogs/C/Commands/Cm}). A node without modules
     * (an attribute) gets a folder no module lives in; an address it cannot read gets {@code null}, which
     * excludes nothing. Package-visible for tests.
     */
    static String ownedFolder(String fqn)
    {
        if (fqn == null || fqn.isBlank())
        {
            return null;
        }
        String canonical = MetadataTypeUtils.toCanonicalEnglishFqn(MetadataTypeUtils.normalizeFqn(fqn.trim()));
        List<String> parts = canonical == null ? List.of() : Arrays.asList(canonical.split("\\.", -1)); //$NON-NLS-1$
        return parts.contains("") ? null : MetadataPathResolver.objectFolder(parts); //$NON-NLS-1$
    }

    /**
     * One reference as a delete-report row: the shape of EDT's own blocking-reference rows, plus the line
     * of a BSL reference.
     */
    public static Map<String, Object> describe(String targetObject,
        MetadataReferenceService.ReferenceInfo info)
    {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("problemType", info.category != null ? info.category : "Reference"); //$NON-NLS-1$ //$NON-NLS-2$
        if (info.sourcePath != null && !info.sourcePath.isEmpty())
        {
            map.put("referencingObject", info.sourcePath); //$NON-NLS-1$
        }
        if (info.isBslReference)
        {
            map.put(REFERENCE, "BSL code"); //$NON-NLS-1$
            map.put("line", info.line); //$NON-NLS-1$
        }
        else if (info.feature != null && !info.feature.isEmpty())
        {
            map.put(REFERENCE, info.feature);
        }
        map.put("targetObject", targetObject); //$NON-NLS-1$
        return map;
    }

    /** The incoming BSL rows, and whether the code scan ran to completion. */
    public static final class Scan
    {
        public final List<Map<String, Object>> rows;
        public final boolean complete;
        /** Where EDT skips the checks that index BSL references. */
        public final SkippedChecks skippedChecks;

        public Scan(List<Map<String, Object>> rows, boolean complete)
        {
            this(rows, complete, SkippedChecks.NONE);
        }

        public Scan(List<Map<String, Object>> rows, boolean complete, SkippedChecks skippedChecks)
        {
            this.rows = rows;
            this.complete = complete;
            this.skippedChecks = skippedChecks;
        }

        /** Adds the rows to the references EDT reported; a scan that may lack callers is flagged on them. */
        void addTo(DeleteProblems.RefactoringProblems problems)
        {
            problems.references.addAll(rows);
            problems.bslScanIncomplete = !complete;
            problems.skippedChecks = skippedChecks;
        }
    }
}
