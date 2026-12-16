/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.Collection;

import org.eclipse.core.resources.IProject;

import com.e1c.g5.v8.dt.check.settings.ICheckRepository;
import com.ditrix.edt.mcp.server.utils.ProjectCheckSettingsSupport.SwitchPlan;

/** Resolve and validate the source, target and active check profiles. */
public final class CheckProfileValidation
{
    private static final String DEFAULT = "Default";

    private CheckProfileValidation() { }

    /** The public repository has no create method: start from Default unless a source is supplied. */
    public static String validateProfileCopy(ICheckRepository repo, IProject project, String profile,
        String from, boolean requireFrom)
    {
        if (profile == null || profile.isBlank())
        {
            throw new IllegalArgumentException("profile is required for createProfile/copyProfile; "
                + "use project_checks profiles to inspect existing names.");
        }
        // The validator returns a boolean. These are EDT's English validation dialog messages
        // (ValidationPreferencePage_Invalid_settings_profile_name / Non_unique_settings_profile_name).
        if (!repo.validateProfileName(profile))
        {
            throw new IllegalArgumentException("EDT: The profile name " + profile
                + " is invalid. The profile name should not contain spaces, $ or %");
        }
        CheckProfileNames.validateProfileFile(project, profile);
        CheckProfileFiles.requireAbsentProfileTarget(project, profile);
        if (CheckProfileNames.sameProfile(DEFAULT, profile)
            || CheckProfileNames.listedProfile(repo.getAvailableSettingsProfiles(project), profile) != null)
        {
            throw new IllegalArgumentException("EDT: The profile with the name " + profile
                + " already exists. Please enter another name");
        }
        return validateCopySource(repo, project, profile, from, requireFrom);
    }

    private static String validateCopySource(ICheckRepository repo, IProject project, String profile,
        String from, boolean requireFrom)
    {
        String source = from == null && !requireFrom ? DEFAULT : from;
        if (source == null || source.isBlank())
        {
            throw new IllegalArgumentException("from is required for copyProfile; "
                + "use project_checks profiles and choose an existing source.");
        }
        CheckProfileNames.validateProfileFile(project, source);
        if (requireFrom || from != null)
        {
            return requireSource(repo, project, source);
        }
        return source;
    }

    private static String requireSource(ICheckRepository repo, IProject project, String source)
    {
        String listed = CheckProfileNames.listedProfile(repo.getAvailableSettingsProfiles(project), source);
        if (listed == null)
        {
            throw new IllegalArgumentException("Unknown from profile '" + source
                + "'; use project_checks profiles and choose an existing source.");
        }
        return listed;
    }

    /** Refuse unavailable, active and last inactive profiles before destructive consent. */
    public static String validateProfileDelete(ICheckRepository repo, IProject project, String profile)
    {
        if (profile == null || profile.isBlank())
        {
            throw new IllegalArgumentException("profile is required for deleteProfile; use project_checks profiles.");
        }
        CheckProfileNames.validateProfileFile(project, profile);
        return requireListedProfile(repo, project, profile);
    }

    private static String requireListedProfile(ICheckRepository repo, IProject project, String profile)
    {
        Collection<String> available = repo.getAvailableSettingsProfiles(project);
        String listed = CheckProfileNames.listedProfile(available, profile);
        if (listed == null)
        {
            throw new IllegalArgumentException("Unknown profile '" + profile
                + "'; use project_checks profiles and choose an existing name.");
        }
        if (CheckProfileNames.sameProfile(profile, repo.getActiveSettingsProfile(project)))
        {
            throw new IllegalArgumentException("Cannot delete active profile '" + profile
                + "'; switch to another profile with project_checks switch first.");
        }
        if (available.size() <= 1)
        {
            throw lastInactiveProfileRefusal(profile);
        }
        return listed;
    }

    static IllegalStateException lastInactiveProfileRefusal(String profile)
    {
        return Refusals.state("Cannot delete profile '" + profile
            + "': EDT requires more than one listed profile to delete an inactive profile. "
            + "To remove the last saved profile, switch to it and delete it in EDT's validation preferences; "
            + "EDT restores Default when no profiles remain.");
    }

    /** Default is implicit; every other switch target must already be available. */
    static String switchTarget(ICheckRepository repo, IProject project, String profile)
    {
        if (profile == null || profile.isBlank())
        {
            throw new IllegalArgumentException("profile is required for switch; use project_checks profiles.");
        }
        CheckProfileNames.validateProfileFile(project, profile);
        String listed = CheckProfileNames.listedProfile(repo.getAvailableSettingsProfiles(project), profile);
        if (listed != null)
        {
            return listed;
        }
        if (CheckProfileNames.sameProfile(DEFAULT, profile))
        {
            return DEFAULT;
        }
        throw new IllegalArgumentException("Unknown profile '" + profile
            + "'; use project_checks profiles and choose an existing name.");
    }

    public static boolean validateSwitch(ICheckRepository repo, IProject project, String active, String profile)
    {
        return !CheckProfileNames.sameProfile(switchTarget(repo, project, profile), active);
    }

    public static SwitchPlan prepareSwitch(ICheckRepository repo, IProject project, String active, String profile)
    {
        String target = switchTarget(repo, project, profile);
        return new SwitchPlan(active, target, ProjectCheckSettingsSupport.profileFingerprint(repo, project, target));
    }
}
