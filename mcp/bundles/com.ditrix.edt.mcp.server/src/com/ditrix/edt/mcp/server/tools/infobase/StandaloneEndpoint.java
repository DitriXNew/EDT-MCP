/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.KIND_INFOBASE;

import java.net.URI;
import java.nio.file.Path;

import com._1c.g5.v8.dt.common.Pair;

/** Resolves names, handles and URLs for the new standalone application. */
final class StandaloneEndpoint
{
    private StandaloneEndpoint()
    {
    }

    /**
     * Computes a non-empty publication path for the standalone-server create call: a sanitized
     * (alphanumeric) infobase name, falling back to the project name (and finally a literal). EDT
     * ignores this value for a FILE-backed infobase (the publication base is hard-coded to "/"), but
     * the 7-arg API requires a non-empty string, so we always derive a sane one.
     *
     * @param infobaseName the infobase display name
     * @param projectName the project name (fallback)
     * @return the publication path (never {@code null}/empty)
     */
    static String effectivePublicationPath(String infobaseName, String projectName)
    {
        // Sanitize the infobase name to an alnum web path; fall back to the project name.
        String sanitized = infobaseName != null ? infobaseName.replaceAll("[^A-Za-z0-9]", "") : ""; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        if (!sanitized.isEmpty())
        {
            return sanitized;
        }
        String fromProject = projectName != null ? projectName.replaceAll("[^A-Za-z0-9]", "") : ""; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return fromProject.isEmpty() ? KIND_INFOBASE : fromProject;
    }

    /**
     * Returns the given string, or the empty string when it is {@code null}. Behaviour-identical to the
     * former inline {@code platform != null ? platform : ""}.
     *
     * @param value the value (may be {@code null})
     * @return {@code value}, or {@code ""} when {@code null}
     */
    static String orEmpty(String value)
    {
        return value != null ? value : ""; //$NON-NLS-1$
    }

    /**
     * Builds the "no standalone-server runtime registered" error message. Behaviour-identical to the
     * former inline string concatenation, including the optional {@code for version '...'} fragment.
     *
     * @param platform the requested platform version mask (may be {@code null}/empty)
     * @return the error message
     */
    static String noRuntimeError(String platform)
    {
        return "No standalone-server runtime registered" //$NON-NLS-1$
            + (platform != null && !platform.isEmpty() ? " for version '" + platform + "'" : "") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + ". Install a 1C platform >= 8.3.23 with the standalone server (ibsrv/ibcmd) and " //$NON-NLS-1$
            + "register it in EDT (Window -> Preferences -> 1C:Enterprise -> Installed " //$NON-NLS-1$
            + "Installations), or pass a matching platform=..."; //$NON-NLS-1$
    }

    /**
     * Resolves the effective infobase name when the caller omitted it: derives it from the infobase
     * directory's file name, falling back to the project name. Behaviour-identical to the former inline
     * {@code if (infobaseName == null || infobaseName.isEmpty()) { ... }} block — returns the original
     * name unchanged when it is non-empty.
     *
     * @param infobaseName the requested infobase name (may be {@code null}/empty)
     * @param infobaseDir the infobase directory
     * @param projectName the project name (final fallback)
     * @return the effective infobase name
     */
    static String effectiveStandaloneInfobaseName(String infobaseName, Path infobaseDir,
            String projectName)
    {
        if (infobaseName == null || infobaseName.isEmpty())
        {
            Path fileName = infobaseDir.getFileName();
            return fileName != null ? fileName.toString() : projectName;
        }
        return infobaseName;
    }

    /**
     * Casts the create-job result to a {@link Pair} when it is one, else {@code null}. Behaviour-identical
     * to the former inline {@code (result instanceof Pair) ? (Pair<?, ?>)result : null}.
     *
     * @param result the value read back from the create job
     * @return the result as a {@link Pair}, or {@code null}
     */
    static Pair<?, ?> asPair(Object result)
    {
        return (result instanceof Pair) ? (Pair<?, ?>)result : null;
    }

    /**
     * Tells whether the create-job pair carries a usable infobase handle. Behaviour-identical to the
     * former inline {@code !(pair == null || pair.getSecond() == null)} guard.
     *
     * @param pair the create-job result pair (may be {@code null})
     * @return {@code true} when the pair and its second element are both non-{@code null}
     */
    static boolean hasInfobaseHandle(Pair<?, ?> pair)
    {
        return pair != null && pair.getSecond() != null;
    }

    /**
     * Returns the first argument when it is non-empty, else the second. Behaviour-identical to the former
     * inline {@code (actualName != null && !actualName.isEmpty()) ? actualName : infobaseName}.
     *
     * @param preferred the preferred value (used when non-{@code null}/non-empty)
     * @param fallback the fallback value
     * @return {@code preferred} when non-empty, else {@code fallback}
     */
    static String firstNonEmpty(String preferred, String fallback)
    {
        return (preferred != null && !preferred.isEmpty()) ? preferred : fallback;
    }

    /**
     * The URL as a string, or {@code null} when the URL is {@code null}. Behaviour-identical to the former
     * inline {@code (url != null) ? url.toString() : null}.
     *
     * @param url the resolved web URL (may be {@code null})
     * @return the string form, or {@code null}
     */
    static String urlToString(URI url)
    {
        return (url != null) ? url.toString() : null;
    }

    /**
     * The URL's port, or {@code -1} when the URL is {@code null}. Behaviour-identical to the former inline
     * {@code (url != null) ? url.getPort() : -1}.
     *
     * @param url the resolved web URL (may be {@code null})
     * @return the port, or {@code -1}
     */
    static int urlToPort(URI url)
    {
        return (url != null) ? url.getPort() : -1;
    }
}
