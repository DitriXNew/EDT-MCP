/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.exportxml;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.TreeSet;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;

/** Evidence of a configuration or external-object XML export in the staging directory. */
enum ExportRoot
{
    MISSING, INVALID, PARTIAL, PROVEN;

    private static final String CONFIGURATION_ROOT = "Configuration.xml"; //$NON-NLS-1$
    private static final int MAX_LISTED = 20;

    /**
     * The root XML files the platform writes for an external-objects project's own objects, relative to the export
     * directory: {@code ExternalDataProcessors/<Name>.xml} / {@code ExternalReports/<Name>.xml}, sorted.
     */
    static List<String> externalRoots(Collection<? extends MdObject> objects)
    {
        TreeSet<String> roots = new TreeSet<>();
        for (MdObject object : objects)
        {
            MetadataTypeUtils.MetadataTypeInfo type = MetadataTypeUtils.resolve(object.eClass().getName());
            // Only the two standalone kinds have an export folder; an external-objects project holds no other root.
            if (type != null && type.isStandalone() && object.getName() != null && !object.getName().isEmpty())
            {
                roots.add(type.getEnglishPlural() + '/' + object.getName() + ".xml"); //$NON-NLS-1$
            }
        }
        return List.copyOf(roots);
    }

    /** @param externalRoots the expected external roots, or {@code null} for a configuration or extension */
    static String expected(Path outputPath, List<String> externalRoots)
    {
        return externalRoots == null
            ? "root file '" + outputPath.resolve(CONFIGURATION_ROOT) + "'" //$NON-NLS-1$ //$NON-NLS-2$
            : "root files " + list(externalRoots) + " in '" + outputPath + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** @param externalRoots the expected external roots, or {@code null} for a configuration or extension */
    static ExportRoot inspect(Path staging, List<String> externalRoots)
    {
        if (externalRoots == null)
        {
            return state(staging, CONFIGURATION_ROOT);
        }
        int present = 0;
        for (String root : externalRoots)
        {
            ExportRoot state = state(staging, root);
            if (state == INVALID)
            {
                return INVALID;
            }
            present += state == PROVEN ? 1 : 0;
        }
        if (present == 0)
        {
            return MISSING;
        }
        return present == externalRoots.size() ? PROVEN : PARTIAL;
    }

    /** The expected external roots that are not regular files in {@code staging}. */
    static List<String> missing(Path staging, List<String> externalRoots)
    {
        List<String> missing = new ArrayList<>();
        for (String root : externalRoots)
        {
            if (state(staging, root) != PROVEN)
            {
                missing.add(root);
            }
        }
        return missing;
    }

    /** A comma-separated list, capped so a large project cannot flood the message. */
    static String list(List<String> roots)
    {
        if (roots.size() <= MAX_LISTED)
        {
            return String.join(", ", roots); //$NON-NLS-1$
        }
        return String.join(", ", roots.subList(0, MAX_LISTED)) + " and " + (roots.size() - MAX_LISTED) //$NON-NLS-1$ //$NON-NLS-2$
            + " more"; //$NON-NLS-1$
    }

    /** A root counts only as a regular file reached through real directories, never through a link. */
    private static ExportRoot state(Path staging, String relative)
    {
        Path path = staging.resolve(relative);
        for (Path folder = path.getParent(); !folder.equals(staging); folder = folder.getParent())
        {
            if (Files.exists(folder, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS))
            {
                return INVALID;
            }
        }
        if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
        {
            return PROVEN;
        }
        return Files.exists(path, LinkOption.NOFOLLOW_LINKS) ? INVALID : MISSING;
    }
}
