// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic.api;

import java.time.Duration;
import java.util.function.BiFunction;

import org.eclipse.core.runtime.IProgressMonitor;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.bsl.model.Module;

/** Core-owned host operations; no dependency on core implementation packages. */
public interface SemanticHost
{
    enum Kind { GUI, HEADLESS }

    interface Registration extends AutoCloseable
    {
        @Override void close();
    }

    Duration DEFAULT_LEASE_DURATION = Duration.ofHours(6);

    /** Read one short batch; return only detached data, never transaction-owned objects. */
    <T> T readBatch(String projectName, String taskName, BiFunction<IBmTransaction, IProgressMonitor, T> read);

    /** Load a fresh module AST for a project-relative module path, or null if unavailable. */
    Module loadModule(String projectName, String modulePath);

    /** Return the current host kind. */
    Kind kind();

    /** Register an indexing job source until the returned registration closes. */
    Registration registerJobSource(SemanticJobSource source);

    /** Hold idle shutdown until close or expiry; on expiry request checkpoint and stop. */
    Registration acquireLease(Duration maximumDuration, Runnable onExpiry);

    /** Acquire a lease with the default six-hour maximum. */
    default Registration acquireLease(Runnable onExpiry)
    {
        return acquireLease(DEFAULT_LEASE_DURATION, onExpiry);
    }

    /** Register a bounded checkpoint/stop callback that runs before host shutdown drains. */
    Registration registerPreDrain(Runnable callback);
}
