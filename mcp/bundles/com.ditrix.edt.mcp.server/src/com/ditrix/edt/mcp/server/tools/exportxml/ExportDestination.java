/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.exportxml;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.WorkspacePaths;
import com.ditrix.edt.mcp.server.tools.exportxml.ExportPublication.PublicationRefusedException;

/** Examines one candidate destination before replacement, without following links. */
public final class ExportDestination
{
    /**
     * Top-level names a 1C XML export writes: the root files, the configuration's {@code Ext} folder and one folder
     * per top-level metadata type (the shared type catalogue's plural names, which are the dump's folder names). A
     * populated destination is replaced only when it holds a regular Configuration.xml and every entry is one of these
     * or is written by the new export, so a previous export may lose a type folder while foreign content (.git, README,
     * CI files) is never deleted.
     */
    public static final Set<String> EXPORT_ENTRY_NAMES = Collections.unmodifiableSet(exportEntryNames());

    /** The root file that proves a populated destination is a previous XML export. */
    private static final String ROOT_FILE = "Configuration.xml"; //$NON-NLS-1$

    /**
     * Files the OS file managers drop into any folder they display (macOS Finder, Windows Explorer); replaceable at
     * the top level of a previous export despite the hidden-entry rule.
     */
    public static final List<String> OS_METADATA_NAMES = List.of(".DS_Store", "Thumbs.db", "desktop.ini"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    private static Set<String> exportEntryNames()
    {
        Set<String> names = new LinkedHashSet<>(List.of("Configuration.xml", "ConfigDumpInfo.xml", "Ext")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        for (MetadataTypeUtils.MetadataTypeInfo type : MetadataTypeUtils.MetadataTypeInfo.values())
        {
            if (!type.isStandalone())
            {
                names.add(type.getEnglishPlural());
            }
        }
        return names;
    }

    private final List<String> links = new ArrayList<>();
    private final List<String> foreign = new ArrayList<>();
    private boolean populated;
    private boolean root;

    /** Whether the local file system ignores letter case (OS metadata names are then matched ignoring case). */
    boolean foldsCase()
    {
        return !WorkspacePaths.projectFoldersAreCaseSensitive();
    }

    private boolean osMetadata(String name)
    {
        for (String junk : OS_METADATA_NAMES)
        {
            if (junk.equals(name) || junk.equalsIgnoreCase(name) && foldsCase())
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Refuses a populated directory that is not provably a previous export: any top-level link or reparse point
     * (junction), a hidden entry or a name that is neither staged now nor an XML export name, or no regular
     * top-level Configuration.xml. OS metadata files (.DS_Store, Thumbs.db, desktop.ini) are replaceable. Runs on
     * outputPath before anything moves and again on the renamed-aside copy; {@code shown} names outputPath.
     */
    void requireReplaceable(Path listed, Path shown, Set<String> staged, boolean emptyOnly, String prefix)
        throws IOException
    {
        if (emptyOnly)
        {
            if (!isEmptyDirectory(listed))
            {
                throw new PublicationRefusedException(prefix + "External-object outputPath is no longer empty: " //$NON-NLS-1$
                    + shown + ". Use a fresh outputPath.", null); //$NON-NLS-1$
            }
            return;
        }
        checkPreviousExport(listed, shown, staged, prefix);
    }

    static boolean isEmptyDirectory(Path directory) throws IOException
    {
        try (Stream<Path> entries = Files.list(directory))
        {
            return entries.findAny().isEmpty();
        }
    }

    private void checkPreviousExport(Path listed, Path shown, Set<String> staged, String prefix) throws IOException
    {
        try
        {
            List<Path> entries;
            try (Stream<Path> listing = Files.list(listed))
            {
                entries = listing.sorted().toList();
            }
            for (Path entry : entries)
            {
                inspect(entry, staged);
            }
        }
        catch (IOException | UncheckedIOException failure)
        {
            throw new PublicationRefusedException(prefix + "Cannot list outputPath '" + shown //$NON-NLS-1$
                + "' before replacing it: " + PlatformFailures.describe(failure), failure); //$NON-NLS-1$
        }
        verify(shown, prefix);
    }

    private static String shownNames(List<String> names)
    {
        List<String> shown = names.size() > 10 ? names.subList(0, 10) : names;
        return String.join(", ", shown) + (names.size() > 10 ? ", ..." : ""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private void inspect(Path entry, Set<String> staged) throws IOException
    {
        String name = entry.getFileName().toString();
        BasicFileAttributes attributes =
            Files.readAttributes(entry, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (attributes.isSymbolicLink() || attributes.isOther())
        {
            links.add(name);
        }
        else if (attributes.isRegularFile() && osMetadata(name))
        {
            return;
        }
        else if (isForeign(name, staged))
        {
            foreign.add(name);
        }
        else if (name.equals(ROOT_FILE) && attributes.isRegularFile())
        {
            root = true;
        }
        populated = true;
    }

    private void verify(Path shown, String prefix) throws IOException
    {
        if (!links.isEmpty())
        {
            throw new PublicationRefusedException(prefix + String.format(Locale.ROOT,
                McpConstants.EXPORT_LINKED_DESTINATION, shown, shownNames(links)), null);
        }
        if (!foreign.isEmpty())
        {
            throw new PublicationRefusedException(prefix + String.format(Locale.ROOT,
                McpConstants.EXPORT_FOREIGN_DESTINATION, shown, shownNames(foreign)), null);
        }
        if (populated && !root)
        {
            throw new PublicationRefusedException(prefix + String.format(Locale.ROOT,
                McpConstants.EXPORT_NOT_PREVIOUS_EXPORT, shown), null);
        }
    }

    private static boolean isForeign(String name, Set<String> staged)
    {
        return name.startsWith(".") || !staged.contains(name) && !EXPORT_ENTRY_NAMES.contains(name); //$NON-NLS-1$
    }
}
