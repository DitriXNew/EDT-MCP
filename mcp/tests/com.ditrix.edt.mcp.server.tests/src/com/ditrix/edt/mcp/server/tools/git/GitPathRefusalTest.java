/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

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
            List.of("git", "commit", "--message=//host/x"))) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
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
    public void aCloneTargetMustBeAnAbsolutePathUnderTheAllowedRoots() throws IOException
    {
        RecordingProbe probe = new RecordingProbe();
        String share = GitClone.targetRootProblem(SHARE + "\\repo", probe); //$NON-NLS-1$
        assertNotNull(share);
        assertTrue(share, share.contains(SHARE + "\\repo")); //$NON-NLS-1$
        assertTrue(share, share.contains("mcpAllowedRoots")); //$NON-NLS-1$
        assertTrue("asked about " + probe.asked, probe.asked.isEmpty()); //$NON-NLS-1$
        assertNotNull(GitClone.targetRootProblem("relative-repo")); //$NON-NLS-1$
        assertNull(GitClone.targetRootProblem(workTree.resolve("repo").toString())); //$NON-NLS-1$
    }
}
