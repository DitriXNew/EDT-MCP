/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;

import org.junit.Rule;
import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.AllowedRootsFixture;

/**
 * git operands stay inside the repository and a clone target stays under the Allowed roots; a network share or
 * device path is refused by its spelling, so the answer never waits on a host (192.0.2.1 never answers).
 */
public class GitPathRefusalTest
{
    private static final String SHARE = "\\\\192.0.2.1\\share"; //$NON-NLS-1$

    @Rule
    public final AllowedRootsFixture roots = new AllowedRootsFixture();

    private static <T> T fast(Supplier<T> call)
    {
        long start = System.nanoTime();
        T value = call.get();
        long elapsed = (System.nanoTime() - start) / 1_000_000;
        assertTrue("answered in " + elapsed + " ms", elapsed < 3_000); //$NON-NLS-1$ //$NON-NLS-2$
        return value;
    }

    @Test
    public void aNetworkOperandIsOutsideTheRepositoryByItsSpelling() throws IOException
    {
        Path workTree = Files.createTempDirectory("git-operands").toRealPath(); //$NON-NLS-1$
        try
        {
            for (List<String> argv : List.of(List.of("git", "diff", "--", SHARE + "\\x.bsl"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                List.of("git", "log", "--", "//192.0.2.1/share/x.bsl"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                List.of("git", "diff", "--", "\\\\?\\C:\\x.bsl"))) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            {
                String problem = fast(() -> GitOperands.outsideRepositoryOperand(argv, workTree.toFile()));
                assertNotNull(argv.toString(), problem);
                assertTrue(problem, problem.contains("points outside the repository")); //$NON-NLS-1$
            }
        }
        finally
        {
            Files.deleteIfExists(workTree);
        }
    }

    @Test
    public void aCloneTargetMustBeAnAbsolutePathUnderTheAllowedRoots() throws IOException
    {
        String share = fast(() -> GitClone.targetRootProblem(SHARE + "\\repo")); //$NON-NLS-1$
        assertNotNull(share);
        assertTrue(share, share.contains(SHARE + "\\repo")); //$NON-NLS-1$
        assertTrue(share, share.contains("mcpAllowedRoots")); //$NON-NLS-1$
        assertNotNull(GitClone.targetRootProblem("relative-repo")); //$NON-NLS-1$
        Path parent = Files.createTempDirectory("git-clone-target").toRealPath(); //$NON-NLS-1$
        try
        {
            assertNull(GitClone.targetRootProblem(parent.resolve("repo").toString())); //$NON-NLS-1$
        }
        finally
        {
            Files.deleteIfExists(parent);
        }
    }
}
