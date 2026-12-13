/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.text.Normalizer;
import java.util.Collection;

import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;

import com.e1c.g5.v8.dt.check.settings.ICheckRepository;

/** Comparison and validation of EDT profile names. */
final class CheckProfileNames
{
    private CheckProfileNames() { }

    static boolean sameProfile(String left, String right)
    {
        return left != null && right != null && Normalizer.normalize(left, Normalizer.Form.NFC)
            .equalsIgnoreCase(Normalizer.normalize(right, Normalizer.Form.NFC));
    }

    static String listedProfile(Collection<String> available, String requested)
    {
        return available.stream().filter(name -> sameProfile(name, requested)).findFirst().orElse(null);
    }

    static String requirePlannedActiveProfile(ICheckRepository repo, IProject project, String planned)
    {
        String active = repo.getActiveSettingsProfile(project);
        if (!sameProfile(planned, active))
        {
            throw new IllegalArgumentException("The active profile changed from '" + planned + "' to '"
                + active + "'; re-run the preview with project_checks before applying changes.");
        }
        return active;
    }

    /** A profile is one file stem directly in .settings, never a path. */
    static void validateProfileFile(IProject project, String profile)
    {
        if (profile == null || profile.isBlank())
        {
            throw new IllegalArgumentException("A non-empty profile name is required; inspect project_checks profiles.");
        }
        IFolder settingsFolder = project.getFolder(".settings");
        if (invalidStem(profile, settingsFolder))
        {
            throw new IllegalArgumentException("Invalid profile name '" + profile
                + "': a profile name is a file stem in .settings, not a path; '/', '\\' and ':' are not allowed.");
        }
        if (!project.getWorkspace().validateName(profile + ".cset", IResource.FILE).isOK())
        {
            throw new IllegalArgumentException("Invalid profile name '" + profile
                + "': EDT workspace requires a valid .cset file name in .settings.");
        }
    }

    private static boolean invalidStem(String profile, IFolder settingsFolder)
    {
    return profile.indexOf('/') >= 0 || profile.indexOf('\\') >= 0 || profile.indexOf(':') >= 0
        || !settingsFolder.getFile(profile + ".cset").getParent().equals(settingsFolder);
    }
}
