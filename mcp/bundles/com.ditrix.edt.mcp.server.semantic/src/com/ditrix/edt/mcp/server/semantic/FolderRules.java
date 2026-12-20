// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Folder setting lines: {@code +:path} (or a bare path) names folders to index, {@code -:pattern}
 * ignores files and folders. Wildcards follow .gitignore: {@code *}, {@code ?}, {@code [abc]},
 * {@code **}; a pattern without a slash matches a name at any depth, a trailing slash only a folder.
 */
final class FolderRules {
    static final String INCLUDE = "+:";
    static final String IGNORE = "-:";
    private static final boolean WINDOWS = java.io.File.separatorChar == '\\';

    /** A folder line; {@code below} selects folders up to {@code depth} levels under {@code base} when the line has wildcards. */
    record Include(String line, String base, Pattern below, int depth) {
        boolean wildcard() { return below != null; }
    }

    /** An ignore line: an absolute pattern matches absolute paths, a relative one paths below an indexed folder. */
    record Ignore(String line, Pattern pattern, boolean absolute, boolean directoryOnly) {
        boolean matches(String path, boolean directory) {
            return (directory || !directoryOnly) && pattern.matcher(path).matches();
        }
    }

    final List<Include> includes;
    final List<Ignore> ignores;

    private FolderRules(List<Include> includes, List<Ignore> ignores) {
        this.includes = List.copyOf(includes);
        this.ignores = List.copyOf(ignores);
    }

    static FolderRules parse(List<String> lines) {
        var includes = new ArrayList<Include>();
        var ignores = new ArrayList<Ignore>();
        for (String raw : lines) {
            String line = raw.strip();
            if (line.isEmpty()) { continue; }
            if (line.startsWith(IGNORE)) {
                String pattern = line.substring(IGNORE.length()).strip();
                if (!pattern.isEmpty()) { ignores.add(ignore(line, pattern)); }
            } else {
                String path = line.startsWith(INCLUDE) ? line.substring(INCLUDE.length()).strip() : line;
                if (!path.isEmpty()) { includes.add(include(line, path)); }
            }
        }
        return new FolderRules(includes, ignores);
    }

    /** Settings store lines joined by the path separator; on Unix that is ':' and splits a "+:"/"-:" prefix. */
    static List<String> split(String stored) {
        var out = new ArrayList<String>();
        String[] parts = stored.split(Pattern.quote(java.io.File.pathSeparator), -1);
        int i = 0;
        while (i < parts.length) {
            String part = parts[i].strip();
            if ((part.equals("+") || part.equals("-")) && i + 1 < parts.length && ":".equals(java.io.File.pathSeparator)) {
                i++;
                part = part + ":" + parts[i].strip();
            }
            if (!part.isEmpty()) { out.add(part); }
            i++;
        }
        return out;
    }

    /** The stored lines one per line, each "+:"/"-:" prefix kept whole even where ':' is the path separator. */
    static String editorText(String stored) {
        return String.join("\n", split(stored));
    }

    private static Include include(String line, String path) {
        String[] segments = separators(path).split("/", -1);
        int first = -1;
        for (int i = 0; i < segments.length; i++) {
            if (wildcard(segments[i])) { first = i; break; }
        }
        if (first < 0) { return new Include(line, path, null, 0); }
        String base = String.join("/", java.util.Arrays.copyOfRange(segments, 0, first));
        if (base.isEmpty() && path.startsWith("/")) { base = "/"; }
        // The base is a literal path: off Windows its glob escapes are decoded.
        if (!WINDOWS) { base = base.replaceAll("\\\\(.)", "$1"); }
        // "D:" alone is drive-relative; a wildcard right under a drive root keeps the root.
        if (base.matches("[A-Za-z]:")) { base += "/"; }
        String rest = String.join("/", java.util.Arrays.copyOfRange(segments, first, segments.length));
        while (rest.endsWith("/")) { rest = rest.substring(0, rest.length() - 1); }
        return new Include(line, base, compile(regex(rest)), rest.contains("**") ? Integer.MAX_VALUE : rest.split("/").length);
    }

    private static Ignore ignore(String line, String pattern) {
        String p = separators(pattern);
        boolean directoryOnly = p.endsWith("/");
        while (p.length() > 1 && p.endsWith("/")) { p = p.substring(0, p.length() - 1); }
        boolean absolute = absolute(p);
        boolean anchored = absolute || p.contains("/");
        if (!absolute && p.startsWith("/")) { p = p.substring(1); }
        return new Ignore(line, compile((anchored ? "" : "(?:.*/)?") + regex(p)), absolute, directoryOnly);
    }

