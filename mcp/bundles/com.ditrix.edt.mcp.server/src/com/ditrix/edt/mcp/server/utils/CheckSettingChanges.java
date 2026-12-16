/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.eclipse.core.resources.IProject;

import com.e1c.g5.v8.dt.check.settings.CheckUid;
import com.e1c.g5.v8.dt.check.settings.ICheckRepository;
import com.e1c.g5.v8.dt.check.settings.ICheckSettings;
import com.e1c.g5.v8.dt.check.settings.IssueSeverity;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ditrix.edt.mcp.server.utils.ProjectCheckSettingsSupport.Change;
import com.ditrix.edt.mcp.server.utils.ProjectCheckSettingsSupport.Plan;
import com.ditrix.edt.mcp.server.utils.ProjectCheckSettingsSupport.State;

/** Parse changes and prepare a reviewable snapshot of requested check settings. */
public final class CheckSettingChanges
{
    private static final String ENABLED = "enabled";
    private static final String SEVERITY = "severity";

    private CheckSettingChanges() { }

    /** Validate the whole batch before even obtaining settings copies. */
    public static List<Change> parseChanges(ICheckRepository repo, IProject project, String json)
    {
        JsonElement parsed;
        try
        {
            parsed = JsonParser.parseString(json == null ? "" : json);
        }
        catch (RuntimeException e)
        {
            throw new IllegalArgumentException("changes must be a non-empty JSON array of "
                + "{checkId, enabled?, severity?}; see get_tool_guide('project_checks').");
        }
        if (!parsed.isJsonArray() || parsed.getAsJsonArray().isEmpty())
        {
            throw new IllegalArgumentException("changes must be a non-empty JSON array of "
                + "{checkId, enabled?, severity?}; see get_tool_guide('project_checks').");
        }
        List<Change> changes = new ArrayList<>();
        Set<CheckUid> seen = new HashSet<>();
        for (JsonElement entry : parsed.getAsJsonArray())
        {
            changes.add(parseChange(repo, project, entry, seen));
        }
        return List.copyOf(changes);
    }

    private static Change parseChange(ICheckRepository repo, IProject project, JsonElement entry, Set<CheckUid> seen)
    {
        if (!entry.isJsonObject())
        {
            throw new IllegalArgumentException("Each changes entry must be an object with checkId and "
                + "at least one of enabled/severity; see get_tool_guide('project_checks').");
        }
        JsonObject object = entry.getAsJsonObject();
        String id = stringValue(object.get("checkId"), "checkId");
        if (!object.has(ENABLED) && !object.has(SEVERITY))
        {
            throw new IllegalArgumentException("Check '" + id + "' needs at least one of enabled/severity.");
        }
        Boolean enabled = enabledValue(object, id);
        IssueSeverity severity = severityValue(object);
        CheckUid uid = CheckIdentifiers.resolveUid(repo, project, id);
        if (!seen.add(uid))
        {
            throw new IllegalArgumentException("Duplicate check '" + CheckIdentifiers.key(uid)
                + "' in changes; combine its enabled/severity in one entry.");
        }
        return new Change(uid, enabled, severity);
    }

    private static Boolean enabledValue(JsonObject object, String id)
    {
        Boolean enabled = null;
        if (object.has(ENABLED))
        {
            JsonElement value = object.get(ENABLED);
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean())
            {
                throw new IllegalArgumentException("enabled for '" + id + "' must be a JSON boolean.");
            }
            enabled = value.getAsBoolean();
        }
        return enabled;
    }

    private static IssueSeverity severityValue(JsonObject object)
    {
        IssueSeverity severity = null;
        if (object.has(SEVERITY))
        {
            JsonElement raw = object.get(SEVERITY);
            String value = raw.isJsonPrimitive() && raw.getAsJsonPrimitive().isString()
                ? raw.getAsString() : raw.toString();
            try
            {
                severity = IssueSeverity.valueOf(value.toUpperCase(Locale.ROOT));
            }
            catch (IllegalArgumentException e)
            {
                throw new IllegalArgumentException("Unknown severity '" + value
                    + "'; use BLOCKER, CRITICAL, MAJOR, MINOR or TRIVIAL.");
            }
        }
        return severity;
    }

    private static String stringValue(JsonElement value, String name)
    {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
            || value.getAsString().isBlank())
        {
            throw new IllegalArgumentException(name + " must be a non-empty string; "
                + "see get_tool_guide('project_checks').");
        }
        return value.getAsString();
    }

    public static Plan prepare(ICheckRepository repo, IProject project, String profile, String json)
    {
        List<Change> changes = parseChanges(repo, project, json);
        List<State> before = new ArrayList<>();
        List<State> requested = new ArrayList<>();
        int changed = 0;
        int disabled = 0;
        int enabled = 0;
        int severities = 0;
        for (Change change : changes)
        {
            State old = snapshot(repo, project, change.uid());
            State next = requestedState(change, old);
            before.add(old);
            requested.add(next);
            if (!old.equals(next))
            {
                changed++;
            }
            if (old.enabled() != next.enabled())
            {
                if (next.enabled())
                {
                    enabled++;
                }
                else
                {
                    disabled++;
                }
            }
            if (old.severity() != next.severity())
            {
                severities++;
            }
        }
        return new Plan(profile, changes, List.copyOf(before), List.copyOf(requested), changed,
            disabled, enabled, severities);
    }

    private static State requestedState(Change change, State old)
    {
        return new State(change.uid(), change.enabled() == null ? old.enabled() : change.enabled(),
            change.severity() == null ? old.severity() : change.severity(), old.criticalDataIntegrity());
    }

    static State snapshot(ICheckRepository repo, IProject project, CheckUid uid)
    {
        ICheckSettings settings = repo.getSettings(uid, project);
        return new State(uid, settings.isEnabled(), settings.getSeverity(),
            repo.getChecksWithDescriptions().get(uid).isCriticalDataIntegrityCheck());
    }
}
