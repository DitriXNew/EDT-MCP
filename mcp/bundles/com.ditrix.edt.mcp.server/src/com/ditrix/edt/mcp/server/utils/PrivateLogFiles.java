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
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.EnumSet;
import java.util.List;

import com.ditrix.edt.mcp.server.ipc.PrivatePaths;

/** Private file policy supplied to history sinks by the host. */
public final class PrivateLogFiles
{
    private PrivateLogFiles() {}

    /** A caller-selected folder may be shared. Restrict only a newly created file, before writing data. */
    public static void prepare(Path path) throws IOException
    {
        PrivatePaths.noLinks(path);
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS))
        {
            if (PrivatePaths.posix(path.getParent()))
            {
                Files.createFile(path, PosixFilePermissions.asFileAttribute(
                    PosixFilePermissions.fromString("rw-------")));
            }
            else
            {
                Files.createFile(path);
                PrivatePaths.verifyOwner(path);
                var view = Files.getFileAttributeView(path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
                if (view == null)
                {
                    throw new IOException("Private logging requires an ACL");
                }
                view.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(view.getOwner())
                    .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
            }
        }
        PrivatePaths.verifyFile(path);
    }
}