    private static boolean absolute(String p) {
        if (p.matches("[A-Za-z]:/.*") || p.startsWith("//")) { return true; }
        if (WINDOWS || !p.startsWith("/")) { return false; }
        // On Unix a leading slash is an absolute path when its first folder exists; otherwise it anchors, as in .gitignore.
        String first = p.substring(1).split("/", 2)[0];
        return !first.isEmpty() && !wildcard(first) && java.nio.file.Files.isDirectory(Path.of("/", first));
    }

    static boolean wildcard(String text) {
        return text.indexOf('*') >= 0 || text.indexOf('?') >= 0 || text.indexOf('[') >= 0;
    }

    private static Pattern compile(String regex) {
        return Pattern.compile(regex, WINDOWS ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : 0);
    }

    /** A backslash separates folders on Windows; elsewhere it escapes the next character, as in .gitignore. */
    static String separators(String path) {
        return WINDOWS ? path.replace('\\', '/') : path;
    }

    /** .gitignore glob to a regex over '/'-separated paths. */
    static String regex(String glob) {
        return regex(glob, !WINDOWS);
    }

    /** {@code escapes}: a backslash makes the next character literal, inside a class too. */
    static String regex(String glob, boolean escapes) {
        var out = new StringBuilder();
        int n = glob.length();
        int i = 0;
        while (i < n) {
            char c = glob.charAt(i);
            if (escapes && c == '\\' && i + 1 < n) {
                out.append(Pattern.quote(String.valueOf(glob.charAt(i + 1))));
                i += 2;
            } else if (c == '*') {
                i = appendStar(out, glob, i);
            } else if (c == '?') {
                out.append("[^/]");
                i++;
            } else if (c == '[') {
                i = appendClass(out, glob, i, escapes);
            } else {
                out.append(Pattern.quote(String.valueOf(c)));
                i++;
            }
        }
        return out.toString();
    }

    // Appends the '*' or '**' wildcard at index i; returns the index after it.
    private static int appendStar(StringBuilder out, String glob, int i) {
        int n = glob.length();
        boolean twin = i + 1 < n && glob.charAt(i + 1) == '*';
        boolean segmentStart = i == 0 || glob.charAt(i - 1) == '/';
        if (twin && segmentStart && i + 2 == n) {
            out.append(".*");
            return i + 2;
        }
        if (twin && segmentStart && glob.charAt(i + 2) == '/') {
            out.append("(?:.*/)?");
            return i + 3;
        }
        out.append("[^/]*");
        return i + (twin ? 2 : 1);
    }

    // Appends the bracket class that opens at index open, or a literal '[' when it never closes; returns the index after it.
    private static int appendClass(StringBuilder out, String glob, int open, boolean escapes) {
        int n = glob.length();
        int start = open + 1;
        boolean negated = start < n && (glob.charAt(start) == '!' || glob.charAt(start) == '^');
        if (negated) { start++; }
        // The first member may be ']'; it is then a literal, as in .gitignore.
        int close = start < n && glob.charAt(start) == ']' ? start + 1 : start;
        while (close < n && glob.charAt(close) != ']') { close += escapes && glob.charAt(close) == '\\' ? 2 : 1; }
        if (close >= n) { out.append("\\["); return open + 1; }
        // A class never matches '/'; members other than letters, digits and a range '-' are literals.
        out.append("(?!/)[").append(negated ? "^" : "");
        appendClassMembers(out, glob, start, close, escapes);
        out.append(']');
        return close + 1;
    }

    private static void appendClassMembers(StringBuilder out, String glob, int start, int close, boolean escapes) {
        int k = start;
        while (k < close) {
            char m = glob.charAt(k);
            // An escaped member is a literal, so an escaped '-' is never a range.
            if (escapes && m == '\\' && k + 1 < close) {
                k++;
                m = glob.charAt(k);
                out.append(Character.isLetterOrDigit(m) ? String.valueOf(m) : "\\" + m);
            } else {
                boolean range = m == '-' && k > start && k + 1 < close;
                out.append(range || Character.isLetterOrDigit(m) ? String.valueOf(m) : "\\" + m);
            }
            k++;
        }
    }

    /** The ignore line that excludes {@code entry} below {@code root}, or null. */
    String ignoredBy(Path root, Path entry, boolean directory) {
        String relative = separators(root.relativize(entry).toString());
        String absolute = separators(entry.toString());
        for (Ignore ignore : ignores) {
            if (ignore.absolute() ? ignore.matches(absolute, directory) : !relative.isEmpty() && ignore.matches(relative, directory)) {
                return ignore.line();
            }
        }
        return null;
    }

    /** The absolute ignore line that excludes an indexed folder itself or one of its parents, or null. */
    String rootIgnoredBy(Path root) {
        for (Path p = root; p != null; p = p.getParent()) {
            String absolute = separators(p.toString());
            for (Ignore ignore : ignores) {
                if (ignore.absolute() && ignore.matches(absolute, true)) { return ignore.line(); }
            }
        }
        return null;
    }
}
