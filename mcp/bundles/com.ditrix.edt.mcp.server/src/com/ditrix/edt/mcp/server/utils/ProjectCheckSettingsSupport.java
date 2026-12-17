/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceRuleFactory;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.jobs.ISchedulingRule;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.e1c.g5.v8.dt.check.settings.CheckUid;
import com.e1c.g5.v8.dt.check.settings.ICheckRepository;
import com.e1c.g5.v8.dt.check.settings.ICheckSettings;
import com.e1c.g5.v8.dt.check.settings.IssueSeverity;

/** Project check settings operations, independent of service lookup and consent UI. */
public final class ProjectCheckSettingsSupport
{
    public static final int DEFAULT_LIST_LIMIT = 50;
    public static final int MAX_LIST_LIMIT = 100;

    public static final String MARKERS_REFRESH = "EDT removed/retagged markers of the changed checks and "
        + "re-runs enabled ones in the background; poll get_project_errors";

    // Equal project handles share a monitor for the server lifetime, including queued callers.
    private static final Map<IProject, Object> PROFILE_MUTATION_LOCKS = new ConcurrentHashMap<>();

    static Object profileMutationLock(IProject project)
    {
        return PROFILE_MUTATION_LOCKS.computeIfAbsent(project, key -> new Object());
    }

    /** Deliver external profile deltas before both the preview and locked post-consent revalidation. */
    public static void refreshSettingsBeforeRead(IProject project)
    {
        String error = refreshSettings(project, false);
        if (error != null)
        {
            throw new IllegalArgumentException(error);
        }
    }

    public static String refreshSettings(IProject project, boolean afterWrite)
    {
        return refreshSettings(project, afterWrite, WriteStartGate.within(REFRESH_WAIT_MS));
    }

    /** Bound on the wait of a {@code .settings} refresh for its rule (#1352). */
    static final long REFRESH_WAIT_MS = 30_000L;

    /**
     * {@link #refreshSettings(IProject, boolean)} with the gate that bounds the refresh's wait for its rule (#1352).
     * Before the change a closed gate refuses with nothing changed; after it, it is the warning that the change is
     * in but {@code .settings} was not refreshed.
     */
    static String refreshSettings(IProject project, boolean afterWrite, WriteStartGate gate)
    {
        IFolder settings = project.getFolder(".settings");
        try
        {
            // A refresh only syncs the workspace with the disk, so a cancelled one leaves nothing to undo.
            settings.refreshLocal(IResource.DEPTH_ONE, gate.monitor());
            return null;
        }
        catch (OperationCanceledException e)
        {
            gate.giveUp();
            String what = ".settings of project '" + project.getName() + "'";
            if (!afterWrite)
            {
                return (gate.expiredBeforeEntry() ? gate.refusalMessage("project_checks", what, refreshRule(settings))
                    : "project_checks was interrupted before refreshing " + what + ". "
                        + McpConstants.NOTHING_RAN_RETRY_IS_SAFE) + " Nothing was changed.";
            }
            return "Check settings were applied, but EDT could not refresh .settings: the workspace lock on "
                + what + " was not free within " + REFRESH_WAIT_MS / 1000L
                + " s. Refresh the project in EDT, then poll get_project_errors.";
        }
        catch (CoreException e)
        {
            if (!afterWrite)
            {
                return "EDT could not refresh .settings before reading check profiles: " + e.getMessage()
                    + ". Refresh the project in EDT, then retry project_checks.";
            }
            // The repository write has succeeded: preserve the restore recipe and its read-back.
            return "Check settings were applied, but EDT could not refresh .settings: " + e.getMessage()
                + ". Refresh the project in EDT, then poll get_project_errors.";
        }
    }

    /** The rule a refresh of the folder waits for, to name its holders; {@code null} when unknown. */
    private static ISchedulingRule refreshRule(IFolder settings)
    {
        IWorkspace workspace = settings.getWorkspace();
        IResourceRuleFactory rules = workspace == null ? null : workspace.getRuleFactory();
        return rules == null ? null : rules.refreshRule(settings);
    }

    private ProjectCheckSettingsSupport()
    {
    }

    public record Change(CheckUid uid, Boolean enabled, IssueSeverity severity)
    {
    }

    /** Immutable values, never a repository-owned mutable settings object. */
    public record State(CheckUid uid, boolean enabled, IssueSeverity severity, boolean criticalDataIntegrity)
    {
        public Map<String, Object> row()
        {
            return Map.of("uid", CheckIdentifiers.key(uid), "checkId", uid.getCheckId(), "enabled", enabled,
                "severity", severity.name(), "criticalDataIntegrity", criticalDataIntegrity);
        }
    }

    /** Counts describe effective transitions, rather than just the fields present in the input. */
    public record Plan(String profile, List<Change> changes, List<State> before, List<State> requested,
        int changed, int disabled, int enabled, int severityChanges)
    {
        public List<Map<String, Object>> beforeRows()
        {
            return before.stream().map(State::row).toList();
        }

        public List<String> checkIds()
        {
            List<String> ids = new ArrayList<>();
            for (int i = 0; i < changes.size(); i++)
            {
                if (!before.get(i).equals(requested.get(i)))
                {
                    ids.add(CheckIdentifiers.key(changes.get(i).uid()));
                }
            }
            return List.copyOf(ids);
        }
    }

