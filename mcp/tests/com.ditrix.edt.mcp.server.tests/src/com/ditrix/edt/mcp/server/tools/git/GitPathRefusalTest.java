/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.AllowedRoots;
import com.ditrix.edt.mcp.server.utils.AllowedRootsFixture;
import com.ditrix.edt.mcp.server.utils.NetworkPathRefusalTest.RecordingProbe;
import com.ditrix.edt.mcp.server.utils.PathSpelling;

/**
 * git operands stay inside the repository and a clone target stays under the Allowed roots. A network share or
 * device path that may be a path is refused by its spelling and never asked about; a value that is not a path
 * (a search pattern, an author, an attached message) is left alone, also unasked.
 */
public class GitPathRefusalTest
{
    private static final String SHARE = "\\\\192.0.2.1\\share"; //$NON-NLS-1$

    @Rule
    public final AllowedRootsFixture roots = new AllowedRootsFixture();

    private Path workTree;

    @Before
    public void setUp() throws IOException
    {
        workTree = Files.createTempDirectory("git-operands").toRealPath(); //$NON-NLS-1$
    }

    @After
    public void tearDown() throws IOException
    {
        Files.deleteIfExists(workTree);
    }

    private static void assertNoNetworkQuestion(RecordingProbe probe)
    {
        for (Path asked : probe.asked)
        {
            assertTrue("asked about " + asked, !PathSpelling.isNetworkOrDevice(asked.toString())); //$NON-NLS-1$
        }
    }

