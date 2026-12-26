// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;

import java.util.List;

import org.junit.Test;

public class QuickFixRegistrationTest
{
    @Test
    public void onlyUiRegistrationsAreInteractive()
    {
        String ui = "com.e1c.v8codestyle.bsl.ui";
        String core = "com.e1c.v8codestyle.bsl";
        assertEquals("interactive", QuickFixRegistration.classify(List.of(ui, "a.ui.extra"), s -> s).cell());
        assertEquals("yes", QuickFixRegistration.classify(List.of(ui, core), s -> s).cell());
        assertEquals("yes", QuickFixRegistration.classify(List.of(core), s -> s).cell());
        assertEquals("", QuickFixRegistration.of(List.of()).cell());
    }
}
