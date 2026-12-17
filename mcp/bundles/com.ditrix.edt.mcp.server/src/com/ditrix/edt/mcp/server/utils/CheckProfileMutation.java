/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IProject;

import com.e1c.g5.v8.dt.check.settings.ICheckRepository;
import com.ditrix.edt.mcp.server.utils.ProjectCheckSettingsSupport.ProfileSetting;
import com.ditrix.edt.mcp.server.utils.ProjectCheckSettingsSupport.SwitchPlan;

/** Guard profile writes with the project lock and verify their results. */
public final class CheckProfileMutation
{
    private static final String CHANGED = "changed";
    private static final String PERSISTED = "persisted";

    private CheckProfileMutation() { }

    public static Map<String, Object> copyProfile(ICheckRepository repo, IProject project, String profile,
        String source, boolean implicitDefault, List<ProfileSetting> preview, String plannedActive)
    {
        synchronized (ProjectCheckSettingsSupport.profileMutationLock(project))
        {
            ProjectCheckSettingsSupport.refreshSettingsBeforeRead(project);
            // Consent can take time; EDT's duplicate call overwrites an existing target, so revalidate.
            String listedSource = CheckProfileValidation.validateProfileCopy(repo, project, profile,
                implicitDefault ? null : source, !implicitDefault);
            if (!preview.equals(ProjectCheckSettingsSupport.profileFingerprint(repo, project, listedSource)))
            {
                throw new IllegalArgumentException("The source profile changed since the preview; re-run the "
                    + "preview with project_checks before copying '" + listedSource + "'.");
            }
            CheckProfileNames.requirePlannedActiveProfile(repo, project, plannedActive);
            Path plannedParent = CheckProfileFiles.validateProfileTarget(project, profile);
            CheckProfileFiles.requireAbsentProfileTarget(project, profile);
            repo.duplicateSettingsProfile(listedSource, profile, project);
            CheckProfileFiles.verifyProfileTargetAfterWrite(project, profile, plannedParent, true);
            List<ProfileSetting> copied = ProjectCheckSettingsSupport.profileFingerprint(repo, project, profile);
            if (!preview.equals(copied)
                || CheckProfileNames.listedProfile(repo.getAvailableSettingsProfiles(project), profile) == null)
            {
                throw new IllegalArgumentException("EDT's copy could not be verified: target profile '" + profile
                    + "' is missing or its read-back settings differ from source profile '" + listedSource
                    + "' in the preview. Inspect project_checks list/profiles before retrying.");
            }
            String active = repo.getActiveSettingsProfile(project);
            verifyUnchangedActiveProfile(plannedActive, active, "copying profile '" + profile + "'");
            Map<String, Object> result = new LinkedHashMap<>(ProjectCheckSettingsSupport.profiles(repo, project, active));
            result.put("profile", profile);
            result.put("from", listedSource);
            result.put(CHANGED, true);
            result.put(PERSISTED, true);
            return result;
        }
    }

    public static Map<String, Object> deleteProfile(ICheckRepository repo, IProject project, String profile,
        String plannedActive, List<ProfileSetting> preview)
    {
        synchronized (ProjectCheckSettingsSupport.profileMutationLock(project))
        {
            ProjectCheckSettingsSupport.refreshSettingsBeforeRead(project);
            CheckProfileNames.requirePlannedActiveProfile(repo, project, plannedActive);
            String listed = CheckProfileValidation.validateProfileDelete(repo, project, profile);
            List<ProfileSetting> current = ProjectCheckSettingsSupport.profileFingerprint(repo, project, listed);
            if (!preview.equals(current))
            {
                throw new IllegalArgumentException("Profile '" + listed
                    + "' changed since the preview; re-run the preview with project_checks before deleting it.");
            }
            int customized = current.size();
            deleteChecked(repo, project, plannedActive, listed);
            String active = repo.getActiveSettingsProfile(project);
            if (CheckProfileNames.sameProfile(listed, active))
            {
                throw new IllegalArgumentException("Deleted profile '" + listed + "' became active during the write; "
                    + "actually active profile '" + active + "'. Inspect project_checks profiles and switch to an "
                    + "existing profile before retrying.");
            }
            verifyUnchangedActiveProfile(plannedActive, active, "deleting profile '" + listed + "'");
            Map<String, Object> result = new LinkedHashMap<>(ProjectCheckSettingsSupport.profiles(repo, project, active));
            result.put("profile", listed);
            result.put("deletedProfile", listed);
            result.put("deletedCustomizedChecks", customized);
            result.put(CHANGED, true);
            if (CheckProfileNames.listedProfile(repo.getAvailableSettingsProfiles(project), listed) != null)
            {
                throw new IllegalArgumentException("EDT's deletion could not be verified: profile '" + listed
                    + "' is still listed after the write. Inspect project_checks profiles before retrying.");
            }
            result.put(PERSISTED, true);
            return result;
        }
    }

