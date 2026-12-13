// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.host;

import java.time.Duration;
import java.util.function.Consumer;

/** Supplies a short callback budget to integration tests without exposing timer internals to production. */
public final class LifetimeFixture
{
    private LifetimeFixture() { }

    public static HeadlessLifetime withCallbackBudget(HeadlessLifetime.Timer timer, Duration budget,
        Consumer<String> warning)
    {
        return new HeadlessLifetime(Duration.ZERO, timer, () -> { }, true, budget, HeadlessLifetime.STOP_GRACE, warning);
    }
}
