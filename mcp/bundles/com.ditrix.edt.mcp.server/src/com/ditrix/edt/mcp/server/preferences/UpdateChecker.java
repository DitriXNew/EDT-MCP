/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.preferences;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import com.ditrix.edt.mcp.server.host.PluginState;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.settings.PreferenceConstants;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Checks GitHub Releases for a newer version of the EDT MCP Server plugin.
 *
 * <p>The check interval is controlled by the preference
 * {@link PreferenceConstants#PREF_UPDATE_CHECK_INTERVAL}:
 * <ul>
 *   <li>{@code on_startup} – once per EDT session, 60 s after startup</li>
 *   <li>{@code hourly}     – first check after 60 s, then every hour</li>
 *   <li>{@code daily}      – first check after 60 s, then every 24 h</li>
 *   <li>{@code never}      – disabled</li>
 * </ul>
 */
public final class UpdateChecker // NOSONAR intentional singleton (Eclipse service / getInstance); a single instance is by design
{
    /** GitHub API URL for the release list, including paginated older releases. */
    private static final String RELEASES_API_URL =
        "https://api.github.com/repos/DitriXNew/EDT-MCP/releases"; //$NON-NLS-1$

    /** GitHub Releases page URL opened in a browser on "Download". */
    public static final String RELEASES_PAGE_URL =
        "https://github.com/DitriXNew/EDT-MCP/releases"; //$NON-NLS-1$

    private static final int PAGE_SIZE = 30;
    private static final int MAX_PAGES = 3;
    // Accept the historical v.1.24.7 spelling as well as canonical product tags.
    private static final Pattern VERSION = Pattern.compile("(?:0|[1-9]\\d*)\\.(?:0|[1-9]\\d*)\\.(?:0|[1-9]\\d*)"); //$NON-NLS-1$
    private static final Pattern PRODUCT_TAG = Pattern.compile("v\\.?(" + VERSION.pattern() + ")"); //$NON-NLS-1$

    /** Initial delay before the very first check (ms). */
    private static final long INITIAL_DELAY_MS = 10_000L;

    /** HTTP connect/read timeout (ms). */
    private static final int TIMEOUT_MS = 10_000;

    private static final UpdateChecker INSTANCE = new UpdateChecker();

    private final AtomicBoolean updateAvailable  = new AtomicBoolean(false);
    private final AtomicReference<String> latestVersion = new AtomicReference<>("");
    private final AtomicReference<String> releaseNotes  = new AtomicReference<>("");
    private final AtomicReference<String> releaseUrl    = new AtomicReference<>(RELEASES_PAGE_URL);

    private ScheduledExecutorService scheduler;

    private UpdateChecker()
    {
        // private constructor – use getInstance()
    }

    /** Returns the singleton instance. */
    public static UpdateChecker getInstance()
    {
        return INSTANCE;
    }

    /**
     * Reads the current preference and schedules the update check accordingly.
     * Safe to call on every EDT startup and after the preference changes – cancels any previous scheduler first.
     * The preference is read under the same lock as the schedule is replaced, so a startup call that waits for
     * a concurrent Apply schedules what that Apply saved, not a value read before it.
     */
    public synchronized void scheduleCheck()
    {
        schedule(readIntervalPref());
    }

    /** Replaces the running schedule with one for {@code interval}; {@code never} leaves none. */
    synchronized void schedule(String interval)
    {
        stopScheduler();

        if (PreferenceConstants.UPDATE_CHECK_NEVER.equals(interval))
        {
            Log.info("EDT MCP Server update check disabled (preference: never)"); //$NON-NLS-1$
            return;
        }

        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "MCP-Update-Checker"); //$NON-NLS-1$
            t.setDaemon(true);
            return t;
        });

        if (PreferenceConstants.UPDATE_CHECK_ON_STARTUP.equals(interval))
        {
            // Single shot – only once per session
            scheduler.schedule(this::performCheck, INITIAL_DELAY_MS, TimeUnit.MILLISECONDS);
        }
        else if (PreferenceConstants.UPDATE_CHECK_HOURLY.equals(interval))
        {
            scheduler.scheduleAtFixedRate(
                this::performCheck,
                INITIAL_DELAY_MS, TimeUnit.HOURS.toMillis(1),
                TimeUnit.MILLISECONDS);
        }
        else if (PreferenceConstants.UPDATE_CHECK_DAILY.equals(interval))
        {
            scheduler.scheduleAtFixedRate(
                this::performCheck,
                INITIAL_DELAY_MS, TimeUnit.DAYS.toMillis(1),
                TimeUnit.MILLISECONDS);
        }
    }

    /**
     * Runs the update check synchronously on the calling thread (no delay).
     * Can be called from a background thread (e.g. from the UI "Check now" button handler).
     */
    public void checkNow()
    {
        performCheck();
    }

    /** Cancels any running scheduled checks. */
    public synchronized void stopScheduler()
    {
        if (scheduler != null && !scheduler.isShutdown())
        {
            scheduler.shutdownNow();
            scheduler = null;
        }
    }

    /** Whether a scheduler is in place; a {@code never} schedule and {@link #stopScheduler()} leave none. */
    synchronized boolean isScheduled()
    {
        return scheduler != null && !scheduler.isShutdown();
    }

    /** @return {@code true} if a newer release was found on GitHub. */
    public boolean isUpdateAvailable()
    {
        return updateAvailable.get();
    }

    /**
     * @return the latest version string (e.g. {@code "1.25.0"}), or an empty
     *         string if the check has not completed yet or failed.
     */
    public String getLatestVersion()
    {
        return latestVersion.get();
    }

    /**
     * @return the release notes (markdown text) of the latest release, or an empty string.
     */
    public String getReleaseNotes()
    {
        return releaseNotes.get();
    }

    /**
     * @return the HTML URL of the latest GitHub release page.
     */
    public String getReleaseUrl()
    {
        return releaseUrl.get();
    }

    // -----------------------------------------------------------------------
    // Internal helpers
    // -----------------------------------------------------------------------

    private void performCheck()
    {
        Log.info("EDT MCP Server update check started (current: " + McpConstants.PLUGIN_VERSION + ")"); //$NON-NLS-1$ //$NON-NLS-2$
        try
        {
            ProductRelease info = fetchReleaseInfo(UpdateChecker::fetchRelease);
            if (info == null)
            {
                updateAvailable.set(false);
                latestVersion.set("");
                releaseNotes.set("");
                releaseUrl.set(RELEASES_PAGE_URL);
                Log.info("EDT MCP Server update check: no stable product release found"); //$NON-NLS-1$
                return;
            }

            Log.info("EDT MCP Server update check: GitHub returned tag_name='" + info.tag() + "'"); //$NON-NLS-1$ //$NON-NLS-2$

            String remote = info.version();
            latestVersion.set(remote);
            releaseNotes.set(info.notes());
            releaseUrl.set(info.url());

            boolean newer = isNewer(remote, McpConstants.PLUGIN_VERSION);
            Log.info("EDT MCP Server update check: remote=" + remote //$NON-NLS-1$
                + " current=" + McpConstants.PLUGIN_VERSION //$NON-NLS-1$
                + " isNewer=" + newer); //$NON-NLS-1$

            if (newer)
            {
                if (!updateAvailable.getAndSet(true))
                {
                    Log.info("New EDT MCP Server version available: " + remote //$NON-NLS-1$
                        + " (current: " + McpConstants.PLUGIN_VERSION + ")"); //$NON-NLS-1$ //$NON-NLS-2$
                }
            }
            else
            {
                // Reset flag in case the user installed an update mid-session
                updateAvailable.set(false);
                Log.info("EDT MCP Server is up to date: " + McpConstants.PLUGIN_VERSION); //$NON-NLS-1$
            }
        }
        catch (Exception e)
        {
            // Network errors are not critical – just log and continue
            Log.info("EDT MCP Server update check failed: " + e.getClass().getSimpleName() //$NON-NLS-1$
                + ": " + e.getMessage()); //$NON-NLS-1$
        }
    }

    /** Restrict external browser launches to the release list and exact product tags. */
    public static String safeReleaseUrl(String url)
    {
        String prefix = RELEASES_PAGE_URL + "/tag/"; //$NON-NLS-1$
        return url != null && url.startsWith(prefix) && PRODUCT_TAG.matcher(url.substring(prefix.length())).matches()
            ? url : RELEASES_PAGE_URL;
    }

    record ProductRelease(String tag, String version, String notes)
    {
        String url()
        {
            return RELEASES_PAGE_URL + "/tag/" + tag; //$NON-NLS-1$
        }
    }

    @FunctionalInterface
    interface ReleaseFetcher
    {
        JsonElement fetch(String suffix) throws Exception; // NOSONAR test seam over platform calls that throw unrelated checked exceptions
    }

    /** Normally one request; search a bounded release list if Latest is not a product. */
    static ProductRelease fetchReleaseInfo(ReleaseFetcher fetcher) throws Exception
    {
        ProductRelease latest = productRelease(fetcher.fetch("/latest")); //$NON-NLS-1$
        if (latest != null)
        {
            return latest;
        }
        ProductRelease best = null;
        for (int page = 1; page <= MAX_PAGES; page++)
        {
            JsonArray releases = fetcher.fetch("?per_page=" + PAGE_SIZE + "&page=" + page).getAsJsonArray(); //$NON-NLS-1$ //$NON-NLS-2$
            for (JsonElement release : releases)
            {
                ProductRelease candidate = productRelease(release);
                if (candidate != null && (best == null || isNewer(candidate.version(), best.version())))
                {
                    best = candidate;
                }
            }
            if (releases.size() < PAGE_SIZE)
            {
                break;
            }
        }
        return best;
    }

    private static ProductRelease productRelease(JsonElement release)
    {
        if (release == null || !release.isJsonObject())
        {
            return null;
        }
        JsonObject obj = release.getAsJsonObject();
        if (!isFalse(obj.get("draft")) || !isFalse(obj.get("prerelease"))) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return null;
        }
        String tag = stringValue(obj.get("tag_name")); //$NON-NLS-1$
        var matcher = PRODUCT_TAG.matcher(tag);
        return matcher.matches() ? new ProductRelease(tag, matcher.group(1), stringValue(obj.get("body"))) : null; //$NON-NLS-1$
    }

    private static boolean isFalse(JsonElement value)
    {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean()
            && !value.getAsBoolean();
    }

    private static String stringValue(JsonElement value)
    {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
            ? value.getAsString() : "";
    }

    private static JsonElement fetchRelease(String suffix) throws Exception
    {
        URL url = new URL(RELEASES_API_URL + suffix); // NOSONAR deprecated EDT API used intentionally
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setInstanceFollowRedirects(false);
        try
        {
            connection.setRequestMethod("GET"); //$NON-NLS-1$
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            connection.setRequestProperty("Accept", "application/vnd.github+json"); //$NON-NLS-1$ //$NON-NLS-2$
            connection.setRequestProperty("User-Agent", "EDT-MCP-Plugin/" + McpConstants.PLUGIN_VERSION); //$NON-NLS-1$ //$NON-NLS-2$
            int responseCode = connection.getResponseCode();
            if (responseCode == HttpURLConnection.HTTP_NOT_FOUND && "/latest".equals(suffix)) //$NON-NLS-1$
            {
                // GitHub has no Latest release (e.g. a repository with only prereleases).
                return null;
            }
            if (responseCode != HttpURLConnection.HTTP_OK)
            {
                throw new java.io.IOException("GitHub API returned HTTP " + responseCode); //$NON-NLS-1$
            }
            try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8)))
            {
                return JsonParser.parseReader(reader);
            }
        }
        finally
        {
            connection.disconnect();
        }
    }

    /**
     * Reads the update-check-interval preference.
     * Falls back to {@code on_startup} when the plugin/store is unavailable.
     */
    private static String readIntervalPref()
    {
        try
        {
            if (PluginState.current() != null)
            {
                String val = PluginState.current().getPreferenceStore()
                    .getString(PreferenceConstants.PREF_UPDATE_CHECK_INTERVAL);
                if (val != null && !val.isEmpty())
                {
                    return val;
                }
            }
        }
        catch (Exception ignored)
        {
            // ignore
        }
        return PreferenceConstants.DEFAULT_UPDATE_CHECK_INTERVAL;
    }

    /**
     * Returns {@code true} if {@code remote} is semantically newer than
     * {@code current}.  Both are expected to be in {@code major.minor.patch}
     * format.
     */
    static boolean isNewer(String remote, String current)
    {
        if (!VERSION.matcher(remote).matches() || !VERSION.matcher(current).matches())
        {
            return false;
        }
        String[] r = remote.split("\\."); //$NON-NLS-1$
        String[] c = current.split("\\."); //$NON-NLS-1$
        for (int i = 0; i < Math.min(r.length, c.length); i++)
        {
            int comparison = new BigInteger(r[i]).compareTo(new BigInteger(c[i]));
            if (comparison != 0)
            {
                return comparison > 0;
            }
        }
        return r.length > c.length;
    }
}
