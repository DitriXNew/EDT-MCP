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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyZeroInteractions;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.junit.Rule;
import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.impl.RemoveBreakpointTool;
import com.ditrix.edt.mcp.server.tools.impl.SetBreakpointTool;

/**
 * Network shares and device paths are refused by their spelling, before anything asks the filesystem or the
 * workspace about them: the module resolvers and breakpoints refuse before the project is looked at, and the
 * Allowed-roots check never asks its probe about a path that lies under no root by name.
 */
public class NetworkPathRefusalTest
{
    private static final String SHARE = "\\\\192.0.2.1\\share"; //$NON-NLS-1$
    private static final String NO_SUCH_PROJECT = "ZzNoSuchProjectForNetworkPaths"; //$NON-NLS-1$

    @Rule
    public final AllowedRootsFixture roots = new AllowedRootsFixture();

    /** Records every question; the answers describe an empty filesystem. */
    public static final class RecordingProbe
        implements FileProbe
    {
        public final List<Path> asked = new ArrayList<>();

        @Override
        public boolean exists(Path path)
        {
            asked.add(path);
            return false;
        }

        @Override
        public boolean entryExists(Path path)
        {
            asked.add(path);
            return false;
        }

        @Override
        public boolean isDirectory(Path path)
        {
            asked.add(path);
            return false;
        }

        @Override
        public Path realPath(Path path) throws IOException
        {
            asked.add(path);
            throw new IOException("not expected"); //$NON-NLS-1$
        }
    }

    @Test
    public void aModulePathOnAShareIsRefusedBeforeTheProjectIsLookedAt()
    {
        for (String value : new String[] { SHARE + "\\Module.bsl", "//192.0.2.1/share/Module.bsl", //$NON-NLS-1$ //$NON-NLS-2$
            "\\\\?\\C:\\x\\Module.bsl" }) //$NON-NLS-1$
        {
            IProject project = mock(IProject.class);
            IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> BslModuleFiles.resolveModuleFile(project, value));
            assertTrue(refused.getMessage(), refused.getMessage().contains(value));
            verifyZeroInteractions(project);
            IllegalArgumentException breakpoint = assertThrows(IllegalArgumentException.class,
                () -> BreakpointUtils.resolveModuleFile(NO_SUCH_PROJECT, value));
            assertTrue(breakpoint.getMessage(), breakpoint.getMessage().contains("must be relative")); //$NON-NLS-1$
        }
    }

    /** The spelling is judged first: a missing project or projectName would otherwise be the answer. */
    @Test
    public void breakpointToolsRefuseANetworkModulePathBeforeTheProject()
    {
        String module = SHARE + "\\Module.bsl"; //$NON-NLS-1$
        for (Map<String, String> args : List.of(Map.of("modulePath", module, "lineNumber", "2"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            Map.of("projectName", NO_SUCH_PROJECT, "modulePath", module, "lineNumber", "2"))) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {
            for (String answer : new String[] { new SetBreakpointTool().execute(new HashMap<>(args)),
                new RemoveBreakpointTool().execute(new HashMap<>(args)) })
            {
                assertTrue(answer, answer.contains("must be relative")); //$NON-NLS-1$
                assertFalse(answer, answer.contains("projectName is required")); //$NON-NLS-1$
                assertFalse(answer, answer.contains("not found")); //$NON-NLS-1$
            }
        }
    }

    @Test
    public void anAbsoluteToolPathOnAShareIsRefusedUnlessUnderAnAllowedRoot()
    {
        String problem = WorkspacePaths.networkPathProblem(SHARE + "\\x.cfe", "cfePath"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull(problem);
        assertTrue(problem, problem.startsWith("cfePath '" + SHARE + "\\x.cfe'")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(problem, problem.contains("ask the user to add the share to Allowed roots in EDT Preferences > MCP Server")); //$NON-NLS-1$
        for (String device : new String[] { "\\\\?\\C:\\x.cfe", "\\\\.\\pipe\\x", "\\??\\C:\\x" }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            assertNotNull(device, WorkspacePaths.networkPathProblem(device, "cfePath")); //$NON-NLS-1$
        }
        assertNull(WorkspacePaths.networkPathProblem("C:\\local\\x.cfe", "cfePath")); //$NON-NLS-1$ //$NON-NLS-2$
        IllegalArgumentException profiling = assertThrows(IllegalArgumentException.class,
            () -> ProfilingFiles.absolute(SHARE + "\\x.pff", "path")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(profiling.getMessage(), profiling.getMessage().contains("network share")); //$NON-NLS-1$
    }

    private static boolean windows()
    {
        return java.io.File.separatorChar == '\\';
    }

    /** A native absolute root that never exists, so nothing below it can be probed by accident. */
    private static Path nativeRoot()
    {
        return Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().resolve("zz-no-such-allowed-root"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Elsewhere a Windows share spelling is not an absolute path, so no root can contain it. */
    @Test
    public void aWindowsShareSpellingIsUnderNoRootOffWindows()
    {
        org.junit.Assume.assumeFalse(windows());
        String configured = nativeRoot().toString();
        assertFalse(WorkspacePaths.isUnderAllowedRootByName(SHARE + "\\x.cfe", null, configured)); //$NON-NLS-1$
        assertNotNull(WorkspacePaths.networkPathProblem(SHARE + "\\x.cfe", "cfePath")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aShareNamedByAnAllowedRootIsJudgedByNameOnly()
    {
        org.junit.Assume.assumeTrue("a share is an absolute root only on Windows", windows()); //$NON-NLS-1$
        String configured = SHARE + ";" + nativeRoot(); //$NON-NLS-1$
        assertTrue(WorkspacePaths.isUnderAllowedRootByName(SHARE + "\\x.cfe", null, configured)); //$NON-NLS-1$
        assertFalse(WorkspacePaths.isUnderAllowedRootByName("\\\\192.0.2.2\\share\\x.cfe", null, configured)); //$NON-NLS-1$
        assertFalse(WorkspacePaths.isUnderAllowedRootByName(SHARE + "\\..\\other\\x.cfe", null, configured)); //$NON-NLS-1$
        assertFalse(WorkspacePaths.isUnderAllowedRootByName("relative\\x.cfe", null, configured)); //$NON-NLS-1$
    }

    /** The Allowed-roots check asks nothing about a path that lies under no root by name. */
    @Test
    public void theAllowedRootsCheckNeverAsksAboutAPathUnderNoRoot() throws IOException
    {
        RecordingProbe probe = new RecordingProbe();
        String configured = nativeRoot().toString();
        for (String value : new String[] { SHARE + "\\x", "//192.0.2.1/share/x" }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            assertFalse(WorkspacePaths.isAllowed(Path.of(value), null, configured, probe));
        }
        assertTrue("asked about " + probe.asked, probe.asked.isEmpty()); //$NON-NLS-1$
        // A path under a root by name is asked about, so the probe is genuinely the one consulted.
        WorkspacePaths.isAllowed(nativeRoot().resolve("x"), null, configured, probe); //$NON-NLS-1$
        assertFalse(probe.asked.isEmpty());
    }
}
