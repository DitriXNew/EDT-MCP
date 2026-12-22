// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.utils;

import java.util.concurrent.CopyOnWriteArrayList;
import com.ditrix.edt.mcp.server.semantic.api.SemanticHost.Registration;
import com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationOutcome;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.CancellationResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.JobSnapshot;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.ProgressEntry;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs.Status;

/** Bridges optional job sources to the existing polling and cancellation renderer. */
public final class SemanticJobs
{
    private static final CopyOnWriteArrayList<SemanticJobSource> SOURCES = new CopyOnWriteArrayList<>();

    private SemanticJobs() { }

    public static Registration register(SemanticJobSource source)
    {
        if (!SOURCES.addIfAbsent(java.util.Objects.requireNonNull(source))) {
            throw new IllegalArgumentException("Semantic job source is already registered");
        }
        var closed = new java.util.concurrent.atomic.AtomicBoolean();
        return () -> { if (closed.compareAndSet(false, true)) { SOURCES.remove(source); } };
    }

    public static JobSnapshot await(String id, long waitMillis)
    {
        for (var source : SOURCES)
        {
            var snapshot = source.await(id, waitMillis);
            if (snapshot != null) { return convert(snapshot, null); }
        }
        return null;
    }

    public static CancellationResult cancel(String id)
    {
        for (var source : SOURCES)
        {
            var result = source.cancel(id);
            if (result != null)
            {
                return new CancellationResult(CancellationOutcome.valueOf(result.outcome().name()),
                    convert(result.snapshot(), result.detail()), result.detail());
            }
        }
        return null;
    }

    private static JobSnapshot convert(SemanticJobSource.Snapshot job, String cancellationDetail)
    {
        String detail = cancellationDetail == null ? "" : "\n\n" + cancellationDetail; //$NON-NLS-1$ //$NON-NLS-2$
        Object result = job.state() == SemanticJobSource.State.CANCELLED && job.result() == null
            ? "The semantic job stopped after cancellation was requested; the index keeps its last checkpoint."
                + detail
            : job.result();
        return new JobSnapshot(JobSnapshot.Origin.of(job.jobId(), job.owningTool()),
            Status.valueOf(job.state().name()),
            new JobSnapshot.Timing(job.startedAtMs(), job.completedAtMs(), job.elapsedMs()),
            job.progress().stream().map(entry -> new ProgressEntry(entry.timestampMs(), entry.message())).toList(),
            new JobSnapshot.Outcome(result, job.errorMessage(), null), job.cancellationPreview(),
            JobSnapshot.Hold.of(false, false));
    }
}
