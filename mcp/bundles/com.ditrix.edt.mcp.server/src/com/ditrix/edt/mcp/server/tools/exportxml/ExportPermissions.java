/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.exportxml;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.FileOwnerAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.util.Locale;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.tools.exportxml.ExportSupport.AccessCopy;

/** Preserves available destination access attributes when replacing an export. */
final class ExportPermissions
{
    private final ExportSupport support;

    ExportPermissions(ExportSupport support)
    {
        this.support = support;
    }

    /** Copies the destination's access to staging; a copy the filesystem does not permit is skipped. */
    void preserveDestinationAccess(Path outputPath, Path staging) throws IOException
    {
        var owner = Files.getFileAttributeView(outputPath, FileOwnerAttributeView.class);
        var stagedOwner = Files.getFileAttributeView(staging, FileOwnerAttributeView.class);
        if (owner != null && stagedOwner != null)
        {
            bestEffort("owner", () -> { //$NON-NLS-1$
                if (!owner.getOwner().equals(stagedOwner.getOwner()))
                {
                    stagedOwner.setOwner(owner.getOwner());
                }
            }, staging);
        }
        var posix = Files.getFileAttributeView(outputPath, PosixFileAttributeView.class);
        var stagedPosix = Files.getFileAttributeView(staging, PosixFileAttributeView.class);
        if (posix != null && stagedPosix != null)
        {
            var attributes = posix.readAttributes();
            bestEffort("group", () -> { //$NON-NLS-1$
                if (!attributes.group().equals(stagedPosix.readAttributes().group()))
                {
                    stagedPosix.setGroup(attributes.group());
                }
            }, staging);
            bestEffort("permissions", () -> stagedPosix.setPermissions(attributes.permissions()), staging); //$NON-NLS-1$
        }
        var acl = Files.getFileAttributeView(outputPath, AclFileAttributeView.class);
        var stagedAcl = Files.getFileAttributeView(staging, AclFileAttributeView.class);
        if (acl != null && stagedAcl != null)
        {
            bestEffort("acl", () -> stagedAcl.setAcl(acl.getAcl()), staging); //$NON-NLS-1$
        }
    }

    private void bestEffort(String attribute, AccessCopy copy, Path staging) throws IOException
    {
        try
        {
            support.copyAccess(attribute, copy);
        }
        catch (IOException failure)
        {
            if (!notPermitted(failure))
            {
                throw failure;
            }
            Log.warning("export_configuration_to_xml: " + attribute //$NON-NLS-1$
                + " of the previous outputPath is not copied to " + staging + ": " //$NON-NLS-1$ //$NON-NLS-2$
                + PlatformFailures.describe(failure));
        }
    }

    /** EACCES maps to AccessDeniedException; EPERM (operation not permitted) to a plain FileSystemException. */
    static boolean notPermitted(IOException failure)
    {
        if (failure instanceof AccessDeniedException)
        {
            return true;
        }
        String reason = failure instanceof FileSystemException fs ? fs.getReason() : null;
        return reason != null && reason.toLowerCase(Locale.ROOT).contains("not permitted"); //$NON-NLS-1$
    }
}
