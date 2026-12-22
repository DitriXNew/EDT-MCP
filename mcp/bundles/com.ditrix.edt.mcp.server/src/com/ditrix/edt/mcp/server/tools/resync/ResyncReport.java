/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.resync;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.RoleRightsOrphans;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Formats resync results, including role-rights and missing-file summaries. */
public final class ResyncReport
{
    private ResyncReport()
    {
    }

    static ToolResult envelope(boolean exported)
    {
        // The force-export swallows failures and returns false (unresolved
        // services/project, or the export threw). `exported` is true when the export
        // list was empty (a genuine in-sync no-op), so false here always means an
        // export was expected but did not run/succeed - report success:false so the
        // caller is not misled by a success envelope.
        return !exported
            ? ToolResult.error("Force-export to disk did not run or failed (services/project/FQN " //$NON-NLS-1$
                + "unresolved or export threw); see message/objectsExported") //$NON-NLS-1$
            : ToolResult.success();
    }

    /** Caps a list to {@link ResyncFields#MAX_LISTED_FQNS} entries for a bounded JSON response. */
    static List<String> limit(List<String> values)
    {
        if (values.size() <= ResyncFields.MAX_LISTED_FQNS)
        {
            return values;
        }
        return new ArrayList<>(values.subList(0, ResyncFields.MAX_LISTED_FQNS));
    }

    /** Caps a list of detail maps to {@link ResyncFields#MAX_LISTED_FQNS} entries. */
    static List<Map<String, Object>> limitObjects(List<Map<String, Object>> values)
    {
        if (values.size() <= ResyncFields.MAX_LISTED_FQNS)
        {
            return values;
        }
        return new ArrayList<>(values.subList(0, ResyncFields.MAX_LISTED_FQNS));
    }

    /**
     * The dangling-reference outcome a summary reports: how many were found, whether they were removed from the
     * model, and whether their removal was requested.
     */
    record DanglingOutcome(int found, boolean removedFromModel, boolean cleanRequested)
    {
    }

    /** Builds a concise human-readable summary of the outcome. */
    static String buildMessage(boolean exported, int objectsExported, boolean fullExport,
        int missingBefore, int stillMissing, DanglingOutcome dangling)
    {
        StringBuilder sb = new StringBuilder();
        if (!exported)
        {
            sb.append("Export to disk did not run (services/project unavailable). ").append(missingBefore) //$NON-NLS-1$
                .append(" object(s) were missing on disk before the attempt."); //$NON-NLS-1$
        }
        else if (fullExport)
        {
            sb.append("Re-exported all ").append(objectsExported).append(" top object(s) to src/. "); //$NON-NLS-1$ //$NON-NLS-2$
            if (missingBefore == 0)
            {
                sb.append("Already in sync: no .mdo files were missing."); //$NON-NLS-1$
            }
            else
            {
                appendMissingOutcome(sb, missingBefore, stillMissing);
            }
        }
        else if (missingBefore == 0)
        {
            sb.append("Already in sync: no .mdo files were missing, nothing to export."); //$NON-NLS-1$
        }
        else
        {
            appendMissingOutcome(sb, missingBefore, stillMissing);
        }
        // Dangling-reference summary.
        sb.append(' ');
        if (dangling.found() == 0)
        {
            sb.append("No dangling references in Configuration.mdo."); //$NON-NLS-1$
        }
        else if (dangling.removedFromModel())
        {
            sb.append("Removed ").append(dangling.found()) //$NON-NLS-1$
                .append(" dangling reference(s) from Configuration.mdo."); //$NON-NLS-1$
        }
        else
        {
            sb.append("Found ").append(dangling.found()) //$NON-NLS-1$
                .append(" dangling reference(s) in Configuration.mdo"); //$NON-NLS-1$
            sb.append(dangling.cleanRequested()
                ? " (not removed - see danglingWarning)." //$NON-NLS-1$
                : " (report-only; pass cleanDanglingReferences=true to remove them)."); //$NON-NLS-1$
        }
        return sb.toString();
    }

