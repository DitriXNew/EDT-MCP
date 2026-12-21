/** SPDX-License-Identifier: AGPL-3.0-or-later */
package com.ditrix.edt.mcp.server.preferences;

import static org.junit.Assert.*;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.jface.preference.PreferenceStore;
import org.junit.Test;

import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.ActivatorSwap;
import com.ditrix.edt.mcp.server.host.PluginState;
import com.ditrix.edt.mcp.server.settings.PreferenceConstants;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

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
        return UpdateChecker.fetchReleaseInfo(suffix -> {
            if ("/latest".equals(suffix))
            {
                return null;
            }
            assertEquals("?per_page=30&page=1", suffix);
            return page;
        });
    }

    @Test public void onlyExactReleasePagesReachTheBrowser()
    {
        String root = UpdateChecker.RELEASES_PAGE_URL;
        for (String url : List.of("file:///temp", "https://github.com.invalid/", root + "/tag/v1.2.3/../other",
            root + "/tag/v1.2.3?x", root + "/tag/v1.2.3\n"))
        {
            assertEquals(root, UpdateChecker.safeReleaseUrl(url));
        }
        assertEquals(root + "/tag/v1.2.3", UpdateChecker.safeReleaseUrl(root + "/tag/v1.2.3"));
    }

    @Test public void stableLatestIsTheOnlyRequest() throws Exception
    {
        List<String> requests = new ArrayList<>();
        var selected = UpdateChecker.fetchReleaseInfo(suffix -> {
            requests.add(suffix);
            assertEquals("/latest", suffix);
            return release("v3.2.1", false, false);
        });
        assertEquals(List.of("/latest"), requests);
        assertEquals("3.2.1", selected.version());
        assertEquals("Notes for v3.2.1", selected.notes());
        assertTrue(selected.url().endsWith("/tag/v3.2.1"));
    }

    @Test public void newestAndLatestModelIsIgnoredAndProductLinkUsesItsTag() throws Exception
    {
        JsonObject model = release("semantic-model-user2-1c-onnx-int8-1.0.0", false, false);
        model.addProperty("isLatest", true);
        JsonArray page = new JsonArray();
        page.add(model);
        page.add(release("v2.9.0", false, false));
        page.add(release("v2.10.0", false, false));
        page.add(release("v3.0.0", true, false));
        List<String> requests = new ArrayList<>();
        var selected = UpdateChecker.fetchReleaseInfo(suffix -> {
            requests.add(suffix);
            return "/latest".equals(suffix) ? model : page;
        });
        assertEquals(List.of("/latest", "?per_page=30&page=1"), requests);
        assertEquals("2.10.0", selected.version());
        assertEquals("Notes for v2.10.0", selected.notes());
        assertEquals("https://github.com/DitriXNew/EDT-MCP/releases/tag/v2.10.0", selected.url());
        assertTrue(UpdateChecker.isNewer(selected.version(), "2.9.9"));
        assertFalse(UpdateChecker.isNewer(selected.version(), "2.10.0"));
    }

    @Test public void invalidLatestDraftOrPrereleaseFallsBack() throws Exception
    {
        for (JsonObject latest : List.of(release("v4.0.0", true, false),
            release("v4.0.0", false, true), release("v4.0", false, false),
            release("v4.00.0", false, false)))
        {
            List<String> requests = new ArrayList<>();
            JsonArray page = new JsonArray();
            page.add(release("v2.0.0", false, false));
            var selected = UpdateChecker.fetchReleaseInfo(suffix -> {
                requests.add(suffix);
                return "/latest".equals(suffix) ? latest : page;
            });
            assertEquals(List.of("/latest", "?per_page=30&page=1"), requests);
            assertEquals("2.0.0", selected.version());
        }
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
        for (int i = 0; i < 30; i++)
        {
            first.add(release("semantic-model-" + i, false, false));
        }
        JsonArray later = new JsonArray();
        later.add(release("v3.1.0", false, false));
        later.add(release("v2.27.2", false, false));
        UpdateChecker.ReleaseFetcher fetcher = suffix -> switch (suffix)
        {
            case "/latest" -> null;
            case "?per_page=30&page=1" -> first;
            case "?per_page=30&page=2" -> later;
            default -> throw new AssertionError("Unexpected request: " + suffix);
        };
        assertEquals("3.1.0", UpdateChecker.fetchReleaseInfo(fetcher).version());
        first.set(0, release("v2.29.0", false, false));
        assertEquals("3.1.0", UpdateChecker.fetchReleaseInfo(fetcher).version());
    }

    @Test public void repeatedFullPageStopsAtCap() throws Exception
    {
        JsonArray full = new JsonArray();
        for (int i = 0; i < 30; i++)
        {
            full.add(release("semantic-model-" + i, false, false));
        }
        List<String> expected = List.of("/latest", "?per_page=30&page=1",
            "?per_page=30&page=2", "?per_page=30&page=3");
        List<String> requests = new ArrayList<>();
        UpdateChecker.ReleaseFetcher fetcher = suffix -> {
            assertTrue("Exceeded request cap", requests.size() < expected.size());
            requests.add(suffix);
            return "/latest".equals(suffix) ? full.get(0) : full;
        };
        assertNull(UpdateChecker.fetchReleaseInfo(fetcher));
        assertEquals(expected, requests);
        requests.clear();
        full.set(1, release("v2.3.4", false, false));
        assertEquals("2.3.4", UpdateChecker.fetchReleaseInfo(fetcher).version());
        assertEquals(expected, requests);
    }

    /** Issue #1382: switching to "never" cancels the schedule already running, not only a future one. */
    @Test public void neverStopsTheRunningSchedule()
    {
        UpdateChecker checker = UpdateChecker.getInstance();
        try
        {
            checker.schedule(PreferenceConstants.UPDATE_CHECK_HOURLY);
            assertTrue(checker.isScheduled());
            checker.schedule(PreferenceConstants.UPDATE_CHECK_NEVER);
            assertFalse(checker.isScheduled());
        }
        finally
        {
            checker.stopScheduler();
        }
    }

    /**
     * Issue #1382: the interval is read under the lock the schedule is replaced under, so a startup call that
     * waits for a concurrent Apply cannot act on a value it read before that Apply saved.
     */
    @Test public void scheduleCheckReadsTheIntervalUnderTheSchedulerLock() throws Exception
    {
        UpdateChecker checker = UpdateChecker.getInstance();
        AtomicReference<Boolean> readUnderLock = new AtomicReference<>();
        PreferenceStore store = new PreferenceStore()
        {
            @Override
            public String getString(String name)
            {
                if (PreferenceConstants.PREF_UPDATE_CHECK_INTERVAL.equals(name))
                {
                    readUnderLock.set(Thread.holdsLock(checker));
                }
                return super.getString(name);
            }
        };
        store.setValue(PreferenceConstants.PREF_UPDATE_CHECK_INTERVAL, PreferenceConstants.UPDATE_CHECK_NEVER);
        checker.stopScheduler();
        try (ActivatorSwap swap = ActivatorSwap.install(activator -> when(activator.getPreferenceStore()).thenReturn(store)))
        {
            PluginState.install(Activator::getDefault);
            checker.scheduleCheck();
            assertEquals("the interval is read holding the scheduler lock", Boolean.TRUE, readUnderLock.get()); //$NON-NLS-1$
            assertFalse("the saved never was the value read", checker.isScheduled()); //$NON-NLS-1$
        }
        finally
        {
            checker.stopScheduler();
        }
    }
}
