/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Locale;
import java.util.function.UnaryOperator;

/**
 * Where the BSL modules of a renamed object live after the rename (#1067 part C): a pure translation of a
 * src/-relative module path from before the rename to after it.
 * <p>
 * It exists so that the markers of a renamed object's modules (the folder {@code Catalogs/Old/} becomes
 * {@code Catalogs/New/}) are not all read as new ones. Only renames that move a module folder are translated: a
 * top object ({@code Type.Old}, including common modules, forms and commands), a form ({@code Type.Obj.Form.Old}) and
 * a command ({@code Type.Obj.Command.Old}); every other target (attribute, tabular section, predefined item, form
 * element, ...) keeps its modules where they are and the translation is the identity. The type tokens are bilingual
 * (English and Russian); the object names are compared case-insensitively, as 1C names are unique without case.
 * A wrong translation costs only false "new" markers in a report.
 */
public final class RenamedModulePaths
{
    private RenamedModulePaths()
    {
        // Utility class
    }

    /**
     * @param objectFqn the rename target, in any accepted spelling
     * @param newName the new name of the target
     * @return the translation of a src/-relative module path before the rename into the path after it; paths
     *         outside the renamed folder are returned as they are
     */
    public static UnaryOperator<String> forRename(String objectFqn, String newName)
    {
        String folder = moduleFolder(objectFqn);
        if (folder == null || newName == null || newName.isEmpty())
        {
            return path -> path;
        }
        String newFolder = folder.substring(0, folder.lastIndexOf('/') + 1) + newName + '/';
        String prefix = folder + '/';
        String lowerPrefix = prefix.toLowerCase(Locale.ROOT);
        return path -> {
            if (path != null && path.toLowerCase(Locale.ROOT).startsWith(lowerPrefix))
            {
                return newFolder + path.substring(prefix.length());
            }
            return path;
        };
    }

    /**
     * @param objectFqn a top object, form or command, in any accepted spelling
     * @return the src/-relative folder of its modules ({@code Catalogs/Old}, {@code Catalogs/Obj/Forms/Old}), or null
     */
    public static String moduleFolder(String objectFqn)
    {
        if (objectFqn == null || objectFqn.isEmpty())
        {
            return null;
        }
        String canonical = MetadataTypeUtils.toCanonicalEnglishFqn(MetadataTypeUtils.normalizeFqn(objectFqn.trim()));
        if (canonical == null)
        {
            return null;
        }
        String[] segments = canonical.split("\\.", -1); //$NON-NLS-1$
        if (segments.length != 2 && segments.length != 4)
        {
            return null;
        }
        return validateOldPath(segments);
    }

    private static String validateOldPath(String[] segments)
    {
        for (String segment : segments)
        {
            if (segment.isEmpty())
            {
                return null;
            }
        }
        String dir = MetadataPathResolver.resolveMetadataDir(segments[0]);
        if (dir == null)
        {
            return null;
        }
        if (segments.length == 2)
        {
            return dir + '/' + segments[1];
        }
        String sub;
        if ("Form".equals(segments[2])) //$NON-NLS-1$
        {
            sub = "Forms"; //$NON-NLS-1$
        }
        else if ("Command".equals(segments[2])) //$NON-NLS-1$
        {
            sub = "Commands"; //$NON-NLS-1$
        }
        else
        {
            return null;
        }
        return dir + '/' + segments[1] + '/' + sub + '/' + segments[3];
    }
}