    /** Fresh settings copies, one persistence/listener call, then an independent read-back. */
    public static Map<String, Object> applyAll(ICheckRepository repo, IProject project, Plan plan)
    {
        synchronized (profileMutationLock(project))
        {
            refreshSettingsBeforeRead(project);
            List<ICheckSettings> settings = checkedCopies(repo, project, plan);
            String writeProfile = CheckProfileNames.requirePlannedActiveProfile(repo, project, plan.profile());
            Path plannedParent = CheckProfileFiles.validateProfileTarget(project, writeProfile, !CheckProfileNames.sameProfile("Default", writeProfile));
            repo.applyChanges(settings, project);
            List<State> after = plan.changes().stream().map(change -> CheckSettingChanges.snapshot(repo, project, change.uid())).toList();
            String active = repo.getActiveSettingsProfile(project);
            if (!CheckProfileNames.sameProfile(plan.profile(), active) || !plan.requested().equals(after))
            {
                throw new IllegalArgumentException("EDT's write could not be verified: planned profile '"
                    + plan.profile() + "', actually active profile '" + active + "'; the change may have landed in '"
                    + active + "'. " + (!CheckProfileNames.sameProfile(plan.profile(), active)
                        ? "The active profile changed during the write. "
                        : "The read-back check values differ from the planned values. ")
                    + "Restore values from the preview in profile '" + plan.profile() + "': "
                    + GsonProvider.toJson(plan.beforeRows()) + ". Inspect project_checks list/profiles "
                    + "before restoring or retrying.");
            }
            CheckProfileFiles.verifyProfileTargetAfterWrite(project, writeProfile, plannedParent, true);
            if (!writeProfile.equals(active))
            {
                CheckProfileFiles.verifyProfileTargetAfterWrite(project, active, plannedParent, true);
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("before", plan.beforeRows());
            result.put("after", after.stream().map(State::row).toList());
            result.put("changed", plan.changed());
            result.put("persisted", true);
            result.put("markersRefresh", MARKERS_REFRESH);
            List<String> criticalDisabled = after.stream()
                .filter(state -> state.criticalDataIntegrity() && !state.enabled())
                .map(state -> CheckIdentifiers.key(state.uid())).toList();
            if (!criticalDisabled.isEmpty())
            {
                result.put("criticalDataIntegrityWarning", "EDT will now load the configuration without these "
                    + "critical data integrity checks: " + String.join(", ", criticalDisabled)
                    + ". Restore their before values when finished.");
            }
            return result;
        }
    }

    private static List<ICheckSettings> checkedCopies(ICheckRepository repo, IProject project, Plan plan)
    {
        List<ICheckSettings> settings = new ArrayList<>();
        for (int i = 0; i < plan.changes().size(); i++)
        {
            Change change = plan.changes().get(i);
            ICheckSettings copy = repo.getSettings(change.uid(), project);
            State current = new State(change.uid(), copy.isEnabled(), copy.getSeverity(),
                repo.getChecksWithDescriptions().get(change.uid()).isCriticalDataIntegrityCheck());
            if (!plan.before().get(i).equals(current))
            {
                throw new IllegalArgumentException("Check settings in profile '" + plan.profile()
                    + "' changed since the preview; re-run the preview with project_checks before applying changes.");
            }
            if (change.enabled() != null)
            {
                copy.setEnabled(change.enabled());
            }
            if (change.severity() != null)
            {
                copy.setSeverity(change.severity());
            }
            settings.add(copy);
        }
        return settings;
    }

    public static Map<String, Object> profiles(ICheckRepository repo, IProject project, String active)
    {
        List<Map<String, Object>> profiles = repo.getAvailableSettingsProfiles(project).stream().sorted()
            .map(name -> Map.<String, Object>of("name", name, "active", CheckProfileNames.sameProfile(name, active),
                "customizedChecks", repo.getCustomizedSettingsFromProfile(name, project).size())).toList();
        return Map.of("activeProfile", active, "profiles", profiles);
    }

    /** Immutable, order-independent CheckSettingChanges.snapshot of every customized value that copying or deletion affects. */
    public record ProfileSetting(String checkId, String contributorId, boolean enabled, IssueSeverity severity,
        List<ProfileParameter> parameters)
    {
    }

    public record ProfileParameter(String name, String value)
    {
    }

    public static List<ProfileSetting> profileFingerprint(ICheckRepository repo, IProject project, String profile)
    {
        return repo.getCustomizedSettingsFromProfile(profile, project).entrySet().stream()
            .map(entry -> new ProfileSetting(entry.getKey().getCheckId(), entry.getKey().getContributorId(),
                entry.getValue().isEnabled(), entry.getValue().getSeverity(),
                entry.getValue().getParameters().entrySet().stream().sorted(Map.Entry.comparingByKey())
                    .map(parameter -> new ProfileParameter(parameter.getKey(), parameter.getValue().getValue()))
                    .toList()))
            .sorted(Comparator.comparing(ProfileSetting::checkId).thenComparing(ProfileSetting::contributorId))
            .toList();
    }

    public record SwitchPlan(String active, String target, List<ProfileSetting> fingerprint)
    {
        public boolean changed()
        {
            return !CheckProfileNames.sameProfile(active, target);
        }
    }
}
