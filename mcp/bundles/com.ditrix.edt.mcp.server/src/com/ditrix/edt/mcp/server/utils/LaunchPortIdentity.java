/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

/** Server identity and concise details from a port conflict message. */
final class LaunchPortIdentity
{
    private LaunchPortIdentity() { }

    /**
     * Cap on the port-conflict detail carried into an error message
     * ({@link #summarizePortConflictText}) — it is quoted inside a single tool error, so a
     * pathological dialog must not turn one failure into a wall of text.
     */
    private static final int MAX_PORT_CONFLICT_DETAIL_CHARS = 400;

    /**
     * Whether {@code detail} quotes {@code serverName} verbatim.
     *
     * @param detail the dialog text (may be {@code null})
     * @param serverName the arm's resolved server name (may be {@code null})
     * @return {@code true} when some quoted segment IS that name
     */
    static boolean namesThisServerExactly(String detail, String serverName)
    {
        if (detail == null || serverName == null || serverName.isEmpty())
        {
            return false;
        }
        for (String quoted : quotedSegments(detail))
        {
            if (quoted.equals(serverName))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Reduces the port-conflict dialog's collected text to one bounded line — EDT renders the
     * header and one "- &lt;port&gt; - &lt;role&gt;" line per busy port, and the caller puts the
     * result inside a single error message.
     *
     * <p>Pure (test seam) and deliberately NOT a parser: the port lines are localized and
     * formatted by EDT, so the text is normalized, not interpreted — nothing here can claim a
     * port number the dialog did not state.
     *
     * @param dialogText the collected dialog text (may be {@code null})
     * @return the one-line summary, or {@code null} when there was nothing readable
     */
    static String summarizePortConflictText(String dialogText)
    {
        if (dialogText == null)
        {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        boolean previousWasBullet = false;
        String[] rawLines = dialogText.split("\n"); //$NON-NLS-1$
        for (int i = 0; i < rawLines.length && sb.length() < MAX_PORT_CONFLICT_DETAIL_CHARS; i++)
        {
            String line = rawLines[i].trim();
            if (line.isEmpty() || LaunchDialogTitles.isPortConflictTitle(line))
            {
                continue;
            }
            // EDT renders one "- <port> - <role>" bullet per busy port. Flattened to a single
            // line the bullet dashes read as sentence dashes, so the leading marker is dropped
            // and consecutive bullets are separated by "; " — the ports stay countable inside
            // one line of an error message.
            boolean bullet = line.startsWith("-"); //$NON-NLS-1$
            line = bullet ? line.substring(1).trim() : line;
            if (!line.isEmpty())
            {
                previousWasBullet = appendDetail(sb, previousWasBullet, bullet, line);
            }
        }
        if (sb.length() > MAX_PORT_CONFLICT_DETAIL_CHARS)
        {
            sb.setLength(MAX_PORT_CONFLICT_DETAIL_CHARS);
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    static boolean appendDetail(StringBuilder sb, boolean previousWasBullet, boolean bullet, String line)
    {
        if (sb.length() > 0)
        {
            sb.append(previousWasBullet && bullet ? "; " : " "); //$NON-NLS-1$ //$NON-NLS-2$
        }
        sb.append(line);
        return bullet;
    }

    /**
     * The open windows a port-conflict event belongs to.
     *
     * <p>The modal names the SERVER ("Standalone server for <em>X</em>"), not the infobase, so it
     * cannot be attributed the way the external-changes modal is. But EDT derives that server name
     * FROM the infobase, so a window whose infobase the dialog text mentions is demonstrably about
     * this server — those windows, and only those, get the event. Otherwise a concurrent operation
     * on a DIFFERENT standalone server would be reported as failed (or as re-addressed) by an event
     * that had nothing to do with it.
     *
     * <p>When nothing matches — an unreadable dialog, or a caller that could not resolve its own
     * infobase name — the event goes to every open window: an unattributable conflict still has to
     * explain SOMEONE's failure, and a call that did not fail never reads the flag.
     *
     * <p>Must be called with {@code LOCK} held; the result is a snapshot.
     */
    /**
     * Pure decision (and test seam): does the port-conflict dialog text name the standalone server
     * OF this infobase?
     *
     * <p>A plain {@code contains} cross-matches overlapping names — a dialog about {@code "Base
     * Copy"} would also claim a window watching {@code "Base"}, and that unrelated operation would
     * then report a failure (or a re-address) that was never its own. EDT names the server
     * {@code "<localized prefix> <infobase>"} and QUOTES it, so the exact test is: some quoted
     * segment either IS the infobase name or ENDS with it after a space. That holds in both shipped
     * locales without hard-coding either prefix.
     *
     * @param detail the dialog text (may be {@code null})
     * @param infobaseName the watching window's infobase (may be {@code null})
     * @return {@code true} when the text demonstrably names this infobase's server
     */
    static boolean namesThisServer(String detail, String infobaseName)
    {
        if (detail == null || infobaseName == null || infobaseName.isEmpty())
        {
            return false;
        }
        for (String quoted : quotedSegments(detail))
        {
            if (quoted.equals(infobaseName) || (quoted.length() > infobaseName.length()
                && quoted.endsWith(infobaseName)
                && quoted.charAt(quoted.length() - infobaseName.length() - 1) == ' '))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Every quoted segment of {@code text}, for each quotation style EDT uses — the same set
     * {@link LaunchDialogText#mentionsQuoted} tests. Never throws.
     */
    static List<String> quotedSegments(String text)
    {
        List<String> segments = new ArrayList<>();
        char[][] pairs = {{'"', '"'}, {'\'', '\''},
            {'\u00AB', '\u00BB'}, {'\u201C', '\u201D'}};
        for (char[] pair : pairs)
        {
            int from = 0;
            int open = text.indexOf(pair[0], from);
            int close = open < 0 ? -1 : text.indexOf(pair[1], open + 1);
            while (open >= 0 && close >= 0)
            {
                segments.add(text.substring(open + 1, close));
                from = close + 1;
                open = text.indexOf(pair[0], from);
                close = open < 0 ? -1 : text.indexOf(pair[1], open + 1);
            }
        }
        return segments;
    }
}
