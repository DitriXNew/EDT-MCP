// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.utils;

import java.util.regex.Pattern;

import org.eclipse.core.runtime.Platform;
import org.osgi.framework.Bundle;

import com.ditrix.edt.mcp.server.host.Log;

/** Installed EDT version shared by tools and transports. */
public final class EdtVersion
{
    private static final String EDT_CORE_BUNDLE = "com._1c.g5.v8.dt.core"; //$NON-NLS-1$
    private static final String UNKNOWN = "Unknown"; //$NON-NLS-1$
    private static final Pattern RELEASE = Pattern.compile("20\\d\\d\\.\\d"); //$NON-NLS-1$

    private EdtVersion() {}

    /**
     * Returns the EDT release (e.g. "2025.2.0.454"), or the version of the EDT core bundle when the
     * installation does not name its release: an EDT assembled from the update site carries the
     * Eclipse build id instead.
     *
     * @return EDT version or "Unknown" if cannot be determined
     */
    public static String getEdtVersion()
    {
        try
        {
            Bundle core = Platform.getBundle(EDT_CORE_BUNDLE);
            return select(System.getProperty("eclipse.buildId"), System.getProperty("product.version"), //$NON-NLS-1$ //$NON-NLS-2$
                core == null ? null : core.getVersion().toString());
        }
        catch (Exception e)
        {
            Log.error("Failed to get EDT version", e); //$NON-NLS-1$
        }
        return UNKNOWN;
    }

    static String select(String buildId, String productVersion, String coreVersion)
    {
        if (isRelease(buildId)) { return buildId; }
        if (isRelease(productVersion)) { return productVersion; }
        return coreVersion == null ? UNKNOWN : coreVersion;
    }

    private static boolean isRelease(String value)
    {
        return value != null && RELEASE.matcher(value).lookingAt();
    }
}
