/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools;

/**
 * A read-only tool that, called without {@code fqn}, acts on the active editor. Dispatch refuses such a call when it
 * carries an unknown argument ({@link UnknownArguments#refuses}): the caller meant some object the tool cannot see,
 * and the answer would describe whatever editor happens to be active.
 */
public interface ActiveEditorFallback
{
}
