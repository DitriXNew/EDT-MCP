/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.exportxml;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;

/** Evidence of a configuration or external-object XML export in the staging directory. */
enum ExportRoot
{
    MISSING, INVALID, PROVEN;

    /** Standalone XML export folders, ordered for stable diagnostics. */
    private static final List<String> EXTERNAL_ROOT_FOLDERS = Stream.of(MetadataTypeUtils.MetadataTypeInfo.values())
        .filter(MetadataTypeUtils.MetadataTypeInfo::isStandalone)
        .map(MetadataTypeUtils.MetadataTypeInfo::getEnglishPlural)
        .distinct()
        .sorted()
        .toList();

    static String expected(Path outputPath, boolean externalObjects)
    {
        return externalObjects
            ? "a root .xml file directly in " + String.join(" or ", EXTERNAL_ROOT_FOLDERS) //$NON-NLS-1$ //$NON-NLS-2$
            : "root file '" + outputPath.resolve("Configuration.xml") + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    static ExportRoot inspect(Path staging, boolean externalObjects) throws IOException
    {
        if (!externalObjects)
        {
            Path path = staging.resolve("Configuration.xml"); //$NON-NLS-1$
            if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
            {
                return ExportRoot.PROVEN;
            }
            return Files.exists(path, LinkOption.NOFOLLOW_LINKS) ? ExportRoot.INVALID : ExportRoot.MISSING;
        }

        return inspectExternal(staging);
    }

    private static ExportRoot inspectExternal(Path staging) throws IOException
    {
        ExportRoot result = ExportRoot.MISSING;
        for (String type : EXTERNAL_ROOT_FOLDERS)
        {
            Path folder = staging.resolve(type);
            if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS))
            {
                if (Files.exists(folder, LinkOption.NOFOLLOW_LINKS))
                {
                    return ExportRoot.INVALID;
                }
                continue;
            }
            ExportRoot state = inspectFolder(folder);
            if (state == ExportRoot.INVALID)
            {
                return state;
            }
            if (state == ExportRoot.PROVEN)
            {
                result = state;
            }
        }
        return result;
    }

    private static ExportRoot inspectFolder(Path folder) throws IOException
    {
        ExportRoot result = ExportRoot.MISSING;
        try (Stream<Path> entries = Files.list(folder))
        {
            for (Path path : (Iterable<Path>)entries::iterator)
            {
                if (path.getFileName().toString().endsWith(".xml")) //$NON-NLS-1$
                {
                    if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    {
                        return ExportRoot.INVALID;
                    }
                    result = ExportRoot.PROVEN;
                }
            }
        }
        return result;
    }
}