    /** Adds the orphaned role-rights report (and removal outcome) to the result. */
    static void putOrphanRoleRights(ToolResult result, RoleRightsOrphans.Sweep orphans, boolean clean)
    {
        List<Map<String, Object>> entries = new ArrayList<>();
        for (RoleRightsOrphans.Entry entry : orphans.scan.entries)
        {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("role", entry.role); //$NON-NLS-1$
            row.put("target", entry.target); //$NON-NLS-1$
            row.put("verdict", entry.verdict.label()); //$NON-NLS-1$
            row.put("rights", entry.rights); //$NON-NLS-1$
            row.put("hasRls", Boolean.valueOf(entry.hasRls)); //$NON-NLS-1$
            if (entry.reason != null)
            {
                row.put("reason", entry.reason); //$NON-NLS-1$
            }
            entries.add(row);
        }
        List<Map<String, Object>> fields = new ArrayList<>();
        for (RoleRightsOrphans.RlsField field : orphans.scan.rlsFields)
        {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("role", field.role); //$NON-NLS-1$
            row.put("target", field.target); //$NON-NLS-1$
            row.put("right", field.right); //$NON-NLS-1$
            row.put("field", field.field); //$NON-NLS-1$
            fields.add(row);
        }
        result.put(ResyncFields.KEY_CLEAN_ORPHAN_ROLE_RIGHTS, clean)
            .put("orphanRoleRightsFound", orphans.scan.count(RoleRightsOrphans.Verdict.ABSENT)) //$NON-NLS-1$
            .put("orphanRoleRightsUndetermined", //$NON-NLS-1$
                orphans.scan.count(RoleRightsOrphans.Verdict.UNDETERMINED))
            .put("orphanRoleRightsRemovedCount", orphans.removed().size()) //$NON-NLS-1$
            .put("orphanRoleRights", limitObjects(entries)) //$NON-NLS-1$
            .put("orphanRlsFieldsFound", fields.size()) //$NON-NLS-1$
            .put("orphanRlsFields", limitObjects(fields)); //$NON-NLS-1$
        if (orphans.warning != null)
        {
            result.put("orphanRoleRightsWarning", orphans.warning); //$NON-NLS-1$
        }
    }

    /** The orphaned role-rights sentence restated from a result JSON; empty when its fields are absent. */
    public static String orphanSummaryFrom(JsonObject json)
    {
        JsonElement found = json.get("orphanRoleRightsFound"); //$NON-NLS-1$
        JsonElement undetermined = json.get("orphanRoleRightsUndetermined"); //$NON-NLS-1$
        JsonElement removed = json.get("orphanRoleRightsRemovedCount"); //$NON-NLS-1$
        JsonElement fields = json.get("orphanRlsFieldsFound"); //$NON-NLS-1$
        JsonElement clean = json.get(ResyncFields.KEY_CLEAN_ORPHAN_ROLE_RIGHTS);
        if (found == null || undetermined == null || removed == null || fields == null || clean == null)
        {
            return ""; //$NON-NLS-1$
        }
        return orphanSummary(found.getAsInt(), undetermined.getAsInt(), removed.getAsInt(),
            fields.getAsInt(), clean.getAsBoolean());
    }

    /**
     * The orphaned role-rights sentence appended to the summary. Pure.
     *
     * @param absent entries proven absent
     * @param undetermined unresolved entries whose absence is not proven
     * @param removed entries removed
     * @param rlsFields dangling RLS field references
     * @param clean whether removal was requested
     * @return the sentence, starting with a space; empty when there is nothing to say
     */
    public static String orphanSummary(int absent, int undetermined, int removed, int rlsFields, boolean clean)
    {
        if (absent == 0 && undetermined == 0 && rlsFields == 0)
        {
            return ""; //$NON-NLS-1$
        }
        StringBuilder sb = new StringBuilder(" Role rights: "); //$NON-NLS-1$
        if (removed > 0)
        {
            sb.append("removed ").append(removed).append(" entry(ies) on deleted objects"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        else
        {
            sb.append(absent).append(" entry(ies) on deleted objects"); //$NON-NLS-1$
            if (absent > 0)
            {
                sb.append(clean ? " (not removed - see orphanRoleRightsWarning)" //$NON-NLS-1$
                    : " (report-only; pass cleanOrphanRoleRights=true to remove them)"); //$NON-NLS-1$
            }
        }
        if (undetermined > 0)
        {
            sb.append("; ").append(undetermined) //$NON-NLS-1$
                .append(" unresolved entry(ies) kept - absence not proven, see each reason"); //$NON-NLS-1$
        }
        if (rlsFields > 0)
        {
            sb.append("; ").append(rlsFields) //$NON-NLS-1$
                .append(" RLS field reference(s) do not resolve (report-only)"); //$NON-NLS-1$
        }
        return sb.append('.').toString();
    }

    /** Appends the missing-before/still-missing outcome shared by both export modes. */
    private static void appendMissingOutcome(StringBuilder sb, int missingBefore, int stillMissing)
    {
        sb.append(missingBefore)
            .append(" object(s) had no .mdo on disk before and were written out"); //$NON-NLS-1$
        if (stillMissing == 0)
        {
            sb.append("; all are present now."); //$NON-NLS-1$
        }
        else
        {
            sb.append("; ").append(stillMissing).append(" still missing after export."); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }
}
