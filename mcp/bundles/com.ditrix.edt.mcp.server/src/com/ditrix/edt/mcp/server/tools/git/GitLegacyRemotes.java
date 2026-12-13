/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;


/** Checks the remotes/ and branches/ files that Git reads outside the config. */
final class GitLegacyRemotes
{
    private GitLegacyRemotes()
    {
    }

    /**
     * git's LEGACY per-remote files, relative to the COMMON directory - not to the git directory,
     * which is a different place in a linked worktree and which git ignores there (see
     * {@link GitCommonDirectory}). Not configuration: {@code remotes/<name>} carries {@code URL:}
     * lines, {@code branches/<name>} a bare URL, and {@code git remote get-url} prints either
     * verbatim while JGit's config knows nothing of them.
     */
    private static final String LEGACY_REMOTES_DIRECTORY = "remotes"; //$NON-NLS-1$

    /** The one of those two whose format ends a URL at {@code #} and reads the tail as a HEAD. */
    private static final String LEGACY_BRANCHES_DIRECTORY = "branches"; //$NON-NLS-1$

    private static final List<String> LEGACY_REMOTE_DIRECTORIES =
        List.of(LEGACY_REMOTES_DIRECTORY, LEGACY_BRANCHES_DIRECTORY);

    /**
     * The three line keys git recognises in a {@code remotes/} file, spelled as it spells them -
     * the match is case-SENSITIVE and anchored at the start of the line, which is what was measured:
     * {@code url:}, {@code Url:}, an indented key and {@code URL :} all yield no address at all.
     */
    private static final List<String> LEGACY_REMOTE_KEYS =
        List.of("URL:", "Push:", "Pull:"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    /** Most legacy files read per directory; beyond that the directory is refused, not walked. */
    private static final int MAX_LEGACY_REMOTE_FILES = 256;

    /** Most bytes read from one legacy file; a genuine one is a line or two. */
    private static final int MAX_LEGACY_REMOTE_BYTES = 64 * 1024;

    /**
     * Judges git's LEGACY per-remote files, {@code $GIT_COMMON_DIR/remotes/*} and
     * {@code $GIT_COMMON_DIR/branches/*}, which hold a URL and are not configuration at all.
     * <p>
     * The COMMON directory, not the git directory, and the distinction is not pedantry: in a linked
     * worktree those two are different places, and git reads only the first. Measured on git 2.35.1
     * from inside such a worktree - a legacy file in the SHARED directory is printed by
     * {@code git remote get-url} verbatim, credential and all, while the same file in the worktree's
     * own git directory answers {@code No such remote}. Reading both would therefore refuse a
     * repository over a file git never looks at, which is the more expensive mistake of the two
     * (see {@link GitCommonDirectory}).
     * <p>
     * They are still live: {@code git remote get-url <name>} and {@code git remote show -n} print
     * what stands in them, verbatim - measured, credential and all - and JGit's configuration never
     * mentions them. A {@code remotes/} file is judged line by line; a {@code branches/} file holds
     * ONE record and only that one is judged, trimmed at both ends, because that is all git reads
     * from it (measured - a credential on a second line is printed by nothing). Only as much of
     * each format is honoured as it takes to find the value: a {@code remotes/} file carries {@code URL:} / {@code Push:} / {@code Pull:}
     * lines, a {@code branches/} file a bare URL. The key prefix HAS to come off - it ends in a
     * colon, and a colon in front of an {@code @} is exactly what marks a password, so judging the
     * raw line would refuse every legacy file ever written. The prefix is recognised by the KEY,
     * anchored at the start of the line and case-sensitively, with any run of indent after the
     * colon - or none at all: {@code URL:git@github.com:acme/repo.git} is an ordinary, healthy line
     * and demanding a space after the colon left the key on it, whose colon then read as the
     * password marker in front of the {@code @} and refused a working repository. A bare
     * {@code https://...} line matches no key ({@code https:} is not one of the three), so it keeps
     * its scheme and is judged as the URL it is rather than as plain text.
     * <p>
     * Bounded on both sides: at most {@value #MAX_LEGACY_REMOTE_FILES} files per directory and
     * {@value #MAX_LEGACY_REMOTE_BYTES} bytes each, because both are untrusted content in a
     * repository that may have been produced by someone else. Anything larger is refused rather
     * than read - it cannot be shown to be safe, and no genuine file of either kind is that big.
     *
     * @param commonDirectory where the SHARED part of the repository lives
     *            ({@link GitCommonDirectory#directory()}); may be {@code null}
     * @return the refusal message, or {@code null} when these files hold nothing un-printable
     * @throws IOException when a file cannot be read
     */
    static String legacyRemoteRefusal(File commonDirectory) throws IOException
    {
        if (commonDirectory == null)
        {
            return null;
        }
        // KNOWN OVER-REFUSAL, measured and deliberately still here. git resolves a remote name as
        // configuration, then remotes/<name>, then branches/<name>, stopping at the first source
        // that answers (remote.c, remote_get_1): a clean 'origin' in the configuration makes
        // 'git remote get-url origin' print the configured URL while a credential in
        // remotes/origin or branches/origin is printed by nothing, and a valid remotes/x shadows
        // branches/x. This scan judges them all, so a stale legacy file under a name the
        // configuration has taken over refuses commands git would have run.
        //
        // The obvious repair - skip a name a higher-precedence source answers - was written and
        // withdrawn, because it turned this into the opposite defect: JGit's merged chain carries
        // a jgit/config that native git never reads (a clean remote there would shadow a REAL
        // legacy credential), git lower-cases the deprecated dotted [remote.X] where JGit keeps the
        // spelling, and a name must count as answered only once its source is shown to be
        // OPENABLE - a remotes/<name> directory does not shadow a reachable branches/<name>.
        // Getting that right means resolving sources the way git resolves them, with source
        // identity and answered/fell-through state, not adding a skip condition to a flat scan.
        // Tracked separately rather than half-done here.
        for (String directory : LEGACY_REMOTE_DIRECTORIES)
        {
            File parent = new File(commonDirectory, directory);
            if (!parent.isDirectory())
            {
                continue;
            }
            // Streamed, not listed: listFiles() builds one File per entry BEFORE anything can
            // look at how many there are, so a directory stuffed with entries would be paid for
            // in full just to find out it is over the bound. The stream stops at the bound.
            int seen = 0;
            try (DirectoryStream<Path> entries = Files.newDirectoryStream(parent.toPath()))
            {
                for (Path entry : entries)
                {
                    if (++seen > MAX_LEGACY_REMOTE_FILES)
                    {
                        return GitRemoteCheck.unprintableRemoteRefusal(directory,
                            GitUrls.StoredRemoteFlaw.UNMASKABLE_CREDENTIAL, GitRemoteCheck.RemoteSource.LEGACY_FILE);
                    }
                    String refusal = legacyFileRefusal(entry.toFile(), directory);
                    if (refusal != null)
                    {
                        return refusal;
                    }
                }
            }
        }
        return null;
    }

    /**
     * Judges one legacy remote file - its NAME, which {@code git remote} lists, and its CONTENT,
     * which {@code git remote get-url} prints.
     *
     * @param file the file to judge
     * @return the refusal message, or {@code null}
     * @throws IOException when the file cannot be read
     */
    private static String legacyFileRefusal(File file, String directory) throws IOException
    {
        if (!file.isFile())
        {
            return null;
        }
        GitUrls.StoredRemoteFlaw nameFlaw = GitUrls.storedTextFlaw(file.getName());
        if (nameFlaw != null)
        {
            return GitRemoteCheck.unprintableRemoteRefusal(file.getName(), nameFlaw, GitRemoteCheck.RemoteSource.LEGACY_FILE);
        }
        if (file.length() > MAX_LEGACY_REMOTE_BYTES)
        {
            return GitRemoteCheck.unprintableRemoteRefusal(file.getName(),
                GitUrls.StoredRemoteFlaw.UNMASKABLE_CREDENTIAL, GitRemoteCheck.RemoteSource.LEGACY_FILE);
        }
        String content = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        // A branches/ file holds ONE record, and git reads only that one - measured: with a second
        // line carrying a credential, 'git remote get-url' and 'git remote show -n' both print the
        // first URL and the second appears nowhere. Judging the tail would refuse every remote
        // command of a repository over text no command can reach, which is the more expensive
        // mistake. A remotes/ file is different: its URL:/Push:/Pull: lines are all live, so it is
        // read whole.
        String[] lines = content.split("\n"); //$NON-NLS-1$
        int judged = LEGACY_BRANCHES_DIRECTORY.equals(directory) ? Math.min(1, lines.length)
            : lines.length;
        for (int at = 0; at < judged; at++)
        {
            String line = lines[at];
            for (String value : legacyValuesOf(line, directory))
            {
                GitUrls.StoredRemoteFlaw flaw = GitUrls.storedTextFlaw(value);
                if (flaw != null)
                {
                    return GitRemoteCheck.unprintableRemoteRefusal(file.getName(), flaw, GitRemoteCheck.RemoteSource.LEGACY_FILE);
                }
            }
        }
        return null;
    }

    /**
     * Trims a {@code branches/} record the way git trims it - both ends, over git's own whitespace
     * set.
     * <p>
     * Deliberately not {@link String#trim}: that removes every character up to {@code U+0020}, and
     * the vertical tab and form feed were measured NOT to be whitespace to git here (see
     * {@link #isLegacyIndent}). Removing them would delete exactly the control bytes this check
     * refuses on.
     *
     * @param value the record, without its line terminator
     * @return it with git's whitespace removed from both ends
     */
    private static String trimLegacyRecord(String value)
    {
        int from = 0;
        int to = value.length();
        while (from < to && isLegacyWhitespace(value.charAt(from)))
        {
            from++;
        }
        while (to > from && isLegacyWhitespace(value.charAt(to - 1)))
        {
            to--;
        }
        return value.substring(from, to);
    }

    /** The characters git strips around a legacy record - measured, one byte at a time. */
    private static boolean isLegacyWhitespace(char c)
    {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n';
    }

    /**
     * Whether git treats this character as INDENT after a legacy key - measured, one byte at a
     * time, because "whitespace" is not the same set here as anywhere else.
     * <p>
     * Consumed by git (the value comes back clean): space, tab, runs and mixtures of the two, and a
     * carriage return. NOT consumed: vertical tab and form feed - {@code URL:<VT>https://host/r.git}
     * comes back out of {@code git remote get-url} with the byte still on it. Treating those two as
     * indent would delete exactly the control byte this check refuses on, and hand the caller a
     * value git prints with it. So they are left where they are and judged.
     *
     * @param c the character after the key
     * @return {@code true} when git would skip it
     */
    private static boolean isLegacyIndent(char c)
    {
        return c == ' ' || c == '\t' || c == '\r';
    }

    /**
     * The value(s) of one line of a legacy remote file - everything on it that git will use as an
     * address or a ref, each piece judged on its own.
     * <p>
     * The KEY comes off first: {@code URL: } / {@code Push: } / {@code Pull: } in a
     * {@code remotes/} file. It has to, because it ends in a colon, and a colon in front of an
     * {@code @} is exactly what marks a password - the raw line would refuse every legacy file ever
     * written. The key is recognised by NAME, anchored at the start of the line and case-sensitively
     * - one of exactly three - with any run of indent after the colon, or none at all. A space is
     * NOT required, and demanding one was the bug: it left the key on the perfectly ordinary
     * {@code URL:git@github.com:acme/repo.git} and refused a healthy repository. A bare
     * {@code https://host/r.git} line survives on the other half of the same rule - {@code https:}
     * is not one of the three names - so it is still judged as the URL it is.
     * <p>
     * A {@code branches/} file then splits at {@code #}. There that character is NOT a URL
     * fragment: the documented format is {@code <url>#<head>}, and git turns the tail into a REF -
     * measured, {@code https://example.com/r.git#sec:ret@x} produced
     * {@code fatal: invalid refspec 'refs/heads/sec:ret@x:refs/heads/bh'}, the text printed as a
     * refspec with nothing masked. Judging it as a fragment would hand it to the redaction, which
     * never sees a URL there at all. This is not the query/fragment boundary of a URL - that one is
     * about a fragment the redaction DOES mask, and it stays where it is.
     * <p>
     * Nothing is trimmed beyond the line terminator IN A {@code remotes/} FILE. {@link String#trim}
     * removes every character up to {@code U+0020}, so it would eat exactly the control bytes this
     * check exists to catch, before {@link GitUrls#storedTextFlaw} ever saw them; a lone trailing
     * {@code \r} is dropped because that is a line ending, not content.
     * <p>
     * A {@code branches/} record IS trimmed at both ends, over git's own set and not
     * {@link String#trim}'s - see {@link #trimLegacyRecord}. Measured: git ignores a file whose
     * record trims to nothing, and strips spaces, tabs and CRs around a healthy URL, so judging
     * that padding refused a repository over bytes no command prints.
     *
     * @param line one line of the file, terminator included
     * @param directory which legacy directory the file came from
     * @return the pieces to judge
     */
    private static List<String> legacyValuesOf(String line, String directory)
    {
        String value = line.endsWith("\r") ? line.substring(0, line.length() - 1) : line; //$NON-NLS-1$
        // ONLY for remotes/, whose format is 'key: value'. A branches/ file has no keys at all - its
        // line IS the value - so taking a prefix off there removes text git prints, and worse: the
        // thing removed ends in a colon, which is the password marker itself. 'user: sec ret@host'
        // in a branches/ file would lose the very ':' that condemns it and be waved through, while
        // 'git remote get-url' printed it whole. Two formats, two readings.
        if (LEGACY_REMOTES_DIRECTORY.equals(directory))
        {
            return legacyRemoteValues(value);
        }
        if (LEGACY_BRANCHES_DIRECTORY.equals(directory))
        {
            // git TRIMS this record, both ends - measured: a file holding one TAB gives
            // 'No such remote' (trimmed to nothing, the file ignored), and spaces, tabs or CRs
            // around a healthy URL come back off it. Judging the untrimmed text refused a working
            // repository over padding git never looks at. The set is git's own - space, tab, CR,
            // LF - and NOT String.trim(), which would also eat the vertical tab and form feed that
            // isLegacyIndent was measured to leave in place.
            value = trimLegacyRecord(value);
        }
        int head = LEGACY_BRANCHES_DIRECTORY.equals(directory) ? value.indexOf('#') : -1;
        return head < 0 ? List.of(value)
            : List.of(value.substring(0, head), value.substring(head + 1));
    }

    private static List<String> legacyRemoteValues(String value)
    {
        // Exactly git's own reading, measured rather than guessed: the line has to BEGIN with
        // one of three keys, case and all, and any run of SPACE, TAB or CR after the colon - or
        // none at all - is indent, not value. Not "whitespace": vertical tab and form feed were
        // measured NOT to be consumed by git (see isLegacyIndent), and treating them as indent
        // would delete the very control byte this check refuses on. Demanding a single space
        // instead ('URL: ' only) left the key
        // on an ordinary 'URL:git@github.com:acme/repo.git', and the colon of that key then
        // read as the password marker in front of the '@' - a REFUSAL on a healthy repository,
        // which is worse than a missed leak: a leak leaves things as they were, a false refusal
        // breaks what worked.
        int after = -1;
        for (String key : LEGACY_REMOTE_KEYS)
        {
            if (value.startsWith(key))
            {
                after = key.length();
                break;
            }
        }
        if (after < 0)
        {
            // git recognises nothing else here - 'url:' in lower case, an indented key and
            // 'URL :' were all measured to yield no address at all - so it prints nothing from
            // such a line, and judging it would only invent refusals.
            return List.of();
        }
        while (after < value.length() && isLegacyIndent(value.charAt(after)))
        {
            after++;
        }
        return List.of(value.substring(after));
    }
}