    private static void deleteChecked(ICheckRepository repo, IProject project, String plannedActive, String listed)
    {
        try
        {
            CheckProfileNames.requirePlannedActiveProfile(repo, project, plannedActive);
            Path plannedParent = CheckProfileFiles.validateProfileTarget(project, listed);
            repo.deleteSettingsProfile(listed, project);
            if (CheckProfileFiles.profileTargetExists(project, listed))
            {
                throw new IllegalArgumentException("Profile '" + listed + "' was recreated during the write; "
                    + "its .cset still exists in .settings. Inspect the file before retrying deletion.");
            }
            CheckProfileFiles.verifyProfileTargetAfterWrite(project, listed, plannedParent, false);
        }
        catch (IllegalStateException e)
        {
            // EDT rechecks under its lock; UI edits can still invalidate our snapshot.
            if ("The last profile cannot be inactive".equals(e.getMessage()))
            {
                throw CheckProfileValidation.lastInactiveProfileRefusal(listed);
            }
            throw e;
        }
    }

    private static void verifyUnchangedActiveProfile(String planned, String active, String operation)
    {
        if (!CheckProfileNames.sameProfile(planned, active))
        {
            throw new IllegalArgumentException("EDT's write could not be verified after " + operation
                + ": planned active profile '" + planned + "', actually active profile '" + active
                + "'; the active profile changed during the write. Inspect project_checks list/profiles before retrying.");
        }
    }

    public static Map<String, Object> switchProfile(ICheckRepository repo, IProject project,
        String active, String profile)
    {
        return switchProfile(repo, project, CheckProfileValidation.prepareSwitch(repo, project, active, profile));
    }

    public static Map<String, Object> switchProfile(ICheckRepository repo, IProject project, SwitchPlan plan)
    {
        synchronized (ProjectCheckSettingsSupport.profileMutationLock(project))
        {
            ProjectCheckSettingsSupport.refreshSettingsBeforeRead(project);
            // Revalidate at the write boundary as well as before consent.
            String target = CheckProfileValidation.switchTarget(repo, project, plan.target());
            if (!plan.changed())
            {
                return Map.of(CHANGED, false);
            }
            if (!plan.fingerprint().equals(ProjectCheckSettingsSupport.profileFingerprint(repo, project, target)))
            {
                throw new IllegalArgumentException("The target profile changed since the preview; re-run the "
                    + "preview with project_checks before switching to '" + target + "'.");
            }
            CheckProfileNames.requirePlannedActiveProfile(repo, project, plan.active());
            Path plannedParent = CheckProfileFiles.validateProfileTarget(project, target, !CheckProfileNames.sameProfile("Default", target));
            // With an empty overlay EDT does not save a missing implicit Default.cset.
            boolean requireFile = CheckProfileFiles.profileTargetExists(project, target);
            repo.setActiveSettingsProfile(target, Collections.emptyList(), project);
            String after = repo.getActiveSettingsProfile(project);
            if (!CheckProfileNames.sameProfile(target, after))
            {
                throw new IllegalArgumentException("EDT's write could not be verified: planned profile '" + target
                    + "', actually active profile '" + after + "'. Inspect project_checks list/profiles "
                    + "before restoring or retrying.");
            }
            CheckProfileFiles.verifyProfileTargetAfterWrite(project, target, plannedParent, requireFile);
            verifyActivated(repo, project, plan, target);
            return Map.of("before", Map.of("activeProfile", plan.active()), "after", Map.of("activeProfile", after),
                CHANGED, true, PERSISTED, true, "markersRefresh", ProjectCheckSettingsSupport.MARKERS_REFRESH);
        }
    }

    private static void verifyActivated(ICheckRepository repo, IProject project, SwitchPlan plan, String target)
    {
        if (!plan.fingerprint().equals(ProjectCheckSettingsSupport.profileFingerprint(repo, project, target))
            || (!CheckProfileNames.sameProfile("Default", target)
                && CheckProfileNames.listedProfile(repo.getAvailableSettingsProfiles(project), target) == null))
        {
            throw new IllegalArgumentException("EDT's switch could not be verified: target profile '" + target
                + "' is no longer listed or its read-back settings differ from the preview. "
                + "Inspect project_checks list/profiles before retrying.");
        }
    }
}
