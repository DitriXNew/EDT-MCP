// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils.clientwindow;

/** Windows argv quoting, including empty arguments and trailing backslashes. */
final class WindowsCommandLine
{
    private WindowsCommandLine() { }

    static String quote(String argument)
    {
        boolean needsQuotes = argument.isEmpty() || argument.indexOf(' ') >= 0 || argument.indexOf('\t') >= 0;
        StringBuilder value = new StringBuilder(needsQuotes ? "\"" : "");
        int backslashes = 0;
        for (char ch : argument.toCharArray())
        {
            if (ch == '\\') { backslashes++; continue; }
            value.append("\\".repeat(ch == '"' ? backslashes * 2 + 1 : backslashes));
            backslashes = 0;
            value.append(ch);
        }
        value.append("\\".repeat(needsQuotes ? backslashes * 2 : backslashes));
        if (needsQuotes) { value.append('"'); }
        return value.toString();
    }
}
