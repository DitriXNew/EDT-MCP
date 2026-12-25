// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.tools.base.MetadataBatchRunner.Env;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate.ConsentDecision;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;

/** Checks readiness and consent before handing the validated batch to the step executor. */
final class MetadataBatchExecution
{
    private MetadataBatchExecution()
    {
    }

    static String work(Env env, MetadataChangeBatch batch, boolean preview, String hash, String expected,
        MetadataBatchSteps.JobRun job)
    {
        long readyMs = job.readyMs();
        List<MetadataChangeBatch.Step> steps = batch.steps();
        BooleanSupplier cancelled = cancellation(job);
        String refusal = awaitReady(env, batch, steps.get(0), readyMs, cancelled);
        if (refusal != null)
        {
            return refusal;
        }
        Set<Integer> createdEarlier = new LinkedHashSet<>();
        Set<Integer> deferred = new LinkedHashSet<>();
        List<Map<String, Object>> problems;
        try
        {
            problems = env.reader().read(batch.projectName(), lookup -> MetadataBatchValidation.virtualProblems(batch, lookup, createdEarlier, deferred));
        }
        catch (IllegalStateException | IllegalArgumentException e)
        {
            return MetadataBatchAnswers.stopped(batch, "notReady", "The project's model could not be read, so the batch was not " //$NON-NLS-1$ //$NON-NLS-2$
                + "checked: " + e.getMessage() + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!problems.isEmpty())
        {
            return MetadataBatchAnswers.invalidBatch(batch, problems);
        }
        if (preview)
        {
            return MetadataBatchPreview.previewAnswer(env, batch, createdEarlier, deferred, cancelled);
        }
        Map<Integer, String> scopeHashes = Map.of();
        Map<Integer, String> previews = Map.of();
        if (batch.hasDelete())
        {
            previews = MetadataBatchPreview.deletePreviews(env, batch, createdEarlier, cancelled);
            Integer failed = MetadataBatchPreview.failedPreview(previews);
            if (failed != null)
            {
                return MetadataBatchAnswers.stopped(batch, "previewFailed", "The preview of delete step " + failed + " failed: " //$NON-NLS-1$ //$NON-NLS-2$
                    + MetadataChangeBatch.messageOf(previews.get(failed)) + " " + McpConstants.NOTHING_RAN); //$NON-NLS-1$
            }
            scopeHashes = MetadataBatchPreview.scopeHashes(previews);
            String current = batch.contentHash(scopeHashes);
            if (!current.equals(expected))
            {
                return MetadataBatchAnswers.hashMismatch(batch, expected);
            }
            hash = current;
        }
        var plan = MetadataBatchConsent.consentPreview(batch, previews, createdEarlier, deferred);
        if (!plan.covered().isEmpty())
        {
            ConsentDecision decision = env.consent().apply(MetadataBatchRunner.NAME, plan.preview());
            if (decision != ConsentDecision.ALLOW)
            {
                return MetadataBatchAnswers.stopped(batch, "consentDenied", DestructiveConsentGate.consentDeniedMessage(decision, MetadataBatchRunner.NAME) //$NON-NLS-1$
                    + " " + McpConstants.NOTHING_RAN); //$NON-NLS-1$
            }
        }
        return MetadataBatchSteps.runSteps(env, batch, hash, scopeHashes, plan.covered(), job, cancelled);
    }

    /** Whether the job must stop: after a committed step its own stop flag decides, before that the cancel request. */
    private static BooleanSupplier cancellation(MetadataBatchSteps.JobRun job)
    {
        BackgroundJobs.ProgressReporter progress = job.progress();
        AtomicBoolean committed = job.committed();
        AtomicBoolean stop = job.stop();
        return () -> committed.get()
            ? stop.get() || progress.remainingMillis() <= 0L
            : progress.isCancellationRequested() || progress.remainingMillis() <= 0L;
    }

    private static String awaitReady(Env env, MetadataChangeBatch batch, MetadataChangeBatch.Step first,
        long readyMs, BooleanSupplier cancelled)
    {
        Map<String, String> firstParams = MetadataBatchSteps.stepParams(batch, first, false);
        if (readyMs > 0L)
        {
            String notReady = env.ready().await(env.tools().apply(first.toolName()), firstParams, readyMs, cancelled);
            if (notReady != null)
            {
                return MetadataBatchAnswers.stopped(batch, "notReady", MetadataChangeBatch.messageOf(notReady));
            }
        }
        return null;
    }
}
