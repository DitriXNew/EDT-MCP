// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.extension;


interface BaseProjects
{
    /** Refusal when EDT's project services are not available, else null. */
    String servicesRefusal();

    /** Refusal when the project is missing, closed or not an extension, else null. */
    String extensionRefusal(String project);

    /** Refusal when the base is missing, closed, not loaded or not a configuration, else null. */
    String baseRefusal(String base);

    /** The base EDT resolves for the extension; unavailable when EDT could not be asked. */
    BaseReading runtimeBase(String extension);

    /** The Base-Project declared in DT-INF/PROJECT.PMF; unavailable when the manifest could not be read. */
    BaseReading declaredBase(String extension);

    /**
     * The bytes of DT-INF/PROJECT.PMF as they are on disk now, or null when the file cannot be read (the
     * manifest is then reported as possibly changed).
     */
    byte[] manifestBytes(String extension);

    /** Refusal when the extension or the new base is not ready, else null. */
    String notReadyRefusal(String extension, String base);

    /** Refusal when the extension has unsaved editor changes (or this could not be checked), else null. */
    String unsavedRefusal(String extension);
}
