// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.extension;

import com.ditrix.edt.mcp.server.utils.AdoptedBasePairs;

interface BaseDependencies
{
    /** The adopted objects of the extension against the base; throws when they cannot be read. */
    AdoptedBasePairs.Report adoptedReport(String extension, String base) throws Exception; // NOSONAR

    /** The applications of the project; with {@code inheriting}, those of its base when it has none. */
    AppsView applications(String project, boolean inheriting);
}
