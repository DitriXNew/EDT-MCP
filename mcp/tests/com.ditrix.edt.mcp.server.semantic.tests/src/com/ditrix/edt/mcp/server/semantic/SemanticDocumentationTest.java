// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import static org.junit.Assert.*;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

public class SemanticDocumentationTest {
    @Test public void preferenceLinkPointsToCheckedInDocumentation() {
        String base = "https://github.com/DitriXNew/EDT-MCP/blob/master/";
        String url = SemanticPreferencePage.DOCUMENTATION_URL;
        assertEquals(base + "docs/semantic-search.md", url);
        var root = Path.of("").toAbsolutePath();
        while (root != null && !Files.isRegularFile(root.resolve(".github/workflows/release.yml"))) {
            root = root.getParent();
        }
        assertNotNull("Cannot locate repository", root);
        assertTrue("Preference link target is missing", Files.isRegularFile(root.resolve(url.substring(base.length()))));
    }
}
