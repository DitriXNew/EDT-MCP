/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;

/** Validate the location and persistence of an EDT profile file. */
final class CheckProfileFiles
{
    private static final String PROFILE = "Profile '";

    private CheckProfileFiles() { }

    /** Resolve physical paths immediately before calling EDT, including dangling links. */
    static Path validateProfileTarget(IProject project, String profile)
    {
        return validateProfileTarget(project, profile, false);
    }

    static Path validateProfileTarget(IProject project, String profile, boolean requireFile)
    {
        CheckProfileNames.validateProfileFile(project, profile);
        IFolder settings = project.getFolder(".settings");
        var folderLocation = settings.getLocation();
        if (folderLocation == null)
        {
            throw unsafeProfileTarget(profile);
        }
        Path parent = validateProfileTarget(folderLocation.toFile().toPath(), profileTargetPath(project, profile), profile);
        if (requireFile && !profileTargetExists(project, profile))
        {
            throw new IllegalArgumentException(PROFILE + profile + "' .cset is missing from .settings; "
                + "refresh project_checks profiles and re-run the preview before writing.");
        }
        return parent;
    }

    private static Path profileTargetPath(IProject project, String profile)
    {
        var location = project.getFolder(".settings").getFile(profile + ".cset").getLocation();
        if (location == null)
        {
            throw unsafeProfileTarget(profile);
        }
        return location.toFile().toPath();
    }

    static boolean profileTargetExists(IProject project, String profile)
    {
        return Files.exists(profileTargetPath(project, profile), LinkOption.NOFOLLOW_LINKS);
    }

    static void requireAbsentProfileTarget(IProject project, String profile)
    {
        if (profileTargetExists(project, profile))
        {
            throw new IllegalArgumentException("Cannot create profile '" + profile + "': a file named "
                + profile + ".cset already exists in .settings; choose another name or remove the file, "
                + "then re-run the preview.");
        }
    }

    static Path validateProfileTarget(Path settings, Path target, String profile)
    {
        try
        {
            Path realSettings = settings.toRealPath();
            verifySettingsDirectory(settings, profile, realSettings);
            // isSymbolicLink always examines the link itself (NOFOLLOW_LINKS), even if dangling.
            if (Files.isSymbolicLink(target))
            {
                throw unsafeProfileTarget(profile);
            }
            verifyFileLocation(target, realSettings, profile);
            return realSettings;
        }
        catch (IOException | SecurityException e)
        {
            throw unsafeProfileTarget(profile);
        }
    }

    static void verifySettingsDirectory(Path settings, String profile, Path realSettings) throws IOException
    {
        if (Files.isSymbolicLink(settings) || !Files.isDirectory(settings, LinkOption.NOFOLLOW_LINKS)
            || !realSettings.equals(settings.getParent().toRealPath().resolve(settings.getFileName())))
        {
            throw unsafeProfileTarget(profile);
        }
    }

    private static void verifyFileLocation(Path target, Path realSettings, String profile) throws IOException
    {
        boolean exists = Files.exists(target, LinkOption.NOFOLLOW_LINKS);
        Path realParent = exists ? target.toRealPath().getParent() : target.getParent().toRealPath();
        if (!realSettings.equals(realParent)
            || (exists && !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)))
        {
            throw unsafeProfileTarget(profile);
        }
    }

    static void verifyProfileTargetAfterWrite(IProject project, String profile, Path plannedParent,
        boolean requireFile)
    {
        try
        {
            if (!plannedParent.equals(validateProfileTarget(project, profile)))
            {
                throw unsafeProfileTarget(profile);
            }
        }
        catch (IllegalArgumentException e)
        {
            // Reuse the same physical-path checks, but report that EDT has already been called.
            throw new IllegalArgumentException(PROFILE + profile + "' target was replaced during the write; "
                + "EDT may have written through the replacement. Inspect .settings and restore the local profile "
                + "target before retrying.");
        }
        if (requireFile && !profileTargetExists(project, profile))
        {
            throw new IllegalArgumentException(PROFILE + profile + "' .cset is missing after the write; "
                + "EDT's persistence could not be verified. Inspect .settings and project_checks profiles before retrying.");
        }
    }

    private static IllegalArgumentException unsafeProfileTarget(String profile)
    {
        return new IllegalArgumentException("Cannot safely access profile '" + profile
            + "': links and junctions in .settings are refused; the .cset must have the real .settings "
            + "directory as its parent. Remove the link or restore the local .settings directory, "
            + "then re-run the preview.");
    }
}
