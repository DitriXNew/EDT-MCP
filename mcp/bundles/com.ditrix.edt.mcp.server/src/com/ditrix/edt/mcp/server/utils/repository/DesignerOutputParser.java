/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.repository;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.SecretScrubber;

/**
 * Classifies a Designer batch launch by its exit code and its English messages. Every launch runs with {@code /L en},
 * so there are no Russian message patterns here: a line in another language is an unknown line, and an unknown line
 * never reads as success. Object names inside messages are data in the configuration language and are matched
 * through the bilingual type tokens of {@link MetadataTypeUtils}.
 */
final class DesignerOutputParser
{
    private static final String DESIGNER_EXITED_WITH_CODE = "Designer exited with code "; //$NON-NLS-1$

    /** At most this many unknown lines are kept in an outcome. */
    static final int MAX_LINES = 50;

    /*
     * Each known message must be the whole line (stripped), with at most trailing punctuation: a longer line that only
     * contains one, such as "Error: ... Object is not changed ... failed", is an unknown line.
     */

    /** {@code Object is locked for editing by another user: Справочник.Справочник1 (admin)}. */
    private static final Pattern LOCKED_BY_OTHER = Pattern.compile(
        "Object is locked for editing by another user:\\s*(\\S+?)\\s*\\(((?:[^()]++|\\([^()]*+\\))*+)\\)[.;!]?"); //$NON-NLS-1$

    /** {@code Object is not changed}, optionally followed by one object address: {@code : Catalog.Products}. */
    private static final Pattern NOT_CHANGED = Pattern.compile("Object is not changed(?::\\s*[^\\s:]+)?[.;!]?"); //$NON-NLS-1$

    private static final Pattern INFOBASE_BUSY = Pattern.compile("Error locking infobase for configuration[.;!]?"); //$NON-NLS-1$

    private DesignerOutputParser()
    {
    }

    /**
     * @param exitCode the process exit code
     * @param timedOut whether the launch was stopped on time-out
     * @param log the {@code /Out} log text, {@code null} when Designer left none
     * @param logCut whether the log was larger than the reader takes
     * @param processOutput stdout and stderr together, may be empty
     * @param scrubber removes credentials from every text kept in the outcome
     * @return the outcome
     */
    static DesignerOutcome parse(int exitCode, boolean timedOut, String log, boolean logCut, String processOutput,
        SecretScrubber scrubber)
    {
        Scan scan = new Scan();
        for (String line : lines(log, logCut, processOutput, scrubber))
        {
            scan.accept(line, scrubber);
        }
        Verdict verdict = verdict(exitCode, timedOut, log, logCut, scan);
        return new DesignerOutcome(verdict.status(), exitCode, timedOut, scan.locked, scan.notChanged,
            scan.infobaseBusy, scan.unknown, verdict.reason());
    }

    /** The status of a launch and why. */
    private record Verdict(DesignerOutcome.Status status, String reason)
    {
    }

    /** What the lines of a launch reported: locked objects, known messages and the unknown lines. */
    private static final class Scan
    {
        private final List<DesignerOutcome.LockedObject> locked = new ArrayList<>();
        private final List<String> unknown = new ArrayList<>();
        private boolean notChanged;
        private boolean infobaseBusy;
        private int unknownCount;

        void accept(String line, SecretScrubber scrubber)
        {
            Matcher matcher = LOCKED_BY_OTHER.matcher(line);
            if (matcher.matches())
            {
                String name = scrubber.scrub(matcher.group(1));
                locked.add(new DesignerOutcome.LockedObject(name, MetadataTypeUtils.normalizeFqn(name),
                    scrubber.scrub(matcher.group(2))));
            }
            else if (NOT_CHANGED.matcher(line).matches())
            {
                notChanged = true;
            }
            else if (INFOBASE_BUSY.matcher(line).matches())
            {
                infobaseBusy = true;
            }
            else
            {
                unknownCount++;
                if (unknown.size() < MAX_LINES)
                {
                    unknown.add(line);
                }
            }
        }
    }

