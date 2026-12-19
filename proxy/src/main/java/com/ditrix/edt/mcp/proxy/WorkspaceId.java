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
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The name a workspace is selected by without saying where it lives: the last segment of its folder, {@code ~},
 * and the first four hex digits of the SHA-256 of its normalised location - {@code edt-main~2120}. It is computed
 * from the string alone, as the proxy derives it from an older plugin's location. The only transformations, each
 * mapping spellings of ONE folder to one string:
 * <ul>
 * <li>a Windows location (known by its root, {@link #isWindowsLocation}): case folding, {@code /} to {@code \},
 * trailing {@code \} removed;</li>
 * <li>any other location: trailing {@code /} removed; {@code \} is a filename character.</li>
 * </ul>
 * Nothing else: no whitespace trimming, no Unicode normalisation. Runs of separators and {@code .} segments are left
 * as they are - the plugin passes Eclipse's canonical {@code IPath.toOSString()}, which has none. A {@code null} or
 * blank string names no folder and has no id.
 */
public final class WorkspaceId
{
    private static final Pattern DRIVE = Pattern.compile("^[A-Za-z]:"); //$NON-NLS-1$
    /** A drive followed by a separator or the end, or a UNC or {@code \\?\} / {@code \\.\} prefix. */
    private static final Pattern WINDOWS_ROOT = Pattern.compile("^(?:[A-Za-z]:(?:[\\\\/]|$)|\\\\\\\\)"); //$NON-NLS-1$
    private static final String NO_SEGMENT = "workspace"; //$NON-NLS-1$
    private static final char[] HEX = "0123456789abcdef".toCharArray(); //$NON-NLS-1$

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
        String path = location;
        boolean windows = isWindowsLocation(path);
        if (windows)
        {
            path = path.replace('/', '\\').toLowerCase(Locale.ROOT);
        }
        char separator = windows ? '\\' : '/';
        path = withoutTrailingSeparators(path, separator);
        String segment = path.substring(path.lastIndexOf(separator) + 1);
        if (segment.isEmpty() || DRIVE.matcher(segment).matches())
        {
            segment = NO_SEGMENT;
        }
        return segment + '~' + hash(path);
    }

    private static String withoutTrailingSeparators(String path, char separator)
    {
        int end = path.length();
        while (end > 1 && path.charAt(end - 1) == separator)
        {
            end--;
        }
        return path.substring(0, end);
    }

    private static String hash(String path)
    {
        try
        {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(path.getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
            return new String(new char[] { HEX[(digest[0] >> 4) & 0xF], HEX[digest[0] & 0xF],
                HEX[(digest[1] >> 4) & 0xF], HEX[digest[1] & 0xF] });
        }
        catch (NoSuchAlgorithmException e)
        {
            // Every Java platform must provide SHA-256.
            throw new IllegalStateException(e);
        }
    }
}
