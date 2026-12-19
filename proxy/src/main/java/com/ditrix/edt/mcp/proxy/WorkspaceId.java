/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

// Mirrors com.ditrix.edt.mcp.server.protocol.WorkspaceId of the EDT plugin, which this module does not compile against.
// Everything but this note and the package line is identical to it; MirroredSourcesTest compares the two files.
package com.ditrix.edt.mcp.proxy;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.regex.Pattern;

/**
 * The name a workspace is selected by without saying where it lives: the last segment of its folder, {@code ~}, and
 * the first eight hex digits of the SHA-256 of the location exactly as given - {@code EDT-main~4347e319}. No
 * spelling is normalised: two folders merged into one id could route a call to the wrong workspace, while one folder
 * split into two ids only refuses a stale selector. One EDT always reports one string (its {@code toOSString()}), so
 * its id is stable. The segment is cosmetic; a {@code null} or blank location has no id.
 */
public final class WorkspaceId
{
    private static final Pattern DRIVE = Pattern.compile("^[A-Za-z]:$"); //$NON-NLS-1$
    /** A drive followed by a separator or the end, or a UNC or {@code \\?\} / {@code \\.\} prefix. */
    private static final Pattern WINDOWS_ROOT = Pattern.compile("^(?:[A-Za-z]:(?:[\\\\/]|$)|\\\\\\\\)"); //$NON-NLS-1$
    private static final String NO_SEGMENT = "workspace"; //$NON-NLS-1$
    private static final char[] HEX = "0123456789abcdef".toCharArray(); //$NON-NLS-1$
    private static final int HASH_BYTES = 4;

    private WorkspaceId()
    {
    }

    /**
     * @param location an absolute location
     * @return whether its root is a Windows one; a location starting with {@code /}, or with no root, is not
     */
    public static boolean isWindowsLocation(String location)
    {
        return location != null && WINDOWS_ROOT.matcher(location).lookingAt();
    }

    /**
     * @param location the workspace folder as an OS path, as {@code IPath.toOSString()} spells it
     * @return its id, or {@code null} for a {@code null} or blank location
     */
    public static String of(String location)
    {
        if (location == null || location.isBlank())
        {
            return null;
        }
        return lastSegment(location) + '~' + hash(location);
    }

    /** The last non-empty segment as written; a Windows location also splits on {@code \}. A root has none. */
    private static String lastSegment(String location)
    {
        boolean windows = isWindowsLocation(location);
        int end = location.length();
        while (end > 0 && isSeparator(location.charAt(end - 1), windows))
        {
            end--;
        }
        int start = end;
        while (start > 0 && !isSeparator(location.charAt(start - 1), windows))
        {
            start--;
        }
        String segment = location.substring(start, end);
        return segment.isEmpty() || windows && DRIVE.matcher(segment).matches() ? NO_SEGMENT : segment;
    }

    private static boolean isSeparator(char c, boolean windows)
    {
        return c == '/' || windows && c == '\\';
    }

    private static String hash(String location)
    {
        try
        {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(location.getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
            char[] hex = new char[HASH_BYTES * 2];
            for (int i = 0; i < HASH_BYTES; i++)
            {
                hex[2 * i] = HEX[(digest[i] >> 4) & 0xF];
                hex[2 * i + 1] = HEX[digest[i] & 0xF];
            }
            return new String(hex);
        }
        catch (NoSuchAlgorithmException e)
        {
            // Every Java platform must provide SHA-256.
            throw new IllegalStateException(e);
        }
    }
}