    private static Verdict verdict(int exitCode, boolean timedOut, String log, boolean logCut, Scan scan)
    {
        if (timedOut)
        {
            return new Verdict(DesignerOutcome.Status.UNKNOWN,
                "Designer ran past its time limit and was stopped, together with any Designer child process that " //$NON-NLS-1$
                + "may have been running; the repository may have been changed in part."); //$NON-NLS-1$
        }
        if (log == null)
        {
            return new Verdict(DesignerOutcome.Status.UNKNOWN,
                DESIGNER_EXITED_WITH_CODE + exitCode + " and left no output log, so its result cannot " //$NON-NLS-1$
                + "be confirmed."); //$NON-NLS-1$
        }
        if (logCut)
        {
            return new Verdict(DesignerOutcome.Status.UNKNOWN,
                "The Designer output log is larger than the reader takes, so its result cannot be confirmed."); //$NON-NLS-1$
        }
        if (scan.unknownCount > 0)
        {
            return new Verdict(DesignerOutcome.Status.UNKNOWN,
                DESIGNER_EXITED_WITH_CODE + exitCode + " and printed " + scan.unknownCount //$NON-NLS-1$
                + " line(s) that match no known English message, so its result cannot be confirmed."); //$NON-NLS-1$
        }
        if (exitCode == 0)
        {
            return exitZeroVerdict(scan);
        }
        if (!scan.locked.isEmpty() || scan.infobaseBusy || scan.notChanged)
        {
            return new Verdict(DesignerOutcome.Status.FAILED,
                failureReason(exitCode, scan.locked.size(), scan.infobaseBusy, scan.notChanged));
        }
        return new Verdict(DesignerOutcome.Status.UNKNOWN,
            DESIGNER_EXITED_WITH_CODE + exitCode + " without a message, so its result cannot be " //$NON-NLS-1$
            + "confirmed."); //$NON-NLS-1$
    }

    /** A clean exit with every line known: success, unless a line reported a failure. */
    private static Verdict exitZeroVerdict(Scan scan)
    {
        if (!scan.locked.isEmpty() || scan.infobaseBusy)
        {
            return new Verdict(DesignerOutcome.Status.UNKNOWN,
                "Designer exited with code 0 but reported a failure, so its result cannot be confirmed."); //$NON-NLS-1$
        }
        return new Verdict(DesignerOutcome.Status.SUCCEEDED,
            scan.notChanged ? "Designer reported that the object is not changed." //$NON-NLS-1$
                : "Designer exited with code 0."); //$NON-NLS-1$
    }

    /**
     * The outcome of a launch whose process was started but whose result could not be read.
     *
     * @param detail the scrubbed description of the failure
     * @return an {@link DesignerOutcome.Status#UNKNOWN} outcome
     */
    static DesignerOutcome startedButUnread(String detail)
    {
        return startedButUnread(detail, false);
    }

    /**
     * @param detail the scrubbed failure
     * @param childMayRun whether waiting failed with the parent gone, so that a child of it could have outlived the
     *     launch (it was stopped if it was seen, but it may not have been seen)
     */
    static DesignerOutcome startedButUnread(String detail, boolean childMayRun)
    {
        return new DesignerOutcome(DesignerOutcome.Status.UNKNOWN, -1, false, List.of(), false, false, List.of(),
            "Designer was started, but its result could not be read (" + detail + "); the repository may have " //$NON-NLS-1$ //$NON-NLS-2$
                + "been changed, so read its state again before the next change." //$NON-NLS-1$
                + (childMayRun ? " A Designer child process may still be running; the repository state is unknown." //$NON-NLS-1$
                    : ""));
    }

    private static String failureReason(int exitCode, int lockedCount, boolean infobaseBusy, boolean notChanged)
    {
        StringBuilder reason = new StringBuilder(DESIGNER_EXITED_WITH_CODE).append(exitCode).append(':');
        if (infobaseBusy)
        {
            reason.append(" the repository infobase is open in another Designer session;"); //$NON-NLS-1$
        }
        if (lockedCount > 0)
        {
            reason.append(' ').append(lockedCount).append(" object(s) are locked by another user;"); //$NON-NLS-1$
        }
        if (notChanged)
        {
            reason.append(" the object is not changed;"); //$NON-NLS-1$
        }
        reason.setLength(reason.length() - 1);
        return reason.append('.').toString();
    }

    /**
     * The non-blank lines, each scrubbed as read: the scrub runs on the original line, before any whitespace is
     * stripped, so a credential with leading or trailing blanks is still found at a line boundary.
     */
    private static List<String> lines(String log, boolean logCut, String processOutput, SecretScrubber scrubber)
    {
        List<String> lines = new ArrayList<>();
        String[] texts = {log, processOutput};
        for (int t = 0; t < texts.length; t++)
        {
            String text = texts[t];
            if (text == null)
            {
                continue;
            }
            boolean isLog = t == 0;
            String[] parts = text.split("\\R"); //$NON-NLS-1$
            for (int i = 0; i < parts.length; i++)
            {
                // The last line of a cut log may end inside a credential: guard against a secret cut in two.
                boolean tail = logCut && isLog && i == parts.length - 1;
                String stripped = scrubbed(parts[i], tail, scrubber);
                if (!stripped.isEmpty())
                {
                    lines.add(stripped);
                }
            }
        }
        return lines;
    }

    /** A line scrubbed (a cut log's last line as a possibly cut tail) and stripped, without a leading BOM. */
    private static String scrubbed(String line, boolean tail, SecretScrubber scrubber)
    {
        String stripped = (tail ? scrubber.scrubCutTail(line) : scrubber.scrub(line)).strip();
        if (!stripped.isEmpty() && stripped.charAt(0) == '\uFEFF')
        {
            stripped = stripped.substring(1).strip();
        }
        return stripped;
    }
}