    @Test
    public void aNetworkOperandThatMayBeAPathIsRefusedUnasked()
    {
        for (List<String> argv : List.of(List.of("git", "diff", "--", SHARE + "\\x.bsl"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            List.of("git", "log", "--", "//192.0.2.1/share/x.bsl"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            List.of("git", "diff", "\\\\?\\C:\\x.bsl"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            List.of("git", "diff", "HEAD", "//192.0.2.1/share/x.bsl"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            List.of("git", "diff", "-pO" + SHARE + "\\order"))) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {
            RecordingProbe probe = new RecordingProbe();
            String problem = GitOperands.outsideRepositoryOperand(argv, workTree.toFile(), probe);
            assertNotNull(argv.toString(), problem);
            assertTrue(problem, problem.contains("points outside the repository")); //$NON-NLS-1$
            assertNoNetworkQuestion(probe);
        }
    }

    @Test
    public void aValueThatIsNotAPathIsAcceptedUnasked()
    {
        for (List<String> argv : List.of(List.of("git", "log", "--grep=//api/v1"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            List.of("git", "log", "--author=//team"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            List.of("git", "log", "-S//192.0.2.1/share"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            List.of("git", "commit", "-m//host/x"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            List.of("git", "commit", "--message=//host/x"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            List.of("git", "commit", "-m//fix the build"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            List.of("git", "log", "-S// Deprecated"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            List.of("git", "log", "-G//x"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            List.of("git", "log", "--grep=//x"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            List.of("git", "log", "--author=//x"))) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            RecordingProbe probe = new RecordingProbe();
            assertNull(argv.toString(), GitOperands.outsideRepositoryOperand(argv, workTree.toFile(), probe));
            assertNoNetworkQuestion(probe);
        }
    }

    @Test
    public void theLongOrderFileOptionIsBlocked()
    {
        for (String token : new String[] { "--orderfile=" + SHARE + "\\order", "--orderfile=order.txt", "--orderf" }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {
            assertThrows(token, GitCommand.CommandRejectedException.class,
                () -> GitOptions.checkBlockedOption(token, "diff")); //$NON-NLS-1$
        }
    }

    @Test
    public void aCloneTargetMustBeRootRelative() throws Exception
    {
        String url = "https://example.com/team/repo.git"; //$NON-NLS-1$
        for (String target : new String[] { SHARE + "\\repo", workTree.resolve("repo").toString(), //$NON-NLS-1$ //$NON-NLS-2$
            AllowedRootsFixture.TEMP + "/../repo", "~/repo" }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            GitCommand.CommandRejectedException refused = assertThrows(target, GitCommand.CommandRejectedException.class,
                () -> GitCloneGrammar.checkCloneGrammar(List.of(url, target)));
            assertTrue(refused.getMessage(), refused.getMessage().contains("Pass '<root>/<relative path>' with one of the Allowed roots: ") //$NON-NLS-1$
                && refused.getMessage().contains(AllowedRootsFixture.TEMP));
        }
        String absolute = assertThrows(GitCommand.CommandRejectedException.class, () -> GitCloneGrammar
            .checkCloneGrammar(List.of(url, workTree.resolve("repo").toString()))).getMessage(); //$NON-NLS-1$
        // An absolute target under a root is named in its root form, never echoed.
        assertTrue(absolute, absolute.startsWith("The clone target must be '<root>/<relative path>', not an absolute path, a home-relative path,"
            + " a network share, a device path or a URI; here that is '" //$NON-NLS-1$
            + AllowedRootsFixture.rooted(workTree.resolve("repo")) + "'")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(absolute, absolute.contains(workTree.toString()));
        String rooted = AllowedRootsFixture.rooted(workTree.resolve("repo")); //$NON-NLS-1$
        assertTrue(rooted, rooted.startsWith(AllowedRootsFixture.TEMP + "/")); //$NON-NLS-1$
        assertEquals(rooted, GitCloneGrammar.checkCloneGrammar(List.of(url, rooted)).directory());
        assertEquals(workTree.resolve("repo"), AllowedRoots.resolve(rooted, "The clone target").path()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The attached spellings survive the command parser as one argument each, so git reads them as values. */
    @Test
    public void attachedValuesParseAsOneArgumentAndStayInside() throws Exception
    {
        for (String command : new String[] { "commit \"-m//fix the build\"", "log \"-S// Deprecated\"", //$NON-NLS-1$ //$NON-NLS-2$
            "log -G//x", "log --grep=//x", "log --author=//x" }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            List<String> argv = GitCommand.parseCommand(command);
            assertTrue(argv.toString(), argv.size() == 3);
            assertNull(command, GitOperands.outsideRepositoryOperand(argv, workTree.toFile(), new RecordingProbe()));
        }
    }

    @Test
    public void aSeparateValueOfAShortOptionIsRefusedWithItsAttachedSpelling()
    {
        String search = GitOperands.outsideRepositoryOperand(List.of("git", "log", "-S", "// Deprecated"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            workTree.toFile(), new RecordingProbe());
        assertNotNull(search);
        assertTrue(search, search.contains("'// Deprecated' points outside the repository")); //$NON-NLS-1$
        assertTrue(search, search.endsWith("If it is the value of '-S' and not a path, attach it to the option as " //$NON-NLS-1$
            + "one argument: '-S// Deprecated'.")); //$NON-NLS-1$
        String message = GitOperands.outsideRepositoryOperand(List.of("git", "commit", "-am", "//api/v1"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            workTree.toFile(), new RecordingProbe());
        assertTrue(message, message.endsWith("attach it to the option as one argument: '-am//api/v1'.")); //$NON-NLS-1$
        // No hint after a token that is not a short option ending in a value-taking letter.
        for (List<String> argv : List.of(List.of("git", "diff", "//host/x"), List.of("git", "log", "-p", "//host/x"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
            List.of("git", "log", "-Sp", "//host/x"), List.of("git", "log", "--", "//host/x"))) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
        {
            String problem = GitOperands.outsideRepositoryOperand(argv, workTree.toFile(), new RecordingProbe());
            assertNotNull(argv.toString(), problem);
            assertTrue(problem, problem.endsWith("Pass a path inside the project.")); //$NON-NLS-1$
        }
    }

    /** The hint is offered only when the attached token would become a non-path value of the option. */
    @Test
    public void theAttachHintIsOfferedOnlyWhereAttachingMakesAValue()
    {
        // Offered: a cluster of one, and a cluster whose only rest-consuming letter is its last.
        assertHint(List.of("git", "log", "-S", "//x"), "'-S//x'"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertHint(List.of("git", "log", "-pS", "//x"), "'-pS//x'"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertHint(List.of("git", "commit", "-am", "//x"), "'-am//x'"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        // Not offered: a file-taking letter consumes the rest ('-OS' reads 'S//x' as an order file), an earlier
        // value letter already owns the rest, a letter that takes a file ('commit -t', 'blame -S'), no letter
        // takes a value, or the subcommand has no table entry.
        for (List<String> argv : List.of(List.of("git", "diff", "-OS", "//x"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            List.of("git", "log", "-Sp", "//x"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            List.of("git", "commit", "-t", "//x"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            List.of("git", "blame", "-S", "//x"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            List.of("git", "log", "-p", "//x"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            List.of("git", "status", "-s", "//x"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            List.of("git", "log", "--grep", "//x"))) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {
            String problem = GitOperands.outsideRepositoryOperand(argv, workTree.toFile(), new RecordingProbe());
            assertNotNull(argv.toString(), problem);
            assertTrue(argv + ": " + problem, problem.endsWith("Pass a path inside the project.")); //$NON-NLS-1$
        }
    }

    private void assertHint(List<String> argv, String attached)
    {
        String problem = GitOperands.outsideRepositoryOperand(argv, workTree.toFile(), new RecordingProbe());
        assertNotNull(argv.toString(), problem);
        assertTrue(argv + ": " + problem, problem.endsWith("attach it to the option as one argument: " + attached + ".")); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
