// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import com._1c.g5.v8.dt.validation.marker.IMarkerManager;
import com.e1c.g5.dt.core.api.dependencies.IDependenciesManager;
import com.e1c.g5.v8.dt.check.ICheckScheduler;
import com.e1c.g5.v8.dt.check.qfix.IFixManager;
import com.e1c.g5.v8.dt.check.qfix.IFixRepository;
import com.e1c.g5.v8.dt.check.settings.ICheckRepository;

/** Marker, check and quick-fix services used by project validation. */
public interface EdtValidationServices
{
    IMarkerManager getMarkerManager();

    ICheckScheduler getCheckScheduler();

    ICheckRepository getCheckRepository();

    /** Names what a check of an object also covers: its nested objects and modules. */
    IDependenciesManager getDependenciesManager();

    IFixManager getFixManager();

    IFixRepository getFixRepository();
}
