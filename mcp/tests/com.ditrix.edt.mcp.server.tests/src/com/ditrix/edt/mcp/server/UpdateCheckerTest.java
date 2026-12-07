/** SPDX-License-Identifier: AGPL-3.0-or-later */
package com.ditrix.edt.mcp.server;

import static org.junit.Assert.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.Test;

public class UpdateCheckerTest
{
    private static JsonObject release(String tag, boolean draft, boolean prerelease)
    {
        JsonObject obj = new JsonObject();
        obj.addProperty("tag_name", tag);
        obj.addProperty("draft", draft);
        obj.addProperty("prerelease", prerelease);
        obj.addProperty("body", "Notes for " + tag);
        return obj;
    }

    private static UpdateChecker.ProductRelease select(JsonObject... releases) throws Exception
    {
        JsonArray page = new JsonArray();
        for (JsonObject release : releases)
        {
            page.add(release);
        }
        return UpdateChecker.fetchReleaseInfo(number -> {
            assertEquals(1, number);
            return page;
        });
    }

    @Test public void newestAndLatestModelIsIgnoredAndProductLinkUsesItsTag() throws Exception
    {
        JsonObject model = release("semantic-model-user2-1c-onnx-int8-1.0.0", false, false);
        model.addProperty("isLatest", true);
        var selected = select(model, release("v2.9.0", false, false),
            release("v2.10.0", false, false), release("v3.0.0", true, false));
        assertEquals("2.10.0", selected.version());
        assertEquals("Notes for v2.10.0", selected.notes());
        assertEquals("https://github.com/DitriXNew/EDT-MCP/releases/tag/v2.10.0", selected.url());
        assertTrue(UpdateChecker.isNewer(selected.version(), "2.9.9"));
        assertFalse(UpdateChecker.isNewer(selected.version(), "2.10.0"));
    }

    @Test public void prereleasesOnly() throws Exception
    {
        assertNull(select(release("v4.0.0", false, true), release("v5.0.0-rc1", false, true)));
    }

    @Test public void emptyList() throws Exception
    {
        assertNull(select());
    }

    @Test public void malformedTagsAndNonProductsAreIgnored() throws Exception
    {
        assertNull(select(release("vfoo", false, false), release("vx.9.9", false, false),
            release("v1.99", false, false), release("v1.2.3-rc1", false, false),
            release("v1.02.3", false, false), release("2.0.0", false, false),
            release("v1.1.1", true, false)));
    }

    @Test public void historicalDotTagStillWorks() throws Exception
    {
        var selected = select(release("v.1.24.7", false, false));
        assertEquals("1.24.7", selected.version());
        assertTrue(selected.url().endsWith("/tag/v.1.24.7"));
    }

    @Test public void productFoundOnLaterPageAndHighestVersionWinsAcrossPages() throws Exception
    {
        JsonArray first = new JsonArray();
        for (int i = 0; i < 100; i++)
        {
            first.add(release("semantic-model-" + i, false, false));
        }
        JsonArray later = new JsonArray();
        later.add(release("v3.1.0", false, false));
        later.add(release("v2.27.2", false, false));
        assertEquals("3.1.0", UpdateChecker.fetchReleaseInfo(page -> page == 1 ? first : later).version());
        first.set(0, release("v2.29.0", false, false));
        assertEquals("3.1.0", UpdateChecker.fetchReleaseInfo(page -> page == 1 ? first : later).version());
    }
}
