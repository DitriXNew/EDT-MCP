// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

final class SimilarQuery {
    static String comment(String selection) {
        if (selection.isBlank()) { return null; }
        var lines = selection.strip().lines().toList();
        if (lines.stream().filter(s -> !s.isBlank()).anyMatch(s -> !s.stripLeading().startsWith("//"))) { return null; }
        return String.join("\n", lines.stream().map(s -> s.stripLeading().replaceFirst("^//\\s*", "")).toList()).strip();
    }
}
