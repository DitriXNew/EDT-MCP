/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.nio.file.Path;
import java.util.function.Supplier;

import org.junit.Rule;
import org.junit.Test;

/**
 * Network shares and device paths are refused by their spelling, so the answer never waits on a host. The
 * address 192.0.2.1 is reserved for documentation (TEST-NET-1) and never answers: a probe would hang for the
 * SMB timeout, which the 3-second bound catches.
 */
public class NetworkPathRefusalTest
{
    private static final String SHARE = "\\\\192.0.2.1\\share"; //$NON-NLS-1$
    private static final long BOUND_MS = 3_000;

    @Rule
    public final AllowedRootsFixture roots = new AllowedRootsFixture();

    private static <T> T fast(Supplier<T> call)
    {
        long start = System.nanoTime();
        T value = call.get();
        long elapsed = (System.nanoTime() - start) / 1_000_000;
        assertTrue("answered in " + elapsed + " ms", elapsed < BOUND_MS); //$NON-NLS-1$ //$NON-NLS-2$
        return value;
    }

    @Test
    public void aModulePathOnAShareIsRefusedWithoutAnyLookup()
    {
        for (String value : new String[] { SHARE + "\\Module.bsl", "//192.0.2.1/share/Module.bsl" }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            IllegalArgumentException refused = fast(() -> assertThrows(IllegalArgumentException.class,
                () -> BslModuleFiles.resolveModuleFile(null, value)));
            assertTrue(refused.getMessage(), refused.getMessage().contains(value));
            IllegalArgumentException breakpoint = fast(() -> assertThrows(IllegalArgumentException.class,
                () -> BreakpointUtils.resolveModuleFile("AnyProject", value))); //$NON-NLS-1$
            assertTrue(breakpoint.getMessage(), breakpoint.getMessage().contains("must be relative")); //$NON-NLS-1$
        }
    }

    @Test
    public void anAbsoluteToolPathOnAShareIsRefusedUnlessUnderAnAllowedRoot()
    {
        String problem = fast(() -> WorkspacePaths.networkPathProblem(SHARE + "\\x.cfe", "cfePath")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull(problem);
        assertTrue(problem, problem.startsWith("cfePath '" + SHARE + "\\x.cfe'")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(problem, problem.contains("mcpAllowedRoots")); //$NON-NLS-1$
        for (String device : new String[] { "\\\\?\\C:\\x.cfe", "\\\\.\\pipe\\x", "\\??\\C:\\x" }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            assertNotNull(device, WorkspacePaths.networkPathProblem(device, "cfePath")); //$NON-NLS-1$
        }
        assertNull(WorkspacePaths.networkPathProblem("C:\\local\\x.cfe", "cfePath")); //$NON-NLS-1$ //$NON-NLS-2$
        IllegalArgumentException profiling = fast(() -> assertThrows(IllegalArgumentException.class,
            () -> ProfilingFiles.absolute(SHARE + "\\x.pff", "path"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(profiling.getMessage(), profiling.getMessage().contains("network share")); //$NON-NLS-1$
    }

    @Test
    public void aShareNamedByAnAllowedRootIsJudgedByNameOnly()
    {
        String configured = SHARE + ";" + Path.of("C:\\work"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(fast(() -> WorkspacePaths.isUnderAllowedRootByName(SHARE + "\\x.cfe", null, configured))); //$NON-NLS-1$
        assertFalse(WorkspacePaths.isUnderAllowedRootByName("\\\\192.0.2.2\\share\\x.cfe", null, configured)); //$NON-NLS-1$
        assertFalse(WorkspacePaths.isUnderAllowedRootByName(SHARE + "\\..\\other\\x.cfe", null, configured)); //$NON-NLS-1$
        assertFalse(WorkspacePaths.isUnderAllowedRootByName("relative\\x.cfe", null, configured)); //$NON-NLS-1$
    }
}
