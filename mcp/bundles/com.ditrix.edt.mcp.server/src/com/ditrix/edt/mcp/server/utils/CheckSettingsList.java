/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.core.resources.IProject;

import com.e1c.g5.v8.dt.check.settings.CheckUid;
import com.e1c.g5.v8.dt.check.settings.ICheckDescription;
import com.e1c.g5.v8.dt.check.settings.ICheckParameterSettings;
import com.e1c.g5.v8.dt.check.settings.ICheckRepository;
import com.e1c.g5.v8.dt.check.settings.ICheckSettings;
import com.e1c.g5.v8.dt.check.settings.INamedElement;

/** Build filtered and paginated rows for the project checks tool. */
public final class CheckSettingsList
{
    private CheckSettingsList() { }

    public static Map<String, Object> list(ICheckRepository repo, IProject project, String profile,
        List<String> checkIds, boolean onlyCustomized, int limit, int offset)
    {
        Set<CheckUid> selected = null;
        if (checkIds != null)
        {
            selected = checkIds.stream().map(id -> CheckIdentifiers.resolveUid(repo, project, id)).collect(Collectors.toSet());
        }
        Set<CheckUid> customized = onlyCustomized
            ? repo.getCustomizedSettingsFromProfile(profile, project).keySet() : null;
        List<ICheckDescription> descriptions = new ArrayList<>();
        collect(repo, project, repo.getRootElements(project), repo.getChecksWithDescriptions(),
            descriptions, new HashSet<>());
        List<Map<String, Object>> rows = new ArrayList<>();
        for (ICheckDescription description : descriptions)
        {
            CheckUid uid = description.getId();
            if (!includes(selected, uid) || !includes(customized, uid))
            {
                continue;
            }
            ICheckSettings settings = repo.getSettings(uid, project);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("checkId", uid.getCheckId());
            row.put("contributorId", uid.getContributorId());
            row.put("uid", CheckIdentifiers.key(uid));
            row.put("shortUid", repo.getShortUid(uid, project));
            row.put("title", description.getTitle());
            // EDT returns ancestors nearest-first and excludes the check itself.
            List<INamedElement> path = new ArrayList<>(repo.getPath(description));
            Collections.reverse(path);
            row.put("category", path.stream()
                .map(INamedElement::getTitle).collect(Collectors.joining(" / ")));
            row.put("type", description.getType().name());
            row.put("enabled", settings.isEnabled());
            row.put("severity", settings.getSeverity().name());
            row.put("defaultEnabled", description.isEnabled());
            row.put("defaultSeverity", description.getSeverity().name());
            row.put("customized", !settings.isDefault());
            row.put("criticalDataIntegrity", description.isCriticalDataIntegrityCheck());
            row.put("hasDocumentation", CheckDescriptionLoader.has(uid.getCheckId()));
            if (checkIds != null)
            {
                List<Map<String, Object>> parameters = new ArrayList<>();
                settings.getParameters().entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
                    ICheckParameterSettings parameter = entry.getValue();
                    Map<String, Object> value = new LinkedHashMap<>();
                    value.put("name", parameter.getName());
                    value.put("value", parameter.getValue());
                    value.put("isDefault", parameter.isDefault());
                    value.put("type", parameter.getType().getName());
                    parameters.add(value);
                });
                row.put("parameters", parameters);
            }
            rows.add(row);
        }
        rows.sort(Comparator.comparing((Map<String, Object> row) -> (String)row.get("category"))
            .thenComparing(row -> (String)row.get("checkId")).thenComparing(row -> (String)row.get("uid")));
        int start = Math.min(Math.max(0, offset), rows.size());
        int count = Math.min(Pagination.clampLimit(limit, ProjectCheckSettingsSupport.MAX_LIST_LIMIT), rows.size() - start);
        return Map.of("project", project.getName(), "activeProfile", profile, "total", rows.size(),
            "returned", count, "offset", Math.max(0, offset), "checks", rows.subList(start, start + count));
    }

    private static boolean includes(Set<CheckUid> selection, CheckUid uid)
    {
        return selection == null || selection.contains(uid);
    }

    private static void collect(ICheckRepository repo, IProject project, Collection<INamedElement> elements,
        Map<CheckUid, ICheckDescription> registered, List<ICheckDescription> descriptions, Set<CheckUid> visited)
    {
        for (INamedElement element : elements)
        {
            if (!visited.add(element.getId()))
            {
                continue;
            }
            // CheckRepository.loadIfCheckDescription substitutes ICheckSettings in the tree.
            // Resolve by id so both the public description form and EDT's effective form work.
            ICheckDescription description = registered.get(element.getId());
            if (description != null)
            {
                descriptions.add(description);
            }
            collect(repo, project, repo.getChildren(element, project), registered, descriptions, visited);
        }
    }
}
