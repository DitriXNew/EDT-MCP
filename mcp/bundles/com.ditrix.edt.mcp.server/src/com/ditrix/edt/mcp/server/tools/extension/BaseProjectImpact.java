// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.extension;

import static com.ditrix.edt.mcp.server.tools.impl.SetExtensionBaseProjectTool.NAME;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.extension.BaseProjectChange.Request;
import com.ditrix.edt.mcp.server.utils.AdoptedBasePairs;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;

final class BaseProjectImpact
{
    private BaseProjectImpact() { }

    /** The adopted-object report, or why it is not available; a failed report never fails the call. */
    record AdoptedView(AdoptedBasePairs.Report report, String unavailable)
    {
    }

    static AdoptedView readAdopted(Request request, Platform platform)
    {
        try
        {
            return new AdoptedView(platform.dependencies().adoptedReport(request.projectName(), request.baseProjectName()), null);
        }
        catch (Exception e) // NOSONAR the report is best effort
        {
            Log.warning(NAME + ": could not read the adopted objects of '" + request.projectName() //$NON-NLS-1$
                + "': " + e); //$NON-NLS-1$
            String reason = PlatformFailures.describe(e);
            return new AdoptedView(null, reason == null || reason.isBlank() ? e.getClass().getSimpleName() : reason);
        }
    }

    static void putAdopted(ToolResult result, AdoptedView adopted)
    {
        Map<String, Object> json = new LinkedHashMap<>();
        if (adopted.report() == null)
        {
            json.put("unavailable", adopted.unavailable()); //$NON-NLS-1$
        }
        else
        {
            AdoptedBasePairs.Report report = adopted.report();
            json.put("total", report.total()); //$NON-NLS-1$
            json.put("linked", report.linked()); //$NON-NLS-1$
            json.put("matchedByName", report.matchedByName()); //$NON-NLS-1$
            json.put("uuidDiffers", report.uuidDiffers()); //$NON-NLS-1$
            json.put("missing", report.missing()); //$NON-NLS-1$
            List<Map<String, Object>> rows = new ArrayList<>();
            for (AdoptedBasePairs.Row row : report.rows())
            {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("fqn", row.fqn()); //$NON-NLS-1$
                item.put("pair", row.pair().label()); //$NON-NLS-1$
                rows.add(item);
            }
            json.put("rows", rows); //$NON-NLS-1$
            json.put("truncated", report.truncated()); //$NON-NLS-1$
            result.put("keepMappingByIds", report.keepMappingByIds()); //$NON-NLS-1$
        }
        result.put("adopted", json); //$NON-NLS-1$
    }

    static Map<String, Object> appsJson(AppsView apps)
    {
        Map<String, Object> json = new LinkedHashMap<>();
        if (apps.unavailable() != null)
        {
            json.put("unavailable", apps.unavailable()); //$NON-NLS-1$
        }
        else
        {
            json.put("owner", apps.owner()); //$NON-NLS-1$
            json.put("ids", apps.ids()); //$NON-NLS-1$
        }
        return json;
    }

    /** A forecast: the extension's own applications when it has any, else those of the new base. */
    static AppsView forecastApplications(String extension, AppsView before, Platform platform, String base)
    {
        if (before.unavailable() != null)
        {
            return before;
        }
        if (extension.equals(before.owner()) && !before.ids().isEmpty())
        {
            return before;
        }
        AppsView ofBase = platform.dependencies().applications(base, false);
        if (ofBase.unavailable() != null)
        {
            return ofBase;
        }
        return ofBase.ids().isEmpty() ? new AppsView(extension, List.of(), null) : ofBase;
    }

    static List<String> adoptedWarnings(AdoptedView adopted, Request request, boolean unchanged)
    {
        List<String> warnings = new ArrayList<>();
        if (adopted.report() == null)
        {
            return warnings;
        }
        AdoptedBasePairs.Report report = adopted.report();
        String base = request.baseProjectName();
        String extension = request.projectName();
        if (report.missing() > 0)
        {
            warnings.add(report.missing() + " adopted object(s) have no same-named object in '" + base //$NON-NLS-1$
                + "'. EDT keeps them as they are and reports md-ext-legacy-* errors for them (get_project_errors on '" //$NON-NLS-1$
                + extension + "'); delete them with delete_metadata, or add the counterpart to the base."); //$NON-NLS-1$
        }
        if (report.uuidDiffers() > 0)
        {
            String tail = report.keepMappingByIds()
                ? " The extension keeps the mapping by IDs, so the platform refuses to apply it while they differ: " //$NON-NLS-1$
                    + "modify_metadata {name:\"extendedConfigurationObject\", state:\"Checked\"} re-links an object " //$NON-NLS-1$
                    + "to the base object, state:\"None\" turns the link off, or set " //$NON-NLS-1$
                    + "keepMappingToExtendedConfigurationObjectsByIDs=false on the root." //$NON-NLS-1$
                : " Their link points at another UUID; modify_metadata {name:\"extendedConfigurationObject\", " //$NON-NLS-1$
                    + "state:\"Checked\"} re-links an object to the base object."; //$NON-NLS-1$
            warnings.add(report.uuidDiffers() + " adopted object(s) are linked to a UUID that differs from the " //$NON-NLS-1$
                + "same-named object of '" + base + "' (get_project_errors on '" + extension + "' shows " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "md-ext-legacy-check-extended-configuration-object)." + tail); //$NON-NLS-1$
        }
        return warnings;
    }

    static List<String> applicationWarnings(String extension, AppsView before, AppsView after,
        boolean applied)
    {
        List<String> warnings = new ArrayList<>();
        if (before.unavailable() != null || after.unavailable() != null)
        {
            String reason = before.unavailable() != null ? before.unavailable() : after.unavailable();
            warnings.add("The applications could not be read (" + reason + "); call get_applications for '" //$NON-NLS-1$ //$NON-NLS-2$
                + extension + "' before update_database."); //$NON-NLS-1$
            return warnings;
        }
        String verb = applied ? "now targets" : "would target"; //$NON-NLS-1$ //$NON-NLS-2$
        if (!Objects.equals(before.owner(), after.owner()))
        {
            warnings.add("update_database for '" + extension + "' " + verb + " the applications of '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + after.owner() + "' " + after.ids() + " (was '" + before.owner() + "': " + before.ids() //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "). Check get_applications before updating a database."); //$NON-NLS-1$
        }
        else if (extension.equals(after.owner()) && !after.ids().isEmpty())
        {
            warnings.add("'" + extension + "' keeps its own applications " + after.ids() //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "; this tool does not change them. Check which infobase they are bound to before " //$NON-NLS-1$
                + "update_database."); //$NON-NLS-1$
        }
        return warnings;
    }

    static List<String> nextSteps(Request request, AdoptedView adopted)
    {
        List<String> next = new ArrayList<>();
        next.add("get_project_errors with projectName='" + request.projectName() //$NON-NLS-1$
            + "' to see how EDT validates the extension against the new base."); //$NON-NLS-1$
        AdoptedBasePairs.Report report = adopted.report();
        if (report != null && report.linked() + report.matchedByName() > 0)
        {
            next.add("get_metadata_details with controlledMismatches=true for the paired objects (linked or " //$NON-NLS-1$
                + "matched by name) to compare their properties with the new base."); //$NON-NLS-1$
        }
        return next;
    }
}
