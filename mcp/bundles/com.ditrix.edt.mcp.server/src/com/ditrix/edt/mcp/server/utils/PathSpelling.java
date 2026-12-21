/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.io.File;
import java.util.Locale;
import java.util.Set;

/**
 * Judges a caller's path by its spelling alone, before any filesystem or workspace call: a project-relative
 * address stays relative and inside the project, and a network share or device path is recognised without
 * being opened.
 */
public final class PathSpelling
{
    private static final boolean WINDOWS = File.separatorChar == '\\';

    private static final Set<String> RESERVED_DEVICES = Set.of("CON", "PRN", "AUX", "NUL", "CONIN$", "CONOUT$", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        "COM0", "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$ //$NON-NLS-10$
        "LPT0", "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$ //$NON-NLS-10$
        "COM\u00B9", "COM\u00B2", "COM\u00B3", "LPT\u00B9", "LPT\u00B2", "LPT\u00B3"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$

    private PathSpelling()
    {
    }

    /**
     * Why {@code value} is not a usable project-relative address, or {@code null} when it is one. Refused: control
     * characters; an absolute form (a drive, a leading {@code /} or {@code \}, a network share, a {@code \\?\} or
     * {@code \\.\} device path, a URI); a {@code :} anywhere; a segment of only dots and spaces ({@code ..}); and,
     * on Windows, a reserved device name. Both separators count. No filesystem or workspace call is made.
     *
     * @param value the caller's path
     * @param parameter the parameter name, for the message
     * @return the reason, naming the parameter and the value, or {@code null}
     */
    public static String relativeProblem(String value, String parameter)
    {
        return relativeProblem(value, parameter, WINDOWS);
    }

    static String relativeProblem(String value, String parameter, boolean windows)
    {
        String rule = relativeRule(value, windows, PROJECT_RELATIVE);
        return rule == null ? null : parameter + ' ' + rule + ": '" + display(value) + '\''; //$NON-NLS-1$
    }

    private static final String PROJECT_RELATIVE = "must be relative to the project's source folder, not an " //$NON-NLS-1$
        + "absolute path, a network share, a device path or a URI"; //$NON-NLS-1$

    static final String ROOT_RELATIVE = "must be '<root>/<relative path>', not an absolute path, a " //$NON-NLS-1$
        + "home-relative path, a network share, a device path or a URI"; //$NON-NLS-1$

    /**
     * Why {@code value} is not a usable {@code <root>/<relative path>} spelling, or {@code null}: the
     * {@link #relativeProblem} rules, plus a leading {@code ~}. Names no parameter; the caller words the refusal.
     *
     * @param value the caller's value
     * @return the rule it breaks, or {@code null}
     */
    public static String rootRelativeRule(String value)
    {
        return rootRelativeRule(value, WINDOWS);
    }

    static String rootRelativeRule(String value, boolean windows)
    {
        if (!value.isEmpty() && value.charAt(0) == '~')
        {
            return ROOT_RELATIVE;
        }
        String rule = relativeRule(value, windows, ROOT_RELATIVE);
        if (rule == null && windows)
        {
            // Windows drops a trailing dot or space, so 'a.' would name the file 'a'.
            for (String segment : value.split("[/\\\\]", -1)) //$NON-NLS-1$
            {
                if (!".".equals(segment) && (segment.endsWith(".") || segment.endsWith(" "))) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                {
                    return "must not end a name with a dot or a space"; //$NON-NLS-1$
                }
            }
        }
        return rule;
    }

    private static String relativeRule(String value, boolean windows, String absoluteRule)
    {
        if (value.isEmpty())
        {
            return "must not be empty"; //$NON-NLS-1$
        }
        // The absolute rule first: its refusal never echoes the value.
        if (isSeparator(value.charAt(0)) || hasDrive(value) || hasScheme(value))
        {
            return absoluteRule;
        }
        for (int i = 0; i < value.length(); i++)
        {
            if (isControl(value.charAt(i)))
            {
                return "must not contain control characters"; //$NON-NLS-1$
            }
        }
        if (value.indexOf(':') >= 0)
        {
            return "must not contain ':'"; //$NON-NLS-1$
        }
        for (String segment : value.split("[/\\\\]", -1)) //$NON-NLS-1$
        {
            if (!segment.isEmpty() && isDotsOnly(segment))
            {
                return "must not contain '..' or other dots-only segments"; //$NON-NLS-1$
            }
            if (windows && isReservedDevice(segment))
            {
                return "must not name a reserved device such as CON, NUL or COM1"; //$NON-NLS-1$
            }
        }
        return null;
    }

    /**
     * Whether {@code value} names a network share or a device by its spelling: two leading separators of either
     * kind ({@code \\host\share}, {@code //host/share}, {@code \\?\...}, {@code \\.\pipe\x}) or the NT prefix
     * {@code \??\}. Opening such a path can reach the network; this test touches nothing.
     *
     * @param value the caller's path
     * @return whether the path is a network share or a device path
     */
    public static boolean isNetworkOrDevice(String value)
    {
        if (value == null || value.length() < 2 || !isSeparator(value.charAt(0)))
        {
            return false;
        }
        return isSeparator(value.charAt(1))
            || (value.length() >= 4 && value.charAt(1) == '?' && value.charAt(2) == '?' && isSeparator(value.charAt(3)));
    }

    /**
     * Whether {@code name} can be one path segment: non-empty, without a separator, {@code :} or control character,
     * and not made of dots and spaces only. For names that a resolver joins into a path.
     *
     * @param name the candidate segment
     * @return whether it is a single, ordinary segment
     */
    public static boolean isNameSegment(String name)
    {
        if (name == null || name.isEmpty() || ".".equals(name) || isDotsOnly(name)) //$NON-NLS-1$
        {
            return false;
        }
        for (int i = 0; i < name.length(); i++)
        {
            char c = name.charAt(i);
            if (isSeparator(c) || c == ':' || isControl(c))
            {
                return false;
            }
        }
        return true;
    }

    private static boolean isSeparator(char c)
    {
        return c == '/' || c == '\\';
    }

    private static boolean isControl(char c)
    {
        return c < 0x20 || c == 0x7F;
    }

    private static boolean hasDrive(String value)
    {
        return value.length() >= 2 && value.charAt(1) == ':' && Character.isLetter(value.charAt(0));
    }

    /** A URI scheme ({@code file:}, {@code platform:}): letters, digits, '+', '-' or '.' before the first ':'. */
    private static boolean hasScheme(String value)
    {
        int colon = value.indexOf(':');
        if (colon < 2)
        {
            return false;
        }
        for (int i = 0; i < colon; i++)
        {
            char c = value.charAt(i);
            if (!(Character.isLetterOrDigit(c) || c == '+' || c == '-' || c == '.'))
            {
                return false;
            }
        }
        return Character.isLetter(value.charAt(0));
    }

    /** Windows drops trailing dots and spaces, so {@code ". ."} and {@code "..."} may climb as {@code ".."} does. */
    private static boolean isDotsOnly(String segment)
    {
        boolean dot = false;
        for (int i = 0; i < segment.length(); i++)
        {
            char c = segment.charAt(i);
            if (c == '.')
            {
                dot = true;
            }
            else if (c != ' ')
            {
                return false;
            }
        }
        return dot && !".".equals(segment); //$NON-NLS-1$
    }

    static boolean isReservedDevice(String segment)
    {
        int dot = segment.indexOf('.');
        String stem = (dot >= 0 ? segment.substring(0, dot) : segment).stripTrailing();
        return RESERVED_DEVICES.contains(stem.toUpperCase(Locale.ROOT));
    }

    /** The value with control characters shown as escapes, so a refusal cannot carry them into a log or table. */
    public static String display(String value)
    {
        StringBuilder shown = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++)
        {
            char c = value.charAt(i);
            if (isControl(c))
            {
                shown.append(String.format("\\u%04X", (int)c)); //$NON-NLS-1$
            }
            else
            {
                shown.append(c);
            }
        }
        return shown.toString();
    }
}
