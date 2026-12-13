/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import java.util.Set;
import java.util.regex.Pattern;

/** Validates remote operands and URL-valued options, including the stricter clone source rules. */
final class GitRemoteArgument
{
    private GitRemoteArgument()
    {
    }

    /**
     * A URL carrying USERINFO ({@code scheme://user@host}, with or without a {@code :password}) -
     * rejected so a secret is never written into the repository. The bare {@code token@} form matters
     * too: a token is commonly passed that way ({@code https://<token>@host/...}) and
     * {@code remote add} / {@code set-url} would PERSIST it in the repo config. Applied in exactly
     * two positions: at the START of a token, and to the value after the {@code =} of an option
     * ({@code --repo=https://t@host/r.git}) - a URL further inside a token is text, not a remote.
     * The authority match stops at {@code /}, {@code ?} and {@code #} so an {@code @} inside a path
     * or query is not a false positive.
     * <p>
     * The recorder independently omits request and response bodies for all git calls.
     */
    private static final Pattern CREDENTIAL_URL =
        Pattern.compile("[a-zA-Z][a-zA-Z0-9+.\\-]*+://[^/?#@\\s]*+@"); //$NON-NLS-1$

    /**
     * A transport-helper remote ({@code <helper>::<address>}, e.g. {@code ext::sh -c ...} / {@code fd::})
     * - rejected: the {@code ext} helper runs an arbitrary command, and {@code remote add}/{@code set-url}
     * would PERSIST it (beyond what {@code GIT_ALLOW_PROTOCOL} blocks at use time). The two-colon form
     * distinguishes it from a normal {@code scheme://} URL and a Windows {@code C:\} path.
     */
    // The scheme may start with a digit: git dispatches '9foo::'/'9foo://' as git-remote-9foo too.
    private static final Pattern TRANSPORT_HELPER = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9+.\\-]*::"); //$NON-NLS-1$

    /** Scheme of a {@code scheme://...} URL operand (group 1), used to reject unknown-scheme remotes. */
    static final Pattern URL_SCHEME = Pattern.compile("^([A-Za-z0-9][A-Za-z0-9+.\\-]*)://"); //$NON-NLS-1$

    /**
     * URL schemes accepted for a remote, in git's canonical LOWERCASE. Git treats a URL with any other
     * scheme as a remote-helper ({@code git-remote-<scheme>}) invocation - and it preserves the scheme's
     * case, so {@code HTTPS://} dispatches {@code git-remote-HTTPS}, NOT normal https. We therefore match
     * the scheme case-SENSITIVELY: an unknown or non-canonical-case scheme (e.g. {@code ext://},
     * {@code 9foo://}, {@code HTTPS://}) is rejected, even though {@link #TRANSPORT_HELPER} (the
     * {@code scheme::} form) does not match it. {@code remote add}/{@code set-url} would otherwise persist it.
     * <p>
     * {@code file://} is deliberately NOT here: git would read - and on a push WRITE - a repository
     * anywhere on disk, and the containment check cannot see that path (it lives inside a URI, not in
     * an operand). A local remote without a scheme ({@code ../other-repo}) needs no exception: the
     * containment check already refuses one that leaves the work tree.
     */
    private static final Set<String> SAFE_URL_SCHEMES = Set.of(
        "http", "https", "ssh", "git", "ftp", "ftps", "git+ssh", "ssh+git"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$

    /**
     * The part of a token the URL guards must examine: a LONG option's value ({@code --repo=<url>}),
     * or the token itself. The scheme pattern is anchored, so an attached URL would otherwise slip
     * past every check that starts from it.
     *
     * @param token the raw token
     * @return the text to test as a URL
     */
    static String urlCandidateOf(String token)
    {
        // Trimmed: a quoted operand keeps its spaces (' https://host/r.git?token=x'), and the scheme
        // pattern is anchored, so an untrimmed candidate would match nothing and pass every guard.
        String candidate = token.strip();
        if (candidate.startsWith("--")) //$NON-NLS-1$
        {
            int equals = candidate.indexOf('=');
            if (equals >= 0)
            {
                return candidate.substring(equals + 1).strip();
            }
        }
        return candidate;
    }

    static void checkRemoteCharacters(String urlCandidate)
        throws GitCommand.CommandRejectedException
    {
        if (URL_SCHEME.matcher(urlCandidate).find(0)
            && (GitUrls.hasControlCharacter(urlCandidate) || GitUrls.authorityHasWhitespaceOrControl(urlCandidate)))
        {
            // ASCII whitespace inside the authority ends the '\\s'-based scanning of
            // CREDENTIAL_URL before the '@', so a credential URL would pass the guard AND be
            // persisted, and the output redaction - which stops at that same character - could
            // never mask it afterwards. Git itself still accepts the URL. A plain SPACE does all
            // of that and is NOT a control character (0x20), which is why the authority is
            // inspected separately: otherwise this tool could create the very remote the
            // stored-remote check then has to refuse. A control character that is not whitespace
            // ends none of those scans, but is rejected too (hasControlCharacter, whole URL) -
            // it cannot occur in a legitimate URL and must not reach git or the response.
            // The two guards therefore have two DIFFERENT scopes, and the message has to state
            // both: a plain SPACE is refused only in the authority (a space in the PATH is an
            // everyday spelling and nothing can hide there), while tab, newline and the other
            // control characters are refused anywhere in the URL. Naming one scope for both
            // would send a caller into a retry loop that cannot succeed.
            throw new GitCommand.CommandRejectedException("A remote URL must not contain whitespace or " //$NON-NLS-1$
                + "control characters (a space, tab or newline in its host or credentials hides " //$NON-NLS-1$
                + "the rest of the URL from this tool's checks, and a credential behind one " //$NON-NLS-1$
                + "cannot be masked in git's output). Pass the URL on one line: no space " //$NON-NLS-1$
                + "before the first '/' (a space further along the path is accepted), and no " //$NON-NLS-1$
                + "tab, newline or other control character anywhere in the URL."); //$NON-NLS-1$
        }
    }

    static void checkTransport(String urlCandidate)
        throws GitCommand.CommandRejectedException
    {
        if (TRANSPORT_HELPER.matcher(urlCandidate).find())
        {
            throw new GitCommand.CommandRejectedException("A transport-helper URL ('<helper>::...', e.g. 'ext::' / " //$NON-NLS-1$
                + "'fd::') is not allowed: it runs an arbitrary command, and 'remote add'/'set-url' would " //$NON-NLS-1$
                + "even persist it. Use a normal https:// or ssh remote."); //$NON-NLS-1$
        }
        java.util.regex.Matcher scheme = URL_SCHEME.matcher(urlCandidate);
        if (scheme.find() && !SAFE_URL_SCHEMES.contains(scheme.group(1)))
        {
            throw new GitCommand.CommandRejectedException("The URL scheme '" + scheme.group(1) + "://' is not " //$NON-NLS-1$ //$NON-NLS-2$
                + "allowed: only lowercase http(s), ssh, git and ftp(s) remotes are accepted (git " //$NON-NLS-1$
                + "treats any other/uppercase scheme as a remote-helper program, and a 'file://' " //$NON-NLS-1$
                + "remote would read or WRITE a repository outside this project). Use a normal " //$NON-NLS-1$
                + "remote URL, or a path inside the project."); //$NON-NLS-1$
        }
    }

    /**
     * Whether {@code token} IS a URL carrying userinfo, or carries one as an option VALUE
     * ({@code --repo=https://token@host/...}). Deliberately not a free substring search: a URL quoted
     * inside ordinary text - e.g. {@code commit -m "see https://user@example.com"} - is not a remote
     * this tool would ever persist, and rejecting it would block a legitimate commit message.
     *
     * @param token one parsed token
     * @return {@code true} when the token is (or directly carries) a userinfo URL
     */
    private static boolean hasCredentialUrl(String token)
    {
        // Normalized exactly like every other URL guard: strip() removes Unicode spaces that trim()
        // leaves behind, and a token padded with U+2003 would otherwise pass this check while the
        // scheme check (which uses strip()) saw the URL.
        token = token.strip();
        // Leading/trailing whitespace must not hide the URL: git would still persist the value.
        String value = token.trim();
        if (CREDENTIAL_URL.matcher(value).lookingAt())
        {
            return !GitSshLogin.isPlainSshUser(value);
        }
        // An option-attached URL: everything after the FIRST '=' of a '-'/'--' option.
        if (value.startsWith("-")) //$NON-NLS-1$
        {
            int eq = value.indexOf('=');
            if (eq >= 0 && eq + 1 < value.length())
            {
                String attached = value.substring(eq + 1).trim();
                return CREDENTIAL_URL.matcher(attached).lookingAt() && !GitSshLogin.isPlainSshUser(attached);
            }
        }
        return false;
    }

    static void checkRemoteCredentials(String token, String urlCandidate)
        throws GitCommand.CommandRejectedException
    {
        if (URL_SCHEME.matcher(urlCandidate).find()
            && (urlCandidate.indexOf('?') >= 0 || urlCandidate.indexOf('#') >= 0))
        {
            throw new GitCommand.CommandRejectedException("A remote URL with a query string or fragment is " //$NON-NLS-1$
                + "not accepted: a credential is commonly passed that way " //$NON-NLS-1$
                + "('...repo.git?access_token=<secret>', '...repo.git#token=<secret>') and " //$NON-NLS-1$
                + "'remote add' / 'set-url' would persist it in the repository config. Use a " //$NON-NLS-1$
                + "credential helper or an ssh remote."); //$NON-NLS-1$
        }
        if (hasCredentialUrl(token))
        {
            throw new GitCommand.CommandRejectedException("A URL with an embedded 'username:password@' is not " //$NON-NLS-1$
                + "accepted: git could persist it in the repository config or expose it in process " //$NON-NLS-1$
                + "arguments. Use your git credential helper or an ssh key instead."); //$NON-NLS-1$
        }
    }

    /**
     * The URL schemes a clone accepts: https, ssh (in git's three spellings) and git - plus git's
     * scp-like {@code [user@]host:path} ({@link #SCP_URL}). Narrower than {@link #SAFE_URL_SCHEMES}:
     * {@code file://} and a local path would copy a repository from anywhere on disk, and plain
     * {@code http}/{@code ftp(s)} are left out of a NEW remote by the plan of #934.
     */
    private static final Set<String> CLONE_SCHEMES =
        Set.of("https", "ssh", "git+ssh", "ssh+git", "git"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$

    /**
     * git's scp-like remote, {@code [user@]host:path}: a {@code :} before any {@code /} or {@code \},
     * a host of two characters or more (a one-letter "host" is a Windows drive, which git reads as a
     * local path) or a bracketed IPv6 address, and neither the user nor the host starting with
     * {@code -} (ssh would read it as an option).
     */
    private static final Pattern SCP_URL = Pattern.compile(
        "^(?:[A-Za-z0-9._~][A-Za-z0-9._~+\\-]*+@)?+(?:\\[[0-9A-Fa-f:.]++\\]|[A-Za-z0-9][A-Za-z0-9._\\-]++):([^\\\\].*+)$"); //$NON-NLS-1$

    /**
     * Refuses a clone URL outside the accepted forms: {@code https://}, {@code ssh://} (and git's
     * {@code git+ssh://} / {@code ssh+git://}), {@code git://}, and the scp-like {@code [user@]host:path}.
     * The checks every remote-touching subcommand gets have already run in {@link GitCommand#parseCommand} (no
     * credential, query or fragment, no transport helper); on top of them: no whitespace or control
     * character anywhere, no {@code file://} or local path, a host that does not start with {@code -}
     * (ssh would read it as an option), and an scp-like path without {@code @} (that is
     * {@code user:password@host:path} read by git as host {@code user}).
     */
    static void checkCloneUrl(String url) throws GitCommand.CommandRejectedException
    {
        for (int i = 0; i < url.length(); i++)
        {
            char c = url.charAt(i);
            if (c <= ' ' || c == 0x7F)
            {
                throw new GitCommand.CommandRejectedException("The clone URL must not contain whitespace or control " //$NON-NLS-1$
                    + "characters. Pass it on one line, with any space in the path written as %20."); //$NON-NLS-1$
            }
        }
        java.util.regex.Matcher scheme = URL_SCHEME.matcher(url);
        if (scheme.find())
        {
            checkHost(url, scheme);
            return;
        }
        checkScpUrl(url);
    }

    private static void checkHost(String url, java.util.regex.Matcher scheme)
        throws GitCommand.CommandRejectedException
    {
        if (!CLONE_SCHEMES.contains(scheme.group(1)))
        {
            throw cloneUrlRefused("its scheme '" + scheme.group(1) + "://' is not accepted"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        String rest = url.substring(scheme.end());
        int slash = rest.indexOf('/');
        String authority = slash < 0 ? rest : rest.substring(0, slash);
        String host = authority.substring(authority.lastIndexOf('@') + 1);
        if (host.isEmpty() || host.startsWith("-") || host.startsWith(":")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            throw cloneUrlRefused("it names no host, or a host starting with '-'"); //$NON-NLS-1$
        }
    }

    private static void checkScpUrl(String url)
        throws GitCommand.CommandRejectedException
    {
        java.util.regex.Matcher scp = SCP_URL.matcher(url);
        if (scp.matches())
        {
            if (scp.group(1).indexOf('@') >= 0)
            {
                throw new GitCommand.CommandRejectedException("The clone URL carries an '@' after the ':' of git's " //$NON-NLS-1$
                    + "'host:path' form, which is how 'user:password@host:path' reads - git would take 'user' " //$NON-NLS-1$
                    + "for the host and keep the password in the remote. Use 'git@host:path' with an ssh key, " //$NON-NLS-1$
                    + "or an https URL with a credential helper."); //$NON-NLS-1$
            }
            return;
        }
        throw cloneUrlRefused("it is a local path (or a file:// URL), which would copy a repository from " //$NON-NLS-1$
            + "anywhere on disk"); //$NON-NLS-1$
    }

    private static GitCommand.CommandRejectedException cloneUrlRefused(String why)
    {
        return new GitCommand.CommandRejectedException("The clone URL is refused: " + why + ". Accepted: https://, " //$NON-NLS-1$ //$NON-NLS-2$
            + "ssh:// (also git+ssh://), git:// and git's 'git@host:path' form, e.g. " //$NON-NLS-1$
            + "'https://example.com/team/repo.git' or 'git@example.com:team/repo.git'. A local repository, " //$NON-NLS-1$
            + "'file://' and plain 'http://' are not."); //$NON-NLS-1$
    }
}
