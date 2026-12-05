/**
 * MCP Server for EDT - Multi-EDT proxy
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

/**
 * The proxy's texts about whether a call ran are written in {@link McpWire} alone ({@link AgentTextWordings}); the
 * sentence each answer adds - which EDT, what happened - is built around them.
 */
public class AgentTextOwnersTest
{
    @Test
    public void noProductionSourceButTheOwnerWordsWhetherACallRan() throws IOException
    {
        Path sources = Path.of("src/main/java/com/ditrix/edt/mcp/proxy").toAbsolutePath(); //$NON-NLS-1$
        assertEquals("take these texts from McpWire", List.of(), //$NON-NLS-1$
            AgentTextWordings.outsideTheOwner(sources, "McpWire.java", Set.of(), Map.of())); //$NON-NLS-1$
    }
}
