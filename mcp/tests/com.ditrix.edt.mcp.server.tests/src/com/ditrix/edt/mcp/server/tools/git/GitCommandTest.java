/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.git.GitCommand.CommandRejectedException;
import com.ditrix.edt.mcp.server.tools.impl.GitTool;
import com.ditrix.edt.mcp.server.utils.BranchBindingLock;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.git.BlockingJob;

/** Command validation, refusal order, credential handling and bounded output. */
public class GitCommandTest
{
    @Test
    public void textConversionCannotBeReenabled()
    {
        assertRejected("diff --textconv");
        assertRejected("log --textc");
        assertAccepted("show -- path");
    }

    // ---- tokenizer ----

    @Test
    public void testTokenizeSplitsOnWhitespace() throws Exception
    {
        assertEquals(List.of("push", "origin", "main"), GitCommand.tokenize("push origin main")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    @Test
    public void testTokenizeKeepsQuotedArgumentTogether() throws Exception
    {
        // A commit message with spaces stays one argument.
        List<String> t = GitCommand.tokenize("commit -m \"my long message\""); //$NON-NLS-1$
        assertEquals(List.of("commit", "-m", "my long message"), t); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testTokenizeSingleQuotes() throws Exception
    {
        assertEquals(List.of("commit", "-m", "a b"), GitCommand.tokenize("commit -m 'a b'")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    @Test(expected = CommandRejectedException.class)
    public void testTokenizeRejectsUnbalancedQuote() throws Exception
    {
        GitCommand.tokenize("commit -m \"unterminated"); //$NON-NLS-1$
    }

    // ---- parseCommand: happy paths ----

    @Test
    public void testParseStripsLeadingGitAndBuildsArgv() throws Exception
    {
        assertEquals(List.of("git", "status"), GitCommand.parseCommand("git status")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(List.of("git", "status"), GitCommand.parseCommand("status")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testParseAcceptsWhitelistedSubcommandsWithArgs() throws Exception
    {
        assertEquals(List.of("git", "push", "origin", "main"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            GitCommand.parseCommand("push origin main")); //$NON-NLS-1$
        assertEquals(List.of("git", "commit", "-m", "fix bug"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            GitCommand.parseCommand("commit -m \"fix bug\"")); //$NON-NLS-1$
    }

    // ---- parseCommand: rejections ----

    @Test
    public void testParseRejectsEmpty()
    {
        assertRejected(""); //$NON-NLS-1$
        assertRejected("git"); //$NON-NLS-1$
        assertRejected("   "); //$NON-NLS-1$
    }

    @Test
    public void testParseRejectsNonWhitelistedSubcommand()
    {
        // config = arbitrary exec (core.sshCommand / aliases); clean/reset = data loss; init and clone
        // are accepted with their own grammars (GitToolInitTest, GitToolCloneTest); rebase omitted
        // because its --exec/-x runs a command per step.
        assertRejected("config core.sshCommand=evil"); //$NON-NLS-1$
        assertRejected("clean -fdx"); //$NON-NLS-1$
        assertRejected("reset --hard HEAD~5"); //$NON-NLS-1$
        assertRejected("rebase -x /bin/sh"); //$NON-NLS-1$
        assertRejected("gc"); //$NON-NLS-1$
    }

    @Test
    public void testParseAllowsShortReusedFlagsAfterSubcommand() throws Exception
    {
        // -c / -C are legitimate SUBcommand flags (commit --reuse-message / branch --force-copy); only
        // their GLOBAL form (before the subcommand) is dangerous, and that is caught separately.
        assertEquals(List.of("git", "commit", "-c", "HEAD"), GitCommand.parseCommand("commit -c HEAD")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertEquals(List.of("git", "branch", "-C", "old", "new"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            GitCommand.parseCommand("branch -C old new")); //$NON-NLS-1$
    }

    @Test
    public void testParseRejectsLeadingGlobalOption()
    {
        // A global option before the subcommand (git -c ... push) is an injection vector.
        assertRejected("-c core.sshCommand=evil push"); //$NON-NLS-1$
        assertRejected("-C /other/repo status"); //$NON-NLS-1$
    }

    @Test
    public void testParseRejectsBlockedExecFlagsAnywhere()
    {
        // Long git-level flags that could exec a program or redirect the repo - blocked after the
        // subcommand too (they are never a legitimate whitelisted-subcommand flag).
        assertRejected("push --receive-pack=/bin/sh origin main"); //$NON-NLS-1$
        assertRejected("fetch --upload-pack=/bin/sh origin"); //$NON-NLS-1$
        assertRejected("merge --exec /bin/sh"); //$NON-NLS-1$
        assertRejected("status --git-dir=/other/.git"); //$NON-NLS-1$
        assertRejected("status --work-tree=/other"); //$NON-NLS-1$
        assertRejected("log --config=core.pager=evil"); //$NON-NLS-1$
        assertRejected("log --config-env=CORE_PAGER=x"); //$NON-NLS-1$
        // --help spawns the man viewer; --output writes an arbitrary file; --ext-diff runs an external driver
        assertRejected("status --help"); //$NON-NLS-1$
        assertRejected("diff --output=/etc/passwd"); //$NON-NLS-1$
        assertRejected("diff --ext-diff"); //$NON-NLS-1$
        // --no-index makes diff read arbitrary files outside the repo (information disclosure)
        assertRejected("diff --no-index /etc/passwd /dev/null"); //$NON-NLS-1$
    }

    @Test
    public void testParseRejectsAbbreviatedBlockedFlag()
    {
        // Git resolves any unambiguous prefix of a long option, so an abbreviation of a blocked flag must
        // be rejected too (exact-match alone would be bypassable).
        assertRejected("push --upload-pa origin main"); //$NON-NLS-1$
        assertRejected("fetch --upl origin"); //$NON-NLS-1$
        assertRejected("diff --out=/etc/passwd"); //$NON-NLS-1$
    }

    @Test
    public void testParseScansDeniedFlagsEvenAfterDoubleDash()
    {
        // git may consume a standalone "--" as the value of a preceding option, so a later denied flag is
        // still parsed as an option. We fail closed: scan every token, including after a "--".
        assertRejected("fetch --server-option -- --upload-pack"); //$NON-NLS-1$
        assertRejected("push --push-option -- --receive-pack"); //$NON-NLS-1$
    }

    @Test
    public void testParseAllowsOrdinaryOperandAfterDoubleDash() throws Exception
    {
        // An operand that is not a denied flag is fine (this is the common `-- <pathspec>` use).
        assertEquals(List.of("git", "checkout", "main", "--", "src/File.bsl"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            GitCommand.parseCommand("checkout main -- src/File.bsl")); //$NON-NLS-1$
    }

    @Test
    public void testParseRejectsTransportHelperUrl()
    {
        // ext::/fd:: transport helpers run an arbitrary command; 'remote add' would even persist them.
        assertRejected("fetch ext::sh -c id"); //$NON-NLS-1$
        assertRejected("remote add evil ext::sh -c id"); //$NON-NLS-1$
        assertRejected("pull fd::7,8"); //$NON-NLS-1$
        // an unknown scheme via '//' also selects a remote helper (git-remote-<scheme>)
        assertRejected("remote add evil ext://placeholder"); //$NON-NLS-1$
        assertRejected("fetch custom-helper://example.com/r.git"); //$NON-NLS-1$
        // git dispatches digit-leading and case-preserved schemes as helpers too (git-remote-9foo / -HTTPS)
        assertRejected("remote add evil 9foo::payload"); //$NON-NLS-1$
        assertRejected("fetch 9foo://example.com/r.git"); //$NON-NLS-1$
        assertRejected("remote add evil HTTPS://example.com/r.git"); //$NON-NLS-1$
        // a normal https:// / ssh remote is accepted
        assertEquals(List.of("git", "remote", "add", "o", "https://example.com/r.git"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            parseNoThrow("remote add o https://example.com/r.git")); //$NON-NLS-1$
        assertEquals(List.of("git", "fetch", "git@github.com:o/r.git"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            parseNoThrow("fetch git@github.com:o/r.git")); //$NON-NLS-1$
    }

    private static List<String> parseNoThrow(String command)
    {
        try
        {
            return GitCommand.parseCommand(command);
        }
        catch (CommandRejectedException e)
        {
            throw new AssertionError("unexpected rejection of '" + command + "': " + e.getMessage(), e); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void testParseRejectsCredentialBearingUrl()
    {
        // A bare token in the userinfo is just as sensitive as user:password.
        assertRejected("remote add origin https://ghp_token123@example.com/repo.git"); //$NON-NLS-1$
        // ...including when the URL rides on an option rather than starting the token.
        assertRejected("push --repo=https://ghp_token123@example.com/repo.git --all"); //$NON-NLS-1$
        // A URL with embedded user:password would be persisted and logged.
        assertRejected("remote add origin https://user:token@example.com/repo.git"); //$NON-NLS-1$
        assertRejected("push https://u:p@example.com/r.git main"); //$NON-NLS-1$
    }

    @Test
    public void testParseRejectsWhitespaceInsideACredentialUrl()
    {
        // A plain SPACE is 0x20, so it is NOT a control character: it walked straight through the
        // input guard, git stored the remote verbatim, and the output redaction - which stops at the
        // very same character - then printed the secret. Refused on input now. Every space under
        // test is written as a unicode escape, so it is VISIBLE in the source rather than being an
        // invisible byte in the middle of a URL.
        assertRejected("remote add origin \"https://user:s3cr3t\u0020ok@example.com/r.git\""); //$NON-NLS-1$
        assertRejected("remote set-url origin \"https://user:s3cr3t\u0020ok@example.com/r.git\""); //$NON-NLS-1$
        assertRejected("push \"https://user:s3cr3t\u0020ok@example.com/r.git\" main"); //$NON-NLS-1$
        assertRejected("fetch \"https://user:s3cr3t\u0020ok@example.com/r.git\""); //$NON-NLS-1$
        assertRejected("pull \"https://user:s3cr3t\u0020ok@example.com/r.git\" main"); //$NON-NLS-1$
        // The URL rides on an option's VALUE just as well as on a bare token.
        assertRejected("push --repo=\"https://user:s3cr3t\u0020ok@example.com/r.git\" --all"); //$NON-NLS-1$
        // A credential needs no ':' - a bare PAT in the userinfo is exactly how a token is passed.
        assertRejected("remote add origin \"https://ghp_s3cr3t\u0020ok@example.com/r.git\""); //$NON-NLS-1$

        // ...and the guard reaches no further than that. A normal remote,
        assertAccepted("remote add o https://example.com/r.git"); //$NON-NLS-1$
        // a SPACE that sits in the PATH (the authority ends at the first '/', so nothing can hide
        // a credential there),
        assertAccepted("remote add o \"https://example.com/Program\u0020Files/repo.git\""); //$NON-NLS-1$
        // and a URL-looking string inside a commit MESSAGE - git never resolves one as a remote -
        // all stay accepted.
        assertAccepted("commit -m \"see https://a\u0020b@c for details\""); //$NON-NLS-1$

        // Only a SPACE is accepted there, though. The other ASCII whitespace characters are C0
        // controls, which the older whole-URL guard refuses wherever they sit - quoting keeps the
        // tab inside a single token, so it really does reach that guard. Pinned next to the accepted
        // case because the refusal MESSAGE promises exactly this asymmetry: a message that promised
        // more would send this caller into a retry loop that cannot succeed.
        assertRejected("remote add o \"https://example.com/a\tb.git\""); //$NON-NLS-1$

        // The control-character rejections this widening grew out of still hold; they have to be
        // QUOTED to reach git as one token (see testCredentialUrlNormalizationIsConsistent).
        assertRejected("remote add origin \"https://user:ghp_secret\n@host/r.git\""); //$NON-NLS-1$
        assertRejected("push \"https://user:ghp_secret\t@host/r.git\""); //$NON-NLS-1$
    }

    @Test
    public void testTheWhitespaceRefusalNeverEchoesTheUrl()
    {
        // A refusal travels to the client, into the model's context and into the request history, so
        // it may name the PROBLEM but never the value that caused it.
        String message = refusalFor("remote add origin \"https://user:s3cr3t\u0020ok@example.com/r.git\""); //$NON-NLS-1$

        assertFalse("the credential must not be echoed back: " + message, message.contains("s3cr3t")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("nor the rest of the URL: " + message, message.contains("example.com")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the refusal must say WHAT is wrong: " + message, //$NON-NLS-1$
            message.toLowerCase(java.util.Locale.ROOT).contains("whitespace or control character")); //$NON-NLS-1$
        // ...and it must scope each half of the rule to what is actually enforced. A SPACE is judged
        // in the AUTHORITY only (a space in the PATH stays accepted, see above), while a tab/newline
        // is a control character and is refused ANYWHERE in the URL. Naming the authority scope for
        // both would tell a caller with a tab in the path to retry a command that cannot be accepted.
        assertTrue("the refusal must scope the SPACE rule to the authority: " + message, //$NON-NLS-1$
            message.contains("no space before the first '/'")); //$NON-NLS-1$
        assertTrue("...and say that a control character is refused in the whole URL: " + message, //$NON-NLS-1$
            message.contains("anywhere in the URL")); //$NON-NLS-1$
    }

    private static String refusalFor(String command)
    {
        try
        {
            List<String> argv = GitCommand.parseCommand(command);
            fail("expected a rejection but got argv " + argv); //$NON-NLS-1$
            return null; // unreachable: fail() always throws
        }
        catch (CommandRejectedException expected)
        {
            return expected.getMessage();
        }
    }

    /**
     * The characters an authority may not carry: ASCII whitespace and C0/DEL. They are refused for
     * two DIFFERENT reasons - the ASCII whitespace ones (space, tab, LF, CR, VT, FF) really do end
     * every scan the redaction makes FOR a credential, so a credential behind one cannot be masked
     * at all (the per-URL bound it also computes scans on past whitespace, but it only says where a
     * URL ends, it never locates a secret); DEL and the non-whitespace C0 controls end none of those
     * scans and ARE masked today, and are refused because they can never occur in a legitimate
     * authority. ({@link GitOutput#escapeControlBytes} spells such a byte {@code \xNN} on the way out,
     * which renders the output safely; the refusal is about the stored entry, not about rendering.)
     * <p>
     * Built from code points instead of being written into a literal - a raw VT/FF/DEL in the source
     * would be invisible and encoding-fragile, and a newline cannot be spelled as a unicode escape
     * inside a string literal at all (the lexer expands it before the literal is parsed).
     */
    private static final char[] AUTHORITY_HIDING_CHARACTERS = {' ', '\t', '\n', '\r', 0x0B, '\f', 0x7F};

    @Test
    public void testAuthorityOfCoversExactlyTheAuthority()
    {
        assertEquals("user:s3cr3t@example.com", //$NON-NLS-1$
            GitUrls.authorityOf("https://user:s3cr3t@example.com/r.git")); //$NON-NLS-1$
        // It deliberately does NOT stop at whitespace: stopping there is precisely the blindness that
        // hid the credential from every check.
        assertEquals("user:s3cr3t\u0020ok@example.com", //$NON-NLS-1$
            GitUrls.authorityOf("https://user:s3cr3t\u0020ok@example.com/r.git")); //$NON-NLS-1$
        // '?' and '#' end the authority as well as '/', and so does the end of the string.
        assertEquals("example.com", GitUrls.authorityOf("https://example.com?access_token=x")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("example.com", GitUrls.authorityOf("https://example.com#token=x")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("example.com", GitUrls.authorityOf("https://example.com")); //$NON-NLS-1$ //$NON-NLS-2$
        // A local 'file://' URL has an EMPTY authority - every space in it belongs to the path.
        assertEquals("", GitUrls.authorityOf("file:///C:/Program\u0020Files/repo")); //$NON-NLS-1$ //$NON-NLS-2$
        // Without a '://' there is no authority to judge (scp-style remotes, ordinary text).
        assertNull(GitUrls.authorityOf("git@github.com:acme/repo.git")); //$NON-NLS-1$
        assertNull(GitUrls.authorityOf("origin")); //$NON-NLS-1$
    }

    @Test
    public void testAuthorityWhitespaceOrControlIsAsciiOnlyAndAuthorityScoped()
    {
        // The whole class has to be seen - the whitespace half because it blinds the redaction, the
        // control half because such a character cannot be legitimate here (see the field's javadoc).
        for (char hidden : AUTHORITY_HIDING_CHARACTERS)
        {
            String url = "https://user:s3cr3t" + hidden + "ok@example.com/r.git"; //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue("U+" + Integer.toHexString(hidden) + " must be seen inside the authority", //$NON-NLS-1$ //$NON-NLS-2$
                GitUrls.authorityHasWhitespaceOrControl(url));
        }

        // A readable authority is left alone, credential or not.
        assertFalse(GitUrls.authorityHasWhitespaceOrControl("https://user:s3cr3t@example.com/r.git")); //$NON-NLS-1$
        // Whitespace in the PATH is not in the authority.
        assertFalse(
            GitUrls.authorityHasWhitespaceOrControl("https://example.com/Program\u0020Files/r.git")); //$NON-NLS-1$
        // 'file:///C:/Program Files/repo' is the everyday spelling of a local path and its authority
        // is empty, so this check must stay silent about it. (The command is still refused - by the
        // pre-existing 'file://' scheme rule, see testFileRemotesAreRefused - but not by this one,
        // which would be a wrong and unfixable diagnosis.)
        assertFalse(GitUrls.authorityHasWhitespaceOrControl("file:///C:/Program\u0020Files/repo")); //$NON-NLS-1$
        // The QUERY is out of scope by decision: a secret there is redacted, not refused.
        assertFalse(
            GitUrls.authorityHasWhitespaceOrControl("https://example.com?access_token=sec\u0020ret")); //$NON-NLS-1$
        // ASCII-ONLY on purpose: a U+2003 inside the userinfo must keep being REDACTED (see
        // testRedactionCoversAUnicodeSpaceInsideUserinfo), never refused.
        assertFalse(
            GitUrls.authorityHasWhitespaceOrControl("https://secret\u2003name@example.com/r.git")); //$NON-NLS-1$
        // Nothing without a '<scheme>://' has an authority at all.
        assertFalse(GitUrls.authorityHasWhitespaceOrControl("git@github.com:acme/repo.git")); //$NON-NLS-1$
        assertFalse(GitUrls.authorityHasWhitespaceOrControl("fix the a b@c typo")); //$NON-NLS-1$
    }

    @Test
    public void testUnmaskableCredentialUrlNeedsBothAHiddenAuthorityAndACredential()
    {
        for (char hidden : AUTHORITY_HIDING_CHARACTERS)
        {
            String url = "https://user:s3cr3t" + hidden + "ok@example.com/r.git"; //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue("U+" + Integer.toHexString(hidden) + " next to a credential must be refused", //$NON-NLS-1$ //$NON-NLS-2$
                GitUrls.unmaskableCredentialUrl(url));
        }

        // A '?' or a '#' in front of the '@' blinds the redaction exactly as whitespace does, and it
        // does so ALONE - there is no whitespace anywhere in these two. The authority runs to the
        // first '/', wider than RFC 3986, which would end it at the delimiter and never even see the
        // '@'. Not because git reads such a URL as a credential: it ends the host portion at the
        // first of '/', '?' and '#' too, so it sends no credential at all here and takes
        // 'user:s3cr3t' for the HOST. The reason is the REDACTION - its userinfo scan bails at that
        // same character and finds no '@', so the redaction masks what it takes for a query and
        // prints everything in front of it verbatim ('https://user:s3cr3t?***').
        assertTrue("a '?' inside the userinfo must not hide the credential from this check", //$NON-NLS-1$
            GitUrls.unmaskableCredentialUrl("https://user:s3cr3t?x@example.com/r.git")); //$NON-NLS-1$
        assertTrue("...and neither must a '#'", //$NON-NLS-1$
            GitUrls.unmaskableCredentialUrl("https://user:s3cr3t#x@example.com/r.git")); //$NON-NLS-1$
        // The delimiter rule asks only whether the userinfo scan REACHES an '@' before it stops, the
        // one thing the redaction depends on: here it does, the credential is masked
        // ('https://***@example.com?***'), and refusing would be over-reach. Widen the rule to "any
        // '?' in the authority" and this turns red.
        // (Whitespace is judged blind to position instead: it ends every later scan too, so nothing
        // behind it is masked either. Two different reaches, not one rule applied twice.)
        assertFalse("a delimiter AFTER the userinfo hides nothing - the credential is masked", //$NON-NLS-1$
            GitUrls.unmaskableCredentialUrl("https://user:s3cr3t@example.com?x=1")); //$NON-NLS-1$
        // ...and not even when a SECOND '@' follows the delimiter. Judging the rule against the LAST
        // '@' would read that query address as the userinfo and refuse this remote forever, although
        // the userinfo scan stopped at the '?' long before it and masked the real credential.
        assertFalse("a query that merely CONTAINS an '@' must not turn a masked credential into a " //$NON-NLS-1$
            + "refusal", //$NON-NLS-1$
            GitUrls.unmaskableCredentialUrl("https://user:s3cr3t@example.com?to=a@b")); //$NON-NLS-1$
        // The accepted over-reach, stated rather than discovered: with no '@' before the delimiter
        // the scan reports "no userinfo" and the whole prefix is printed verbatim. That prefix is a
        // plain host here, but nothing tells it from 'user:s3cr3t', so the shape is refused - and the
        // input guard rejects every remote URL with a '?' anyway, so this tool never stores one.
        assertTrue("a URL whose only '@' sits behind the delimiter is refused, host or credential", //$NON-NLS-1$
            GitUrls.unmaskableCredentialUrl("https://example.com?to=a@b")); //$NON-NLS-1$
        // ...while a secret in the QUERY of a credential-free URL stays out of scope by decision: the
        // authority ends at the first '/', so that one is the redaction's business, not the refusal's.
        assertFalse(GitUrls.unmaskableCredentialUrl(
            "https://example.com/r.git?access_token=sec\u0020ret")); //$NON-NLS-1$
        // ...and an '@' in the query of a URL WITH a path is not in the authority at all: it ended at
        // the first '/' long before.
        assertFalse(GitUrls.unmaskableCredentialUrl("https://example.com/r.git?to=a@b")); //$NON-NLS-1$

        // An unreadable authority that carries NO credential has nothing to mask, so nothing to
        // refuse either - refusing it would be an outage for no gain.
        assertFalse(GitUrls.unmaskableCredentialUrl("https://exa\u0020mple.com/r.git")); //$NON-NLS-1$
        // The '@' must be in the AUTHORITY: one in the path belongs to the path.
        assertFalse(GitUrls.unmaskableCredentialUrl("https://ho\u0020st.example/a@b")); //$NON-NLS-1$
        // ...and so must the WHITESPACE - the other half of the same scoping, and the half no
        // case above can fail on, because none of them pairs an authority '@' with whitespace
        // outside the authority. Here the userinfo scan reaches the '@' long before the space, so
        // the credential is masked exactly as usual. It is an everyday remote too - an Azure
        // DevOps project name may legally contain a space - so scanning the whole URL instead of
        // the authority would refuse remote/push/fetch/pull for that remote permanently.
        assertFalse(GitUrls.unmaskableCredentialUrl(
            "https://user:s3cr3t@dev.azure.example/org/My\u0020Project/_git/repo")); //$NON-NLS-1$
        // A credential the redactor CAN mask stays the redactor's job - including one hidden behind a
        // Unicode space, which the ASCII-only predicate must not claim.
        assertFalse(GitUrls.unmaskableCredentialUrl("https://ghp_token@example.com/r.git")); //$NON-NLS-1$
        assertFalse(GitUrls.unmaskableCredentialUrl("https://secret\u2003name@example.com/r.git")); //$NON-NLS-1$
        assertFalse(GitUrls.unmaskableCredentialUrl("git@github.com:acme/repo.git")); //$NON-NLS-1$
    }

    @Test
    public void testStoredTextFlawRefusesACredentialWithNoSchemeToRedactAt()
    {
        // The predicate asks what redactCredentialUrls would be ABLE to do to the value, not what
        // the value looks like - and outside a 'scheme://' URL the answer is NOTHING: the redaction
        // never even looks there. So a credential parked in git's scp-like form reaches the caller
        // whole, whitespace or no whitespace, and is refused.
        assertEquals("a scp-like 'user:password@host:path' is masked by nothing at all", //$NON-NLS-1$
            GitUrls.StoredRemoteFlaw.UNMASKABLE_CREDENTIAL,
            GitUrls.storedTextFlaw("user:s3cr3t@example.com:team/repo.git")); //$NON-NLS-1$
        assertEquals("...and the whitespace-split spelling just the same", //$NON-NLS-1$
            GitUrls.StoredRemoteFlaw.UNMASKABLE_CREDENTIAL,
            GitUrls.storedTextFlaw("user:s3cr3t\u0020ok@example.com:team/repo.git")); //$NON-NLS-1$
        // The percent-encoded colon counts too, and NOT because git decodes it: in this schemeless
        // form it decodes nothing and hands 'user%3As3cr3t@example.com' to ssh as written. It counts
        // because of what the VALUE says - an escaped ':' is still a ':' somebody wrote - and
        // because 'remote -v' prints it either way. (In a 'scheme://' URL git really does decode it,
        // which is why the input guard has refused that spelling all along; see isPlainSshUser.)
        assertEquals("...and the percent-encoded colon", //$NON-NLS-1$
            GitUrls.StoredRemoteFlaw.UNMASKABLE_CREDENTIAL,
            GitUrls.storedTextFlaw("user%3As3cr3t@example.com:r.git")); //$NON-NLS-1$
        // A '://' with no scheme in front of it is not a URL to the redaction either, so what
        // follows it is plain text and judged as such.
        assertEquals("...and a marker the redaction skips leaves plain text behind it", //$NON-NLS-1$
            GitUrls.StoredRemoteFlaw.UNMASKABLE_CREDENTIAL,
            GitUrls.storedTextFlaw("://user:s3cr3t\u0020ok@example.com")); //$NON-NLS-1$

        // The other half, and the one that decides whether this is usable at all. 'git@github.com:'
        // is git's DOCUMENTED ssh spelling - the very alternative this tool's guide recommends - and
        // a ':' in a path or a Windows drive is an everyday character. What separates them is the
        // password MARKER between the '@' and the path separator in front of it, the same marker
        // isPlainSshUser rules by on the input side.
        assertNull("git's documented scp-like ssh remote is a LOGIN, not a credential", //$NON-NLS-1$
            GitUrls.storedTextFlaw("git@github.com:acme/repo.git")); //$NON-NLS-1$
        assertNull("...an explicit user with a port-less host too", //$NON-NLS-1$
            GitUrls.storedTextFlaw("alice@example.com:team/repo.git")); //$NON-NLS-1$
        assertNull("a Windows path whose last segment carries an '@'", //$NON-NLS-1$
            GitUrls.storedTextFlaw("C:\\repos\\my@project")); //$NON-NLS-1$
        assertNull("...and a POSIX one, colon in an earlier segment included", //$NON-NLS-1$
            GitUrls.storedTextFlaw("/srv/git:mirrors/my@project")); //$NON-NLS-1$
        assertNull("an ordinary remote name", GitUrls.storedTextFlaw("origin")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull("...in any script", //$NON-NLS-1$
            GitUrls.storedTextFlaw("\u0438\u0441\u0442\u043e\u043a\u0438")); //$NON-NLS-1$
        assertNull("an ordinary https remote", //$NON-NLS-1$
            GitUrls.storedTextFlaw("https://example.com/team/repo.git")); //$NON-NLS-1$
        assertNull("...and one whose credential the redaction masks correctly", //$NON-NLS-1$
            GitUrls.storedTextFlaw("https://user:s3cr3t@example.com/r.git")); //$NON-NLS-1$
        assertNull("a relative local remote", GitUrls.storedTextFlaw("../sibling.git")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testStoredTextFlawLeavesWhatTheRedactionMasksAlone()
    {
        // The boundary this PR declares and does not move: a credential in the QUERY of a URL. The
        // redaction masks the whole query ('...r.git?***'), so refusing there would take remotes it
        // handles correctly off the air - and it would silently answer a question that is still open
        // with the author. The walk therefore skips exactly the span the redaction covers, and
        // only that one.
        //
        // Each case carries its COUPLING: not just "the predicate says null", but that the
        // redaction really does mask the secret. Without it the pin could stay green while the two
        // drifted apart and this check went on trusting a masking that no longer happens.
        String query = "https://example.com/r.git?tok:en@x"; //$NON-NLS-1$
        assertNull("a ':'-marked '@' inside a query is masked, so it is not refused", //$NON-NLS-1$
            GitUrls.storedTextFlaw(query));
        assertEquals("...and this is the masking it is trusting", //$NON-NLS-1$
            "https://example.com/r.git?***", GitRedaction.redactCredentialUrls(query)); //$NON-NLS-1$
        String fragment = "https://example.com/r.git#tok:en@x"; //$NON-NLS-1$
        assertNull("...and so is a fragment", GitUrls.storedTextFlaw(fragment)); //$NON-NLS-1$
        assertEquals("...masked the same way", "https://example.com/r.git#***", //$NON-NLS-1$ //$NON-NLS-2$
            GitRedaction.redactCredentialUrls(fragment));
        // The known hole in the query, stated rather than discovered: whitespace stops the query
        // scan too. It is the declared boundary of this change, not something this predicate closes.
        assertNull("a whitespace-split query secret stays out of scope by decision", //$NON-NLS-1$
            GitUrls.storedTextFlaw("https://example.com/r.git?access_token=sec\u0020ret")); //$NON-NLS-1$
        // ...and a path segment that merely carries an '@' is a path, not a userinfo: the '/' in
        // front of it ends the candidate.
        assertNull("an '@' in a path segment is not a credential marker", //$NON-NLS-1$
            GitUrls.storedTextFlaw("https://example.com/team/foo@bar.git")); //$NON-NLS-1$
        assertNull("...and neither is one in an Azure DevOps path with a space in it", //$NON-NLS-1$
            GitUrls.storedTextFlaw(
                "https://user:s3cr3t@dev.azure.example/org/My\u0020Project/_git/repo")); //$NON-NLS-1$
    }

    @Test
    public void testStoredTextFlawJudgesWhatFollowsARecognisedUrl()
    {
        // A URL does not swallow the rest of the text. urlLimit - the bound the redaction
        // computes per URL - deliberately runs PAST whitespace, so a walk that jumped straight to
        // it would hand back a whole credential standing behind one; and it does not treat a '/'
        // as a separator either, so a second 'scheme://' reached through one would never be
        // judged at all. Both were live holes, and neither is visible from the authority alone.
        String afterAUrl = "https://clean.example/r.git user:s3cr3t@host:path"; //$NON-NLS-1$
        assertEquals("a credential standing after a clean URL must be refused", //$NON-NLS-1$
            GitUrls.StoredRemoteFlaw.UNMASKABLE_CREDENTIAL, GitUrls.storedTextFlaw(afterAUrl));
        // Positive control: the redaction really does hand this back verbatim - its userinfo scan
        // ended at the first URL's '/' and its query scan at the space.
        assertEquals("the redaction masks nothing here, which is why it must be refused", //$NON-NLS-1$
            afterAUrl, GitRedaction.redactCredentialUrls(afterAUrl));

        String nestedUrl = "https://clean/r/https://user:pass word@host"; //$NON-NLS-1$
        assertEquals("a second URL reached through a '/' must be judged too", //$NON-NLS-1$
            GitUrls.StoredRemoteFlaw.UNMASKABLE_CREDENTIAL, GitUrls.storedTextFlaw(nestedUrl));
        assertEquals("...and the redaction leaves it verbatim as well", nestedUrl, //$NON-NLS-1$
            GitRedaction.redactCredentialUrls(nestedUrl));

        // ...while the same shapes WITHOUT a credential stay accepted, or this rule would refuse
        // every remote whose text merely carries a second URL or an '@'.
        assertNull("a clean URL followed by a clean scp remote is not refused", //$NON-NLS-1$
            GitUrls.storedTextFlaw(
                "https://clean.example/r.git\u0020git@github.com:acme/repo.git")); //$NON-NLS-1$
    }

    @Test
    public void testStoredTextFlawJudgesANestedUrlByItsUserinfoAlone()
    {
        // A URL the redaction SKIPPED is not judged by the schemeless rule. That rule asks for a
        // password marker because a bare '@' in plain text is a login ('git@github.com:...'); in a
        // URL's authority a bare userinfo is how a token is carried, and at the top level the only
        // reason such a URL is allowed is that the redaction masks it. Here it does not - the first
        // URL's bound ran past this one - so the same text has to be refused.
        String nestedToken = "https://clean/r/https://ghp_s3cr3t@example.com/x.git"; //$NON-NLS-1$
        assertEquals("a bare token in a nested URL's userinfo is printed whole - refuse it", //$NON-NLS-1$
            GitUrls.StoredRemoteFlaw.UNMASKABLE_CREDENTIAL, GitUrls.storedTextFlaw(nestedToken));
        // Positive control, and the whole reason the rule differs by position: the redaction really
        // does hand this back untouched.
        assertEquals("the redaction masks nothing here", nestedToken, //$NON-NLS-1$
            GitRedaction.redactCredentialUrls(nestedToken));
        // ...and the same userinfo at the TOP level stays allowed, because there it IS masked. The
        // two assertions together are what pin the rule to the redaction's reach rather than to the
        // shape of the text.
        String topLevel = "https://ghp_s3cr3t@example.com/x.git"; //$NON-NLS-1$
        assertNull("the same token where the redaction reaches it is not refused", //$NON-NLS-1$
            GitUrls.storedTextFlaw(topLevel));
        assertEquals("...precisely because this is what the caller would see", //$NON-NLS-1$
            "https://***@example.com/x.git", GitRedaction.redactCredentialUrls(topLevel)); //$NON-NLS-1$

        // A user name is no better than a token there - nothing tells them apart, and neither is
        // masked. (This case read 'assertNull' until the nested URL was judged; it was wrong.)
        assertEquals("a plain user name in a nested URL is not distinguishable from a token", //$NON-NLS-1$
            GitUrls.StoredRemoteFlaw.UNMASKABLE_CREDENTIAL,
            GitUrls.storedTextFlaw("https://clean/r/https://user@host/x.git")); //$NON-NLS-1$

        // The everyday shapes the new rule must NOT touch: a '://' with no scheme in front of it is
        // not a URL, and a nested URL with no userinfo carries nothing to print.
        assertNull("a nested URL without a userinfo is not refused", //$NON-NLS-1$
            GitUrls.storedTextFlaw("https://clean/r/https://host/x.git")); //$NON-NLS-1$
        assertNull("a scheme-less '://' marker is still not a URL", //$NON-NLS-1$
            GitUrls.storedTextFlaw("label ://alice?team@corp")); //$NON-NLS-1$
        assertNull("git's own scp-like remote is still a login", //$NON-NLS-1$
            GitUrls.storedTextFlaw("git@github.com:acme/repo.git")); //$NON-NLS-1$
        assertNull("...and a local path with an '@' in a segment still passes", //$NON-NLS-1$
            GitUrls.storedTextFlaw("/srv/git:mirrors/my@project")); //$NON-NLS-1$
    }

    @Test
    public void testStoredTextFlawSeesANestedUrlThatStartsOnTheRegionBoundary()
    {
        // The region handed to the plain-text rules begins where the URL before it ends its
        // authority - at the first '/'. When the next thing in the text is itself a URL, that slash
        // is the FIRST slash of its '://', so the separator straddles the boundary and a scan
        // starting at the boundary steps right over it.
        String straddling = "https://https://ghp_s3cr3t@host/x.git"; //$NON-NLS-1$
        assertEquals("a nested URL whose separator straddles the region boundary must be seen", //$NON-NLS-1$
            GitUrls.StoredRemoteFlaw.UNMASKABLE_CREDENTIAL, GitUrls.storedTextFlaw(straddling));
        // Positive control: the redaction hands this back untouched, which is why it must be refused.
        assertEquals("the redaction masks nothing here", straddling, //$NON-NLS-1$
            GitRedaction.redactCredentialUrls(straddling));
        // ...and looking two characters back may not start refusing the OUTER URL, whose credential
        // the redaction masks perfectly well.
        assertNull("the URL the region belongs to is still judged by the redaction's reach", //$NON-NLS-1$
            GitUrls.storedTextFlaw("https://user:s3cr3t@example.com/r.git")); //$NON-NLS-1$
        assertNull("...and an empty authority is not a userinfo either", //$NON-NLS-1$
            GitUrls.storedTextFlaw("file:///C:/Program\u0020Files/repo")); //$NON-NLS-1$
    }

    @Test
    public void testTheSAMEAuthorityRuleAppliesAtEveryPosition()
    {
        // The matrix, in one place. Four rounds of review each found the next pair where a nested
        // authority was judged by a rule that differed from the top level's - a password marker
        // required here but not there, a scan that stopped at whitespace here but not there. There
        // is now one predicate and one boundary; the ONLY thing position changes is a fact - does
        // the redaction scan this URL at all - so exactly two of these eight cells may differ, and
        // both differ in the safe direction.
        //
        // Read it as a table: same authority, once alone and once inside another URL's path.
        String[][] matrix = {
            // authority                       top level                 nested
            {"user:s3cr3t\u0020ok@host.example", "REFUSE", "REFUSE"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            {"ghp_s3cr3t@host.example", "ALLOW", "REFUSE"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            {"user:s3cr3t@host.example", "ALLOW", "REFUSE"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        };
        for (String[] row : matrix)
        {
            String top = "https://" + row[0] + "/x.git"; //$NON-NLS-1$ //$NON-NLS-2$
            String nested = "https://clean.example/r/https://" + row[0] + "/x.git"; //$NON-NLS-1$ //$NON-NLS-2$
            assertVerdict("top level: " + row[0], row[1], top); //$NON-NLS-1$
            assertVerdict("nested: " + row[0], row[2], nested); //$NON-NLS-1$
        }
        // The ssh row needs its own scheme, so it is spelled out rather than squeezed into the
        // table above. It is the row that must read ALLOW on both sides: git documents it.
        assertVerdict("top level: ssh login", "ALLOW", "ssh://git@host.example/x.git"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertVerdict("nested: ssh login", "ALLOW", //$NON-NLS-1$ //$NON-NLS-2$
            "https://clean.example/r/ssh://git@host.example/x.git"); //$NON-NLS-1$
        // Its PASSWORD variant is not exempt - a ':' is a password wherever it rides - so it falls
        // back to the ordinary row and reads exactly like 'user:pass@host': allowed at the top
        // level because the redaction masks it there, refused nested because nothing does. Written
        // out because the obvious guess is "a password must always be refused", and that guess is
        // what this whole check does NOT do: it refuses what cannot be masked, not every secret.
        // (This case first asserted REFUSE on both sides and the matrix caught it.)
        assertVerdict("top level: ssh with a password", "ALLOW", //$NON-NLS-1$ //$NON-NLS-2$
            "ssh://git:s3cr3t@host.example/x.git"); //$NON-NLS-1$
        assertEquals("...and that is the masking it relies on", //$NON-NLS-1$
            "ssh://***@host.example/x.git", //$NON-NLS-1$
            GitRedaction.redactCredentialUrls("ssh://git:s3cr3t@host.example/x.git")); //$NON-NLS-1$
        assertVerdict("nested: ssh with a password", "REFUSE", //$NON-NLS-1$ //$NON-NLS-2$
            "https://clean.example/r/ssh://git:s3cr3t@host.example/x.git"); //$NON-NLS-1$

        // The two cells that DO differ differ for one stated reason, and this is that reason: at the
        // top level the redaction masks them, nested it does not touch the text at all. Asserting
        // the verdicts alone would leave "they differ" unexplained - and unnoticed if it changed.
        assertEquals("the top-level token is allowed because it is MASKED", //$NON-NLS-1$
            "https://***@host.example/x.git", //$NON-NLS-1$
            GitRedaction.redactCredentialUrls("https://ghp_s3cr3t@host.example/x.git")); //$NON-NLS-1$
        String nestedToken = "https://clean.example/r/https://ghp_s3cr3t@host.example/x.git"; //$NON-NLS-1$
        assertEquals("...and the nested one is refused because nothing masks it", nestedToken, //$NON-NLS-1$
            GitRedaction.redactCredentialUrls(nestedToken));
    }

    /**
     * Asserts the verdict of {@link GitUrls#storedTextFlaw} on one authority, in the words the
     * matrix above is written in.
     *
     * @param where which cell of the matrix this is, for the failure message
     * @param expected {@code "REFUSE"} or {@code "ALLOW"}
     * @param text the stored value to judge
     */
    private static void assertVerdict(String where, String expected, String text)
    {
        GitUrls.StoredRemoteFlaw flaw = GitUrls.storedTextFlaw(text);
        if ("REFUSE".equals(expected)) //$NON-NLS-1$
        {
            assertEquals(where + " -> " + text, //$NON-NLS-1$
                GitUrls.StoredRemoteFlaw.UNMASKABLE_CREDENTIAL, flaw);
        }
        else
        {
            assertNull(where + " -> " + text, flaw); //$NON-NLS-1$
        }
    }

    @Test
    public void testANestedSshLoginIsNotACredential()
    {
        // The same doctrine the INPUT guard rules by: for ssh, a userinfo with no password marker is
        // the login git documents - it is the alternative this tool's guide recommends. Refusing it
        // for standing inside another URL's path would judge one spelling by two rules.
        assertNull("a nested ssh LOGIN is not a credential", //$NON-NLS-1$
            GitUrls.storedTextFlaw("https://mirror.example/proxy/ssh://git@github.com/acme/r.git")); //$NON-NLS-1$
        assertNull("...git+ssh and ssh+git spell the same thing", //$NON-NLS-1$
            GitUrls.storedTextFlaw("https://mirror.example/p/git+ssh://git@github.com/a/r.git")); //$NON-NLS-1$
        // ...but a PASSWORD there is a credential, and http(s) userinfo is one whatever it looks
        // like - that is where a token rides. Both are what the exemption must not swallow.
        assertEquals("a password in a nested ssh URL is still a credential", //$NON-NLS-1$
            GitUrls.StoredRemoteFlaw.UNMASKABLE_CREDENTIAL,
            GitUrls.storedTextFlaw("https://mirror.example/p/ssh://git:s3cr3t@github.com/a/r.git")); //$NON-NLS-1$
        assertEquals("...and so is a bare token in a nested https URL", //$NON-NLS-1$
            GitUrls.StoredRemoteFlaw.UNMASKABLE_CREDENTIAL,
            GitUrls.storedTextFlaw("https://mirror.example/p/https://ghp_s3cr3t@github.com/a/r.git")); //$NON-NLS-1$
        // ...and an unknown scheme gets no exemption: only ssh documents a bare user name.
        assertEquals("an exotic scheme is not exempt", //$NON-NLS-1$
            GitUrls.StoredRemoteFlaw.UNMASKABLE_CREDENTIAL,
            GitUrls.storedTextFlaw("https://mirror.example/p/ftp://user@host/a/r.git")); //$NON-NLS-1$
    }

    @Test
    public void testStoredTextFlawFindsTheQueryWhereTheRedactionDoes()
    {
        // The redaction looks for a URL's query from the START of the authority, and that scan stops
        // at the first ASCII whitespace - so in the URL below it never reaches the '?' at all and
        // masks NOTHING. A check that looked for the query from the end of the PATH instead would
        // find that '?', take the tail for a masked query, skip it, and hand the credential back.
        String pastWhitespace = "https://host\u0020name/r.git?user:s3cr3t@evil"; //$NON-NLS-1$
        assertEquals("a query the redaction never reaches must not be treated as masked", //$NON-NLS-1$
            GitUrls.StoredRemoteFlaw.UNMASKABLE_CREDENTIAL, GitUrls.storedTextFlaw(pastWhitespace));
        // Positive control: this is what the redaction really does with it - nothing at all.
        assertEquals("the redaction masks nothing here", pastWhitespace, //$NON-NLS-1$
            GitRedaction.redactCredentialUrls(pastWhitespace));
        assertEquals("...and the same with a fragment", //$NON-NLS-1$
            GitUrls.StoredRemoteFlaw.UNMASKABLE_CREDENTIAL,
            GitUrls.storedTextFlaw("https://host\u0020name/r.git#user:s3cr3t@evil")); //$NON-NLS-1$

        // ...while a query the redaction DOES reach is still trusted to it, delimiter and all. The
        // two cases differ only in that whitespace, which is the whole point.
        String reached = "https://host/r.git?user:s3cr3t@evil"; //$NON-NLS-1$
        assertNull("a query the redaction reaches is masked, so it is not refused", //$NON-NLS-1$
            GitUrls.storedTextFlaw(reached));
        assertEquals("...and this is that masking", "https://host/r.git?***", //$NON-NLS-1$ //$NON-NLS-2$
            GitRedaction.redactCredentialUrls(reached));
        // A query that opens before the path does, too: there the redaction masks from the '?' on.
        String noPath = "https://host?a=b/c@d"; //$NON-NLS-1$
        assertNull("a URL with no path at all is judged the same way", //$NON-NLS-1$
            GitUrls.storedTextFlaw(noPath));
        assertEquals("...and its query is masked whole", "https://host?***", //$NON-NLS-1$ //$NON-NLS-2$
            GitRedaction.redactCredentialUrls(noPath));
        // ...but whitespace INSIDE that query ends the masking, and what follows is verbatim again -
        // so the accepted over-reach on a delimiter-before-the-'@' authority still fires there.
        assertEquals("a query the redaction abandons mid-way is refused", //$NON-NLS-1$
            GitUrls.StoredRemoteFlaw.UNMASKABLE_CREDENTIAL,
            GitUrls.storedTextFlaw("https://host?a\u0020b@c")); //$NON-NLS-1$
    }

    @Test
    public void testAQueryTheRedactionCannotReachIsRefused()
    {
        // Whitespace in the AUTHORITY stops the redaction's query scan before it ever sees the '?',
        // so a query it would have masked whole is printed as it stands - and this shape carries no
        // '@' at all, which is why every userinfo rule walks past it.
        String hidden = "https://exa\u0020mple.com/repo.git?access_token=ghp_s3cr3t"; //$NON-NLS-1$
        assertEquals("a query the redaction cannot get to must be refused", //$NON-NLS-1$
            GitUrls.StoredRemoteFlaw.UNMASKABLE_CREDENTIAL, GitUrls.storedTextFlaw(hidden));
        // Positive control: this is what the caller would otherwise be handed - the whole thing.
        assertEquals("the redaction masks nothing here", hidden, //$NON-NLS-1$
            GitRedaction.redactCredentialUrls(hidden));
        assertEquals("...and a fragment is hidden from it the same way", //$NON-NLS-1$
            GitUrls.StoredRemoteFlaw.UNMASKABLE_CREDENTIAL,
            GitUrls.storedTextFlaw("https://exa\u0020mple.com/r.git#access_token=ghp_s3cr3t")); //$NON-NLS-1$

        // No guess is made about the CONTENT, deliberately: the redaction masks a query wholesale
        // rather than telling 'access_token' from 'depth', and a check that refused only the
        // token-looking ones would be that same list of parameter names by another name. So this is
        // refused too - and it costs nothing real, because whitespace before the first '/' is
        // whitespace in the HOST and such a remote cannot fetch at all (measured: "fatal: unable to
        // access '...': URL using bad/illegal format or missing URL").
        assertEquals("a harmless query behind the same blindness is refused on the same rule", //$NON-NLS-1$
            GitUrls.StoredRemoteFlaw.UNMASKABLE_CREDENTIAL,
            GitUrls.storedTextFlaw("https://exa\u0020mple.com/repo.git?depth=1")); //$NON-NLS-1$

        // ...and the DECLARED query/fragment boundary is untouched: where the redaction reaches the
        // query, it stays the redaction's business. These two are the ones that would turn red if
        // this rule were widened into "a query is suspicious".
        assertNull("a query the redaction reaches is masked, so it is still not refused", //$NON-NLS-1$
            GitUrls.storedTextFlaw("https://example.com/r.git?access_token=sec\u0020ret")); //$NON-NLS-1$
        assertNull("...and neither is one with a ':'-marked '@' in it", //$NON-NLS-1$
            GitUrls.storedTextFlaw("https://example.com/r.git?tok:en@x")); //$NON-NLS-1$
        // ...and whitespace in an authority with nothing behind it is still not refused: there is
        // nothing there the redaction failed to mask.
        assertNull("whitespace in an authority alone is not a leak", //$NON-NLS-1$
            GitUrls.storedTextFlaw("https://exa\u0020mple.com/team/repo.git")); //$NON-NLS-1$
        assertNull("...nor whitespace in the PATH before a query the redaction reaches", //$NON-NLS-1$
            GitUrls.storedTextFlaw("https://example.com/team/my\u0020repo.git")); //$NON-NLS-1$
    }

    @Test
    public void testStoredTextFlawRefusesARawControlCharacterOnItsOwn()
    {
        // The second thing the redaction cannot do: it masks credentials, it never REMOVES a byte.
        // The OUTPUT escaping does spell such a byte '\xNN' rather than passing it through, but that
        // only makes it safe to RENDER; what is judged here is the stored entry - here with no
        // credential anywhere, which is why the credential rule alone would let it through.
        assertEquals("a control byte in a stored URL is refused whatever the output escaping later " //$NON-NLS-1$
            + "does with it", //$NON-NLS-1$
            GitUrls.StoredRemoteFlaw.CONTROL_CHARACTER,
            GitUrls.storedTextFlaw("https://exa\u001bmple.com/r.git")); //$NON-NLS-1$
        assertEquals("...and one in a remote NAME just as much - 'remote -v' prints that too", //$NON-NLS-1$
            GitUrls.StoredRemoteFlaw.CONTROL_CHARACTER,
            GitUrls.storedTextFlaw("ori\u001bgin")); //$NON-NLS-1$
        assertEquals("...DEL included", GitUrls.StoredRemoteFlaw.CONTROL_CHARACTER, //$NON-NLS-1$
            GitUrls.storedTextFlaw("https://example.com/r\u007f.git")); //$NON-NLS-1$

        // The CREDENTIAL diagnosis outranks it when both are present, and it has to: every ASCII
        // whitespace character but the plain space is itself a C0 byte, so a control-first order
        // would relabel the whitespace-split credentials this check was written for.
        assertEquals("a tab-split credential is a CREDENTIAL, not a stray control byte", //$NON-NLS-1$
            GitUrls.StoredRemoteFlaw.UNMASKABLE_CREDENTIAL,
            GitUrls.storedTextFlaw("https://user:s3cr3t\tok@example.com/r.git")); //$NON-NLS-1$

        // And it stays off everything legitimate: a Unicode space is not a control character, and
        // neither is anything in an ordinary remote.
        assertNull("U+2003 is no control character - such a credential is still REDACTED", //$NON-NLS-1$
            GitUrls.storedTextFlaw("https://secret\u2003name@example.com/r.git")); //$NON-NLS-1$
        assertNull("an ordinary remote carries none", //$NON-NLS-1$
            GitUrls.storedTextFlaw("https://example.com/team/my\u0020repo.git")); //$NON-NLS-1$
    }

    @Test
    public void testStoredTextFlawJudgesAHugeNameWithoutCopyingIt()
    {
        // A subsection name is untrusted text of unbounded length, and it is judged BEFORE
        // safeRemoteName's bounded buffer ever runs. A slice taken to decide - 'the tail after
        // scheme://', which has no '/' to stop at here - would let such a name charge the check for
        // its whole size on every remote-reaching command.
        String huge = "https://" + "a".repeat(4_000_000); //$NON-NLS-1$ //$NON-NLS-2$

        // Positive control: the meter has to be able to SEE a copy of this string, or "the check
        // allocates little" would be true of a measurement that sees nothing at all.
        long copying = allocatedBy(() -> huge.substring("https://".length())); //$NON-NLS-1$
        assertTrue("the allocation meter must see a copy of the name (" + copying + " bytes)", //$NON-NLS-1$ //$NON-NLS-2$
            copying >= huge.length());

        long judging = allocatedBy(() -> GitUrls.storedTextFlaw(huge));

        assertTrue("judging the name must not copy it: " + judging + " bytes against " + copying //$NON-NLS-1$ //$NON-NLS-2$
            + " for one copy", judging < copying / 8); //$NON-NLS-1$
        // ...and it still answers correctly on it: an authority of 4 million letters carries no '@'.
        assertNull("a huge but harmless name must not be refused", allocationSink); //$NON-NLS-1$
    }

    /** Where a measured result is parked, so the JIT cannot drop the work as dead code. */
    private static volatile Object allocationSink;

    /**
     * Bytes allocated by the calling thread while {@code work} runs.
     * <p>
     * Read from the thread MX bean rather than from the heap, so a garbage collection in the middle
     * cannot hide the allocation. Reached by REFLECTION through the platform class loader:
     * {@code com.sun.management} is not a {@code java.*} package, so a direct reference would need
     * this test fragment to import it from OSGi - and the measurement is a test concern, not a
     * reason to widen the bundle's wiring.
     * <p>
     * Nothing here is assumed away. When the bean cannot meter allocation it answers {@code -1} and
     * the caller's positive control - which demands that a real copy be SEEN - fails loudly, rather
     * than a skipped case reporting success for a measurement that never happened.
     *
     * @param work the work to measure; its result is parked so it cannot be optimised away
     * @return the bytes allocated by this thread during it, or a value that fails the positive
     *         control when this JVM cannot meter it
     */
    private static long allocatedBy(java.util.function.Supplier<Object> work)
    {
        // Warm up: the first call through a path allocates its own bookkeeping, which would
        // otherwise be counted against the work under test.
        allocationSink = work.get();
        long before = threadAllocatedBytes();
        allocationSink = work.get();
        return threadAllocatedBytes() - before;
    }

    /**
     * @return the running thread's allocation counter, or {@code 0} when this JVM does not keep one
     */
    private static long threadAllocatedBytes()
    {
        try
        {
            Class<?> hotspotBean = Class.forName("com.sun.management.ThreadMXBean", false, //$NON-NLS-1$
                ClassLoader.getPlatformClassLoader());
            Object bean = java.lang.management.ManagementFactory.getThreadMXBean();
            if (!hotspotBean.isInstance(bean))
            {
                return 0;
            }
            Object bytes = hotspotBean.getMethod("getThreadAllocatedBytes", long.class) //$NON-NLS-1$
                .invoke(bean, Thread.currentThread().getId());
            return Math.max(0, ((Long)bytes).longValue());
        }
        catch (ReflectiveOperationException | ClassCastException e)
        {
            return 0;
        }
    }

    @Test
    public void testSafeRemoteNameKeepsTheRefusalActionable()
    {
        assertEquals("origin", GitRemoteCheck.safeRemoteName("origin")); //$NON-NLS-1$ //$NON-NLS-2$

        // A remote name written in any script is legal and must SURVIVE, or the refusal names no
        // remote and the operator cannot act on it: the bundle's existing sanitizers strip everything
        // outside [a-zA-Z0-9_-] and would reduce this one to an empty string.
        // 'istoki' - a real, legal remote name with not one ASCII letter in it.
        String cyrillic = "\u0438\u0441\u0442\u043e\u043a\u0438"; //$NON-NLS-1$
        assertEquals("a Cyrillic remote name must survive intact", cyrillic, //$NON-NLS-1$
            GitRemoteCheck.safeRemoteName(cyrillic));

        // A config subsection name is UNTRUSTED text: a control character in it would travel into the
        // error, the log and the model's context. Built from code points, never a raw byte.
        String hostile = "ori" + (char)0x00 + "gin" + (char)0x1B + (char)0x7F; //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("C0 and DEL must be stripped", "origin", GitRemoteCheck.safeRemoteName(hostile)); //$NON-NLS-1$ //$NON-NLS-2$

        // ...and it is bounded, so a huge name cannot flood the response.
        String bounded = GitRemoteCheck.safeRemoteName("x".repeat(200)); //$NON-NLS-1$
        assertTrue("the echoed name must be bounded to 80 characters, was " + bounded.length(), //$NON-NLS-1$
            bounded.length() <= 80);
        assertTrue("the beginning must stay recognisable: " + bounded, //$NON-NLS-1$
            bounded.startsWith("xxxxxxxxxxxxxxxxxxxx")); //$NON-NLS-1$
    }

    @Test
    public void testARemoteNameThatCouldBeACredentialIsWithheld()
    {
        // git enumerates whatever stands in the subsection header, and a URL is a legal name there:
        // '[remote "https://user:s3cr3t@example.com"]'. Echoing it would hand back the very thing the
        // refusal exists to withhold - and redacting it instead would tie this message to the
        // best-effort redactor, whose reach is exactly what storedRemoteRefusal refuses to depend on.
        String credentialName = "https://user:s3cr3t-in-the-name@example.com"; //$NON-NLS-1$
        String withheld = GitRemoteCheck.safeRemoteName(credentialName);
        assertFalse("the credential in the NAME must not be echoed: " + withheld, //$NON-NLS-1$
            withheld.contains("s3cr3t-in-the-name")); //$NON-NLS-1$
        assertFalse("nor the host it was stored for: " + withheld, //$NON-NLS-1$
            withheld.contains("example.com")); //$NON-NLS-1$
        // ...and it has to SAY it was withheld, or the reader takes the placeholder for the name.
        assertTrue("a withheld name must say so: " + withheld, withheld.contains("withheld")); //$NON-NLS-1$ //$NON-NLS-2$

        // All three carriers, not just the userinfo: a credential rides in a query or a fragment just
        // as well, and the redaction's own scan stops at either one.
        assertEquals("a query in the name is withheld the same way", withheld, //$NON-NLS-1$
            GitRemoteCheck.safeRemoteName("https://example.com/r.git?access_token=s3cr3t")); //$NON-NLS-1$
        assertEquals("...and a fragment", withheld, //$NON-NLS-1$
            GitRemoteCheck.safeRemoteName("https://example.com/r.git#s3cr3t")); //$NON-NLS-1$
        // ...and with no scheme at all, where the redactor would not even look: the '@' decides.
        assertEquals("...and a scheme-less 'user:pass@host'", withheld, //$NON-NLS-1$
            GitRemoteCheck.safeRemoteName("user:s3cr3t@example.com")); //$NON-NLS-1$

        // Withholding may not become the default answer: an everyday name carries none of the three.
        assertEquals("origin", GitRemoteCheck.safeRemoteName("origin")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("a dot, a dash and an underscore are ordinary name characters", //$NON-NLS-1$
            "my_remote-2.old", GitRemoteCheck.safeRemoteName("my_remote-2.old")); //$NON-NLS-1$ //$NON-NLS-2$

        // The marker may sit PAST the part that would be printed, and that is the dangerous case, not
        // a harmless one: in 'https://user:<secret>@host' the prefix IS the credential, so shortening
        // such a name would print the secret and cut away only the '@' that gives it away. The whole
        // name is therefore inspected, not just its printable head.
        String secretBeforeAMarkerPastTheBound = "https://user:" + "s".repeat(500) + "@example.com"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String withheldTooBig = GitRemoteCheck.safeRemoteName(secretBeforeAMarkerPastTheBound);
        assertFalse("the head of a long credential name must not be echoed: " + withheldTooBig, //$NON-NLS-1$
            withheldTooBig.contains("ssssssssssssssssssss")); //$NON-NLS-1$
        assertEquals("a marker past the bound withholds the name like any other", withheld, //$NON-NLS-1$
            withheldTooBig);

        // ...while a long name with no marker anywhere is still SHORTENED, not withheld: dropping
        // that would make every over-long name unactionable.
        String shortened = GitRemoteCheck.safeRemoteName("y".repeat(500)); //$NON-NLS-1$
        assertFalse("a long name without a marker must not be withheld: " + shortened, //$NON-NLS-1$
            shortened.contains("withheld")); //$NON-NLS-1$
        assertTrue("...it is the ordinary shortening: " + shortened, shortened.endsWith("...")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("...bounded like any other, was " + shortened.length(), shortened.length() <= 80); //$NON-NLS-1$
    }

    @Test
    public void testSigningAndUrlGuardsDoNotOverReject()
    {
        // -S means GPG-sign only on a commit-producing subcommand; on log/diff it is the pickaxe
        // search and on blame an unrelated option - those must keep working.
        assertAccepted("log -Spassword"); //$NON-NLS-1$
        assertAccepted("log -S \"needle\""); //$NON-NLS-1$
        assertAccepted("diff -Sneedle"); //$NON-NLS-1$
        // NOT 'blame -S': there it is --ignore-revs-file, i.e. a file operand (see
        // testMoreFileReadingOptionsAreRejected). The pickaxe spellings above stay accepted.
        // 'commit -s' is --signoff, not signing.
        assertAccepted("commit -s -m msg"); //$NON-NLS-1$
        // A URL inside ordinary text (a commit message) is not a remote and must not be refused.
        assertAccepted("commit -m \"see https://user@example.com for details\""); //$NON-NLS-1$
        // A remote URL with a QUERY is refused outright now (a token rides there just as well as in
        // the userinfo, and remote add/set-url would persist it) - see
        // testCredentialsInAUrlQueryAreRedacted.
        assertRejected("push https://example.com/r.git?ref=user@host"); //$NON-NLS-1$
        // A search string or a message is never a remote, so a URL inside one is not refused.
        assertAccepted("log -S https://user@example.com"); //$NON-NLS-1$
        assertAccepted("log --grep=https://user@example.com"); //$NON-NLS-1$
    }

    @Test
    public void testSigningIsNeutralizedByConfigNotByTheParser()
    {
        // Signing spellings are NOT parse errors any more: enumerating them would mean reimplementing
        // git's per-subcommand option arity, and every attempt at that produced false rejections of
        // legitimate values ('commit -m -S', 'log -S<text>', 'commit -mSubject'). They are accepted
        // here and neutralized where it is airtight - in the executed command's configuration.
        assertAccepted("commit -S -m msg"); //$NON-NLS-1$
        assertAccepted("commit --gpg-sign -m msg"); //$NON-NLS-1$
        assertAccepted("tag -s v1.0"); //$NON-NLS-1$
        assertAccepted("push --signed origin main"); //$NON-NLS-1$
        assertAccepted("commit -m -S"); // a message that looks like a flag //$NON-NLS-1$
        assertAccepted("tag -l --format -s"); //$NON-NLS-1$

        List<String> hardened = GitEnvironment.nonInteractiveConfigForTest();
        assertTrue("the signing config must be off: " + hardened, //$NON-NLS-1$
            hardened.contains("commit.gpgSign=false") && hardened.contains("tag.gpgSign=false") //$NON-NLS-1$ //$NON-NLS-2$
                && hardened.contains("push.gpgSign=false") //$NON-NLS-1$
                && hardened.contains("tag.forceSignAnnotated=false")); //$NON-NLS-1$
        assertTrue("no usable signing program may remain: " + hardened, //$NON-NLS-1$
            hardened.contains("gpg.program=/nonexistent/edt-mcp-signing-disabled") //$NON-NLS-1$
                && hardened.contains("gpg.ssh.program=/nonexistent/edt-mcp-signing-disabled")); //$NON-NLS-1$
        assertTrue("ssh key discovery must not become interactive: " + hardened, //$NON-NLS-1$
            hardened.contains("gpg.ssh.defaultKeyCommand=")); //$NON-NLS-1$
    }

    @Test
    public void testOptionValuesAndOperandsAreNotScannedAsFlags()
    {
        // A value that merely looks like a flag is an operand, not an option.
        assertAccepted("commit -m \"-Subject line\""); //$NON-NLS-1$
        assertAccepted("tag -l -- -urgent"); //$NON-NLS-1$
    }

    @Test
    public void testCredentialUrlIsCaughtDespiteSurroundingWhitespace()
    {
        // git would persist the trimmed value, so leading whitespace must not hide the userinfo.
        assertRejected("remote add origin \" https://ghp_token@example.com/r.git\""); //$NON-NLS-1$
    }

    @Test
    public void testUrlInAMessageValueIsNotRejected()
    {
        // A commit message that mentions a URL is not a remote.
        assertAccepted("commit -m \"https://user@example.com is the contact\""); //$NON-NLS-1$
        assertAccepted("commit --message=\"ping https://user@example.com\""); //$NON-NLS-1$
    }

    @Test
    public void testRedactionCoversAUnicodeSpaceInsideUserinfo()
    {
        // The scan must stop only on ASCII whitespace: a Unicode space inside the userinfo is part of
        // it, so stopping there would leave the secret in place.
        String output = "fatal: could not read from https://secret name@example.com/r.git";

        String redacted = GitRedaction.redactCredentialUrls(output);

        assertFalse("the secret must not survive: " + redacted, redacted.contains("secret")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the host must stay readable: " + redacted, //$NON-NLS-1$
            redacted.contains("https://***@example.com/r.git")); //$NON-NLS-1$
    }

    @Test
    public void testFileReadingOptionsAreRejectedOnAllowlistedSubcommands()
    {
        // The diff-operand guard cannot see these: the path is an option VALUE, not an operand.
        assertRejected("blame --contents /etc/passwd -- tracked.txt"); //$NON-NLS-1$
        assertRejected("blame --contents=/etc/passwd -- tracked.txt"); //$NON-NLS-1$
        assertRejected("commit --file /etc/passwd"); //$NON-NLS-1$
        assertRejected("commit -F /etc/passwd"); //$NON-NLS-1$
        assertRejected("tag -F /etc/passwd v1.0"); //$NON-NLS-1$
        assertRejected("add --pathspec-from-file /etc/passwd"); //$NON-NLS-1$

        // '-F' means --fixed-strings for log, which must keep working.
        assertAccepted("log -F --grep=needle"); //$NON-NLS-1$
        assertAccepted("blame -- tracked.txt"); //$NON-NLS-1$
    }

    @Test
    public void testStrategyOptionIsRejectedBecauseItNamesAProgram()
    {
        // git runs 'git-<strategy>' from PATH, so a strategy name is an arbitrary program.
        assertRejected("merge --no-ff -s pwn other"); //$NON-NLS-1$
        assertRejected("merge --strategy=pwn other"); //$NON-NLS-1$
        assertRejected("pull -spwn origin main"); //$NON-NLS-1$
        assertRejected("merge -nspwn other"); // a CLUSTER: git reads '-n -s pwn' //$NON-NLS-1$

        // 'cherry-pick -s' / 'revert -s' are --signoff, not --strategy: they must keep working.
        assertAccepted("cherry-pick -s abc123"); //$NON-NLS-1$
        assertAccepted("revert -s abc123"); //$NON-NLS-1$

        // '-s' means --no-patch for log/show, and -X only configures the built-in strategy.
        assertAccepted("log -s"); //$NON-NLS-1$
        assertAccepted("show -s HEAD"); //$NON-NLS-1$
        assertAccepted("merge -X ours other"); //$NON-NLS-1$
        // An ATTACHED strategy-option value carries an 's' but no flag after it.
        assertAccepted("merge -Xours other"); //$NON-NLS-1$
        assertAccepted("pull -Xtheirs origin main"); //$NON-NLS-1$
        assertAccepted("merge -mfixes other"); //$NON-NLS-1$
    }

    @Test
    public void testCredentialUrlNormalizationIsConsistent()
    {
        // A Unicode space is not trimmed by trim() but is by strip(): with two different
        // normalizations the scheme guard saw a URL while the credential guard did not, and the
        // secret was persisted.
        assertRejected("remote add origin  https://ghp_secret@host/r.git"); //$NON-NLS-1$
        // A control character inside the URL ends the whitespace-based scanning before the '@',
        // hiding the credential from every check while git still accepts the URL. It has to be
        // QUOTED to reach git as one token - unquoted, the tokenizer splits on it.
        assertRejected("remote add origin \"https://user:ghp_secret\n@host/r.git\""); //$NON-NLS-1$
        assertRejected("push \"https://user:ghp_secret\t@host/r.git\""); //$NON-NLS-1$
    }

    @Test
    public void testAnEncodingOptionCannotHideTheOutputFromRedaction()
    {
        // git would emit UTF-16 bytes that this tool decodes as UTF-8, so a credential in the output
        // no longer looks like a URL to the redaction.
        assertRejected("log --encoding=UTF-16 -1"); //$NON-NLS-1$
        // Resolved per traversed directory, so it escapes the work tree from a nested one.
        assertRejected("ls-files --others --exclude-per-directory=../../secret.rules"); //$NON-NLS-1$
    }

    @Test
    public void testTheCommandStringItselfIsBounded()
    {
        StringBuilder huge = new StringBuilder("commit -m "); //$NON-NLS-1$
        for (int i = 0; i < GitCommand.MAX_COMMAND_CHARS; i++)
        {
            huge.append('a');
        }

        // Everything reflected back (the echoed command, errors, the consent preview) derives from
        // this string, so an unbounded one would flood the response, the log and the dialog.
        assertRejected(huge.toString());
    }

    @Test
    public void testRevParseGitDirIsAllowedButNowhereElse()
    {
        // 'rev-parse --git-dir' PRINTS the resolved path - it redirects nothing, and it is the
        // documented way to ask where the repository is.
        assertAccepted("rev-parse --git-dir"); //$NON-NLS-1$
        // Everything else keeps the redirection blocked, including the value form.
        assertRejected("rev-parse --git-dir=/elsewhere/.git"); //$NON-NLS-1$
        assertRejected("status --git-dir"); //$NON-NLS-1$
        assertRejected("log --git-dir"); //$NON-NLS-1$
    }

    @Test
    public void testOrdinaryValuesThatLookLikePathsAreNotRefused()
    {
        // A leading '/' does not make a value a path: these read nothing, and refusing them broke
        // ordinary searches and messages.
        assertAccepted("log --grep=/api/v1/users"); //$NON-NLS-1$
        assertAccepted("commit -m \"/fix search endpoint\""); //$NON-NLS-1$
        assertAccepted("tag -a v2 -m \"/v2 release notes\""); //$NON-NLS-1$
        assertAccepted("stash push -m \"/wip: quick fix\""); //$NON-NLS-1$
    }

    @Test
    public void testOrderFileIsAFileOptionForLogAndShowToo()
    {
        // '-O<orderfile>' is a diff option, and log/show accept diff options - the containment check
        // has to follow it there as well. Decided against a real work tree, like the diff case.
        java.nio.file.Path root;
        java.nio.file.Path outside;
        try
        {
            root = java.nio.file.Files.createTempDirectory("edt-mcp-git-order-root"); //$NON-NLS-1$
            outside = java.nio.file.Files.createTempFile("edt-mcp-order", ".txt"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        catch (java.io.IOException e)
        {
            throw new IllegalStateException(e);
        }
        try
        {
            java.nio.file.Path canonicalRoot = root.toRealPath();
            String outsidePath = outside.toRealPath().toString();

            assertNotNull("log must follow -O into the cluster", //$NON-NLS-1$
                GitOperands.escapingCandidate("-pO" + outsidePath, "log", canonicalRoot)); //$NON-NLS-1$ //$NON-NLS-2$
            assertNotNull("show must too", //$NON-NLS-1$
                GitOperands.escapingCandidate("-O" + outsidePath, "show", canonicalRoot)); //$NON-NLS-1$ //$NON-NLS-2$
            assertNull("the pickaxe value is still left alone", //$NON-NLS-1$
                GitOperands.escapingCandidate("-S" + outsidePath, "log", canonicalRoot)); //$NON-NLS-1$ //$NON-NLS-2$
        }
        catch (java.io.IOException e)
        {
            throw new IllegalStateException(e);
        }
        finally
        {
            try
            {
                java.nio.file.Files.deleteIfExists(outside);
                java.nio.file.Files.deleteIfExists(root);
            }
            catch (java.io.IOException ignored)
            {
                // best-effort cleanup
            }
        }
    }

    @Test
    public void testFileRemotesAreRefused()
    {
        // A 'file://' remote reads - and on a push WRITES - a repository anywhere on disk, and that
        // path lives inside a URI where the containment check cannot see it.
        assertRejected("push file:///tmp/bare HEAD:main"); //$NON-NLS-1$
        assertRejected("remote add backup file:///tmp/bare"); //$NON-NLS-1$
        assertRejected("fetch file://C:/other/repo.git"); //$NON-NLS-1$

        // The normal remotes stay accepted.
        assertAccepted("push https://example.com/repo.git main"); //$NON-NLS-1$
        assertAccepted("fetch ssh://git@example.com/repo.git"); //$NON-NLS-1$
    }

    @Test
    public void testAPlainSshUserIsARemoteNotACredential()
    {
        // 'ssh://[user@]server/project.git' is how git documents an SSH remote - an explicit user or
        // a non-default port needs exactly that spelling, and it is the alternative the guide
        // recommends, so refusing it would break the advice.
        assertAccepted("push ssh://git@example.com/project.git main"); //$NON-NLS-1$
        assertAccepted("remote add origin ssh://git@example.com:2222/project.git"); //$NON-NLS-1$
        assertAccepted("fetch git+ssh://user@host/repo.git"); //$NON-NLS-1$

        // A PASSWORD is still a credential, wherever it rides - and for http(s) any userinfo is,
        // since a token is commonly passed as the user name itself.
        assertRejected("push ssh://user:secret@example.com/project.git"); //$NON-NLS-1$
        // A password hiding after a SECOND '@' (an email-style user name in front of it).
        assertRejected("push ssh://user@example.com:secret@host/project.git"); //$NON-NLS-1$
        // Percent encoding does not hide it either: git decodes '%3A' back to ':'.
        assertRejected("push ssh://user%3Asecret@example.com/project.git"); //$NON-NLS-1$
        assertRejected("push ssh://user%3asecret@example.com/project.git"); //$NON-NLS-1$
        // The exemption must reach an option-ATTACHED url too.
        assertAccepted("push --repo=ssh://git@host/repo.git"); //$NON-NLS-1$
        assertRejected("remote add origin https://ghp_token@example.com/repo.git"); //$NON-NLS-1$
    }

    @Test
    public void testAnUnsupportedSubcommandThatIsAUrlIsRedacted()
    {
        // A pasted remote URL in the SUBCOMMAND position still reaches the "not supported" error.
        try
        {
            GitCommand.parseCommand("https://ghp_s3cret@example.com/repo.git"); //$NON-NLS-1$
            fail("a URL is not a subcommand"); //$NON-NLS-1$
        }
        catch (CommandRejectedException expected)
        {
            assertFalse("the credential must not be echoed: " + expected.getMessage(), //$NON-NLS-1$
                expected.getMessage().contains("ghp_s3cret")); //$NON-NLS-1$
            assertTrue("the host must stay, or the error is not actionable: " //$NON-NLS-1$
                + expected.getMessage(), expected.getMessage().contains("example.com")); //$NON-NLS-1$
        }
    }

    @Test
    public void testARefusalDoesNotEchoTheOptionValue()
    {
        // A refused command can carry a secret in the value of the very option that got it refused,
        // and the error text travels to the client, the model's context and the request history.
        // The cluster forms are covered too: a short option's value has no '=' to cut at.
        try
        {
            GitCommand.parseCommand("fetch --config=http.extraHeader=Authorization:Bearer_s3cret origin"); //$NON-NLS-1$
            fail("a blocked option must be rejected"); //$NON-NLS-1$
        }
        catch (CommandRejectedException expected)
        {
            String message = expected.getMessage();
            assertFalse("the secret must not be echoed back: " + message, //$NON-NLS-1$
                message.contains("s3cret")); //$NON-NLS-1$
            assertTrue("the option NAME must stay, or the error is not actionable: " + message, //$NON-NLS-1$
                message.contains("--config")); //$NON-NLS-1$
        }

        // A SHORT option carries its value attached, and that value may itself contain an '='.
        for (String command : new String[]{"commit -FBearer_s3cret", //$NON-NLS-1$
            "commit -FBearer_s3cret=x", "blame -wSBearer_s3cret -- tracked.bsl", //$NON-NLS-1$ //$NON-NLS-2$
            "merge -nsBearer_s3cret other"}) //$NON-NLS-1$
        {
            try
            {
                GitCommand.parseCommand(command);
                fail("expected rejection of '" + command + "'"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            catch (CommandRejectedException expected)
            {
                assertFalse("the secret must not be echoed for '" + command + "': " //$NON-NLS-1$ //$NON-NLS-2$
                    + expected.getMessage(), expected.getMessage().contains("Bearer_s3cret")); //$NON-NLS-1$
            }
        }
    }

    @Test
    public void testRemoteUrlGuardsOnlyApplyWhereATokenCanBecomeARemote()
    {
        // A commit message is TEXT: git never resolves it as a remote, so an app URL or an
        // "ext::"-looking prefix inside one must not be refused.
        assertAccepted("commit -m \"see vscode://file/c:/x\""); //$NON-NLS-1$
        assertAccepted("commit -m \"ext::note about helpers\""); //$NON-NLS-1$
        assertAccepted("tag -a v1.0 -m \"see myapp://release\""); //$NON-NLS-1$

        // Where a token CAN select or persist a remote, the guards stay.
        assertRejected("remote add origin ext::sh -c payload"); //$NON-NLS-1$
        assertRejected("push vscode://file/c:/x main"); //$NON-NLS-1$
        assertRejected("fetch fd::7"); //$NON-NLS-1$
    }

    @Test
    public void testClusteredFileOptionsAreRejected()
    {
        // git accepts short-option CLUSTERS, so the file option can hide behind another flag.
        assertRejected("commit -qF/etc/passwd"); //$NON-NLS-1$
        assertRejected("tag -aF/etc/passwd v1"); //$NON-NLS-1$
        assertRejected("blame -wS/etc/passwd -- tracked.bsl"); //$NON-NLS-1$

        // The parser lets these through - the path guard below decides them, because whether a path
        // is outside the repository can only be answered against a real work tree.
        assertAccepted("diff -pO/etc/passwd"); //$NON-NLS-1$
        assertAccepted("log -Sfoo/etc/passwd"); //$NON-NLS-1$

        // The SAME letter differs per subcommand: '-c' takes a commit for commit but is --cached for
        // ls-files/blame, so a cluster must not stop there.
        assertRejected("ls-files -cXC:/secret"); //$NON-NLS-1$
        assertRejected("blame -cS/etc/passwd -- tracked.bsl"); //$NON-NLS-1$
        assertAccepted("commit -cHEAD~1 --amend"); //$NON-NLS-1$

        // A value-taking letter ENDS the cluster: what follows is its value, not another flag.
        assertAccepted("commit -m \"Fixed\""); //$NON-NLS-1$
        assertAccepted("commit -mFixed"); //$NON-NLS-1$
        assertAccepted("tag -a v1.0 -mFine"); //$NON-NLS-1$
        assertAccepted("commit -qam \"msg\""); //$NON-NLS-1$
    }

    @Test
    public void testCredentialsInAUrlQueryAreRedacted()
    {
        // A stored remote can carry its secret in the QUERY, where there is no userinfo at all.
        String output = "origin\thttps://example.com/repo.git?access_token=ghp_secret (fetch)"; //$NON-NLS-1$

        String redacted = GitRedaction.redactCredentialUrls(output);

        assertFalse("the token must not survive: " + redacted, //$NON-NLS-1$
            redacted.contains("ghp_secret")); //$NON-NLS-1$
        assertTrue("the remote must stay readable: " + redacted, //$NON-NLS-1$
            redacted.contains("https://example.com/repo.git?***")); //$NON-NLS-1$
        assertTrue("what follows the URL must survive: " + redacted, //$NON-NLS-1$
            redacted.contains("(fetch)")); //$NON-NLS-1$

        // The same URL must not even be ACCEPTED where it would be persisted.
        assertRejected("remote add origin https://example.com/r.git?access_token=ghp_secret"); //$NON-NLS-1$
        assertRejected("push https://example.com/r.git?token=x main"); //$NON-NLS-1$
        // A quoted operand keeps its spaces, and the scheme pattern is anchored.
        assertRejected("remote add origin \" https://example.com/r.git?access_token=secret\""); //$NON-NLS-1$
        // 'commit -t <file>' is --template: a file option, not a plain value.
        assertRejected("commit -t/etc/passwd"); //$NON-NLS-1$
        assertRejected("commit -qt/etc/passwd"); //$NON-NLS-1$

        // Attached to an OPTION, where the anchored scheme pattern would not see it.
        assertRejected("push --repo=https://host/repo.git?access_token=secret"); //$NON-NLS-1$
        assertRejected("remote add origin https://host/r.git#access_token=secret"); //$NON-NLS-1$
        // A '?' outside a URL (a commit message, a pathspec) is untouched.
        assertAccepted("commit -m \"why? because\""); //$NON-NLS-1$

        // Two URLs in one line: the first must not swallow the second's query - or its credential.
        String twoUrls = GitRedaction.redactCredentialUrls("https://a@h/x,https://secret@h/y?k=v"); //$NON-NLS-1$
        assertFalse("neither credential may survive: " + twoUrls, //$NON-NLS-1$
            twoUrls.contains("secret") || twoUrls.contains("k=v")); //$NON-NLS-1$ //$NON-NLS-2$

        // A '?' INSIDE a fragment must not push the redaction past the secret.
        String fragmentThenQuery =
            GitRedaction.redactCredentialUrls("https://h/r.git#access_token=ghp_secret?x=y"); //$NON-NLS-1$
        assertFalse("the fragment secret must not survive: " + fragmentThenQuery, //$NON-NLS-1$
            fragmentThenQuery.contains("ghp_secret")); //$NON-NLS-1$

        // A FRAGMENT hides a credential just as well, and carries neither '@' nor '?'.
        String fragment = GitRedaction.redactCredentialUrls("origin	https://example.com/r.git#access_token=ghp_secret (fetch)"); //$NON-NLS-1$
        assertFalse("the fragment secret must not survive: " + fragment, //$NON-NLS-1$
            fragment.contains("ghp_secret")); //$NON-NLS-1$
        assertTrue("what follows must survive: " + fragment, fragment.contains("(fetch)")); //$NON-NLS-1$ //$NON-NLS-2$

        // A query in an EARLIER url must not hide a later one: the state resets at whitespace.
        String afterQuery = GitRedaction.redactCredentialUrls(
            "https://h/r?x=y done x=https://ghp_secret@evil/r"); //$NON-NLS-1$
        assertFalse("the second credential must not survive: " + afterQuery, //$NON-NLS-1$
            afterQuery.contains("ghp_secret")); //$NON-NLS-1$

        // A '://' inside a query VALUE is not the next URL: the redaction must cover the whole query.
        String schemeInValue = GitRedaction.redactCredentialUrls("https://h/x?token=secret://tail"); //$NON-NLS-1$
        assertFalse("the secret must not survive: " + schemeInValue, //$NON-NLS-1$
            schemeInValue.contains("secret")); //$NON-NLS-1$

        // Userinfo AND query together.
        String both = GitRedaction.redactCredentialUrls("https://tok@host/r.git?k=v"); //$NON-NLS-1$
        assertFalse("neither may survive: " + both, both.contains("tok") || both.contains("k=v")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testMoreFileReadingOptionsAreRejected()
    {
        assertRejected("blame --ignore-revs-file /etc/passwd -- tracked.txt"); //$NON-NLS-1$
        assertRejected("blame -S /etc/passwd -- tracked.txt"); //$NON-NLS-1$
        assertRejected("ls-files -X /etc/passwd"); //$NON-NLS-1$
        assertRejected("ls-files --exclude-from=/etc/passwd"); //$NON-NLS-1$
        // The ATTACHED spellings too - including a bare name, which can be a symlink out of the repo.
        assertRejected("blame -S/etc/passwd -- tracked.txt"); //$NON-NLS-1$
        assertRejected("blame -Soutside -- tracked.txt"); //$NON-NLS-1$
        assertRejected("ls-files -X/etc/passwd"); //$NON-NLS-1$
        assertRejected("commit -F/etc/passwd"); //$NON-NLS-1$

        // The same letters mean something else elsewhere and must keep working.
        assertAccepted("log -S needle"); //$NON-NLS-1$
        assertAccepted("log -Sneedle"); //$NON-NLS-1$
        assertAccepted("merge -X ours other"); //$NON-NLS-1$
    }

    @Test
    public void testAdjacentUrlsAreRedactedIndependently()
    {
        // The scan walks to the LAST '@' of ONE authority: the '/' that opens the next URL ends it,
        // so two comma-separated remotes must not be merged into one redaction.
        assertEquals("https://***@one,https://***@two/x", //$NON-NLS-1$
            GitRedaction.redactCredentialUrls("https://a@one,https://b@two/x")); //$NON-NLS-1$

        // A URL WITHOUT userinfo followed by one that has it must leave the first intact.
        assertEquals("https://plain/host https://***@secret/r", //$NON-NLS-1$
            GitRedaction.redactCredentialUrls("https://plain/host https://tok@secret/r")); //$NON-NLS-1$
    }

    @Test
    public void testRedactionCoversAnEmailStyleUserName()
    {
        // git accepts an email-style user name, so the REAL userinfo separator is the LAST '@';
        // stopping at the first would leave the token in the output.
        String output = "origin\thttps://user@example.com:ghp_secrettoken@host/acme/repo.git (fetch)"; //$NON-NLS-1$

        String redacted = GitRedaction.redactCredentialUrls(output);

        assertFalse("the token must not survive: " + redacted, //$NON-NLS-1$
            redacted.contains("ghp_secrettoken")); //$NON-NLS-1$
        assertFalse("the user name must not survive either: " + redacted, //$NON-NLS-1$
            redacted.contains("user@example.com")); //$NON-NLS-1$
        assertTrue("the host must stay readable: " + redacted, //$NON-NLS-1$
            redacted.contains("https://***@host/acme/repo.git")); //$NON-NLS-1$
    }

    @Test
    public void testConsentIsAskedForEveryWriteAndForNoRead()
    {
        // Reading never asks, so an agent can inspect the repository freely.
        for (String readOnly : new String[]{"status", "diff", "log", "show", "blame", "ls-files", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            "rev-parse", "describe"}) //$NON-NLS-1$ //$NON-NLS-2$
        {
            assertNull(readOnly + " must not ask for consent", GitRepositoryCommand.destructiveForm(argv(readOnly))); //$NON-NLS-1$
        }

        // Everything that WRITES asks - deliberately NOT flag-driven: bundles (-fq), attached values
        // (-bfeature) and git's accepted abbreviations (--forc) make an option-level rule both leaky
        // (push +main:main, merge --abort) and over-eager.
        for (String subcommand : GitCommand.ALLOWED_SUBCOMMANDS)
        {
            if (GitRepositoryCommand.destructiveForm(argv(subcommand)) == null)
            {
                assertTrue(subcommand + " is not read-only, so it must ask for consent", //$NON-NLS-1$
                    List.of("status", "diff", "log", "show", "blame", "ls-files", "rev-parse", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
                        "describe").contains(subcommand)); //$NON-NLS-1$
            }
        }

        // The forms an option-level rule kept missing are covered by construction.
        assertNotNull(GitRepositoryCommand.destructiveForm(argv("push", "origin", "+main:main"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertNotNull(GitRepositoryCommand.destructiveForm(argv("checkout", "--forc", "main"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertNotNull(GitRepositoryCommand.destructiveForm(argv("merge", "--abort"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull(GitRepositoryCommand.destructiveForm(argv("stash", "pop"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void gitArgumentsAreShownToAHumanAndKeptOutOfTheLogWhenTheyCanCarryAMessage()
    {
        // commit / tag / stash / merge / pull accept the caller's own text (-m, -F, or
        // 'stash save' positionally), and the unattended bypass writes the preview into
        // <workspace>/.metadata/.log - a file that outlives the run and travels with bug reports.
        // A credential URL is refused earlier by parseCommand, but nothing can prove a MESSAGE
        // holds no token.
        for (String subcommand : new String[] {"commit", "tag", "stash", "merge", "pull"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        {
            ConsentPreview preview = GitRepositoryCommand.consentPreview(subcommand,
                argv(subcommand, "-m", "wip: token=ghp_secretvalue")); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse("git " + subcommand + " can carry a message, so its arguments must not " //$NON-NLS-1$ //$NON-NLS-2$
                + "reach the audit line", preview.areNamesLoggable()); //$NON-NLS-1$
            assertTrue("but the human deciding must still see the whole command", //$NON-NLS-1$
                preview.getTopNames().get(0).contains("token=ghp_secretvalue")); //$NON-NLS-1$
        }
    }

    @Test
    public void theAuditKeepsTheTargetOfAGitCommandThatLeavesNoOtherTrace()
    {
        // The other edge. 'restore --worktree <path>' and 'branch -D <name>' destroy something and
        // leave NO commit, NO reflog entry and NO remote behind - so for these the audit line is
        // the only place the target is written down, and redacting it would make the line evidence
        // of nothing. Their grammar carries refs and paths, never a message.
        ConsentPreview restore =
            GitRepositoryCommand.consentPreview("restore", argv("restore", "--worktree", "src/Module.bsl")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue("a restore's path is what it destroyed and must be recorded", //$NON-NLS-1$
            restore.areNamesLoggable());
        assertTrue("and it must actually be in the preview: " + restore.getTopNames(), //$NON-NLS-1$
            restore.getTopNames().get(0).contains("src/Module.bsl")); //$NON-NLS-1$

        ConsentPreview branch =
            GitRepositoryCommand.consentPreview("branch", argv("branch", "-D", "feature/x")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue("a deleted branch name has no other record either", branch.areNamesLoggable()); //$NON-NLS-1$
        assertTrue("and must name the branch: " + branch.getTopNames(), //$NON-NLS-1$
            branch.getTopNames().get(0).contains("feature/x")); //$NON-NLS-1$
    }

    @Test
    public void anUnclassifiedGitSubcommandIsRedactedByDefault()
    {
        // The property that keeps this from rotting: the classification is an ALLOW-list, so a
        // subcommand added to ALLOWED_SUBCOMMANDS later is redacted until someone reads its
        // grammar. The failure mode of forgetting is a thinner audit line, never a leak.
        assertFalse("an unclassified subcommand must default to redacted", //$NON-NLS-1$
            GitRepositoryCommand.consentPreview("wibble", argv("wibble", "whatever")).areNamesLoggable()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void aTransmittedServerOptionIsCallerTextToo()
    {
        // push/fetch carry no message, but --push-option / --server-option transmit an arbitrary
        // server-specific payload - a CI variable, say - which is the caller's text under a
        // different spelling, and parseCommand does not refuse it. Both leave their own trace in
        // the remote-tracking refs they move, so redacting them costs the audit little.
        ConsentPreview push = GitRepositoryCommand.consentPreview("push", //$NON-NLS-1$
            argv("push", "--push-option=ci.variable=TOKEN=s3cret", "origin", "main")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertFalse("a transmitted push option may hold a secret and must not be logged", //$NON-NLS-1$
            push.areNamesLoggable());
        assertFalse("fetch transmits the same way", //$NON-NLS-1$
            GitRepositoryCommand.consentPreview("fetch", argv("fetch", "--server-option=x")).areNamesLoggable()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void theAuditLineKeepsTheBoundariesBetweenArguments()
    {
        // Flattening argv with a plain join makes two DIFFERENT destructive operations produce the
        // same record: restoring one path called 'a b' and restoring the two paths 'a' and 'b'.
        // Since this line is the only record either leaves, they must not read alike.
        String onePath = GitRepositoryCommand.consentPreview("restore", //$NON-NLS-1$
            argv("restore", "--worktree", "a b")).getTopNames().get(0); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String twoPaths = GitRepositoryCommand.consentPreview("restore", //$NON-NLS-1$
            argv("restore", "--worktree", "a", "b")).getTopNames().get(0); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

        assertNotEquals("one path with a space must not read like two paths", onePath, twoPaths); //$NON-NLS-1$
        assertTrue("and the one with a space must show where it ended: " + onePath, //$NON-NLS-1$
            onePath.contains("\"a b\"")); //$NON-NLS-1$
        assertEquals("while an ordinary command stays exactly what was sent", //$NON-NLS-1$
            "restore --worktree a b", twoPaths); //$NON-NLS-1$
    }

    @Test
    public void testConsentGateAndAnnotationListsAgreeOnGit()
    {
        assertTrue("the git tool must be gated", //$NON-NLS-1$
            DestructiveConsentGate.GATED_TOOLS.contains(GitTool.NAME));
    }

    @Test
    public void testClusteredFileOptionValueIsCheckedAgainstTheWorkTree()
        throws java.io.IOException
    {
        // 'diff -pO<file>' is '-p -O <file>': git reads that order file, so the value inside the
        // cluster must be checked - while a value that merely CONTAINS a path (a pickaxe string)
        // must not be, or an ordinary search would be refused.
        java.nio.file.Path root = java.nio.file.Files.createTempDirectory("edt-mcp-git-root"); //$NON-NLS-1$
        java.nio.file.Path outside = java.nio.file.Files.createTempFile("edt-mcp-outside", ".txt"); //$NON-NLS-1$ //$NON-NLS-2$
        try
        {
            java.nio.file.Path canonicalRoot = root.toRealPath();
            String outsidePath = outside.toRealPath().toString();

            assertNotNull("an order file outside the repository must be caught inside a cluster", //$NON-NLS-1$
                GitOperands.escapingCandidate("-pO" + outsidePath, "diff", canonicalRoot)); //$NON-NLS-1$ //$NON-NLS-2$
            assertNotNull("the separated-looking attached form too", //$NON-NLS-1$
                GitOperands.escapingCandidate("-O" + outsidePath, "diff", canonicalRoot)); //$NON-NLS-1$ //$NON-NLS-2$
            assertNull("a value-taking letter ends the scan: '-S' consumes the rest as a search string", //$NON-NLS-1$
                GitOperands.escapingCandidate("-Sfoo" + outsidePath, "diff", canonicalRoot)); //$NON-NLS-1$ //$NON-NLS-2$
            assertNull("'log' has no file-taking short option, so a pickaxe value is left alone", //$NON-NLS-1$
                GitOperands.escapingCandidate("-Sfoo" + outsidePath, "log", canonicalRoot)); //$NON-NLS-1$ //$NON-NLS-2$
            assertNull("a path INSIDE the repository is fine", //$NON-NLS-1$
                GitOperands.escapingCandidate("-O" + canonicalRoot.resolve("order.txt"), "diff", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    canonicalRoot));
        }
        finally
        {
            java.nio.file.Files.deleteIfExists(outside);
            java.nio.file.Files.deleteIfExists(root);
        }
    }

    private static List<String> argv(String... tokens)
    {
        List<String> argv = new ArrayList<>();
        argv.add("git"); //$NON-NLS-1$
        argv.addAll(Arrays.asList(tokens));
        return argv;
    }

    @Test
    public void testRedactionIsLinearOnHostileOutput()
    {
        // The credential pattern must not backtrack: a long scheme-like run that never becomes a URL
        // would otherwise rescan every suffix and stall the CPU on git output that merely contains '@'.
        StringBuilder hostile = new StringBuilder(100_000);
        for (int i = 0; i < 100_000; i++)
        {
            hostile.append('a');
        }
        hostile.append(":@"); //$NON-NLS-1$

        long startedAt = System.nanoTime();
        String result = GitRedaction.redactCredentialUrls(hostile.toString());
        long elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000L;

        assertEquals("nothing to redact here", hostile.toString(), result); //$NON-NLS-1$
        assertTrue("redaction must stay linear, took " + elapsedMillis + " ms", elapsedMillis < 2000); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testRedactionStaysLinearOnManyUrlLikeFragments()
    {
        // The URL-boundary scan must be computed ONCE per URL: recomputing it inside every scanner
        // would rescan the rest of the output for each fragment, which is quadratic.
        StringBuilder hostile = new StringBuilder(120_000);
        for (int i = 0; i < 12_000; i++)
        {
            hostile.append("?a://x=a://x="); //$NON-NLS-1$
        }

        long startedAt = System.nanoTime();
        GitRedaction.redactCredentialUrls(hostile.toString());
        long elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000L;

        assertTrue("redaction must stay linear, took " + elapsedMillis + " ms", elapsedMillis < 2000); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testCredentialUrlsAreRedactedFromGitOutput()
    {
        // A repository can ALREADY hold a credential-bearing remote; 'remote -v' prints it verbatim,
        // which would hand an agent a token that merely sat in the repo config.
        String output = "origin\thttps://ghp_secrettoken@example.com/acme/repo.git (fetch)"; //$NON-NLS-1$

        String redacted = GitRedaction.redactCredentialUrls(output);

        assertFalse("the token must not survive: " + redacted, //$NON-NLS-1$
            redacted.contains("ghp_secrettoken")); //$NON-NLS-1$
        assertTrue("the remote must stay readable: " + redacted, //$NON-NLS-1$
            redacted.contains("https://***@example.com/acme/repo.git")); //$NON-NLS-1$
        assertTrue("the remote name must stay readable: " + redacted, //$NON-NLS-1$
            redacted.contains("origin")); //$NON-NLS-1$
    }

    @Test
    public void testRedactionLeavesOutputWithoutCredentialsUntouched()
    {
        String clean = "On branch master\nnothing to commit, working tree clean"; //$NON-NLS-1$

        assertSame("output without an '@' must not even be rebuilt", //$NON-NLS-1$
            clean, GitRedaction.redactCredentialUrls(clean));
        String scpStyle = "origin\tgit@github.com:acme/repo.git (push)"; //$NON-NLS-1$
        assertEquals("an scp-style remote carries no userinfo URL to redact", //$NON-NLS-1$
            scpStyle, GitRedaction.redactCredentialUrls(scpStyle));
    }

    @Test
    public void testCredentialHelpersAreKeptNonInteractive()
    {
        // core.askPass / GIT_TERMINAL_PROMPT do not cover a GUI credential HELPER (Git Credential
        // Manager), which pops its own window when nothing is cached.
        assertTrue("a GUI credential helper must be told not to prompt", //$NON-NLS-1$
            GitEnvironment.nonInteractiveConfigForTest().contains("credential.interactive=false")); //$NON-NLS-1$
    }

    // ---- control bytes in git's output ----

    /**
     * The table: every C0 control character and DEL is escaped as {@code \xNN}, EXCEPT tab, LF and
     * CR - those three ARE the structure of {@code status --short}, {@code diff} and {@code log},
     * and escaping them would destroy the output instead of protecting it.
     */
    @Test
    public void testEveryControlByteIsEscapedExceptTabNewlineAndCarriageReturn()
    {
        for (int code = 0x00; code <= 0x7F; code++)
        {
            if (code > 0x1F && code != 0x7F)
            {
                continue; // printable ASCII has its own test
            }
            String input = "a" + (char)code + "b"; //$NON-NLS-1$ //$NON-NLS-2$
            String escaped = GitOutput.escapeControlBytes(input);
            if (code == 0x09 || code == 0x0A || code == 0x0D)
            {
                assertEquals("0x" + Integer.toHexString(code) + " is structure and must survive", //$NON-NLS-1$ //$NON-NLS-2$
                    input, escaped);
                assertSame("text that needs no escaping must not be copied", input, escaped); //$NON-NLS-1$
            }
            else
            {
                assertEquals("0x" + Integer.toHexString(code) + " must be escaped", //$NON-NLS-1$ //$NON-NLS-2$
                    "a\\x" + String.format("%02x", code) + "b", escaped); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            }
        }
    }

    /** The three that matter most, spelled out so a failure names them rather than a loop index. */
    @Test
    public void testNulEscapeAndDelAreEscapedInLowercaseHex()
    {
        assertEquals("\\x00", GitOutput.escapeControlBytes(String.valueOf((char)0x00))); //$NON-NLS-1$
        assertEquals("\\x1b", GitOutput.escapeControlBytes(String.valueOf((char)0x1B))); //$NON-NLS-1$
        assertEquals("\\x7f", GitOutput.escapeControlBytes(String.valueOf((char)0x7F))); //$NON-NLS-1$
    }

    /**
     * Everything a control byte is not passes through byte for byte, and without a copy: printable
     * ASCII, a Latin-1 letter, an astral emoji (a surrogate PAIR - a split one serializes as a
     * replacement character) and a ZWJ sequence.
     */
    @Test
    public void testPrintableAndNonAsciiTextIsReturnedUnchangedAndUncopied()
    {
        StringBuilder printable = new StringBuilder();
        for (int code = 0x20; code <= 0x7E; code++)
        {
            printable.append((char)code);
        }
        // Non-ASCII spelled as unicode escapes on purpose: a raw literal risks corruption under a
        // non-UTF-8 build, which is this bundle's standing rule for non-ASCII in source. (The
        // escape's own spelling cannot be written out here - the lexer expands it inside comments.)
        String text = printable + "\u00e9\ud83d\ude00\ud83d\udc69\u200d\ud83d\udcbb"; //$NON-NLS-1$

        assertEquals(text, GitOutput.escapeControlBytes(text));
        assertSame("nothing needed escaping, so the same instance must come back", //$NON-NLS-1$
            text, GitOutput.escapeControlBytes(text));
    }

    /**
     * The documented ambiguity. The backslash is NOT escaped, so output that literally spells the
     * four characters {@code \x01} is indistinguishable from output that carried the byte. This pins
     * the documented behaviour, not a wish: escaping the backslash would rewrite every Windows path
     * and every literal {@code \n} in every commit message.
     */
    @Test
    public void testALiteralEscapeSpellingIsIndistinguishableFromAnEscapedByte()
    {
        String spelledOut = "msg\\x01end"; //$NON-NLS-1$
        String withTheByte = "msg" + (char)0x01 + "end"; //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("the backslash itself is not escaped", //$NON-NLS-1$
            spelledOut, GitOutput.escapeControlBytes(spelledOut));
        assertEquals(spelledOut, GitOutput.escapeControlBytes(withTheByte));
        assertEquals("the two are the same text on the wire - that is the stated boundary", //$NON-NLS-1$
            GitOutput.escapeControlBytes(spelledOut), GitOutput.escapeControlBytes(withTheByte));
    }

    /**
     * The ORDER is LOAD-BEARING: redaction first, escaping second, or a credential is handed back.
     * <p>
     * {@code urlLimit} decides where one URL ends by finding the next {@code ://}, walking BACK over
     * its scheme characters and asking whether what stands in front of them separates two URLs. A VT
     * (0x0B) does; the backslash that {@link GitOutput#escapeControlBytes} puts in its place does not -
     * and {@code x} plus the two hex digits are all scheme characters, so the walk back runs into
     * that backslash and the boundary is lost. Escape first and the second URL is swallowed into the
     * first one's span, the first one's own scan stops at its {@code /} having found no {@code @},
     * and the second URL is never examined at all - its credential comes back verbatim.
     */
    @Test
    public void testEscapingRunsAfterRedactionSoASecondUrlsCredentialIsStillMasked()
    {
        GitOutput.OutputBuffer out = new GitOutput.OutputBuffer();
        // Built from the code point: a raw VT in the source would be invisible on review.
        out.text.append("https://public/path").append((char)0x0B) //$NON-NLS-1$
            .append("https://secret@host/repo"); //$NON-NLS-1$

        GitOutput.Capture captured = GitOutput.capture(out, true);

        assertFalse("the SECOND url's credential must still be masked - escaping before the " //$NON-NLS-1$
            + "redaction erases the boundary between the two urls and hides it from the scan. Got: " //$NON-NLS-1$
            + captured.text, captured.text.contains("secret")); //$NON-NLS-1$
        // Positive controls: the redaction really ran, and the byte really was there to be escaped.
        assertTrue("the redaction must have masked it rather than dropped the url: " + captured.text, //$NON-NLS-1$
            captured.text.contains("***")); //$NON-NLS-1$
        assertTrue("the control byte must still leave escaped: " + captured.text, //$NON-NLS-1$
            captured.text.contains("\\x0b")); //$NON-NLS-1$
    }

    /**
     * The same order seen from the other side, where the wrong one costs readability rather than a
     * secret: a VT ends the redaction's userinfo scan, so the host in front of it survives. Escape
     * first and the scan runs past the four characters {@code \x0b} to the {@code @} further along,
     * and the whole readable prefix - host included - is replaced by {@code ***@}.
     */
    @Test
    public void testEscapingRunsAfterRedactionSoAControlByteDoesNotWidenTheCredentialScan()
    {
        GitOutput.OutputBuffer out = new GitOutput.OutputBuffer();
        out.text.append("https://plain.example").append((char)0x0B).append("user@else.com"); //$NON-NLS-1$ //$NON-NLS-2$

        GitOutput.Capture captured = GitOutput.capture(out, true);

        assertTrue("the readable host must survive: the redaction's scan ends at the VT, and the " //$NON-NLS-1$
            + "escaping must not remove that boundary before the redaction has looked at it. Got: " //$NON-NLS-1$
            + captured.text, captured.text.contains("plain.example")); //$NON-NLS-1$
        assertTrue("the control byte itself must still leave escaped: " + captured.text, //$NON-NLS-1$
            captured.text.contains("\\x0b")); //$NON-NLS-1$
        assertEquals("no raw VT may reach the caller: " + captured.text, //$NON-NLS-1$
            -1, captured.text.indexOf(0x0B));
    }

    /**
     * The cap bounds what is SENT. It is enforced by the drain on what git PRINTED, and one byte
     * becomes four characters, so text that fitted as git printed it can cross the cap once escaped:
     * it is cut back, and the result says it was truncated.
     */
    @Test
    public void testEscapedOutputIsCutBackToTheBudgetAndFlagged()
    {
        GitOutput.OutputBuffer out = new GitOutput.OutputBuffer();
        while (out.text.length() < GitOutput.MAX_OUTPUT_CHARS)
        {
            out.text.append("ab").append((char)0x01); //$NON-NLS-1$
        }
        out.text.setLength(GitOutput.MAX_OUTPUT_CHARS);
        // Positive control: without growth past the cap this test would pass on any implementation.
        assertTrue("escaping must grow this text past the cap, or the assertions below prove nothing", //$NON-NLS-1$
            GitOutput.escapeControlBytes(out.text.toString()).length() > GitOutput.MAX_OUTPUT_CHARS);

        GitOutput.Capture captured = GitOutput.capture(out, true);

        assertTrue("the cap bounds what is sent, but " + captured.text.length() + " was returned", //$NON-NLS-1$ //$NON-NLS-2$
            captured.text.length() <= GitOutput.MAX_OUTPUT_CHARS);
        assertTrue("an output cut by the escaping must still be reported as truncated", //$NON-NLS-1$
            captured.truncated);
        assertNoDanglingEscape(captured.text);
    }

    /**
     * The cut never leaves half an escape behind at any budget: not a lone backslash, not
     * {@code \x}, not {@code \x} plus one hex digit.
     */
    @Test
    public void testTheBudgetCutNeverSplitsAnEscapeSequence()
    {
        String text = "ab\\x1bcd"; //$NON-NLS-1$
        for (int budget = 0; budget <= text.length(); budget++)
        {
            String cut = GitOutput.cutToEscapeBoundary(text, budget);

            assertTrue("budget " + budget + " returned " + cut.length() + " characters", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                cut.length() <= budget);
            assertTrue("the cut must be a prefix of the text, but was '" + cut + "'", //$NON-NLS-1$ //$NON-NLS-2$
                text.startsWith(cut));
            assertNoDanglingEscape(cut);
        }
        // A budget past the end changes nothing, instance included.
        assertSame(text, GitOutput.cutToEscapeBoundary(text, text.length()));
    }

    /** Fails when {@code text} ends in half of a {@code \xNN} escape. */
    private static void assertNoDanglingEscape(String text)
    {
        int length = text.length();
        assertFalse("ends in a lone backslash: '" + lastCharacters(text) + "'", //$NON-NLS-1$ //$NON-NLS-2$
            text.endsWith("\\")); //$NON-NLS-1$
        assertFalse("ends in a half escape: '" + lastCharacters(text) + "'", //$NON-NLS-1$ //$NON-NLS-2$
            text.endsWith("\\x")); //$NON-NLS-1$
        assertFalse("ends in a one-digit escape: '" + lastCharacters(text) + "'", //$NON-NLS-1$ //$NON-NLS-2$
            length >= 3 && text.charAt(length - 3) == '\\' && text.charAt(length - 2) == 'x'
                && Character.digit(text.charAt(length - 1), 16) >= 0);
    }

    private static String lastCharacters(String text)
    {
        return text.substring(Math.max(0, text.length() - 8));
    }

    private static void assertAccepted(String command)
    {
        try
        {
            assertNotNull(GitCommand.parseCommand(command));
        }
        catch (CommandRejectedException unexpected)
        {
            fail("'" + command + "' must be accepted but was rejected: " + unexpected.getMessage()); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    private static void assertRejected(String command)
    {
        try
        {
            List<String> argv = GitCommand.parseCommand(command);
            fail("expected rejection of '" + command + "' but got argv " + argv); //$NON-NLS-1$ //$NON-NLS-2$
        }
        catch (CommandRejectedException expected)
        {
            assertNotNull(expected.getMessage());
            assertFalse(expected.getMessage().isBlank());
        }
    }

    // ==================== #656 round 5: which commands move the branch, and the refresh after them ====================

    @Test
    public void everyAllowedWorkTreeRewriteNeedsSavedModels() throws Exception
    {
        for (String command : List.of("checkout feature/x", "checkout -- file", "checkout HEAD -- file",
            "switch -c x", "pull", "pull --rebase", "merge side", "merge --abort", "cherry-pick a12",
            "cherry-pick --continue", "revert HEAD", "revert --abort", "stash", "stash push -u",
            "stash save message", "stash apply", "stash pop", "stash branch x", "stash -- list",
            "restore file", "restore -- file", "restore -- --staged", "restore -SW file",
            "restore --staged --worktree file", "restore --source --staged file", "restore -S --workt file"))
        {
            assertTrue(command, GitRefresh.requiresSavedModels(GitCommand.parseCommand(command)));
        }
        for (String blocked : List.of("reset --hard", "rebase main", "clean -fd", "apply patch"))
        {
            assertRejected(blocked);
        }
    }

    @Test
    public void readsFetchAndIndexOrRefOnlyFormsDoNotRequireSavedModels() throws Exception
    {
        for (String command : List.of("status", "diff", "log", "show", "blame file", "ls-files", "rev-parse HEAD",
            "describe", "fetch origin", "push", "remote -v", "tag -l", "branch -m old new", "add file",
            "commit -m msg", "stash list", "stash show -p", "stash drop", "stash clear", "stash create",
            "stash store hash", "restore --staged -- file", "restore -q -s HEAD -S file", "pull --dry-run origin",
            "merge --quit", "cherry-pick --quit", "revert --quit"))
        {
            assertFalse(command, GitRefresh.requiresSavedModels(GitCommand.parseCommand(command)));
        }
    }

    @Test
    public void testOnlyTheCommandsThatCanMoveTheCheckedOutBranchAreBranchChanging() throws Exception
    {
        for (String moving : new String[] {"checkout feature/x", "switch -c x", "branch -m renamed", "pull --rebase", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "stash branch from-stash"}) //$NON-NLS-1$
        {
            assertTrue("'" + moving + "' can move the checked-out branch", //$NON-NLS-1$ //$NON-NLS-2$
                GitRefresh.changesBranch(GitCommand.parseCommand(moving)));
        }
        for (String staying : new String[] {"stash", "stash push -m note", "stash list", "stash pop", "merge feature/x", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "cherry-pick abc123", "revert abc123", "fetch origin", "status", "commit -m msg"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        {
            assertFalse("'" + staying + "' does not move the checked-out branch", //$NON-NLS-1$ //$NON-NLS-2$
                GitRefresh.changesBranch(GitCommand.parseCommand(staying)));
        }
    }

    /** #922 round 6: the projects a switch did not register (nested repositories) are refreshed outside it, in order. */
    @Test
    public void testTheProjectsOutsideTheChangeAreTheUnregisteredOnes()
    {
        org.eclipse.core.resources.IProject outer = org.mockito.Mockito.mock(org.eclipse.core.resources.IProject.class);
        org.mockito.Mockito.when(outer.getName()).thenReturn("Outer"); //$NON-NLS-1$
        org.eclipse.core.resources.IProject nested = org.mockito.Mockito.mock(org.eclipse.core.resources.IProject.class);
        org.mockito.Mockito.when(nested.getName()).thenReturn("Nested"); //$NON-NLS-1$

        assertEquals(List.of(nested), GitRefresh.outsideTheChange(List.of(outer, nested), List.of(outer)));
        assertTrue(GitRefresh.outsideTheChange(List.of(outer), List.of(outer)).isEmpty());
    }

    /** #922: the commands that switch the work tree to another branch - the ones registered as a model reload. */
    @Test
    public void testOnlyTheCommandsThatSwitchTheWorkTreeAreRegisteredAsAReload() throws Exception
    {
        for (String switching : new String[] {"checkout feature/x", "switch -c x", "pull --rebase", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "stash branch from-stash"}) //$NON-NLS-1$
        {
            assertTrue("'" + switching + "' switches the work tree", //$NON-NLS-1$ //$NON-NLS-2$
                GitRefresh.switchesWorkTree(GitCommand.parseCommand(switching)));
        }
        for (String other : new String[] {"branch -m renamed", "branch -f x HEAD~1", "merge feature/x", "stash pop", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "status", "fetch origin"}) //$NON-NLS-1$ //$NON-NLS-2$
        {
            assertFalse("'" + other + "' is not a branch switch of the work tree", //$NON-NLS-1$ //$NON-NLS-2$
                GitRefresh.switchesWorkTree(GitCommand.parseCommand(other)));
        }
    }

    /**
     * The refresh after a branch-changing command is where EDT's workspace catches up with the new branch: one that
     * outlives its bounded wait is recorded as still running for the refreshed projects until it ends, so a detach
     * for them refuses meanwhile. After any other command the wait is a plain bounded join and records nothing.
     */
    @Test(timeout = 60_000)
    public void testARefreshAfterABranchChangeThatOutlivesItsWaitIsRecordedUntilItEnds() throws Exception
    {
        BlockingJob afterSwitch = BlockingJob.running();
        BlockingJob afterMerge = BlockingJob.running();
        try
        {
            GitRefresh.awaitRefresh(afterSwitch, 100, true, List.of("Switched")); //$NON-NLS-1$
            GitRefresh.awaitRefresh(afterMerge, 100, false, List.of("Merged")); //$NON-NLS-1$
            assertEquals("Switched", BranchBindingLock.inFlightAmong(List.of("Switched"))); //$NON-NLS-1$ //$NON-NLS-2$
            assertNull("a refresh after a command that moves no branch is not recorded", //$NON-NLS-1$
                BranchBindingLock.inFlightAmong(List.of("Merged"))); //$NON-NLS-1$
        }
        finally
        {
            afterSwitch.finish();
            afterMerge.finish();
        }
        BlockingJob.awaitNotInFlight("Switched"); //$NON-NLS-1$
    }

    // === Locations in git output (#1374) ===

    private static final String HOME = System.getProperty("user.home"); //$NON-NLS-1$

    @Test
    public void testRepositoryContentStaysByteForByte()
    {
        String output = "diff --git a/cfg.txt b/cfg.txt\n+path=" + HOME + "/cfg.xml\r\n" //$NON-NLS-1$ //$NON-NLS-2$
            + "commit 0123abc\n    Moved files out of " + HOME + "\n" //$NON-NLS-1$ //$NON-NLS-2$
            + "[main 0123abc] " + HOME + " cleanup\n"; //$NON-NLS-1$ //$NON-NLS-2$
        for (String subcommand : List.of("diff", "log", "show", "blame", "commit")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        {
            assertEquals(subcommand, output,
                GitProcess.withoutLocations(output, List.of("git", subcommand), new java.io.File("repo"))); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void testGitsOwnDiagnosticsAndLocationAnswersNameNoHostFolder()
    {
        String output = "+kept " + HOME + "/a\nfatal: '" + HOME + "/b' is outside repository\n"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String scrubbed = GitProcess.withoutLocations(output, List.of("git", "diff"), new java.io.File("repo")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(scrubbed, scrubbed.startsWith("+kept " + HOME + "/a\n")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(scrubbed, scrubbed.contains(HOME + "/b")); //$NON-NLS-1$
        String operand = HOME + "/c"; //$NON-NLS-1$
        assertEquals("fatal: '" + operand + "' is outside repository\n", GitProcess.withoutLocations( //$NON-NLS-1$ //$NON-NLS-2$
            "fatal: '" + operand + "' is outside repository\n", List.of("git", "diff", operand), null)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        java.io.File tree = new java.io.File(HOME, "work-tree"); //$NON-NLS-1$
        assertEquals("{repository}\n", GitProcess.withoutLocations(tree.getAbsolutePath() + "\n", //$NON-NLS-1$ //$NON-NLS-2$
            List.of("git", "rev-parse", "--show-toplevel"), tree)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testOutputOutsideTheLocationSubcommandsIsPassedThroughAsGitReportsIt()
    {
        java.io.File tree = new java.io.File("repo"); //$NON-NLS-1$
        // A commit subject is repository content, whatever folder it names.
        String applying = "Applying: move exports to " + HOME + "/private/exports\n"; //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(applying, GitProcess.withoutLocations(applying, List.of("git", "pull", "--rebase"), tree)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        // Stored configuration is shown as stored: a local remote that this command did not name.
        String remote = HOME + "/private-backups/project.git"; //$NON-NLS-1$
        String listed = "origin\t" + remote + " (fetch)\norigin\t" + remote + " (push)\n"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(listed, GitProcess.withoutLocations(listed, List.of("git", "remote", "-v"), tree)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(java.util.Set.of("init"), GitProcess.LOCATION_SUBCOMMANDS); //$NON-NLS-1$
    }

    @Test
    public void testRevParseIsScrubbedOnlyWhenItIsAskedForALocation()
    {
        java.io.File tree = new java.io.File(HOME, "work-tree"); //$NON-NLS-1$
        // A branch name is repository content, even one that spells a folder of this host.
        String branch = "fix-" + HOME + "/config\n"; //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(branch, GitProcess.withoutLocations(branch, List.of("git", "rev-parse", "--abbrev-ref", "HEAD"), tree)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals("{repository}\n", GitProcess.withoutLocations(tree.getAbsolutePath() + "\n", //$NON-NLS-1$ //$NON-NLS-2$
            List.of("git", "rev-parse", "--show-toplevel"), tree)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String gitDir = tree.getAbsolutePath() + "/.git\n"; //$NON-NLS-1$
        assertFalse(GitProcess.withoutLocations(gitDir, List.of("git", "rev-parse", "--absolute-git-dir"), tree) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .contains(tree.getAbsolutePath()));
    }

    @Test
    public void testGitsMessagesAreUntranslated() throws Exception
    {
        ProcessBuilder status = GitEnvironment.processFor(GitCommand.parseCommand("status"), //$NON-NLS-1$
            new java.io.File(System.getProperty("java.io.tmpdir"))); //$NON-NLS-1$
        assertEquals("C", status.environment().get("LC_ALL")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("C", status.environment().get("LANGUAGE")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testTheParsedOperandsAreKeptWholeAsTheCallersValues()
    {
        String operand = HOME + "/exports dir/file"; //$NON-NLS-1$
        try (var caller = com.ditrix.edt.mcp.server.utils.LocationScrubber.asCaller(List.of()))
        {
            new GitTool().execute(java.util.Map.of("projectName", "NoSuchProject_1374_operands", //$NON-NLS-1$ //$NON-NLS-2$
                "command", "diff -- '" + operand + "'")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            List<String> kept = com.ditrix.edt.mcp.server.utils.LocationScrubber.callerValues();
            assertTrue(kept.toString(), kept.containsAll(List.of("diff", "--", operand))); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse("an operand is never split again: " + kept, kept.contains(HOME + "/exports")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void testATextForTheServerIsMaskedInEverySpellingGitTakes() throws Exception
    {
        java.util.Map<String, String> commands = new java.util.LinkedHashMap<>();
        commands.put("push --push-option=TOKEN-1 origin main", "git push --push-option=[REDACTED] origin main"); //$NON-NLS-1$ //$NON-NLS-2$
        commands.put("push --push-option TOKEN-1 origin main", "git push --push-option [REDACTED] origin main"); //$NON-NLS-1$ //$NON-NLS-2$
        commands.put("push --push-opt=TOKEN-1 origin", "git push --push-opt=[REDACTED] origin"); //$NON-NLS-1$ //$NON-NLS-2$
        commands.put("push -o TOKEN-1 origin", "git push -o [REDACTED] origin"); //$NON-NLS-1$ //$NON-NLS-2$
        commands.put("push -foTOKEN-1 origin", "git push -fo[REDACTED] origin"); //$NON-NLS-1$ //$NON-NLS-2$
        commands.put("fetch --server-option 'a TOKEN-1' origin", "git fetch --server-option [REDACTED] origin"); //$NON-NLS-1$ //$NON-NLS-2$
        commands.put("pull --server=TOKEN-1 origin", "git pull --server=[REDACTED] origin"); //$NON-NLS-1$ //$NON-NLS-2$
        // Git takes "--" or an option as the value of --repo and goes on reading options.
        commands.put("push --repo -- --push-option=TOKEN-1 HEAD", "git push --repo -- --push-option=[REDACTED] HEAD"); //$NON-NLS-1$ //$NON-NLS-2$
        commands.put("push --repo -- -o TOKEN-1 HEAD", "git push --repo -- -o [REDACTED] HEAD"); //$NON-NLS-1$ //$NON-NLS-2$
        for (java.util.Map.Entry<String, String> command : commands.entrySet())
        {
            List<String> argv = GitCommand.parseCommand(command.getKey());
            assertEquals(command.getValue(), GitRedaction.safeCommand(argv));
            assertTrue(command.getKey(), GitRedaction.serverPayloads(argv).get(0).endsWith("TOKEN-1")); //$NON-NLS-1$
            String echoed = GitRedaction.redactServerPayloads(
                "remote: got " + GitRedaction.serverPayloads(argv).get(0), argv); //$NON-NLS-1$
            assertEquals("remote: got [REDACTED]", echoed); //$NON-NLS-1$
        }
        assertEquals("git push --repo -o [REDACTED] [REDACTED] HEAD", //$NON-NLS-1$
            GitRedaction.safeCommand(GitCommand.parseCommand("push --repo -o -o TOKEN-1 HEAD"))); //$NON-NLS-1$
        // Not such options: a strategy option, a set-upstream and an operand stay readable.
        for (String plain : List.of("pull -Xours origin main", "fetch --set-upstream origin main", //$NON-NLS-1$ //$NON-NLS-2$
            "push --porcelain origin topic", "log -o main")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            assertEquals("git " + plain, GitRedaction.safeCommand(GitCommand.parseCommand(plain))); //$NON-NLS-1$
        }
    }
}
