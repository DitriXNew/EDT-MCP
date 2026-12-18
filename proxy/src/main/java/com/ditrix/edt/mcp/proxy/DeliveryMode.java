/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.proxy;

/**
 * How a client session takes its tool results: one per MCP endpoint of the plugin, which the proxy serves on the
 * same paths. A session belongs to the endpoint its {@code initialize} came on, as the plugin's do: its backend
 * sessions are opened on the same endpoint, and it is unknown on the other one.
 */
enum DeliveryMode
{
    /** {@code /mcp}: a JSON payload in {@code structuredContent} with a digest as text, Markdown as a resource. */
    STRUCTURED("/mcp"), //$NON-NLS-1$

    /** {@code /mcp/plaintext}: the whole result as text in {@code content[0].text}, JSON in both channels. */
    PLAIN_TEXT("/mcp/plaintext"); //$NON-NLS-1$

    private final String path;

    DeliveryMode(String path)
    {
        this.path = path;
    }

    /** @return the endpoint path, on the proxy and on every EDT */
    String path()
    {
        return path;
    }

    /** @return whether results are delivered as text */
    boolean plainText()
    {
        return this == PLAIN_TEXT;
    }
}
