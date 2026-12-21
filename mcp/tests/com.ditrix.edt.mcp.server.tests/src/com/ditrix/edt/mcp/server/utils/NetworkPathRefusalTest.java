/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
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

    /** A path in the module address is no address: refused by its spelling before the project is looked up. */
    @Test
    public void breakpointToolsRefuseANetworkPathAsTheModuleBeforeTheProject()
    {
        String fqn = SHARE + "\\Module.bsl"; //$NON-NLS-1$
        String refusal = assertThrows(IllegalArgumentException.class, () -> BslModuleAddress.parse(fqn, null))
            .getMessage();
        Map<String, String> args = Map.of("projectName", NO_SUCH_PROJECT, "fqn", fqn, "lineNumber", "2"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        for (String answer : new String[] { new SetBreakpointTool().execute(new HashMap<>(args)),
            new RemoveBreakpointTool().execute(new HashMap<>(args)) })
        {
            assertEquals(answer, refusal,
                com.google.gson.JsonParser.parseString(answer).getAsJsonObject().get("error").getAsString()); //$NON-NLS-1$
        }
    }

    /** A native absolute root that never exists, so nothing below it can be probed by accident. */
    private static AllowedRoots.Config noSuchRoot()
    {
        Path root = Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().resolve("zz-no-such-allowed-root"); //$NON-NLS-1$ //$NON-NLS-2$
        return new AllowedRoots.Config(List.of(new AllowedRoots.Root("r", root)), List.of(), false); //$NON-NLS-1$
    }

    /** A share or device spelling is no '<root>/<path>': refused by its spelling, before anything is probed. */
    @Test
    public void aShareOrDeviceLocationIsRefusedWithoutAProbe()
    {
        RecordingProbe probe = new RecordingProbe();
        for (String value : new String[] { SHARE + "\\x.cfe", "//192.0.2.1/share/x", "\\\\?\\C:\\x.cfe", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "\\\\.\\pipe\\x", "\\??\\C:\\x" }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            IllegalArgumentException refused = assertThrows(value, IllegalArgumentException.class,
                () -> AllowedRoots.resolve(value, "cfePath", noSuchRoot(), probe)); //$NON-NLS-1$
            assertTrue(refused.getMessage(), refused.getMessage().startsWith("cfePath must be '<root>/<relative path>'")); //$NON-NLS-1$
            assertFalse("the share is not echoed: " + refused.getMessage(), refused.getMessage().contains("192.0.2.1")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(refused.getMessage(), refused.getMessage().contains("Allowed roots: r.")); //$NON-NLS-1$
        }
        assertTrue("asked about " + probe.asked, probe.asked.isEmpty()); //$NON-NLS-1$
        IllegalArgumentException profiling = assertThrows(IllegalArgumentException.class,
            () -> ProfilingFiles.location(SHARE + "\\x.pff", "exportPath")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(profiling.getMessage(), profiling.getMessage().contains("must be '<root>/<relative path>'")); //$NON-NLS-1$
    }

    /** A location under a root by name is probed, so the probe is genuinely the one consulted. */
    @Test
    public void aLocationUnderARootIsProbed()
    {
        RecordingProbe probe = new RecordingProbe();
        assertThrows(IllegalArgumentException.class, () -> AllowedRoots.resolve("r/x", "cfePath", noSuchRoot(), probe)); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(probe.asked.isEmpty());
    }
}
