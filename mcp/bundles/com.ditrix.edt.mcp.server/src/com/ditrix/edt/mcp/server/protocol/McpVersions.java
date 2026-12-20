package com.ditrix.edt.mcp.server.protocol;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/** Wire revisions shared by the standalone transports and the plugin. */
public final class McpVersions
{
    private McpVersions() {}

    public static final String MODERN = "2026-07-28";
    public static final String NS = "io.modelcontextprotocol/";
    public static final String PROTOCOL = NS + "protocolVersion";
    public static final String CAPABILITIES = NS + "clientCapabilities";
    public static final Set<String> LEGACY = Collections.unmodifiableSet(
        new LinkedHashSet<>(Arrays.<String> asList(
            "2025-11-25",
            "2025-06-18", //$NON-NLS-1$
            "2025-03-26", //$NON-NLS-1$
            "2024-11-05" //$NON-NLS-1$
        )));

    public static boolean stateless(String header, boolean modernHeader, boolean metadata, Object version)
    {
        if (header != null && LEGACY.contains(header) && !MODERN.equals(version))
        {
            return false;
        }
        return metadata || modernHeader;
    }
}
